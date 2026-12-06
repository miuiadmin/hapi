import {
    MODEL_RELAY_DATA_IDLE_TIMEOUT_MS,
    MODEL_RELAY_PING_MS,
    MODEL_RELAY_PONG_TIMEOUT_MS,
    MODEL_RELAY_RUNNER_PATH,
    MODEL_RELAY_TTFB_TIMEOUT_MS,
    type DshProtocol,
} from '@hapi/protocol/modelCatalog'
import {
    MACHINE_RECONNECT_BASE_MS,
    RECONNECT_CEILING_MS,
    RECONNECT_RANDOMIZATION_FACTOR,
} from '@/api/socketReconnect'
import { getActiveHubBaseUrl } from '@/api/hubEntryManager'
import { configuration } from '@/configuration'
import { logger } from '@/ui/logger'
import { upstreamAuth, type IncomingAuthStyle } from '@/agentModelConfig/sessionProxy'
import { MachineKeyStore, keyFor, type HeldAgent } from './machineKeys'

export const RELAY_REPLACED_CLOSE_CODE = 4001
export const RELAY_REPLACED_MIN_DELAY_MS = 10_000
export const RELAY_STABLE_CONNECTION_MS = 5_000
export const RELAY_WS_HIGH_WATER_MARK_BYTES = 2 * 1024 * 1024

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
 *     in this runner's log — never a key or a token.
 */

type AuthStyle = IncomingAuthStyle
/** A gateway as the hub names it in its frames. */
interface RelayGateway { id: string; agent: HeldAgent; protocol: DshProtocol; gatewayBase: string }
interface OpenFrame { t: 'open'; id: number; session: string; tokenHash: string; source: RelayGateway; method: string; path: string; headers: Record<string, string>; bodyBytes: number; authStyle: AuthStyle }
type InFrame =
    | OpenFrame
    | { t: 'register'; session: string; tokenHash: string; sources: RelayGateway[] }
    | { t: 'revoke'; session: string; tokenHash?: string }
    | { t: 'abort'; id: number; reason?: string }
    | { t: 'ping'; ts?: number }
    | { t: 'pong'; ts?: number }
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
    /** Returns true when a newer runner process on this host has superseded this one (used on close code 4001). */
    isSuperseded?: () => boolean
    /** How long a connection must remain open before resetting the reconnect attempt counter. Default 5s. */
    stableResetMs?: number
    /** Random source in [0, 1) for reconnect jitter (injectable for deterministic tests). */
    random?: () => number
    /** App-level ping interval in ms (default 15s). */
    pingMs?: number
    /** App-level pong timeout in ms before closing a half-open socket (default 30s). */
    pongTimeoutMs?: number
    /** Upstream TTFB timeout in ms (default 180s). */
    ttfbTimeoutMs?: number
    /** Upstream stream idle timeout between chunks in ms (default 120s). */
    dataIdleTimeoutMs?: number
    /** Pause reading from upstream while ws.bufferedAmount exceeds this threshold (default 2 MiB). */
    wsHighWaterMarkBytes?: number
    /** Clock for ping/pong watchdog tests (default Date.now). */
    now?: () => number
}

export function computeRelayReconnectDelay(
    attempt: number,
    options: { replaced: boolean; random?: () => number }
): number {
    const draw = Math.min(Math.max((options.random ?? Math.random)(), 0), 1)
    if (options.replaced) {
        const target = Math.min(RECONNECT_CEILING_MS, RELAY_REPLACED_MIN_DELAY_MS * 2 ** Math.min(attempt, 4))
        const minDelay = Math.max(RELAY_REPLACED_MIN_DELAY_MS, Math.round(target * (1 - RECONNECT_RANDOMIZATION_FACTOR)))
        const maxDelay = Math.min(RECONNECT_CEILING_MS, Math.round(target * (1 + RECONNECT_RANDOMIZATION_FACTOR)))
        return minDelay + Math.round(draw * (maxDelay - minDelay))
    }
    const raw = Math.min(RECONNECT_CEILING_MS, MACHINE_RECONNECT_BASE_MS * 2 ** Math.min(attempt, 16))
    const factor = 1 + (draw * 2 - 1) * RECONNECT_RANDOMIZATION_FACTOR
    return Math.min(RECONNECT_CEILING_MS, Math.max(0, Math.round(raw * factor)))
}

export function startRunnerRelay(deps: RunnerRelayDeps): { stop: () => Promise<void>; connected: () => boolean; reconnect: () => void } {
    const MACHINE = deps.machineId
    const keys = deps.keys ?? new MachineKeyStore()
    const hubEntry = deps.hubEntry ?? ((): string => getActiveHubBaseUrl())
    const fetchImpl = deps.fetch ?? globalThis.fetch
    const stableResetMs = deps.stableResetMs ?? RELAY_STABLE_CONNECTION_MS
    const random = deps.random ?? Math.random
    const now = deps.now ?? Date.now
    const pingMs = deps.pingMs ?? MODEL_RELAY_PING_MS
    const pongTimeoutMs = deps.pongTimeoutMs ?? MODEL_RELAY_PONG_TIMEOUT_MS
    const enforceAppPong = deps.pongTimeoutMs !== undefined
    const ttfbTimeoutMs = deps.ttfbTimeoutMs ?? MODEL_RELAY_TTFB_TIMEOUT_MS
    const dataIdleTimeoutMs = deps.dataIdleTimeoutMs ?? MODEL_RELAY_DATA_IDLE_TIMEOUT_MS
    const wsHighWaterMarkBytes = deps.wsHighWaterMarkBytes ?? RELAY_WS_HIGH_WATER_MARK_BYTES
    const admitted = new Map<string, Admitted>()
    const bodies = new Map<number, { frame: OpenFrame; parts: Uint8Array[]; got: number }>()
    const inFlight = new Map<number, AbortController & { why?: string }>()
    /** Tokens whose registration is under way; a call that arrives meanwhile waits for it. */
    const admitting = new Map<string, Promise<void>>()
    let ws: WebSocket | null = null
    let stopped = false
    let attempt = 0
    let reconnect: ReturnType<typeof setTimeout> | null = null
    let stableTimer: ReturnType<typeof setTimeout> | null = null
    let pingTimer: ReturnType<typeof setInterval> | null = null
    let lastPongAt = now()
    let seenAppPong = false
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

    async function waitForWsDrain(socket: WebSocket | null, signal: AbortSignal): Promise<void> {
        while (
            socket
            && ws === socket
            && socket.readyState === 1
            && !signal.aborted
            && typeof socket.bufferedAmount === 'number'
            && socket.bufferedAmount > wsHighWaterMarkBytes
        ) {
            await new Promise<void>((resolve) => setTimeout(resolve, 10))
        }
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
        let ttfbTimer: ReturnType<typeof setTimeout> | null = null
        let idleTimer: ReturnType<typeof setTimeout> | null = null
        const activeSocket = ws
        try {
            try {
                const parsed = JSON.parse(new TextDecoder().decode(body)) as { model?: unknown }
                if (typeof parsed.model === 'string') model = parsed.model
            } catch { /* a body that is not JSON names no model */ }
            if (!model && source.protocol === 'google-generative-ai') model = /\/models\/([^:]+):/.exec(frame.path)?.[1] ?? null
            // The key goes where the caller's protocol keeps it, in place of the token the caller sent.
            const key = keyFor(await keys.held(), source.agent, source.protocol, source.gatewayBase)
            if (!key) throw new Error(`this machine holds no key for that gateway (${source.id})`)
            // Tell the hub this runner accepted the call and assembled the full body.
            send(JSON.stringify({ t: 'ack', id: frame.id }))
            const auth = upstreamAuth(frame.authStyle, key.value)
            ttfbTimer = setTimeout(() => {
                ac.why = `upstream ttfb timeout (${ttfbTimeoutMs} ms)`
                send(JSON.stringify({ t: 'error', id: frame.id, message: `the gateway did not respond within ${Math.round(ttfbTimeoutMs / 1000)} s` }))
                ac.abort()
            }, ttfbTimeoutMs)
            ttfbTimer.unref?.()
            const upstream = await fetchImpl(`${source.gatewayBase}${frame.path}`, {
                method: frame.method,
                headers: { ...frame.headers, [auth.authHeaderName]: auth.authHeaderValue },
                body: body.byteLength ? body : undefined,
                signal: ac.signal,
                redirect: 'manual',
            })
            if (ttfbTimer) {
                clearTimeout(ttfbTimer)
                ttfbTimer = null
            }
            status = upstream.status
            const headers: Record<string, string> = {}
            upstream.headers.forEach((value, name) => {
                if (!NOT_FORWARDED_RESPONSE_HEADERS.has(name.toLowerCase())) headers[name.toLowerCase()] = value
            })
            send(JSON.stringify({ t: 'head', id: frame.id, status, headers }))
            if (upstream.body) {
                const reader = upstream.body.getReader()
                for (;;) {
                    idleTimer = setTimeout(() => {
                        ac.why = `upstream stream idle timeout (${dataIdleTimeoutMs} ms)`
                        send(JSON.stringify({ t: 'error', id: frame.id, message: `the gateway stream stalled for ${Math.round(dataIdleTimeoutMs / 1000)} s` }))
                        ac.abort()
                    }, dataIdleTimeoutMs)
                    idleTimer.unref?.()
                    let readResult: Awaited<ReturnType<typeof reader.read>>
                    try {
                        readResult = await reader.read()
                    } finally {
                        if (idleTimer) {
                            clearTimeout(idleTimer)
                            idleTimer = null
                        }
                    }
                    const { done, value } = readResult
                    if (done) break
                    bytesOut += value.byteLength
                    await waitForWsDrain(activeSocket, ac.signal)
                    if (ac.signal.aborted) break
                    send(withStreamId(frame.id, value))
                }
            }
            if (!ac.signal.aborted) {
                end = 'ok'
                send(JSON.stringify({ t: 'end', id: frame.id }))
            }
        } catch (error) {
            if (ac.signal.aborted) {
                reason = ac.why ?? 'cancelled by the session'
                end = reason === 'cancelled by the session' ? 'cancelled' : 'error'
            } else {
                reason = String((error as Error)?.message ?? error)
                send(JSON.stringify({ t: 'error', id: frame.id, message: `the machine holding this gateway's key could not reach it: ${reason}` }))
            }
        } finally {
            if (ttfbTimer) clearTimeout(ttfbTimer)
            if (idleTimer) clearTimeout(idleTimer)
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
        if (frame.t === 'ping') {
            seenAppPong = true
            lastPongAt = now()
            send(JSON.stringify({ t: 'pong', ts: typeof frame.ts === 'number' ? frame.ts : now() }))
            return Promise.resolve()
        }
        if (frame.t === 'pong') {
            seenAppPong = true
            lastPongAt = now()
            return Promise.resolve()
        }
        if (frame.t === 'register') {
            const pending = admit(frame).finally(() => { if (admitting.get(frame.tokenHash) === pending) admitting.delete(frame.tokenHash) })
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
            bodies.delete(frame.id)
            const target = inFlight.get(frame.id)
            if (target) {
                target.why = frame.reason ?? 'cut by the hub'
                target.abort()
            }
            return Promise.resolve()
        }
        if (frame.t !== 'open') return Promise.resolve()
        const gatewayId = frame.source?.id
        const refuse = (message: string, reasonCode: 'not-admitted' | 'no-key'): void => {
            if (typeof frame.id === 'number') {
                bodies.delete(frame.id)
                send(JSON.stringify({ t: 'error', id: frame.id, message }))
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
        if (pending.got > pending.frame.bodyBytes) {
            bodies.delete(id)
            send(JSON.stringify({ t: 'error', id, message: 'request body exceeded declared length' }))
            return
        }
        if (pending.got !== pending.frame.bodyBytes) return
        // Not admitted yet (its registration is under way): the registration's own continuation serves the call.
        const entry = admitted.get(pending.frame.tokenHash)
        const source = entry?.gateways.get(pending.frame.source.id)
        if (!entry || !source) return
        bodies.delete(id)
        void serve(pending.frame, entry, source, concat(pending.parts))
    }

    const clearStableTimer = (): void => {
        if (stableTimer) {
            clearTimeout(stableTimer)
            stableTimer = null
        }
    }

    const clearPingTimer = (): void => {
        if (pingTimer) {
            clearInterval(pingTimer)
            pingTimer = null
        }
    }

    const stopInternal = (): void => {
        stopped = true
        clearStableTimer()
        clearPingTimer()
        if (reconnect) {
            clearTimeout(reconnect)
            reconnect = null
        }
        try { ws?.close() } catch { /* already closed */ }
        for (const ac of inFlight.values()) {
            ac.why = 'this runner stopped'
            ac.abort()
        }
        bodies.clear()
        admitted.clear()
    }

    function connect(): void {
        if (stopped) return
        const headers = { authorization: `Bearer ${token}` }
        const socket = deps.socketFactory ? deps.socketFactory(relaySocketUrlFor(hubEntry(), MACHINE), headers) : new WebSocket(relaySocketUrlFor(hubEntry(), MACHINE), { headers })
        socket.binaryType = 'arraybuffer'
        socket.onopen = () => {
            audit({ event: 'connected' })
            lastPongAt = now()
            seenAppPong = false
            // Reset backoff only after the socket stays healthy for `stableResetMs`
            // so rapid 4001/drop flaps never reset into a tight reconnect loop.
            clearStableTimer()
            stableTimer = setTimeout(() => {
                stableTimer = null
                if (ws === socket && !stopped) {
                    attempt = 0
                }
            }, stableResetMs)
            stableTimer.unref?.()

            clearPingTimer()
            pingTimer = setInterval(() => {
                if (ws !== socket || stopped) {
                    clearPingTimer()
                    return
                }
                if ((seenAppPong || enforceAppPong) && now() - lastPongAt >= pongTimeoutMs) {
                    audit({ event: 'ping-timeout' })
                    clearPingTimer()
                    try { socket.close(4008, 'relay ping timeout') } catch { /* closing */ }
                    return
                }
                send(JSON.stringify({ t: 'ping', ts: now() }))
            }, pingMs)
            pingTimer.unref?.()
        }
        socket.onmessage = (event) => {
            lastPongAt = now()
            const data = event.data
            try {
                if (typeof data === 'string') void onText(data).catch(() => undefined)
                else if (data instanceof ArrayBuffer || data instanceof Uint8Array) onBinary(data)
            } catch {
                // A frame that cannot be read is dropped; the hub's own record says the call went unanswered.
            }
        }
        socket.onclose = (event) => {
            clearStableTimer()
            clearPingTimer()
            audit({ event: 'disconnected', code: event.code, reason: String(event.reason).slice(0, 120) })
            // Calls that were under way end here; the hub has already told their sessions.
            // The hub can no longer be reached: these calls did not go on, and nobody cancelled them.
            for (const ac of inFlight.values()) {
                ac.why = 'the connection to the hub dropped'
                ac.abort()
            }
            bodies.clear()
            if (ws === socket) ws = null
            if (stopped) return
            const replaced = event.code === RELAY_REPLACED_CLOSE_CODE
            if (replaced && deps.isSuperseded?.()) {
                audit({ event: 'superseded', code: event.code })
                stopInternal()
                return
            }
            const delay = computeRelayReconnectDelay(attempt++, { replaced, random })
            reconnect = setTimeout(connect, delay)
            reconnect.unref?.()
        }
        ws = socket
    }

    const reconnectNow = (): void => {
        if (stopped) return
        clearStableTimer()
        clearPingTimer()
        if (reconnect) {
            clearTimeout(reconnect)
            reconnect = null
        }
        attempt = 0
        const previous = ws
        ws = null
        if (previous) {
            previous.onopen = null
            previous.onmessage = null
            previous.onclose = null
            previous.onerror = null
            try { previous.close(1000, 'hub entry switched') } catch { /* closing */ }
        }
        for (const ac of inFlight.values()) {
            ac.why = 'hub entry switched'
            ac.abort()
        }
        bodies.clear()
        connect()
    }

    void keys.held()
        .then((held) => audit({ event: 'keys-read', gateways: held.length }))
        .catch(() => audit({ event: 'keys-read', gateways: 0 }))
    connect()
    return {
        connected: () => ws !== null && ws.readyState === 1,
        reconnect: reconnectNow,
        stop: async () => {
            stopInternal()
        },
    }
}
