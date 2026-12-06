import { createHash, randomBytes } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { mkdir, rename, writeFile } from 'node:fs/promises'
import { dirname } from 'node:path'
import {
    MODEL_RELAY_ACK_TIMEOUT_MS,
    MODEL_RELAY_BODY_CHUNK_BYTES,
    MODEL_RELAY_DATA_IDLE_TIMEOUT_MS,
    MODEL_RELAY_FRAME,
    MODEL_RELAY_KEEP_ALIVE_MS,
    MODEL_RELAY_MAX_BODY_BYTES,
    MODEL_RELAY_MAX_CALL_MS,
    MODEL_RELAY_PING_MS,
    MODEL_RELAY_PONG_TIMEOUT_MS,
    MODEL_RELAY_RUNNER_PATH,
    MODEL_RELAY_TOKEN_IDLE_MS,
    MODEL_RELAY_TTFB_TIMEOUT_MS,
    type DshProtocol,
    type ModelCallAuditRow,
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
 *     server closes anything silent for 30 s), and a ping on each runner socket;
 *   · one audit row per call and per refusal — never a key, a token, or content.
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
    acked: boolean
    headReceived: boolean
    keepAlive?: ReturnType<typeof setInterval>
    cap?: ReturnType<typeof setTimeout>
    ackTimer?: ReturnType<typeof setTimeout>
    ttfbTimer?: ReturnType<typeof setTimeout>
    dataIdleTimer?: ReturnType<typeof setTimeout>
}
interface SocketWatchdogState {
    lastPongAt: number
    supportsProtocolV2: boolean
}
type RelaySocket = import('bun').ServerWebSocket<{ machineId: string; relayPing?: ReturnType<typeof setInterval> }>
type End = 'ok' | 'cancelled' | 'error'

/** A session keeps at most this many tokens; an older one beyond that is withdrawn (a dsh process keeps the one it was started with, so it is the oldest that go last). */
const TOKENS_PER_SESSION = 8
const MODEL_RELAY_DRAIN_TIMEOUT_MS = 60_000
const DEFAULT_STREAM_HIGH_WATER_MARK_BYTES = 4 * 1024 * 1024
const DEFAULT_MAX_WS_BUFFERED_BYTES = 16 * 1024 * 1024
const DEFAULT_SAVE_DEBOUNCE_MS = 250
const RELAY_REPLACED_CLOSE_REASON = 'replaced by a newer connection of the same runner'
const MACHINE_ID = /^[A-Za-z0-9_-]{1,128}$/
const HOP_BY_HOP = new Set(['host', 'connection', 'keep-alive', 'transfer-encoding', 'upgrade', 'te', 'trailer', 'content-length', 'proxy-authorization'])
const TOKEN_PLACES = ['authorization', 'x-api-key', 'x-goog-api-key']
const sha = (value: string): string => createHash('sha256').update(value).digest('hex')
const utf8 = new TextEncoder()

export interface ModelRelayDeps {
    /** Whether `machineId` is a machine this hub knows (a runner may only open a relay socket for itself). */
    isKnownMachine?: (machineId: string) => boolean
    /** Where the hub keeps the hashes of session tokens and its record of calls: the hub's data directory. Nothing is kept on disk without it. */
    dataDir?: string
    maxCallMs?: number
    tokenIdleMs?: number
    drainTimeoutMs?: number
    pingMs?: number
    pongTimeoutMs?: number
    ackTimeoutMs?: number
    ttfbTimeoutMs?: number
    dataIdleTimeoutMs?: number
    streamHighWaterMarkBytes?: number
    maxWsBufferedBytes?: number
    saveDebounceMs?: number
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
    private readonly sockets = new Map<string, RelaySocket>()
    private readonly socketState = new Map<RelaySocket, SocketWatchdogState>()
    private readonly draining = new Map<RelaySocket, ReturnType<typeof setTimeout>>()
    private readonly sessions = new Map<string, SessionRecord>()
    private readonly byHash = new Map<string, { sessionId: string; token: SessionToken }>()
    private readonly streams = new Map<number, Stream>()
    private readonly audit: ModelCallAudit
    private readonly tokenFile: string | undefined
    private readonly known: ((machineId: string) => boolean) | undefined
    private readonly now: () => number
    private readonly maxCallMs: number
    private readonly tokenIdleMs: number
    private readonly drainTimeoutMs: number
    private readonly pingMs: number
    private readonly pongTimeoutMs: number
    private readonly enforceAppPong: boolean
    private readonly ackTimeoutMs: number
    private readonly enforceAckTimeout: boolean
    private readonly ttfbTimeoutMs: number
    private readonly dataIdleTimeoutMs: number
    private readonly streamHighWaterMarkBytes: number
    private readonly maxWsBufferedBytes: number
    private readonly saveDebounceMs: number
    private nextId = 1
    private timers: Array<ReturnType<typeof setInterval>> = []
    private tokensDirty = false
    private saveTokensTimer: ReturnType<typeof setTimeout> | null = null
    private tokenWriteChain: Promise<void> = Promise.resolve()

    constructor(private readonly deps: ModelRelayDeps = {}) {
        this.known = deps.isKnownMachine
        this.now = deps.now ?? Date.now
        this.maxCallMs = deps.maxCallMs ?? MODEL_RELAY_MAX_CALL_MS
        this.tokenIdleMs = deps.tokenIdleMs ?? MODEL_RELAY_TOKEN_IDLE_MS
        this.drainTimeoutMs = deps.drainTimeoutMs ?? MODEL_RELAY_DRAIN_TIMEOUT_MS
        this.pingMs = deps.pingMs ?? MODEL_RELAY_PING_MS
        this.pongTimeoutMs = deps.pongTimeoutMs ?? MODEL_RELAY_PONG_TIMEOUT_MS
        this.enforceAppPong = deps.pongTimeoutMs !== undefined
        this.ackTimeoutMs = deps.ackTimeoutMs ?? MODEL_RELAY_ACK_TIMEOUT_MS
        this.enforceAckTimeout = deps.ackTimeoutMs !== undefined
        this.ttfbTimeoutMs = deps.ttfbTimeoutMs ?? MODEL_RELAY_TTFB_TIMEOUT_MS
        this.dataIdleTimeoutMs = deps.dataIdleTimeoutMs ?? MODEL_RELAY_DATA_IDLE_TIMEOUT_MS
        this.streamHighWaterMarkBytes = deps.streamHighWaterMarkBytes ?? DEFAULT_STREAM_HIGH_WATER_MARK_BYTES
        this.maxWsBufferedBytes = deps.maxWsBufferedBytes ?? DEFAULT_MAX_WS_BUFFERED_BYTES
        this.saveDebounceMs = deps.saveDebounceMs ?? DEFAULT_SAVE_DEBOUNCE_MS
        const dir = deps.dataDir
        this.tokenFile = dir ? `${dir}/model-relay-tokens.json` : undefined
        this.audit = new ModelCallAudit(
            dir ? `${dir}/model-call-audit.jsonl` : undefined,
            this.now,
            { flushDebounceMs: this.saveDebounceMs }
        )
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
            setInterval(() => { void this.audit.prune() }, 6 * 60 * 60_000),
        ]
    }

    stopTimers(): void {
        for (const timer of this.timers.splice(0)) clearInterval(timer)
    }

    /** Flush pending debounced token-store and audit-log writes to disk. */
    async flush(): Promise<void> {
        await Promise.all([this.flushTokens(), this.audit.flush()])
    }

    /** Graceful shutdown: stop periodic timers and flush all pending disk writes. */
    async close(): Promise<void> {
        this.stopTimers()
        await this.flush()
    }

    /** The hub's catalog: which gateways there are, for which agent, and which machines hold a key for each. */
    setCatalog(catalog: ModelCatalog | null): void {
        this.gateways.clear()
        this.holders.clear()
        for (const source of catalog?.sources ?? []) {
            for (const agent of RELAY_AGENTS) {
                if (!source[agent]) continue
                const key = gatewayKey(source.id, agent)
                this.gateways.set(key, { id: source.id, agent, protocol: agent === 'dsh' ? dshProtocolOf(source) : 'anthropic-messages', gatewayBase: source.baseUrl })
                this.holders.set(key, keyHoldersOf(catalog as ModelCatalog, source.id, agent))
            }
        }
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
            for (const ws of this.sockets.values()) this.send(ws, { t: 'revoke', session: input.sessionId, tokenHash: dropped.hash })
        }
        this.register(input.sessionId, next, minted)
        this.saveTokens()
        this.log(`token issued for session ${input.sessionId} on machine ${input.machine} (${keys.length} gateway(s))`)
        return token
    }

    /** The session was used just now (a prompt reached it), so its token is not idle. */
    touch(sessionId: string): void {
        const record = this.sessions.get(sessionId)
        if (record) record.lastUsedAt = this.now()
    }

    /** The session ended: every token it was given is refused from now on, here and on the runners. */
    revokeSession(sessionId: string): boolean {
        const record = this.sessions.get(sessionId)
        if (!record) return false
        this.sessions.delete(sessionId)
        for (const token of record.tokens) this.byHash.delete(token.hash)
        for (const ws of this.sockets.values()) this.send(ws, { t: 'revoke', session: sessionId })
        this.saveTokens()
        return true
    }

    /** The catalog was switched off: no session reaches anything through the hub any more. */
    revokeAll(): number {
        const count = this.sessions.size
        for (const sessionId of [...this.sessions.keys()]) this.revokeSession(sessionId)
        for (const stream of this.streams.values()) {
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: 'the model catalog was switched off' }))
            this.abortAt(stream, 'error', 'the catalog was switched off')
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
        this.sockets.set(ws.data.machineId, ws)
        this.socketState.set(ws, { lastPongAt: this.now(), supportsProtocolV2: false })
        if (previous && previous !== ws) {
            if (this.hasActiveStreams(previous)) {
                this.startDraining(previous)
            } else {
                previous.close(4001, RELAY_REPLACED_CLOSE_REASON)
            }
        }
        ws.data.relayPing = setInterval(() => {
            const state = this.socketState.get(ws)
            if (state && (state.supportsProtocolV2 || this.enforceAppPong) && this.now() - state.lastPongAt >= this.pongTimeoutMs) {
                this.log(`runner of machine ${ws.data.machineId} missed relay pong for ${this.now() - state.lastPongAt} ms; closing`)
                try { ws.close(4008, 'relay ping timeout') } catch { /* closing */ }
                return
            }
            try { ws.ping() } catch { /* closing */ }
            this.send(ws, { t: 'ping', ts: this.now() })
        }, this.pingMs)
        // A runner that comes back (after a restart) knows none of the tokens: every token of every
        // session that may still be live is registered again, whether or not this machine holds a key.
        let again = 0
        for (const [sessionId, record] of this.sessions) {
            for (const token of record.tokens) this.register(sessionId, record, token, ws)
            again += 1
        }
        this.log(`runner of machine ${ws.data.machineId} connected its relay socket (${again} session(s) known)`)
    }

    onMessage(ws: RelaySocket, message: string | ArrayBuffer | Uint8Array): void {
        const state = this.socketState.get(ws)
        if (state) state.lastPongAt = this.now()
        if (typeof message === 'string') {
            let frame: { t: string; id?: number; ts?: number; status?: number; headers?: Record<string, string>; message?: string }
            try {
                frame = JSON.parse(message) as { t: string; id?: number; ts?: number; status?: number; headers?: Record<string, string>; message?: string }
            } catch {
                return
            }
            if (frame.t === 'ping') {
                if (state) state.supportsProtocolV2 = true
                this.send(ws, { t: 'pong', ts: typeof frame.ts === 'number' ? frame.ts : this.now() })
                return
            }
            if (frame.t === 'pong') {
                if (state) state.supportsProtocolV2 = true
                return
            }
            if (frame.t === 'ack') {
                if (state) state.supportsProtocolV2 = true
                const stream = frame.id === undefined ? undefined : this.streams.get(frame.id)
                if (stream && stream.ws === ws && !stream.done) {
                    stream.acked = true
                    clearTimeout(stream.ackTimer)
                    stream.ackTimer = undefined
                }
                return
            }
            const stream = frame.id === undefined ? undefined : this.streams.get(frame.id)
            if (!stream || stream.ws !== ws || stream.done) return
            if (frame.t === 'head') {
                stream.acked = true
                stream.headReceived = true
                clearTimeout(stream.ackTimer)
                stream.ackTimer = undefined
                clearTimeout(stream.ttfbTimer)
                stream.ttfbTimer = undefined
                this.resetDataIdleTimer(stream)
                this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.HEAD, { status: frame.status, headers: frame.headers }))
            }
            if (frame.t === 'end') this.closeWell(stream)
            if (frame.t === 'error') {
                this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: frame.message }))
                this.finish(stream, 'error', frame.message)
                this.closeController(stream)
            }
            return
        }
        const bytes = message instanceof ArrayBuffer ? new Uint8Array(message) : message instanceof Uint8Array ? message : new Uint8Array(message)
        if (bytes.byteLength < 4) return
        const stream = this.streams.get(new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(0))
        if (!stream || stream.ws !== ws || stream.done) return
        if (!stream.acked) {
            stream.acked = true
            clearTimeout(stream.ackTimer)
            stream.ackTimer = undefined
        }
        this.resetDataIdleTimer(stream)
        const payload = bytes.subarray(4)
        stream.bytesOut += payload.byteLength
        this.emit(stream, this.dataFrame(MODEL_RELAY_FRAME.DATA, payload))
    }

    onClose(ws: RelaySocket, code: number, reason: string): void {
        clearInterval(ws.data.relayPing)
        this.socketState.delete(ws)
        const drainTimer = this.draining.get(ws)
        if (drainTimer) {
            clearTimeout(drainTimer)
            this.draining.delete(ws)
        }
        if (this.sockets.get(ws.data.machineId) === ws) this.sockets.delete(ws.data.machineId)
        for (const stream of [...this.streams.values()]) {
            if (stream.ws !== ws) continue
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: "the machine holding this gateway's key went away" }))
            this.finish(stream, 'error', 'runner went away')
            this.closeController(stream)
        }
        this.log(`runner of machine ${ws.data.machineId} closed its relay socket (${code}${reason ? ` ${String(reason).slice(0, 120)}` : ''})`)
    }

    // ------------------------------------------------------------------ the entry a session calls
    /**
     * `MODEL_CALL_PREFIX<agent>/<gateway>/<rest>`: the gateway's answer, framed;
     * or an ordinary HTTP error said before anything began.
     */
    async call(req: Request, agent: RelayAgent, sourceId: string, rest: string): Promise<Response> {
        const key = gatewayKey(sourceId, agent)
        const authorization = req.headers.get('authorization')
        const bearer = Boolean(authorization?.startsWith('Bearer '))
        const token = bearer ? authorization!.slice(7) : req.headers.get('x-goog-api-key') ?? req.headers.get('x-api-key') ?? undefined
        const authStyle: AuthStyle = bearer ? 'bearer' : req.headers.get('x-goog-api-key') !== null ? 'x-goog-api-key' : 'x-api-key'
        const found = token === undefined ? undefined : this.byHash.get(sha(token))
        const record = found ? this.sessions.get(found.sessionId) : undefined
        const refuse = (status: number, reason: string): Response => {
            this.audit.add({ at: this.now(), sessionId: found?.sessionId ?? null, caller: record?.machine ?? null, provider: null, gateway: sourceId, model: null, end: 'refused', reason, bytesIn: 0, bytesOut: 0, ms: 0 })
            return Response.json({ type: 'error', error: { type: status === 401 ? 'authentication_error' : 'api_error', message: reason } }, { status })
        }
        if (token === undefined) return refuse(401, 'no session token')
        if (!found || !record) return refuse(401, 'not a token of any live session')
        if (this.now() - record.lastUsedAt >= this.tokenIdleMs) {
            this.revokeSession(found.sessionId)
            return refuse(401, 'the session token expired')
        }
        if (!found.token.gateways.includes(key)) return refuse(403, 'this session was not given this gateway')
        const gateway = this.gateways.get(key)
        if (!gateway) return refuse(404, 'no such gateway')
        const ws = this.holderOf(key)
        if (!ws) return refuse(503, "the machine holding this gateway's key is not online")
        const buffered = typeof ws.getBufferedAmount === 'function' ? ws.getBufferedAmount() : 0
        if (buffered > this.maxWsBufferedBytes) {
            return refuse(503, "the machine holding this gateway's key is overloaded")
        }
        const declared = Number(req.headers.get('content-length') ?? '0')
        if (declared > MODEL_RELAY_MAX_BODY_BYTES) return refuse(413, 'the request is larger than the hub takes')
        const body = new Uint8Array(await req.arrayBuffer())
        if (body.byteLength > MODEL_RELAY_MAX_BODY_BYTES) return refuse(413, 'the request is larger than the hub takes')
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
                stream = {
                    id,
                    ws,
                    sessionId: found.sessionId,
                    gateway,
                    caller,
                    model,
                    controller,
                    bytesIn: body.byteLength,
                    bytesOut: 0,
                    startedAt: this.now(),
                    done: false,
                    acked: false,
                    headReceived: false,
                }
            },
            // The session went away: tell the runner at once.
            cancel: () => this.abortAt(stream, 'cancelled'),
        }, {
            highWaterMark: this.streamHighWaterMarkBytes,
            size: (chunk) => chunk?.byteLength ?? 0,
        })

        const headers: Record<string, string> = {}
        req.headers.forEach((value, name) => {
            const lower = name.toLowerCase()
            if (!HOP_BY_HOP.has(lower) && !TOKEN_PLACES.includes(lower)) headers[lower] = value
        })

        this.streams.set(id, stream)
        const openSent = this.sendChecked(ws, JSON.stringify({
            t: 'open',
            id,
            session: found.sessionId,
            tokenHash: found.token.hash,
            authStyle,
            source: gateway,
            method: req.method,
            path: rest,
            headers,
            bodyBytes: body.byteLength,
        }))
        if (!openSent) {
            this.streams.delete(id)
            stream.done = true
            return refuse(503, "the machine holding this gateway's key could not receive the request")
        }
        // Chunk request bodies at 64 KiB so multi-megabyte prompts stay well
        // below Cloudflare's 1 MiB single WS frame cap and never head-of-line
        // block control frames (abort/ping) on the shared relay socket.
        for (let offset = 0; offset < body.byteLength; offset += MODEL_RELAY_BODY_CHUNK_BYTES) {
            const chunk = body.subarray(offset, Math.min(offset + MODEL_RELAY_BODY_CHUNK_BYTES, body.byteLength))
            if (!this.sendChecked(ws, this.withStreamId(id, chunk))) {
                this.send(ws, { t: 'abort', id, reason: 'failed to send request body' })
                this.streams.delete(id)
                stream.done = true
                return refuse(503, "the machine holding this gateway's key could not receive the request")
            }
        }

        stream.keepAlive = setInterval(() => this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.KEEP_ALIVE, {})), MODEL_RELAY_KEEP_ALIVE_MS)
        stream.ackTimer = setTimeout(() => {
            if (stream.done || stream.acked || stream.headReceived) return
            const state = this.socketState.get(ws)
            if (ws.readyState !== 1 || state?.supportsProtocolV2 || this.enforceAckTimeout) {
                this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: "the machine holding this gateway's key did not acknowledge the call in time" }))
                this.abortAt(stream, 'error', 'runner ack timeout')
                this.closeController(stream)
                return
            }
            // Legacy runner compatibility: probe transport liveness instead of killing slow prefills.
            try {
                ws.ping()
            } catch {
                this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: "the machine holding this gateway's key went away" }))
                this.abortAt(stream, 'error', 'runner went away')
                this.closeController(stream)
            }
        }, this.ackTimeoutMs)
        stream.ackTimer.unref?.()
        stream.ttfbTimer = setTimeout(() => {
            if (stream.done || stream.headReceived) return
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: `the gateway did not respond within ${Math.round(this.ttfbTimeoutMs / 1000)} s` }))
            this.abortAt(stream, 'error', `ttfb timeout (${this.ttfbTimeoutMs} ms)`)
            this.closeController(stream)
        }, this.ttfbTimeoutMs)
        stream.ttfbTimer.unref?.()
        stream.cap = setTimeout(() => {
            if (stream.done) return
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: `the call ran past the hub's limit of ${Math.round(this.maxCallMs / 1000)} s` }))
            this.abortAt(stream, 'error', `over the hub's limit of ${this.maxCallMs} ms`)
            this.closeController(stream)
        }, this.maxCallMs)
        req.signal.addEventListener('abort', () => this.abortAt(stream, 'cancelled'))

        return new Response(answer, {
            status: 200,
            headers: {
                'content-type': 'application/vnd.hapi.model-relay',
                'cache-control': 'no-cache',
                'x-accel-buffering': 'no',
            },
        })
    }

    // ------------------------------------------------------------------ inside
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
        for (const key of token.gateways) {
            const gateway = this.gateways.get(key)
            if (!gateway) continue
            for (const holder of this.holders.get(key) ?? []) byHolder.set(holder, [...(byHolder.get(holder) ?? []), gateway])
        }
        for (const [holder, list] of byHolder) {
            const ws = this.sockets.get(holder)
            if (!ws || ws.readyState !== 1 || (only && ws !== only)) continue
            this.send(ws, { t: 'register', session: sessionId, tokenHash: token.hash, sources: list })
        }
    }

    private send(ws: RelaySocket, frame: Record<string, unknown>): void {
        try { ws.send(JSON.stringify(frame)) } catch { /* the runner is gone */ }
    }

    private sendChecked(ws: RelaySocket, payload: string | Uint8Array): boolean {
        try {
            const res = ws.send(payload) as unknown
            if (typeof res === 'number' && res <= 0) {
                return false
            }
            return true
        } catch {
            return false
        }
    }

    private resetDataIdleTimer(stream: Stream): void {
        clearTimeout(stream.dataIdleTimer)
        if (stream.done) return
        stream.dataIdleTimer = setTimeout(() => {
            if (stream.done) return
            this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.ERROR, { message: `the gateway stream stalled for ${Math.round(this.dataIdleTimeoutMs / 1000)} s` }))
            this.abortAt(stream, 'error', `stream idle timeout (${this.dataIdleTimeoutMs} ms)`)
            this.closeController(stream)
        }, this.dataIdleTimeoutMs)
        stream.dataIdleTimer.unref?.()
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
        this.tokensDirty = true
        if (this.saveTokensTimer) return
        const delay = Math.max(0, this.saveDebounceMs)
        this.saveTokensTimer = setTimeout(() => {
            this.saveTokensTimer = null
            void this.flushTokens()
        }, delay)
        this.saveTokensTimer.unref?.()
    }

    private clearSaveTokensTimer(): void {
        if (!this.saveTokensTimer) return
        clearTimeout(this.saveTokensTimer)
        this.saveTokensTimer = null
    }

    private flushTokens(): Promise<void> {
        this.clearSaveTokensTimer()
        if (!this.tokenFile) return this.tokenWriteChain
        const next = this.tokenWriteChain.then(
            () => this.writeTokensIfDirty(),
            () => this.writeTokensIfDirty()
        )
        this.tokenWriteChain = next.catch(() => {})
        return next
    }

    private async writeTokensIfDirty(): Promise<void> {
        const tokenFile = this.tokenFile
        if (!tokenFile) return
        while (this.tokensDirty) {
            this.tokensDirty = false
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
                await mkdir(dirname(tokenFile), { recursive: true, mode: 0o700 })
                const temporary = `${tokenFile}.tmp`
                await writeFile(temporary, JSON.stringify(file), { mode: 0o600 })
                await rename(temporary, tokenFile)
            } catch (error) {
                console.warn(`[MODEL RELAY] could not keep the hashes of session tokens: ${error instanceof Error ? error.message : String(error)}`)
            }
        }
    }

    private emit(stream: Stream, bytes: Uint8Array): void {
        if (stream.done) return
        const desired = stream.controller.desiredSize
        if (desired !== null && desired <= -this.streamHighWaterMarkBytes) {
            this.abortAt(stream, 'error', 'caller too slow (backpressure limit exceeded)')
            try { stream.controller.error(new Error('caller too slow (backpressure limit exceeded)')) } catch { /* already closed */ }
            return
        }
        try { stream.controller.enqueue(bytes) } catch { /* the session is gone; its cancel() sent the abort */ }
    }

    private hasActiveStreams(ws: RelaySocket): boolean {
        for (const stream of this.streams.values()) {
            if (stream.ws === ws && !stream.done) return true
        }
        return false
    }

    private startDraining(ws: RelaySocket): void {
        if (this.draining.has(ws)) return
        const timer = setTimeout(() => {
            this.draining.delete(ws)
            try { ws.close(4001, RELAY_REPLACED_CLOSE_REASON) } catch { /* closing */ }
        }, this.drainTimeoutMs)
        timer.unref?.()
        this.draining.set(ws, timer)
        this.log(`draining replaced relay socket of machine ${ws.data.machineId}`)
    }

    private closeIfDrained(ws: RelaySocket): void {
        const timer = this.draining.get(ws)
        if (!timer || this.hasActiveStreams(ws)) return
        clearTimeout(timer)
        this.draining.delete(ws)
        try { ws.close(4001, RELAY_REPLACED_CLOSE_REASON) } catch { /* closing */ }
    }

    private finish(stream: Stream, end: End, reason?: string): void {
        if (stream.done) return
        stream.done = true
        this.streams.delete(stream.id)
        clearInterval(stream.keepAlive)
        clearTimeout(stream.cap)
        clearTimeout(stream.ackTimer)
        clearTimeout(stream.ttfbTimer)
        clearTimeout(stream.dataIdleTimer)
        this.audit.add({
            at: this.now(),
            sessionId: stream.sessionId,
            caller: stream.caller,
            provider: stream.ws.data.machineId,
            gateway: stream.gateway.id,
            model: stream.model,
            end,
            reason: reason ?? null,
            bytesIn: stream.bytesIn,
            bytesOut: stream.bytesOut,
            ms: this.now() - stream.startedAt,
        })
        this.closeIfDrained(stream.ws)
    }

    private closeController(stream: Stream): void {
        try { stream.controller.close() } catch { /* the session is gone */ }
    }

    private closeWell(stream: Stream): void {
        this.emit(stream, this.jsonFrame(MODEL_RELAY_FRAME.END, {}))
        this.finish(stream, 'ok')
        this.closeController(stream)
    }

    /** Stop the call, and tell the runner why so that its own record tells the same story. The reason is said to the caller before this. */
    private abortAt(stream: Stream, end: End, reason?: string): void {
        if (stream.done) return
        this.send(stream.ws, { t: 'abort', id: stream.id, reason: end === 'cancelled' ? 'cancelled by the session' : (reason ?? 'cut by the hub') })
        this.finish(stream, end, reason)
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
