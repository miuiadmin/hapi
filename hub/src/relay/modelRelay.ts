import { createHash, randomBytes } from 'node:crypto'
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { dirname } from 'node:path'
import {
    MODEL_CALL_ADDRESS_RATE,
    MODEL_CALL_ANONYMOUS_RATE,
    MODEL_CALL_SESSION_RATE,
    MODEL_RELAY_FRAME,
    MODEL_RELAY_KEEP_ALIVE_MS,
    MODEL_RELAY_MAX_BODY_BYTES,
    MODEL_RELAY_MAX_CALL_MS,
    MODEL_RELAY_PING_MS,
    MODEL_RELAY_RUNNER_PATH,
    MODEL_RELAY_TOKEN_IDLE_MS,
    type DshProtocol,
    type ModelCallAuditRow,
    type ModelCallRateLimited,
    type ModelCallReasonCode,
    type ModelCallRefusedWithoutToken,
    type ModelCatalog,
} from '@hapi/protocol/modelCatalog'
import { dshProtocolOf, keyHoldersOf } from '../config/modelCatalog'
import { parseAccessToken } from '../utils/accessToken'
import { constantTimeEquals } from '../utils/crypto'
import { getConfiguration } from '../configuration'
import { ModelCallAudit } from './modelCallAudit'

/**
 * Calls between runners.
 *
 * A gateway's key stays on the machine that holds it. A session elsewhere
 * calls the hub's entry (`/cli/model-call/<agent>/<gateway>/<the gateway's own
 * path>`) with a session-level token; the hub hands the call to the runner of
 * a machine that holds the key, over that runner's relay socket, and the
 * answer streams back framed. Nothing here ever sees a key.
 *
 *   · one token per session and set of gateways: the hub keeps its hash — on
 *     disk too, so that a restart of the hub does not cut live sessions — and
 *     the runners keep its hash; it is refused when missing, wrong, expired
 *     or revoked, and each refusal is written down;
 *   · keep-alive frames on a stream that has nothing to deliver yet (the hub's
 *     server closes anything silent for 30 s), and a ping on each runner socket
 *     — which the hub gives up on when nothing comes back for a minute, as a
 *     runner gives up on one from which nothing comes;
 *   · one audit row per call and per refusal — never a key, a token, or content;
 *   · nothing is sent to a runner without looking at what Bun did with it: a
 *     message the server could not queue is gone (it answers 0), so the call it
 *     belonged to is ended with an error, and the socket is closed for the
 *     runner to connect again and be told everything anew.
 */

export type RelayAgent = 'claude' | 'dsh'
export type AuthStyle = 'bearer' | 'x-api-key' | 'x-goog-api-key'
const RELAY_AGENTS: readonly RelayAgent[] = ['claude', 'dsh']

/** A gateway as a session can call it through the entry: for one agent, with the protocol that agent speaks to it. */
export interface RelayGateway {
    id: string
    agent: RelayAgent
    protocol: DshProtocol
    /** Where the machine that holds the key reaches it, e.g. `https://gw.example.com/v1`. */
    gatewayBase: string
}
const gatewayKey = (sourceId: string, agent: RelayAgent): string => `${agent}:${sourceId}`

/** One token a session was given. `token` is its value, kept only in this hub's memory to give it to the session's later plans. */
interface SessionToken {
    token?: string
    hash: string
    /** What the token is good for: gateway keys (see `gatewayKey`). */
    gateways: string[]
    issuedAt: number
}
interface SessionRecord {
    /** The machine the session runs on. */
    machine: string
    tokens: SessionToken[]
    lastUsedAt: number
}
interface Stream {
    id: number
    ws: RelaySocket
    sessionId: string
    gateway: RelayGateway
    caller: string
    model: string | null
    controller: ReadableStreamDefaultController<Uint8Array>
    bytesIn: number
    bytesOut: number
    startedAt: number
    done: boolean
    /** What the gateway answered, from the holder's head frame; null until it did. */
    status: number | null
    keepAlive?: ReturnType<typeof setInterval>
    cap?: ReturnType<typeof setTimeout>
}
type RelaySocket = import('bun').ServerWebSocket<{ machineId: string; relayPing?: ReturnType<typeof setInterval>; heardFrom?: number }>
type End = 'ok' | 'cancelled' | 'error'
/** What a runner may say of an error it reports, as the hub keeps it in its record (`MODEL_CALL_REASON_CODES`); anything else is `runner-error`. */
const RUNNER_ERROR_CODES = new Set<string>(['runner-not-admitted', 'runner-no-key', 'gateway-unreachable', 'gateway-unreachable-timeout', 'gateway-unreachable-tls'])
const runnerCode = (code: unknown): ModelCallReasonCode => (typeof code === 'string' && RUNNER_ERROR_CODES.has(code) ? code as ModelCallReasonCode : 'runner-error')

/** A session keeps at most this many tokens; an older one beyond that is withdrawn (a dsh process keeps the one it was started with, so it is the oldest that go last). */
const TOKENS_PER_SESSION = 8
/** Tokens refill at `perSecond` up to `burst`; each call takes one. */
class Allowance {
    private tokens: number
    private at: number
    constructor(private readonly perSecond: number, private readonly burst: number, private readonly now: () => number) {
        this.tokens = burst
        this.at = now()
    }
    take(): boolean {
        const now = this.now()
        this.tokens = Math.min(this.burst, this.tokens + (Math.max(0, now - this.at) / 1000) * this.perSecond)
        this.at = now
        if (this.tokens < 1) return false
        this.tokens -= 1
        return true
    }
}
/** Beyond this many sessions or addresses under a limit, the table starts over: a flood from countless sources must not grow it without end. */
const MAX_LIMITED_KEYS = 10_000
const HOUR_MS = 60 * 60_000
/** One line on the hub's console every so often, come what may: who else would say that nothing happened. */
const SUMMARY_EVERY_MS = 15 * 60_000
/** Alerts are looked for this often. */
const ALERT_CHECK_MS = 60_000
/** This many calls failed or refused inside ten minutes: said through the hub's notification channel. A session whose gateway is down makes a few; twenty is nobody's good day. */
const ALERT_FAILURE_COUNT = 20
const ALERT_FAILURE_WINDOW_MS = 10 * 60_000
/** A machine online by its heartbeat, with no relay socket for this long: said — it is the one state the settings page used to call "online". */
const RELAY_DOWN_ALERT_MS = 5 * 60_000
/** The same thing is not said again within half an hour while it goes on. */
const ALERT_REPEAT_MS = 30 * 60_000
const ALERTS_OFF = ['0', 'off', 'false', 'no']
/** A write that failed is said again no sooner than this: once and never more hid a disk that stayed full. */
const WARN_EVERY_MS = 10 * 60_000

/** Calls the entry counted and did not keep one by one: in all, and with when, for the last hour. */
class Counters {
    total = 0
    private times: number[] = []
    constructor(private readonly now: () => number) {}
    note(): void {
        this.total += 1
        this.times.push(this.now())
        if (this.times.length > 150_000) this.times = this.times.filter((at) => at >= this.now() - HOUR_MS)
    }
    lastHour(): number {
        const cutoff = this.now() - HOUR_MS
        let count = 0
        for (let index = this.times.length - 1; index >= 0 && this.times[index]! >= cutoff; index -= 1) count += 1
        return count
    }
}

/** Over a relay socket from which nothing has come for this long — no pong, no frame — the hub stops talking too: the runner only thinks it is connected. */
const RELAY_SILENT_MS = 60_000
const MACHINE_ID = /^[A-Za-z0-9_-]{1,128}$/
const HOP_BY_HOP = new Set(['host', 'connection', 'keep-alive', 'transfer-encoding', 'upgrade', 'te', 'trailer', 'content-length', 'proxy-authorization'])
const TOKEN_PLACES = ['authorization', 'x-api-key', 'x-goog-api-key']
const sha = (value: string): string => createHash('sha256').update(value).digest('hex')
const utf8 = new TextEncoder()

export interface ModelRelayDeps {
    /** Whether `machineId` is a machine this hub knows (a runner may only open a relay socket for itself). */
    isKnownMachine?: (machineId: string) => boolean
    /**
     * Whether a machine's runner is online by its heartbeat. The entry's answer when no holder of a
     * gateway's key is connected says which it is: the machine is not online, or it is and only its
     * relay socket is missing. Absent, the entry says only what it knows.
     */
    isMachineOnline?: (machineId: string) => boolean
    /**
     * Where an alert is sent (the hub's notification channel): when many calls fail at once, or a
     * machine is online without its relay socket. Nothing is sent without it; `HAPI_MODEL_RELAY_ALERTS`
     * = off turns it off even then.
     */
    notify?: (message: string) => void | Promise<void>
    /** How the hub names a machine, when it does: an alert says that name beside the id. */
    machineName?: (machineId: string) => string | null
    /** How often the one line on the relay is put on the hub's console. */
    summaryEveryMs?: number
    /** Where the hub keeps the hashes of session tokens and its record of calls: the hub's data directory. Nothing is kept on disk without it. */
    dataDir?: string
    maxCallMs?: number
    tokenIdleMs?: number
    now?: () => number
}

/** The file is written whole, under a lock of its own: one hub writes it. */
interface TokenFile {
    version: 1
    sessions: Array<{ id: string; machine: string; lastUsedAt: number; tokens: Array<{ hash: string; gateways: string[]; issuedAt: number }> }>
}

export class ModelRelayService {
    private readonly gateways = new Map<string, RelayGateway>()
    /** Gateway key → the machines that hold a key for it. */
    private readonly holders = new Map<string, string[]>()
    /** The key a call names when it names a gateway by an id it no longer has (merged into another on upgrade) → that gateway's key now. */
    private readonly formerKeys = new Map<string, string>()
    private readonly sockets = new Map<string, RelaySocket>()
    private readonly sessions = new Map<string, SessionRecord>()
    private readonly byHash = new Map<string, { sessionId: string; token: SessionToken }>()
    private readonly streams = new Map<number, Stream>()
    private readonly audit: ModelCallAudit
    /** Calls refused for want of a valid session token: counted, not kept (they name no session, and their senders need not be the hub's own). */
    private readonly noToken = new Counters(() => this.now())
    private readonly noTokenByReason = new Map<ModelCallReasonCode, number>()
    private readonly limited = new Counters(() => this.now())
    private readonly limitedByScope = { session: 0, address: 0 }
    private readonly sessionAllowances = new Map<string, Allowance>()
    /** Per address, for calls that carry a valid session token only. */
    private readonly addressAllowances = new Map<string, Allowance>()
    /** Per address, for calls that carry none: apart from the other, so that a flood cannot crowd out the sessions behind the same address. */
    private readonly anonymousAllowances = new Map<string, Allowance>()
    /** What went through the entry since the last line on the console. */
    private readonly window = { calls: 0, ok: 0, error: 0, refused: 0, byReason: new Map<string, number>(), opened: 0, closed: 0, dropped: 0 }
    /** When calls failed or were refused, with why: the last ten minutes are read off this for an alert. */
    private failures: Array<{ at: number; code: string }> = []
    /** Machines that hold a key and whose relay socket closed, with when: one online for long without it is news. */
    private readonly relayDownSince = new Map<string, number>()
    /** When each thing was last put on the console, and when it was last sent: sent only while alerts are on. */
    private readonly saidAt = new Map<string, number>()
    private readonly sentAt = new Map<string, number>()
    private tokenFileFailures = 0
    private tokenFileWarnedAt: number | null = null
    private readonly summaryEveryMs: number
    private readonly notify: ((message: string) => void | Promise<void>) | undefined
    private readonly tokenFile: string | undefined
    private readonly known: ((machineId: string) => boolean) | undefined
    private machineOnline: ((machineId: string) => boolean) | undefined
    private machineNameOf: ((machineId: string) => string | null) | undefined
    private readonly now: () => number
    private readonly maxCallMs: number
    private readonly tokenIdleMs: number
    private nextId = 1
    private timers: Array<ReturnType<typeof setInterval>> = []

    constructor(private readonly deps: ModelRelayDeps = {}) {
        this.known = deps.isKnownMachine
        this.machineOnline = deps.isMachineOnline
        this.machineNameOf = deps.machineName
        this.now = deps.now ?? Date.now
        this.maxCallMs = deps.maxCallMs ?? MODEL_RELAY_MAX_CALL_MS
        this.tokenIdleMs = deps.tokenIdleMs ?? MODEL_RELAY_TOKEN_IDLE_MS
        this.summaryEveryMs = deps.summaryEveryMs ?? SUMMARY_EVERY_MS
        this.notify = deps.notify
        const dir = deps.dataDir
        this.tokenFile = dir ? `${dir}/model-relay-tokens.json` : undefined
        this.audit = new ModelCallAudit(dir ? `${dir}/model-call-audit.jsonl` : undefined, this.now)
        this.loadTokens()
        this.audit.start()
    }

    private log(message: string): void {
        console.info(`[MODEL RELAY] ${message}`)
    }

    /** What runs as long as the hub does: tokens nobody has used for long enough are dropped, and the record of calls is trimmed. */
    startTimers(): void {
        this.stopTimers()
        this.timers = [
            setInterval(() => this.sweep(), 10 * 60_000),
            setInterval(() => this.audit.prune(), 6 * 60 * 60_000),
            setInterval(() => this.logSummary(), this.summaryEveryMs),
            setInterval(() => this.checkAlerts(), ALERT_CHECK_MS),
        ]
    }

    /** One line on the hub's console about the relay, every so often — also when nothing went on. */
    logSummary(): void {
        const w = this.window
        const refused = [...w.byReason].sort((a, b) => b[1] - a[1]).map(([code, count]) => `${code} ${count}`).join(', ')
        const connected = [...this.sockets.values()].filter((ws) => ws.readyState === 1).length
        this.log(`last ${Math.round(this.summaryEveryMs / 60_000)} min: ${w.calls} call(s) through the entry (ok ${w.ok}, error ${w.error}, refused ${w.refused}${refused ? `: ${refused}` : ''}); ` +
            `refused without a token ${this.noToken.total} (rate-limited ${this.limited.total}) since the hub started; ` +
            `relay sockets: ${w.opened} opened, ${w.closed} closed, ${connected} connected now; frames dropped ${w.dropped}; ` +
            `audit write failures ${this.audit.failures}; token file write failures ${this.tokenFileFailures}`)
        w.calls = 0
        w.ok = 0
        w.error = 0
        w.refused = 0
        w.byReason.clear()
        w.opened = 0
        w.closed = 0
        w.dropped = 0
    }

    /**
     * Whether anyone but the log should hear of the relay: many calls failing at once, or a machine
     * online with no relay socket. Sent through the channel the hub was given, each thing once in
     * half an hour, and not at all with `HAPI_MODEL_RELAY_ALERTS` off.
     */
    checkAlerts(): void {
        const now = this.now()
        this.failures = this.failures.filter((failure) => failure.at >= now - ALERT_FAILURE_WINDOW_MS)
        if (this.failures.length >= ALERT_FAILURE_COUNT) {
            const byCode = new Map<string, number>()
            for (const failure of this.failures) byCode.set(failure.code, (byCode.get(failure.code) ?? 0) + 1)
            const breakdown = [...byCode].sort((a, b) => b[1] - a[1]).map(([code, count]) => `${code} ${count}`).join(', ')
            this.say('failures', `${this.failures.length} call(s) through the entry failed or were refused in the last ${Math.round(ALERT_FAILURE_WINDOW_MS / 60_000)} minutes (${breakdown})`)
        }
        for (const [machineId, since] of this.relayDownSince) {
            if (now - since < RELAY_DOWN_ALERT_MS) continue
            const minutes = Math.round((now - since) / 60_000)
            // A machine that is simply offline is not news; one that is online and cannot relay is.
            if (!this.machineOnline?.(machineId)) continue
            const name = this.machineNameOf?.(machineId)
            this.say(`relay-down:${machineId}`, `machine ${name && name !== machineId ? `${name} (${machineId})` : machineId} has been online for ${minutes} minutes without its relay socket connected: calls to the gateways it holds a key for are refused`)
        }
    }

    private say(key: string, message: string): void {
        const now = this.now()
        const said = this.saidAt.get(key)
        if (said === undefined || now - said >= ALERT_REPEAT_MS) {
            this.saidAt.set(key, now)
            this.log(`alert: ${message}`)
        }
        const flag = process.env.HAPI_MODEL_RELAY_ALERTS
        if (!this.notify || (flag !== undefined && ALERTS_OFF.includes(flag.trim().toLowerCase()))) return
        // Sent on its own count: off for a while and then on again, an alert still out there is sent.
        const sent = this.sentAt.get(key)
        if (sent !== undefined && now - sent < ALERT_REPEAT_MS) return
        this.sentAt.set(key, now)
        Promise.resolve()
            .then(() => this.notify!(message))
            .catch((error: unknown) => { console.warn(`[MODEL RELAY] could not send an alert (${message}): ${error instanceof Error ? error.message : String(error)}`) })
    }

    /** Whether the machine's runner has its relay socket connected just now — which is not the same as the machine being online by its heartbeat. */
    isConnected(machineId: string): boolean {
        const ws = this.sockets.get(machineId)
        return ws !== undefined && ws.readyState === 1
    }

    /** See `ModelRelayDeps.isMachineOnline`; the web server gives the relay the engine's answer once there is an engine. */
    setMachineOnlineLookup(lookup: ((machineId: string) => boolean) | undefined): void {
        this.machineOnline = lookup
    }

    /** See `ModelRelayDeps.machineName`. */
    setMachineNameLookup(lookup: ((machineId: string) => string | null) | undefined): void {
        this.machineNameOf = lookup
    }

    stopTimers(): void {
        for (const timer of this.timers.splice(0)) clearInterval(timer)
    }

    /**
     * The hub's catalog: which gateways there are, for which agent, and which machines hold a key for each.
     * A runner's relay socket that was open before this is told every token now, as one that opens
     * after it is told in `onOpen`: which of the two came first must not matter to a session that
     * calls through a gateway from before the hub restarted.
     */
    setCatalog(catalog: ModelCatalog | null): void {
        this.gateways.clear()
        this.holders.clear()
        this.formerKeys.clear()
        for (const source of catalog?.sources ?? []) {
            // Ids this gateway had before (an upgrade merges gateways of one address and keeps the survivor's
            // earlier ids as former ones): a session given the gateway under one of them goes on naming it so.
            const formerIds = (source as { formerIds?: unknown }).formerIds
            for (const agent of RELAY_AGENTS) {
                if (!source[agent]) continue
                const key = gatewayKey(source.id, agent)
                this.gateways.set(key, { id: source.id, agent, protocol: agent === 'dsh' ? dshProtocolOf(source) : 'anthropic-messages', gatewayBase: source.baseUrl })
                this.holders.set(key, keyHoldersOf(catalog as ModelCatalog, source.id, agent))
                if (Array.isArray(formerIds)) for (const formerId of formerIds) if (typeof formerId === 'string') this.formerKeys.set(gatewayKey(formerId, agent), key)
            }
        }
        if (this.sockets.size > 0) {
            for (const [sessionId, record] of this.sessions) for (const token of record.tokens) this.register(sessionId, record, token)
        }
        // A machine that holds a key and has no relay socket is watched from here: the hub's start, or a
        // change of the catalog, is when "online without its relay socket" begins for it — not only a
        // close seen by this hub. (After the hub's own restart no close was seen, and that is the usual case.)
        const holders = new Set([...this.holders.values()].flat())
        // A machine the catalog no longer has holding a key is no longer watched: with the catalog off nothing is
        // relayed, and there is no call of a gateway of that machine that would be refused for want of its socket.
        for (const machineId of [...this.relayDownSince.keys()]) if (!holders.has(machineId)) this.relayDownSince.delete(machineId)
        for (const machineId of holders) {
            if (!this.sockets.has(machineId) && !this.relayDownSince.has(machineId)) this.relayDownSince.set(machineId, this.now())
        }
    }

    /** Calls refused for want of a valid session token since the hub started, in all and in the last hour, by reason — counted, never kept one by one. */
    refusedWithoutToken(): ModelCallRefusedWithoutToken {
        return { total: this.noToken.total, lastHour: this.noToken.lastHour(), byReason: Object.fromEntries(this.noTokenByReason) }
    }

    /** Calls the entry answered 429, counted the same way. */
    rateLimited(): ModelCallRateLimited {
        return { total: this.limited.total, lastHour: this.limited.lastHour(), byScope: { ...this.limitedByScope } }
    }

    /** The newest rows of the record of calls, for the settings page. */
    recentCalls(limit = 200, machine?: string): ModelCallAuditRow[] {
        return this.audit.recent(limit, machine)
    }

    // ------------------------------------------------------------------ what issues and withdraws session tokens
    /**
     * The session's token for gateways that are not on its machine. The token
     * a session already has is kept as long as it covers these gateways (a dsh
     * process goes on using the one it was started with); otherwise a new one
     * is minted, and the old ones stay good until the session ends. Its hash —
     * never the token — is registered with each runner that holds one of the keys.
     */
    tokenFor(input: { sessionId: string; machine: string; gateways: Array<{ sourceId: string; agent: RelayAgent }> }): string {
        const now = this.now()
        const keys = [...new Set(input.gateways.map((gateway) => gatewayKey(gateway.sourceId, gateway.agent)))]
        const record = this.sessions.get(input.sessionId)
        const current = record?.tokens.at(-1)
        if (record && current?.token !== undefined && now - record.lastUsedAt < this.tokenIdleMs && keys.every((key) => current.gateways.includes(key))) {
            record.lastUsedAt = now
            this.register(input.sessionId, record, current)
            return current.token
        }
        const token = randomBytes(24).toString('base64url')
        const minted: SessionToken = { token, hash: sha(token), gateways: keys, issuedAt: now }
        // The session is in use right now, whatever its token was doing before.
        const next: SessionRecord = record ? { ...record, machine: input.machine, lastUsedAt: now } : { machine: input.machine, tokens: [], lastUsedAt: now }
        next.tokens.push(minted)
        this.byHash.set(minted.hash, { sessionId: input.sessionId, token: minted })
        this.sessions.set(input.sessionId, next)
        // A session with more tokens than are kept loses its oldest.
        for (const dropped of next.tokens.splice(0, Math.max(0, next.tokens.length - TOKENS_PER_SESSION))) {
            this.byHash.delete(dropped.hash)
            for (const ws of this.sockets.values()) this.tell(ws, { t: 'revoke', session: input.sessionId, tokenHash: dropped.hash })
        }
        this.register(input.sessionId, next, minted)
        this.saveTokens()
        this.log(`token issued for session ${input.sessionId} on machine ${input.machine} (${keys.length} gateway(s))`)
        return token
    }

    /**
     * The gateways the session's tokens are for, as the tokens name them
     * (`agent:gateway`), newest token last. None when the hub holds no token for
     * the session. Read-only, for the hub to find a session's gateway when its
     * row has none: a token is always for the gateway the session was calling.
     */
    gatewaysOf(sessionId: string): string[] {
        return (this.sessions.get(sessionId)?.tokens ?? []).flatMap((token) => token.gateways)
    }

    /** The sessions the hub holds tokens for. */
    sessionsWithTokens(): string[] {
        return [...this.sessions.keys()]
    }

    /**
     * The session was used just now (a prompt reached it), so its token is
     * not idle. Whether the hub still has a token for the session: false when
     * it was swept for lying unused, withdrawn, or never given.
     */
    touch(sessionId: string): boolean {
        const record = this.sessions.get(sessionId)
        if (!record) return false
        record.lastUsedAt = this.now()
        return true
    }

    /** The session ended: every token it was given is refused from now on, here and on the runners. */
    revokeSession(sessionId: string): boolean {
        const record = this.sessions.get(sessionId)
        if (!record) return false
        this.sessions.delete(sessionId)
        for (const token of record.tokens) this.byHash.delete(token.hash)
        for (const ws of this.sockets.values()) this.tell(ws, { t: 'revoke', session: sessionId })
        this.saveTokens()
        return true
    }

    /** The catalog was switched off: no session reaches anything through the hub any more. */
    revokeAll(): number {
        const count = this.sessions.size
        for (const sessionId of [...this.sessions.keys()]) this.revokeSession(sessionId)
        for (const stream of this.streams.values()) {
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: 'the model catalog was switched off' }))
            this.abortAt(stream, 'error', 'the catalog was switched off', 'catalog-switched-off')
            this.closeController(stream)
        }
        return count
    }

    /** Tokens of sessions nobody used for long enough are dropped. */
    sweep(): void {
        const now = this.now()
        let dropped = 0
        for (const [sessionId, record] of this.sessions) {
            if (now - record.lastUsedAt < this.tokenIdleMs) continue
            this.revokeSession(sessionId)
            dropped += 1
        }
        if (dropped > 0) this.log(`${dropped} session token(s) dropped for lying unused ${Math.round(this.tokenIdleMs / 3_600_000)} h`)
        else this.saveTokens()
    }

    // ------------------------------------------------------------------ the runner socket
    /** `MODEL_RELAY_RUNNER_PATH`: a runner opens its relay socket here. A Response refuses; `undefined` means upgraded. */
    upgrade(req: Request, server: { upgrade: (req: Request, opts?: unknown) => boolean }, url: URL): Response | undefined {
        const header = req.headers.get('authorization') ?? ''
        const parsed = header.startsWith('Bearer ') ? parseAccessToken(header.slice(7)) : null
        if (!parsed || !constantTimeEquals(parsed.baseToken, getConfiguration().cliApiToken)) return new Response('not a runner of this hub', { status: 401 })
        const machineId = url.searchParams.get('machineId') ?? ''
        if (!MACHINE_ID.test(machineId) || (this.known && !this.known(machineId))) return new Response('not a machine of this hub', { status: 403 })
        return server.upgrade(req, { data: { machineId, relay: true } }) ? undefined : new Response('upgrade failed', { status: 500 })
    }

    onOpen(ws: RelaySocket): void {
        const previous = this.sockets.get(ws.data.machineId)
        if (previous) previous.close(4001, 'replaced by a newer connection of the same runner')
        this.sockets.set(ws.data.machineId, ws)
        this.window.opened += 1
        this.relayDownSince.delete(ws.data.machineId)
        ws.data.heardFrom = this.now()
        ws.data.relayPing = setInterval(() => this.pingSockets(), MODEL_RELAY_PING_MS)
        // A runner that comes back (after a restart) knows none of the tokens: every token of every
        // session that may still be live is registered again, whether or not this machine holds a key.
        let again = 0
        for (const [sessionId, record] of this.sessions) {
            for (const token of record.tokens) this.register(sessionId, record, token, ws)
            again += 1
        }
        this.log(`runner of machine ${ws.data.machineId} connected its relay socket (${again} session(s) known)`)
    }

    /** A pong to one of the hub's pings: the socket is alive. */
    onPong(ws: RelaySocket): void {
        if (this.sockets.get(ws.data.machineId) === ws) ws.data.heardFrom = this.now()
    }

    /**
     * On every ping: each relay socket is asked whether it is still there — with a WebSocket ping, which
     * no client shows to the runner, and with a frame it can see, so that a runner may give up on a
     * socket from which nothing comes — and one from which nothing has come for a minute, not even a
     * pong Bun answers by itself, is closed: the machine behind it is asleep or gone, and only the
     * runner thinks otherwise.
     */
    pingSockets(): void {
        for (const ws of this.sockets.values()) {
            if (ws.readyState !== 1) continue
            if (this.now() - (ws.data.heardFrom ?? 0) > RELAY_SILENT_MS) {
                this.log(`closed the relay socket of machine ${ws.data.machineId}: nothing came over it for ${Math.round(RELAY_SILENT_MS / 1000)} s`)
                this.dropConnection(ws, 4003, 'nothing came over this relay socket for a minute')
                continue
            }
            try { ws.ping() } catch { /* closing */ }
            // A ping that cannot be queued is not worth a closed socket: a big body is on its way, that is all.
            this.send(ws, { t: 'ping' })
        }
    }

    onMessage(ws: RelaySocket, message: string | ArrayBuffer | Uint8Array): void {
        ws.data.heardFrom = this.now()
        if (typeof message === 'string') {
            // A frame that is not JSON is the runner's doing, not Bun's to catch: dropped, said, and the socket stays.
            let frame: { t: string; id?: number; status?: number; headers?: Record<string, string>; message?: string; code?: unknown }
            try {
                frame = JSON.parse(message)
            } catch {
                this.log(`dropped a text frame from machine ${ws.data.machineId} that is not JSON (${message.length} characters)`)
                return
            }
            const stream = frame.id === undefined ? undefined : this.streams.get(frame.id)
            if (!stream || stream.ws !== ws || stream.done) return
            if (frame.t === 'head') {
                stream.status = typeof frame.status === 'number' ? frame.status : null
                this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.HEAD, { status: frame.status, headers: frame.headers }))
            }
            if (frame.t === 'end') this.closeWell(stream)
            if (frame.t === 'error') {
                this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: frame.message }))
                this.finish(stream, 'error', frame.message, runnerCode(frame.code))
                this.closeController(stream)
            }
            return
        }
        const bytes = message instanceof ArrayBuffer ? new Uint8Array(message) : message instanceof Uint8Array ? message : new Uint8Array(message)
        if (bytes.byteLength < 4) return
        const stream = this.streams.get(new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(0))
        if (!stream || stream.ws !== ws || stream.done) return
        const payload = bytes.subarray(4)
        stream.bytesOut += payload.byteLength
        this.emit(stream, this.dataFrame(MODEL_RELAY_FRAME.DATA, payload))
    }

    onClose(ws: RelaySocket, code: number, reason: string): void {
        clearInterval(ws.data.relayPing)
        this.window.closed += 1
        if ([...this.holders.values()].some((machines) => machines.includes(ws.data.machineId))) this.relayDownSince.set(ws.data.machineId, this.now())
        if (this.sockets.get(ws.data.machineId) === ws) this.sockets.delete(ws.data.machineId)
        for (const stream of [...this.streams.values()]) {
            if (stream.ws !== ws) continue
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: "the machine holding this gateway's key went away" }))
            this.finish(stream, 'error', 'runner went away', 'holder-went-away')
            this.closeController(stream)
        }
        this.log(`runner of machine ${ws.data.machineId} closed its relay socket (${code}${reason ? ` ${String(reason).slice(0, 120)}` : ''})`)
    }

    // ------------------------------------------------------------------ the entry a session calls
    /**
     * `MODEL_CALL_PREFIX<agent>/<gateway>/<rest>`: the gateway's answer, framed;
     * or an ordinary HTTP error said before anything began.
     */
    async call(req: Request, agent: RelayAgent, sourceId: string, rest: string, client: { address: string | null } = { address: null }): Promise<Response> {
        // What the call names, and what the catalog calls that gateway now (the same, unless the id was merged away).
        const asked = gatewayKey(sourceId, agent)
        const key = this.currentKey(asked)
        const authorization = req.headers.get('authorization')
        const bearer = Boolean(authorization?.startsWith('Bearer '))
        const token = bearer ? authorization!.slice(7) : req.headers.get('x-goog-api-key') ?? req.headers.get('x-api-key') ?? undefined
        const authStyle: AuthStyle = bearer ? 'bearer' : req.headers.get('x-goog-api-key') !== null ? 'x-goog-api-key' : 'x-api-key'
        const found = token === undefined ? undefined : this.byHash.get(sha(token))
        const record = found ? this.sessions.get(found.sessionId) : undefined
        /** The refusal is written down with its code; one for want of a holder names the machine that was missing. */
        const refuse = (status: number, reason: string, reasonCode: ModelCallReasonCode, provider: string | null = null): Response => {
            this.window.calls += 1
            this.window.refused += 1
            this.window.byReason.set(reasonCode, (this.window.byReason.get(reasonCode) ?? 0) + 1)
            this.failures.push({ at: this.now(), code: reasonCode })
            this.audit.add({ at: this.now(), sessionId: found?.sessionId ?? null, caller: record?.machine ?? null, provider, gateway: this.gateways.get(key)?.id ?? sourceId, model: null, end: 'refused', reason, reasonCode, status: null, bytesIn: 0, bytesOut: 0, ms: 0 })
            return Response.json({ type: 'error', error: { type: status === 401 ? 'authentication_error' : 'api_error', message: reason } }, { status })
        }
        // Without a valid token a call names no session: counted, not kept — the page's rows are for calls — and it has an allowance of its own.
        if (token === undefined) return this.refuseNoToken(client, 401, 'no session token', 'no-token')
        if (!found || !record) return this.refuseNoToken(client, 401, 'not a token of any live session', 'token-unknown')
        // The address's allowance is spent on calls that carry a valid token only: behind the hub's reverse proxy every caller has one address (see MODEL_CALL_ADDRESS_RATE).
        if (!this.allowance(this.addressAllowances, client.address ?? '', MODEL_CALL_ADDRESS_RATE).take()) return this.tooMany('address')
        if (this.now() - record.lastUsedAt >= this.tokenIdleMs) {
            this.revokeSession(found.sessionId)
            return refuse(401, 'the session token expired', 'token-expired')
        }
        // The token was given the gateway under the id of its time — the one the call names, or another that is the same gateway now.
        if (!found.token.gateways.some((given) => given === asked || this.currentKey(given) === key)) return refuse(403, 'this session was not given this gateway', 'gateway-not-given')
        const gateway = this.gateways.get(key)
        if (!gateway) return refuse(404, 'no such gateway', 'gateway-unknown')
        if (!this.allowance(this.sessionAllowances, found.sessionId, MODEL_CALL_SESSION_RATE).take()) return this.tooMany('session')
        const noHolder = (): Response => {
            const [reason, reasonCode, provider] = this.noHolderConnected(key)
            return refuse(503, reason, reasonCode, provider)
        }
        const ws = this.holderOf(key)
        if (!ws) return noHolder()
        const declared = Number(req.headers.get('content-length') ?? '0')
        if (declared > MODEL_RELAY_MAX_BODY_BYTES) return refuse(413, 'the request is larger than the hub takes', 'body-too-large')
        const body = new Uint8Array(await req.arrayBuffer())
        if (body.byteLength > MODEL_RELAY_MAX_BODY_BYTES) return refuse(413, 'the request is larger than the hub takes', 'body-too-large')
        // What was so before the body was read may not be any more: the session may have ended, the runner
        // closed its socket (a restart, the hub's own restart a moment ago). Look again.
        if (this.byHash.get(found.token.hash)?.token !== found.token) return refuse(401, 'not a token of any live session', 'token-unknown')
        const holder = this.holderOf(key)
        if (!holder) return noHolder()
        record.lastUsedAt = this.now()

        let model: string | null = null
        try {
            const parsed = JSON.parse(new TextDecoder().decode(body)) as { model?: unknown }
            if (typeof parsed.model === 'string') model = parsed.model
        } catch { /* a body that is not JSON names no model */ }
        if (!model && gateway.protocol === 'google-generative-ai') model = /\/models\/([^:]+):/.exec(rest)?.[1] ?? null

        const id = this.nextId++
        const caller = record.machine
        let stream!: Stream
        const answer = new ReadableStream<Uint8Array>({
            start: (controller) => {
                stream = { id, ws: holder, sessionId: found.sessionId, gateway, caller, model, controller, bytesIn: body.byteLength, bytesOut: 0, startedAt: this.now(), done: false, status: null }
            },
            // The session went away: tell the runner at once.
            cancel: () => this.abortAt(stream, 'cancelled'),
        })
        this.streams.set(id, stream)
        stream.keepAlive = setInterval(() => this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.KEEP_ALIVE, {})), MODEL_RELAY_KEEP_ALIVE_MS)
        stream.cap = setTimeout(() => {
            if (stream.done) return
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: `the call ran past the hub's limit of ${Math.round(this.maxCallMs / 1000)} s` }))
            this.abortAt(stream, 'error', `over the hub's limit of ${this.maxCallMs} ms`, 'hub-time-limit')
            this.closeController(stream)
        }, this.maxCallMs)
        req.signal.addEventListener('abort', () => this.abortAt(stream, 'cancelled'))

        const headers: Record<string, string> = {}
        req.headers.forEach((value, name) => {
            const lower = name.toLowerCase()
            if (!HOP_BY_HOP.has(lower) && !TOKEN_PLACES.includes(lower)) headers[lower] = value
        })
        const told = this.send(holder, { t: 'open', id, session: found.sessionId, tokenHash: found.token.hash, authStyle, source: gateway, method: req.method, path: rest, headers, bodyBytes: body.byteLength })
        const handed = told && this.send(holder, this.withStreamId(id, body))
        if (!told || !handed) {
            // Bun dropped a frame: the runner has half a call at most. The call is ended here and now,
            // then the socket is closed — the only way to take the half call back on the runner — which
            // ends whatever else was on its way to it as a runner going away.
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: "the machine holding this gateway's key could not be reached just now" }))
            this.finish(stream, 'error', 'a frame to the holder was dropped', 'holder-frame-dropped')
            this.closeController(stream)
            this.dropConnection(holder)
        }
        return new Response(answer, { status: 200, headers: { 'content-type': 'application/vnd.hapi.model-relay', 'cache-control': 'no-cache' } })
    }

    // ------------------------------------------------------------------ inside
    /**
     * A call without a valid session token: said so, and counted — never a row. Past what the
     * address may send without a token (`MODEL_CALL_ANONYMOUS_RATE`) it is answered 429 and
     * counted as that: the flood itself is limited, and apart from the sessions' allowance.
     */
    private refuseNoToken(client: { address: string | null }, status: number, reason: string, reasonCode: ModelCallReasonCode): Response {
        if (!this.allowance(this.anonymousAllowances, client.address ?? '', MODEL_CALL_ANONYMOUS_RATE).take()) return this.tooMany('address')
        this.noToken.note()
        this.noTokenByReason.set(reasonCode, (this.noTokenByReason.get(reasonCode) ?? 0) + 1)
        return Response.json({ type: 'error', error: { type: status === 401 ? 'authentication_error' : 'api_error', message: reason } }, { status })
    }

    private tooMany(scope: 'session' | 'address'): Response {
        this.limited.note()
        this.limitedByScope[scope] += 1
        return Response.json({ type: 'error', error: { type: 'rate_limit_error', message: `too many calls from this ${scope}`, reasonCode: scope === 'session' ? 'rate-limited-session' : 'rate-limited-address' } }, { status: 429 })
    }

    private allowance(table: Map<string, Allowance>, key: string, rate: { perSecond: number; burst: number }): Allowance {
        let allowance = table.get(key)
        if (allowance === undefined) {
            if (table.size >= MAX_LIMITED_KEYS) table.clear()
            allowance = new Allowance(rate.perSecond, rate.burst, () => this.now())
            table.set(key, allowance)
        }
        return allowance
    }

    /**
     * The answer when no holder of the gateway's key is connected, as the refusal takes it: what is
     * wrong, in so far as the hub can tell — the machine is not online, or it is and its runner's relay
     * socket is not connected (the hub has just restarted; or the runner's socket only looks open).
     */
    private noHolderConnected(key: string): [reason: string, reasonCode: ModelCallReasonCode, provider: string | null] {
        const holders = this.holders.get(key) ?? []
        const online = this.machineOnline ? holders.filter((machineId) => this.machineOnline!(machineId)) : undefined
        if (online === undefined) return ["no machine holding this gateway's key is connected to the hub right now", 'holder-not-connected', holders[0] ?? null]
        // The first holder in the catalog's order is the one that would have been asked.
        return online.length > 0
            ? ["the machine holding this gateway's key is online, but its relay connection to the hub is not up", 'holder-relay-disconnected', online[0]!]
            : ["the machine holding this gateway's key is not online", 'holder-offline', holders[0] ?? null]
    }

    /** The key of the gateway as the catalog has it now: a former id of a gateway leads to that gateway. */
    private currentKey(key: string): string {
        return this.formerKeys.get(key) ?? key
    }

    /** A connected machine that holds a key for the gateway: the first one in the catalog's order. */
    private holderOf(key: string): RelaySocket | undefined {
        for (const machineId of this.holders.get(key) ?? []) {
            const ws = this.sockets.get(machineId)
            if (ws && ws.readyState === 1) return ws
        }
        return undefined
    }

    /** Tell the runners that hold one of the gateways' keys the token's hash — one runner only when `only` is named. */
    private register(sessionId: string, record: SessionRecord, token: SessionToken, only?: RelaySocket): void {
        const byHolder = new Map<string, RelayGateway[]>()
        for (const wanted of token.gateways) {
            const key = this.currentKey(wanted)
            const gateway = this.gateways.get(key)
            if (!gateway) continue
            for (const holder of this.holders.get(key) ?? []) byHolder.set(holder, [...(byHolder.get(holder) ?? []), gateway])
        }
        for (const [holder, list] of byHolder) {
            const ws = this.sockets.get(holder)
            if (!ws || ws.readyState !== 1 || (only && ws !== only)) continue
            this.tell(ws, { t: 'register', session: sessionId, tokenHash: token.hash, sources: list })
        }
    }

    /**
     * A frame to a runner that must reach it (a registration, a withdrawal), and whether it is on its
     * way. Bun's `send` answers 0 for a message it dropped (too much waiting on that socket already)
     * and throws on a socket that is no longer open; either way the runner will not get it, and the
     * socket is closed so that the runner connects again — its `onOpen` tells it every token anew.
     */
    private tell(ws: RelaySocket, frame: Record<string, unknown>): boolean {
        const queued = this.send(ws, frame)
        if (!queued) this.dropConnection(ws)
        return queued
    }

    /** A frame to a runner, and whether Bun took it. The caller decides what a dropped frame means. */
    private send(ws: RelaySocket, frame: Record<string, unknown> | Uint8Array): boolean {
        try { return ws.send(frame instanceof Uint8Array ? frame : JSON.stringify(frame)) !== 0 } catch { return false }
    }

    private dropConnection(ws: RelaySocket, code = 4002, reason = 'the hub could not get a frame through'): void {
        if (code === 4002) this.window.dropped += 1
        try { ws.close(code, reason) } catch { /* already closed */ }
    }

    private loadTokens(): void {
        if (!this.tokenFile) return
        try {
            const parsed = JSON.parse(readFileSync(this.tokenFile, 'utf8')) as TokenFile
            if (parsed?.version !== 1 || !Array.isArray(parsed.sessions)) return
            for (const saved of parsed.sessions.slice(0, 5000)) {
                if (typeof saved.id !== 'string' || typeof saved.machine !== 'string' || !Array.isArray(saved.tokens)) continue
                const record: SessionRecord = { machine: saved.machine, tokens: [], lastUsedAt: typeof saved.lastUsedAt === 'number' ? saved.lastUsedAt : this.now() }
                for (const savedToken of saved.tokens.slice(0, TOKENS_PER_SESSION)) {
                    if (typeof savedToken.hash !== 'string' || !/^[0-9a-f]{64}$/.test(savedToken.hash) || !Array.isArray(savedToken.gateways)) continue
                    // The token itself was in the memory of the hub that minted it; its hash is what a call is checked against.
                    const token: SessionToken = { hash: savedToken.hash, gateways: savedToken.gateways.filter((key): key is string => typeof key === 'string'), issuedAt: typeof savedToken.issuedAt === 'number' ? savedToken.issuedAt : this.now() }
                    record.tokens.push(token)
                    this.byHash.set(token.hash, { sessionId: saved.id, token })
                }
                if (record.tokens.length > 0) this.sessions.set(saved.id, record)
            }
        } catch {
            // No file yet, or one that cannot be read: the hub starts with no session token known.
        }
    }

    private saveTokens(): void {
        if (!this.tokenFile) return
        const file: TokenFile = {
            version: 1,
            sessions: [...this.sessions].slice(0, 5000).map(([id, record]) => ({
                id,
                machine: record.machine,
                lastUsedAt: record.lastUsedAt,
                tokens: record.tokens.map((token) => ({ hash: token.hash, gateways: token.gateways, issuedAt: token.issuedAt })),
            })),
        }
        try {
            mkdirSync(dirname(this.tokenFile), { recursive: true, mode: 0o700 })
            const temporary = `${this.tokenFile}.tmp`
            writeFileSync(temporary, JSON.stringify(file), { mode: 0o600 })
            renameSync(temporary, this.tokenFile)
        } catch (error) {
            this.tokenFileFailures += 1
            const now = this.now()
            if (this.tokenFileWarnedAt !== null && now - this.tokenFileWarnedAt < WARN_EVERY_MS) return
            this.tokenFileWarnedAt = now
            console.warn(`[MODEL RELAY] could not keep the hashes of session tokens (${this.tokenFileFailures} time(s) since the hub started): ${error instanceof Error ? error.message : String(error)}`)
        }
    }

    private emit(stream: Stream, bytes: Uint8Array): void {
        if (stream.done) return
        try { stream.controller.enqueue(bytes) } catch { /* the session is gone; its cancel() sent the abort */ }
    }

    /** The row of a call that is over: how it ended, why (the hub's sentence and, for the settings page, a code), what the gateway answered, how much, how long. */
    private finish(stream: Stream, end: End, reason?: string, reasonCode: ModelCallReasonCode | null = null): void {
        if (stream.done) return
        stream.done = true
        this.streams.delete(stream.id)
        clearInterval(stream.keepAlive)
        clearTimeout(stream.cap)
        this.audit.add({
            at: this.now(),
            sessionId: stream.sessionId,
            caller: stream.caller,
            provider: stream.ws.data.machineId,
            gateway: stream.gateway.id,
            model: stream.model,
            end,
            reason: reason ?? null,
            reasonCode: end === 'cancelled' && reasonCode === null ? 'cancelled' : reasonCode,
            status: stream.status,
            bytesIn: stream.bytesIn,
            bytesOut: stream.bytesOut,
            ms: this.now() - stream.startedAt,
        })
        this.window.calls += 1
        if (end === 'error') {
            this.window.error += 1
            const code = reasonCode ?? 'runner-error'
            this.window.byReason.set(code, (this.window.byReason.get(code) ?? 0) + 1)
            this.failures.push({ at: this.now(), code })
        } else if (end === 'ok') this.window.ok += 1
    }

    private closeController(stream: Stream): void {
        try { stream.controller.close() } catch { /* the session is gone */ }
    }

    /** The holder says the gateway is done. A gateway that answered 4xx or 5xx did answer: the session got it as it came, and the record says it was no success. */
    private closeWell(stream: Stream): void {
        const status = stream.status
        this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.END, {}))
        if (status !== null && status >= 400) this.finish(stream, 'error', `the gateway answered ${status}`, `gateway-${status}`)
        else this.finish(stream, 'ok')
        this.closeController(stream)
    }

    /** Stop the call, and tell the runner why so that its own record tells the same story. The reason is said to the caller before this. */
    private abortAt(stream: Stream, end: End, reason?: string, reasonCode: ModelCallReasonCode | null = null): void {
        if (stream.done) return
        if (!this.send(stream.ws, { t: 'abort', id: stream.id, reason: end === 'cancelled' ? 'cancelled by the session' : (reason ?? 'cut by the hub') })) this.dropConnection(stream.ws)
        this.finish(stream, end, reason, reasonCode)
    }

    private withStreamId(id: number, bytes: Uint8Array): Uint8Array {
        const out = new Uint8Array(4 + bytes.byteLength)
        new DataView(out.buffer).setUint32(0, id)
        out.set(bytes, 4)
        return out
    }

    private jsonFrame(type: number, value: unknown): Uint8Array {
        const payload = utf8.encode(JSON.stringify(value))
        return this.dataFrame(type, payload)
    }

    private dataFrame(type: number, payload: Uint8Array): Uint8Array {
        const out = new Uint8Array(5 + payload.byteLength)
        out[0] = type
        new DataView(out.buffer).setUint32(1, payload.byteLength)
        out.set(payload, 5)
        return out
    }
}
