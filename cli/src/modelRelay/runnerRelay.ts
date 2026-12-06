import { MODEL_RELAY_PING_MS, MODEL_RELAY_RUNNER_PATH, type DshProtocol } from '@hapi/protocol/modelCatalog'
import { configuration } from '@/configuration'
import { logger } from '@/ui/logger'
import { upstreamAuth, type IncomingAuthStyle } from '@/agentModelConfig/sessionProxy'
import { MachineKeyStore, keyFor, type HeldAgent } from './machineKeys'

/**
 * Calls between runners — the side that holds the keys.
 *
 * This runner answers, for sessions elsewhere, calls to the gateways its own
 * machine holds keys for:
 *   · the keys are this machine's own (see `MachineKeyStore`): in memory only,
 *     nothing is written anywhere;
 *   · one long-lived socket to the hub; over it, only calls that carry the
 *     hash of a token the hub registered for a live session, and only for
 *     gateways this machine really holds a key for (address + protocol +
 *     whether it is Claude Code's or dsh's);
 *   · each call is made to the gateway from here, with the key put where the
 *     caller's protocol keeps it — the same placement the session proxy uses —
 *     so that nothing and nobody else stands between this runner and the
 *     gateway, and a cancel reaches the gateway at once;
 *   · a call is aborted at once when the hub says so; one audit line per call
 *     in this runner's log — never a key or a token;
 *   · the socket does not take its being open for granted: it follows the
 *     runner's own socket to the hub (opened again when that comes back or the
 *     runner is on another hub entry), and is opened again when a hub that
 *     sends its ping goes silent. A hub of an earlier build, which has no such
 *     socket, is told from `/health` where that can be had, and is not tried
 *     every few seconds; a hub restarting for a few seconds is not mistaken
 *     for one.
 */

type AuthStyle = IncomingAuthStyle
/** A gateway as the hub names it in its frames. */
interface RelayGateway { id: string; agent: HeldAgent; protocol: DshProtocol; gatewayBase: string }
/** What the runner says of an error it reports, as the hub keeps it in its record of calls. */
type ErrorCode = 'runner-not-admitted' | 'runner-no-key' | 'gateway-unreachable' | 'gateway-unreachable-timeout' | 'gateway-unreachable-tls'
interface OpenFrame { t: 'open'; id: number; session: string; tokenHash: string; source: RelayGateway; method: string; path: string; headers: Record<string, string>; bodyBytes: number; authStyle: AuthStyle }
type InFrame =
    | OpenFrame
    | { t: 'register'; session: string; tokenHash: string; sources: RelayGateway[] }
    | { t: 'revoke'; session: string; tokenHash?: string }
    | { t: 'abort'; id: number; reason?: string }
/** What one token's session may ask of this machine: the gateways it holds a key for, by id. */
interface Admitted {
    sessionId: string
    gateways: Map<string, RelayGateway>
    /** Calls under way for it. */
    busy: number
}

/** One line in this runner's log: who asked, for which gateway and model, how it ended, how much, how long — never a key or a token. */
function audit(fields: Record<string, unknown>): void {
    logger.info(`[model-relay] ${JSON.stringify(fields)}`)
}

/** Response headers that described the transport in between or the gateway's own encoding, which the fetch here has undone. */
const NOT_FORWARDED_RESPONSE_HEADERS: ReadonlySet<string> = new Set(['connection', 'keep-alive', 'transfer-encoding', 'upgrade', 'te', 'trailer', 'content-length', 'content-encoding'])

const withStreamId = (id: number, bytes: Uint8Array): Uint8Array => {
    const out = new Uint8Array(4 + bytes.byteLength)
    new DataView(out.buffer).setUint32(0, id)
    out.set(bytes, 4)
    return out
}
/**
 * How the gateway could not be reached, from what the fetch threw: it timed out, its certificate
 * was not taken, or nothing answered. A key never reaches here: only the error.
 */
function reachFailure(error: unknown): Extract<ErrorCode, 'gateway-unreachable' | 'gateway-unreachable-timeout' | 'gateway-unreachable-tls'> {
    const text = `${String((error as { name?: unknown })?.name ?? '')} ${String((error as { message?: unknown })?.message ?? '')} ${String((error as { code?: unknown })?.code ?? '')}`
    if (/timeout|timed out|ETIMEDOUT|ECONNABORTED/i.test(text)) return 'gateway-unreachable-timeout'
    if (/certificate|\bSSL\b|\bTLS\b|ERR_TLS|self[- ]signed|CERT_|UNABLE_TO_VERIFY|EPROTO/i.test(text)) return 'gateway-unreachable-tls'
    return 'gateway-unreachable'
}

/** What the hub's `/health` says of the relay socket: `null` when it says nothing usable. */
async function hubHasRelay(healthFetch: NonNullable<RunnerRelayDeps['healthFetch']>, hubEntry: string): Promise<boolean | null> {
    try {
        const response = await healthFetch(`${hubEntry.replace(/\/+$/, '')}/health`, AbortSignal.timeout(HEALTH_TIMEOUT_MS))
        if (!response.ok) return null
        const body = await response.json() as { capabilities?: { modelRelay?: unknown } } | null
        return typeof body?.capabilities?.modelRelay === 'boolean' ? body.capabilities.modelRelay : null
    } catch {
        return null
    }
}

const concat = (parts: Uint8Array[]): Uint8Array => {
    const total = parts.reduce((sum, part) => sum + part.byteLength, 0)
    const out = new Uint8Array(total)
    let offset = 0
    for (const part of parts) {
        out.set(part, offset)
        offset += part.byteLength
    }
    return out
}
/** Three of the hub's ping intervals without any frame from it: the socket only looks open (the machine slept, the network changed). */
const SILENCE_MS = 3 * MODEL_RELAY_PING_MS
/** The hub's own ping, a text frame: Bun's client does not show WebSocket pings to the runner, this it does. */
const PING = '{"t":"ping"}'
/** An upgrade the hub answered otherwise than with 101 comes to the runner as this close code. */
const NOT_AN_UPGRADE = 1002
/** Refused this many times in a row, and for this long: a hub that is restarting answers so for a few seconds — only when it goes on like this do the retries become minutes apart. */
const REFUSED_BEFORE_SLOW = 3
const REFUSED_SPAN_MS = 10_000
const SLOW_RETRY_MS = 60_000
const SLOW_RETRY_MAX_MS = 15 * 60_000
/** `/health` said the hub has no relay socket: looked at again after this, and nothing tried until then. */
const NO_RELAY_RELOOK_MS = 2 * 60_000
const HEALTH_TIMEOUT_MS = 3_000
/** The hub said something within the last two of its ping intervals: it is there. */
const LIVE_WITHIN_MS = 2 * MODEL_RELAY_PING_MS
/** How long a reopen waits for the calls under way on a relay socket the hub still talks on, and how often it looks. */
const REOPEN_WAIT_EVERY_MS = 1_000
const REOPEN_WAIT_MAX_MS = 2 * 60_000
/** What is said of a hub that will not take the relay socket: that it is most likely restarting, once for an entry; that it may be of a build from before calls between runners, once refused for a minute and a half, and then once an hour. */
const REFUSALS_FULL_AFTER_MS = 60_000
const REFUSALS_FULL_REPEAT_MS = 60 * 60_000

/** Where a runner keeps its relay socket on a hub entry: after whatever path prefix the entry has, like the runner's own socket. */
export const relaySocketUrlFor = (hubEntry: string, machineId: string): string => {
    const url = new URL(`${hubEntry.replace(/\/+$/, '')}${MODEL_RELAY_RUNNER_PATH}`)
    url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
    url.searchParams.set('machineId', machineId)
    return url.toString()
}

export interface RunnerRelayDeps {
    machineId: string
    keys?: MachineKeyStore
    /** The hub entry the runner's own socket is on just now. */
    hubEntry?: () => string
    /** The fetch the gateway is asked with. */
    fetch?: typeof globalThis.fetch
    /** How the socket to the hub is opened (a WebSocket client by default). */
    socketFactory?: (url: string, headers: Record<string, string>) => WebSocket
    /**
     * Asks for the hub's `/health`. Given, the hub is looked at before the first try of the socket and
     * after each refused one: one that says it has no relay socket is not tried. Absent, or of no use
     * (nothing there, no answer), the socket is tried as always.
     */
    healthFetch?: (url: string, signal: AbortSignal) => Promise<Response>
    /** How long a hub that sends its ping may go without any frame before the socket is opened again. */
    silenceMs?: number
}

export interface RunnerRelay {
    stop: () => Promise<void>
    connected: () => boolean
    /**
     * The runner's own socket to the hub did this just now, on `entry`. The relay socket follows it:
     * it is opened again on an entry it was not opened for, and when the runner's own socket is back
     * after having been gone while the relay socket had been open all along — that one only looks open.
     */
    hubSocket: (event: 'connected' | 'disconnected', entry: string) => void
}

export function startRunnerRelay(deps: RunnerRelayDeps): RunnerRelay {
    const MACHINE = deps.machineId
    const keys = deps.keys ?? new MachineKeyStore()
    const hubEntry = deps.hubEntry ?? ((): string => configuration.apiUrl)
    const fetchImpl = deps.fetch ?? globalThis.fetch
    const admitted = new Map<string, Admitted>()
    const bodies = new Map<number, { frame: OpenFrame; parts: Uint8Array[]; got: number }>()
    const inFlight = new Map<number, AbortController & { why?: string }>()
    /** Tokens whose registration is under way; a call that arrives meanwhile waits for it. */
    const admitting = new Map<string, Promise<void>>()
    /** Stream ids the hub cancelled before the call was under way (while its token was still being registered, or its body was still coming). */
    const cancelledEarly = new Set<number>()
    /** The record of a call the hub cancelled before it began: the gateway was not asked. */
    const noteCancelledEarly = (frame: OpenFrame, gatewayId: string): void => {
        audit({ event: 'call', session: frame.session, gateway: gatewayId, model: null, status: 0, end: 'cancelled', reason: 'cancelled by the session', reasonCode: 'cancelled', bytesIn: frame.bodyBytes ?? 0, bytesOut: 0, ms: 0 })
    }
    let ws: WebSocket | null = null
    let stopped = false
    let attempt = 0
    let reconnect: ReturnType<typeof setTimeout> | null = null
    /** The hub's /health is being asked before a try: a try is as good as under way, and no second one is started beside it. */
    let looking = false
    /** A retry is armed: when it fires its handle is dropped, so that nobody clears a timer that already rang and takes that for a try waiting. */
    const arm = (delay: number): void => {
        reconnect = setTimeout(() => {
            reconnect = null
            connect()
        }, delay)
        reconnect.unref?.()
    }
    /** Refused upgrades in a row, since when, and how many of the slow retries were made; a socket that opens, or a hub whose /health names the relay socket, ends the streak. */
    let refused = 0
    let refusedSince: number | null = null
    let slowTries = 0
    /** Per hub entry: when each of the two lines about a hub that will not take the relay socket was last said. */
    const refusalsSaid = new Map<string, { restarting: number | null; before: number | null }>()
    const endRefusals = (): void => {
        refused = 0
        refusedSince = null
        slowTries = 0
        attempt = 0 // the ladder of retries starts over
    }
    /** A reopen the runner's own socket asked for, waited for while calls are under way on a socket the hub still talks on. */
    let reopenWanted: ReturnType<typeof setTimeout> | null = null
    let reopenWantedAt = 0
    /** Whether the hub said anything on the relay socket in the last two of its ping intervals: then it is there, and only the runner's own socket was gone. */
    const hubTalksLately = (): boolean => Date.now() - heardFromHubAt <= LIVE_WITHIN_MS
    /** Whether anything of the hub's is under way on the relay socket: a call streaming, one whose body is still coming, or a registration being read. */
    const busy = (): boolean => inFlight.size > 0 || bodies.size > 0 || admitting.size > 0
    /** Whether `/health` is looked at before the next try. */
    let lookAtHealth = deps.healthFetch !== undefined
    /** The hub entry the current socket was opened for. */
    let openedFor = ''
    /** Counts the runner's own socket's disconnects; a relay socket opened before the last one may only look open. */
    let hubDownCount = 0
    let openedAfterDowns = 0
    let heardFromHubAt = 0
    /** This connection has heard the hub's ping: from then on it is held silent when nothing comes. A hub of an earlier build never sends it and is not held silent — on every connection anew, since the hub may have been rolled back in between. */
    let pingsSeen = false
    const silenceMs = deps.silenceMs ?? SILENCE_MS
    const heard = (): void => { heardFromHubAt = Date.now() }
    const send = (payload: string | Uint8Array): void => {
        if (ws && ws.readyState === 1) ws.send(payload)
    }
    const token = configuration.cliApiToken
    if (!token) throw new Error('The relay socket needs the hub\'s token (CLI_API_TOKEN)')

    /** Note which of the token's gateways this machine holds a key for. */
    async function admit(frame: Extract<InFrame, { t: 'register' }>): Promise<void> {
        const held = await keys.held()
        const gateways = new Map<string, RelayGateway>()
        const refused: string[] = []
        for (const source of frame.sources.slice(0, 64)) {
            if (keyFor(held, source.agent, source.protocol, source.gatewayBase)) gateways.set(source.id, source)
            else refused.push(source.id)
        }
        const existing = admitted.get(frame.tokenHash)
        if (existing) existing.gateways = gateways
        else admitted.set(frame.tokenHash, { sessionId: frame.session, gateways, busy: 0 })
        audit({ event: 'session-admitted', session: frame.session, gateways: [...gateways.keys()], refused })
    }

    async function serve(frame: OpenFrame, entry: Admitted, source: RelayGateway, body: Uint8Array): Promise<void> {
        const startedAt = Date.now()
        entry.busy += 1
        // `why` says who cut the call, so that the record tells the same story as the hub's.
        const ac = new AbortController() as AbortController & { why?: string }
        inFlight.set(frame.id, ac)
        let bytesOut = 0
        let status = 0
        let end: 'ok' | 'cancelled' | 'error' = 'error'
        let reason: string | null = null
        let model: string | null = null
        try {
            try {
                const parsed = JSON.parse(new TextDecoder().decode(body)) as { model?: unknown }
                if (typeof parsed.model === 'string') model = parsed.model
            } catch { /* a body that is not JSON names no model */ }
            if (!model && source.protocol === 'google-generative-ai') model = /\/models\/([^:]+):/.exec(frame.path)?.[1] ?? null
            // The key goes where the caller's protocol keeps it, in place of the token the caller sent.
            const key = keyFor(await keys.held(), source.agent, source.protocol, source.gatewayBase)
            if (!key) throw new Error(`this machine holds no key for that gateway (${source.id})`)
            const auth = upstreamAuth(frame.authStyle, key.value)
            const upstream = await fetchImpl(`${source.gatewayBase}${frame.path}`, {
                method: frame.method,
                headers: { ...frame.headers, [auth.authHeaderName]: auth.authHeaderValue },
                body: body.byteLength ? body : undefined,
                signal: ac.signal,
                redirect: 'manual',
            })
            status = upstream.status
            const headers: Record<string, string> = {}
            upstream.headers.forEach((value, name) => {
                if (!NOT_FORWARDED_RESPONSE_HEADERS.has(name.toLowerCase())) headers[name.toLowerCase()] = value
            })
            send(JSON.stringify({ t: 'head', id: frame.id, status, headers }))
            if (upstream.body) {
                const reader = upstream.body.getReader()
                for (;;) {
                    const { done, value } = await reader.read()
                    if (done) break
                    bytesOut += value.byteLength
                    send(withStreamId(frame.id, value))
                }
            }
            end = 'ok'
            send(JSON.stringify({ t: 'end', id: frame.id }))
        } catch (error) {
            if (ac.signal.aborted) {
                reason = ac.why ?? 'cancelled by the session'
                end = reason === 'cancelled by the session' ? 'cancelled' : 'error'
            } else {
                reason = String((error as Error)?.message ?? error)
                send(JSON.stringify({ t: 'error', id: frame.id, message: `the machine holding this gateway's key could not reach it: ${reason}`, code: reachFailure(error) }))
            }
        } finally {
            inFlight.delete(frame.id)
            entry.busy -= 1
            audit({ event: 'call', session: entry.sessionId, gateway: source.id, model, status, end, reason, bytesIn: body.byteLength, bytesOut, ms: Date.now() - startedAt })
        }
    }

    function onText(text: string): Promise<void> {
        let frame: InFrame
        try {
            frame = JSON.parse(text) as InFrame
        } catch {
            return Promise.resolve()
        }
        if (frame.t === 'register') {
            // A registration that fails is written down — a code and the error's name, never what was being read —
            // or every call of that token would be refused ("not admitted") with nothing that says why.
            const pending = admit(frame)
                .catch((error: unknown) => {
                    audit({ event: 'register-failed', session: frame.session, sources: Array.isArray(frame.sources) ? frame.sources.length : 0, error: error instanceof Error ? error.name : typeof error })
                })
                .finally(() => { if (admitting.get(frame.tokenHash) === pending) admitting.delete(frame.tokenHash) })
            admitting.set(frame.tokenHash, pending)
            return pending
        }
        if (frame.t === 'revoke') {
            let withdrawn = 0
            for (const [hash, entry] of [...admitted]) {
                if (entry.sessionId !== frame.session || (frame.tokenHash !== undefined && hash !== frame.tokenHash)) continue
                admitted.delete(hash)
                withdrawn += 1
            }
            if (withdrawn > 0) audit({ event: 'session-revoked', session: frame.session, withdrawn })
            return Promise.resolve()
        }
        if (frame.t === 'abort') {
            const target = inFlight.get(frame.id)
            if (target) {
                target.why = frame.reason ?? 'cut by the hub'
                target.abort()
            } else if (typeof frame.id === 'number' && (admitting.size > 0 || bodies.has(frame.id))) {
                // Not under way yet — its registration is still being read, or its body is still coming: remembered, so that it is not started.
                cancelledEarly.add(frame.id)
            }
            return Promise.resolve()
        }
        if (frame.t !== 'open') return Promise.resolve()
        const gatewayId = frame.source?.id
        const refuse = (message: string, reasonCode: 'not-admitted' | 'no-key'): void => {
            if (typeof frame.id === 'number') {
                cancelledEarly.delete(frame.id)
                send(JSON.stringify({ t: 'error', id: frame.id, message, code: reasonCode === 'not-admitted' ? 'runner-not-admitted' : 'runner-no-key' }))
            }
            if (typeof gatewayId === 'string') audit({ event: 'call', session: frame.session, gateway: gatewayId, model: null, status: 0, end: 'error', reason: message, reasonCode, bytesIn: frame.bodyBytes ?? 0, bytesOut: 0, ms: 0 })
        }
        if (typeof frame.id !== 'number' || typeof gatewayId !== 'string' || typeof frame.session !== 'string') {
            refuse('a call the hub did not say enough about', 'not-admitted')
            return Promise.resolve()
        }
        // The hub sends the body right behind this frame, before anything asynchronous has run: it is looked for from now.
        if (frame.bodyBytes > 0) bodies.set(frame.id, { frame, parts: [], got: 0 })
        // A registration for this token may still be under way: wait for it rather than refuse the call.
        return (admitting.get(frame.tokenHash) ?? Promise.resolve())
            .catch(() => undefined)
            .then(async () => {
                const entry = admitted.get(frame.tokenHash)
                const source = entry?.gateways.get(gatewayId)
                if (!entry || entry.sessionId !== frame.session) {
                    refuse('not a token this machine admitted for that session', 'not-admitted')
                    return
                }
                if (!source) {
                    refuse(`this machine holds no key for that gateway (${gatewayId})`, 'no-key')
                    return
                }
                // Cancelled while it waited: the gateway is not asked, and the record says so.
                if (cancelledEarly.delete(frame.id)) {
                    bodies.delete(frame.id)
                    noteCancelledEarly(frame, gatewayId)
                    return
                }
                if (frame.bodyBytes === 0) {
                    await serve(frame, entry, source, new Uint8Array(0))
                    return
                }
                // The body may have arrived whole while the registration was under way.
                const pending = bodies.get(frame.id)
                if (pending && pending.got === frame.bodyBytes) {
                    bodies.delete(frame.id)
                    await serve(frame, entry, source, concat(pending.parts))
                }
            })
            .then(
                () => undefined,
                (error: unknown) => audit({ event: 'call', session: frame.session, gateway: gatewayId, model: null, status: 0, end: 'error', reason: `the call could not be served: ${String((error as Error)?.message ?? error)}`.slice(0, 200), reasonCode: 'error', bytesIn: frame.bodyBytes ?? 0, bytesOut: 0, ms: 0 }),
            )
    }
    function onBinary(data: ArrayBuffer | Uint8Array): void {
        const bytes = data instanceof ArrayBuffer ? new Uint8Array(data) : data
        if (bytes.byteLength < 4) return
        const id = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(0)
        const pending = bodies.get(id)
        if (!pending) return
        const part = bytes.subarray(4)
        pending.parts.push(part)
        pending.got += part.byteLength
        if (pending.got !== pending.frame.bodyBytes) return
        // Not admitted yet (its registration is under way): the registration's own continuation serves the call.
        // Cancelled while the rest of its body was coming (it was admitted already): not served, and said.
        if (cancelledEarly.delete(id)) {
            bodies.delete(id)
            const { frame } = pending
            noteCancelledEarly(frame, frame.source.id)
            return
        }
        const entry = admitted.get(pending.frame.tokenHash)
        const source = entry?.gateways.get(pending.frame.source.id)
        if (!entry || !source) return
        bodies.delete(id)
        void serve(pending.frame, entry, source, concat(pending.parts))
    }

    function connect(): void {
        if (stopped) return
        if (deps.healthFetch && lookAtHealth) {
            lookAtHealth = false
            looking = true
            void hubHasRelay(deps.healthFetch, hubEntry()).then((hasRelay) => {
                looking = false
                if (stopped) return
                if (hasRelay === true) endRefusals() // whatever refusals came before were a restart, not a hub without the relay socket
                if (hasRelay === false) {
                    const entry = hubEntry()
                    logger.warn(`the hub at ${entry} does not know calls between runners (its /health names no relay socket): it is of a build from before them, or has gone back to one. No relay socket is opened until it says otherwise; looking again in ${Math.round(NO_RELAY_RELOOK_MS / 60_000)} minutes.`)
                    audit({ event: 'hub-without-relay', retryInMs: NO_RELAY_RELOOK_MS })
                    lookAtHealth = true
                    arm(NO_RELAY_RELOOK_MS)
                } else {
                    openSocket()
                }
            })
            return
        }
        openSocket()
    }

    function openSocket(): void {
        if (stopped) return
        const entry = hubEntry()
        const headers = { authorization: `Bearer ${token}` }
        const socket = deps.socketFactory ? deps.socketFactory(relaySocketUrlFor(entry, MACHINE), headers) : new WebSocket(relaySocketUrlFor(entry, MACHINE), { headers })
        socket.binaryType = 'arraybuffer'
        // Known from the moment the socket is made, not only once it opens: the runner's own socket
        // connecting meanwhile (the usual order at a start — /health is the quicker answer) must not
        // take a socket still connecting for one made for another entry.
        openedFor = entry
        openedAfterDowns = hubDownCount
        pingsSeen = false
        socket.onopen = () => {
            attempt = 0
            endRefusals()
            heard()
            // The hub registers every token it still knows on a socket that opens. What this runner
            // remembered from before — of which a token withdrawn while the socket was gone, a word
            // that never arrived — is dropped with the socket: what is live comes again, the rest is gone.
            admitted.clear()
            cancelledEarly.clear()
            audit({ event: 'connected' })
        }
        socket.onmessage = (event) => {
            const data = event.data
            heard()
            try {
                if (typeof data === 'string') {
                    if (data === PING) pingsSeen = true
                    else void onText(data).catch(() => undefined)
                } else if (data instanceof ArrayBuffer || data instanceof Uint8Array) onBinary(data)
            } catch {
                // A frame that cannot be read is dropped; the hub's own record says the call went unanswered.
            }
        }
        socket.onclose = (event) => {
            audit({ event: 'disconnected', code: event.code, reason: String(event.reason).slice(0, 120) })
            // Calls that were under way end here; the hub has already told their sessions.
            // The hub can no longer be reached: these calls did not go on, and nobody cancelled them.
            for (const ac of inFlight.values()) {
                ac.why = 'the connection to the hub dropped'
                ac.abort()
            }
            bodies.clear()
            cancelledEarly.clear()
            const wasCurrent = ws === socket
            if (wasCurrent) ws = null
            if (stopped) return
            // A socket the hub replaced with a newer one of this runner's is not the runner's any more: the newer one is, and its own closing is what would reconnect.
            if (!wasCurrent) return
            let delay: number
            if (event.code === NOT_AN_UPGRADE) {
                refused += 1
                refusedSince ??= Date.now()
            }
            const goneOnFor = refusedSince === null ? 0 : Date.now() - refusedSince
            if (event.code === NOT_AN_UPGRADE && refused >= REFUSED_BEFORE_SLOW && goneOnFor >= REFUSED_SPAN_MS) {
                // Ten seconds of "not an upgrade" is no restart of a few seconds. Mostly it is one that takes longer,
                // or the hub cannot be reached for another reason; `/health` is looked at before each of these tries,
                // and a hub that has no relay socket at all is said so there.
                delay = Math.min(SLOW_RETRY_MAX_MS, SLOW_RETRY_MS * 2 ** slowTries)
                slowTries += 1
                lookAtHealth = deps.healthFetch !== undefined
                // Said of an entry once for as long as this runner runs — not again every time /health ends the streak and it begins anew.
                const said = refusalsSaid.get(entry) ?? { restarting: null, before: null }
                refusalsSaid.set(entry, said)
                if (said.restarting === null) {
                    said.restarting = Date.now()
                    logger.warn(`the hub at ${entry} has not taken the relay socket for ${Math.round(goneOnFor / 1000)} s now (${refused} tries: it answers something else than an upgrade). Most likely it is still restarting, or cannot be reached; trying again in a minute, then less often.`)
                }
                // Refused for a minute and a half: named as what it may be — once an hour, while it goes on.
                if (goneOnFor >= REFUSALS_FULL_AFTER_MS && (said.before === null || Date.now() - said.before >= REFUSALS_FULL_REPEAT_MS)) {
                    said.before = Date.now()
                    logger.warn(`the hub at ${entry} has still not taken the relay socket after ${Math.round(goneOnFor / 1000)} s (${refused} tries). It is restarting for that long, or cannot be reached — or it is a hub from before calls between runners, which has no such socket (where /health can be had it says so). Trying again every few minutes.`)
                }
            } else {
                delay = Math.min(5000, 500 * 2 ** attempt++)
            }
            arm(delay)
        }
        ws = socket
    }

    /** The socket is of no use as it is: closed (nothing more is taken from it) and a new one opened now — to the entry the runner is on by now. */
    function reopen(reason: string): void {
        if (stopped) return
        if (reconnect) {
            clearTimeout(reconnect)
            reconnect = null
        }
        if (reopenWanted) {
            clearTimeout(reopenWanted)
            reopenWanted = null
        }
        const old = ws
        ws = null
        attempt = 0
        if (old) {
            old.onopen = null
            old.onmessage = null
            old.onclose = null
            old.onerror = null
            try { old.close() } catch { /* already closed */ }
            for (const ac of inFlight.values()) {
                ac.why = 'the relay socket was opened again'
                ac.abort()
            }
            bodies.clear()
            cancelledEarly.clear()
            audit({ event: 'reopened', reason })
        }
        connect()
    }

    /**
     * The runner's own socket is back and the relay socket should follow it, but calls are under way
     * on it — streaming, or with their body still coming — and the hub is still talking on it. The hub
     * ends every call on a runner's old socket when a new one opens for it, so the new one waits for
     * the calls — no longer than `REOPEN_WAIT_MAX_MS`.
     */
    function followWhenQuiet(): void {
        if (reopenWanted) return
        reopenWantedAt = Date.now()
        const look = (): void => {
            reopenWanted = null
            if (stopped || !ws) return
            if (!busy() || Date.now() - reopenWantedAt >= REOPEN_WAIT_MAX_MS || !hubTalksLately()) {
                reopen("the runner's own socket to the hub is back")
                return
            }
            reopenWanted = setTimeout(look, REOPEN_WAIT_EVERY_MS)
            reopenWanted.unref?.()
        }
        reopenWanted = setTimeout(look, 0)
        reopenWanted.unref?.()
    }

    const silenceWatch = setInterval(() => {
        const current = ws
        if (!current || current.readyState !== 1 || !pingsSeen) return
        const since = Date.now() - heardFromHubAt
        if (since > silenceMs) reopen(`no frame from the hub for ${since} ms`)
    }, Math.min(5_000, Math.max(50, Math.floor(silenceMs / 3))))
    silenceWatch.unref?.()

    void keys.held()
        .then((held) => audit({ event: 'keys-read', gateways: held.length }))
        .catch(() => audit({ event: 'keys-read', gateways: 0 }))
    connect()
    return {
        connected: () => ws !== null && ws.readyState === 1,
        hubSocket: (event, entry) => {
            if (event === 'disconnected') {
                hubDownCount += 1
                return
            }
            if (!ws) {
                // A try is under way already (the hub's /health is being asked for it): it will open the socket; a second one beside it would only be replaced.
                if (looking) return
                // Not connected, with a try waiting: the runner's own socket has just reached the hub, so that try is made now.
                if (reconnect) {
                    clearTimeout(reconnect)
                    reconnect = null
                    connect()
                }
                return
            }
            if (openedFor === entry && openedAfterDowns === hubDownCount) return
            if (openedFor !== entry) {
                reopen('the runner is on another hub entry')
                return
            }
            // The runner's own socket was gone and is back while this one stayed open. A socket the hub has
            // fallen silent on is opened again at once; one it still talks on, with calls under way, is opened
            // again as soon as they end — the hub would end them with the old socket otherwise.
            if (busy() && hubTalksLately()) {
                followWhenQuiet()
                return
            }
            reopen("the runner's own socket to the hub is back")
        },
        stop: async () => {
            stopped = true
            clearInterval(silenceWatch)
            if (reconnect) clearTimeout(reconnect)
            if (reopenWanted) clearTimeout(reopenWanted)
            try { ws?.close() } catch { /* already closed */ }
            for (const ac of inFlight.values()) {
                ac.why = 'this runner stopped'
                ac.abort()
            }
            admitted.clear()
        },
    }
}
