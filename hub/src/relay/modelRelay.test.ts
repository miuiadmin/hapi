import { afterEach, describe, expect, it } from 'bun:test'
import { createHash } from 'node:crypto'
import { existsSync, mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import {
    MODEL_RELAY_FRAME,
    MODEL_RELAY_KEEP_ALIVE_MS,
    MODEL_RELAY_MAX_BODY_BYTES,
    type ModelCallAuditRow,
    type ModelCatalog,
} from '@hapi/protocol/modelCatalog'
import { _resetConfigurationForTests, createConfiguration } from '../configuration'
import { ModelRelayService, type RelayAgent } from './modelRelay'

const HOME = 'src_aaaaaaaa'
const WORK = 'src_bbbbbbbb'
const DS = 'src_cccccccc'
const sha = (value: string): string => createHash('sha256').update(value).digest('hex')
const utf8 = new TextEncoder()

/**
 * Who holds a key for what: the home machine for its gateway (both agents),
 * the company machine for its gateway (Claude Code only), and a third machine
 * whose dsh routes were filed under the company gateway and under DeepSeek.
 */
function catalog(): ModelCatalog {
    return {
        revision: 1,
        updatedAt: 1,
        sources: [
            { id: HOME, name: 'Home', baseUrl: 'https://home.example.com', discoveredAt: null, claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, dsh: {} },
            { id: WORK, name: 'Work', baseUrl: 'https://work.example.com/api', discoveredAt: null, claude: { authEnvName: 'ANTHROPIC_API_KEY', context1m: false }, dsh: { protocol: 'openai-responses' } },
            { id: DS, name: 'DeepSeek', baseUrl: 'https://api.deepseek.com/anthropic', discoveredAt: null, dsh: { protocol: 'google-generative-ai' } },
        ],
        models: [],
        machines: {
            'm-home': { name: 'Home', collectedAt: 1, claude: { status: 'managed', ownSourceId: HOME, seats: {} }, dsh: { status: 'managed', ownSourceId: HOME, defaultModelId: null } },
            'm-work': { name: 'Work', collectedAt: 1, claude: { status: 'managed', ownSourceId: WORK, seats: {} } },
            'm-ds': { name: 'DS box', collectedAt: 1, dsh: { status: 'routes', defaultModelId: null, ownRoutes: [{ routeId: 'deepseek', displayName: 'DeepSeek', sourceId: DS, models: [] }, { routeId: 'work', displayName: 'Work', sourceId: WORK, models: [] }] } },
        },
    }
}

// ---------------------------------------------------------------------------
// A runner's relay socket, as the hub's server hands it to the relay
// ---------------------------------------------------------------------------

interface FakeSocket {
    data: { machineId: string; relayPing?: ReturnType<typeof setInterval> }
    readyState: number
    sent: Array<string | Uint8Array>
    closed: { code: number; reason: string } | null
    send(frame: string | Uint8Array): void
    close(code?: number, reason?: string): void
    ping(): void
}

function fakeSocket(machineId: string): FakeSocket {
    const socket: FakeSocket = {
        data: { machineId },
        readyState: 1,
        sent: [],
        closed: null,
        send(frame) { socket.sent.push(frame) },
        close(code = 1000, reason = '') { socket.closed = { code, reason }; socket.readyState = 3 },
        ping() { /* the hub pings each runner socket; nothing to answer here */ },
    }
    return socket
}
type RelaySocket = Parameters<ModelRelayService['onOpen']>[0]
const asSocket = (socket: FakeSocket): RelaySocket => socket as unknown as RelaySocket
type Frame = { t: string } & Record<string, unknown>
/** What the hub said to a runner as text: one JSON object each. */
const said = (socket: FakeSocket): Frame[] => socket.sent.filter((frame): frame is string => typeof frame === 'string').map((frame) => JSON.parse(frame) as Frame)
/** What the hub sent a runner as bytes: the request bodies, each behind its stream id. */
const sent = (socket: FakeSocket): Uint8Array[] => socket.sent.filter((frame): frame is Uint8Array => typeof frame !== 'string')
/** A binary frame from a runner: the stream id (4 bytes) in front of the payload. */
function binaryFrame(streamId: number, payload: string | Uint8Array): Uint8Array {
    const bytes = typeof payload === 'string' ? utf8.encode(payload) : payload
    const out = new Uint8Array(4 + bytes.byteLength)
    new DataView(out.buffer).setUint32(0, streamId)
    out.set(bytes, 4)
    return out
}

// ---------------------------------------------------------------------------
// Reading the framed answer the entry gives a session
// ---------------------------------------------------------------------------

interface AnswerFrame { type: number; payload: unknown }

/**
 * Reads the entry's answer, each frame as the session's proxy reads it. Stops
 * when `until` says so, or after `timeoutMs`, or when the answer ends.
 */
async function readAnswer(stream: ReadableStream<Uint8Array>, options: { until?: (frames: AnswerFrame[]) => boolean; timeoutMs?: number } = {}): Promise<{ frames: AnswerFrame[]; ended: boolean }> {
    const reader = stream.getReader()
    const frames: AnswerFrame[] = []
    let buffer = new Uint8Array(0)
    let ended = false
    try {
        while (!options.until?.(frames)) {
            const read = reader.read()
            const outcome = options.timeoutMs === undefined
                ? await read
                : await new Promise<{ done: boolean; value?: Uint8Array } | 'timeout'>((resolve) => {
                    const timer = setTimeout(() => resolve('timeout'), options.timeoutMs)
                    read.then((result) => { clearTimeout(timer); resolve(result) }, (error) => { clearTimeout(timer); resolve(Promise.reject(error)) })
                })
            if (outcome === 'timeout') break
            if (outcome.done) { ended = true; break }
            buffer = Uint8Array.from([...buffer, ...outcome.value!])
            let offset = 0
            while (buffer.byteLength - offset >= 5) {
                const length = new DataView(buffer.buffer, buffer.byteOffset + offset + 1, 4).getUint32(0)
                if (buffer.byteLength - offset - 5 < length) break
                // HEAD, KEEP_ALIVE, END and ERROR frames carry a JSON object; DATA frames carry the gateway's bytes as they came.
                const payload = new TextDecoder().decode(buffer.subarray(offset + 5, offset + 5 + length))
                frames.push({ type: buffer[offset]!, payload: buffer[offset] === MODEL_RELAY_FRAME.DATA ? payload : JSON.parse(payload) })
                offset += 5 + length
            }
            buffer = buffer.slice(offset)
        }
    } finally {
        try { reader.releaseLock() } catch { /* a read left pending by a timeout: it is rejected, nothing more to read */ }
    }
    return { frames, ended }
}

// ---------------------------------------------------------------------------
// The harness
// ---------------------------------------------------------------------------

interface Harness {
    relay: ModelRelayService
    clock: { now: number }
    connect: (machineId: string) => FakeSocket
    disconnect: (socket: FakeSocket, code?: number, reason?: string) => void
    token: (sessionId: string, machine: string, gateways: Array<[string, RelayAgent]>) => string
}

const dirs: string[] = []
const relays: ModelRelayService[] = []
const live = new Set<FakeSocket>()

function make(options: {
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
    isKnownMachine?: (machineId: string) => boolean
} = {}): Harness {
    const clock = { now: 1_000_000 }
    const relay = new ModelRelayService({
        now: () => clock.now,
        ...(options.dataDir === undefined ? {} : { dataDir: options.dataDir }),
        ...(options.maxCallMs === undefined ? {} : { maxCallMs: options.maxCallMs }),
        ...(options.tokenIdleMs === undefined ? {} : { tokenIdleMs: options.tokenIdleMs }),
        ...(options.drainTimeoutMs === undefined ? {} : { drainTimeoutMs: options.drainTimeoutMs }),
        ...(options.pingMs === undefined ? {} : { pingMs: options.pingMs }),
        ...(options.pongTimeoutMs === undefined ? {} : { pongTimeoutMs: options.pongTimeoutMs }),
        ...(options.ackTimeoutMs === undefined ? {} : { ackTimeoutMs: options.ackTimeoutMs }),
        ...(options.ttfbTimeoutMs === undefined ? {} : { ttfbTimeoutMs: options.ttfbTimeoutMs }),
        ...(options.dataIdleTimeoutMs === undefined ? {} : { dataIdleTimeoutMs: options.dataIdleTimeoutMs }),
        ...(options.streamHighWaterMarkBytes === undefined ? {} : { streamHighWaterMarkBytes: options.streamHighWaterMarkBytes }),
        ...(options.maxWsBufferedBytes === undefined ? {} : { maxWsBufferedBytes: options.maxWsBufferedBytes }),
        ...(options.isKnownMachine === undefined ? {} : { isKnownMachine: options.isKnownMachine }),
    })
    relay.setCatalog(catalog())
    relays.push(relay)
    return {
        relay,
        clock,
        connect: (machineId) => {
            const socket = fakeSocket(machineId)
            live.add(socket)
            relay.onOpen(asSocket(socket))
            return socket
        },
        disconnect: (socket, code = 1000, reason = '') => {
            live.delete(socket)
            relay.onClose(asSocket(socket), code, reason)
        },
        token: (sessionId, machine, gateways) => relay.tokenFor({ sessionId, machine, gateways: gateways.map(([sourceId, agent]) => ({ sourceId, agent })) }),
    }
}

const dataDir = (): string => {
    const dir = mkdtempSync(join(tmpdir(), 'hapi-model-relay-'))
    dirs.push(dir)
    return dir
}

/** A call to the entry, as a session's proxy makes it: the session token where the gateway's key would be. */
function request(token: string | undefined, agent: RelayAgent, sourceId: string, rest: string, options: { body?: string | Uint8Array; place?: 'bearer' | 'x-api-key' | 'x-goog-api-key'; headers?: Record<string, string>; signal?: AbortSignal } = {}): Request {
    const place = options.place ?? 'bearer'
    const headers: Record<string, string> = { ...(options.headers ?? {}) }
    if (token !== undefined) {
        if (place === 'bearer') headers.authorization = `Bearer ${token}`
        else headers[place] = token
    }
    return new Request(`https://hub.example.com/cli/model-call/${agent}/${sourceId}${rest}`, {
        method: 'POST',
        headers,
        ...(options.body === undefined ? {} : { body: options.body }),
        ...(options.signal === undefined ? {} : { signal: options.signal }),
    })
}

const call = (h: Harness, req: Request, agent: RelayAgent, sourceId: string, rest: string): Promise<Response> => h.relay.call(req, agent, sourceId, rest)
/** The status of an answer, which is then dropped (an open stream is not left lying around). */
const statusOf = async (response: Response): Promise<number> => {
    const status = response.status
    if (response.body) await response.body.cancel()
    return status
}
const refusal = async (response: Response): Promise<{ status: number; body: { type: string; error: { type: string; message: string } } }> => ({ status: response.status, body: await response.json() as { type: string; error: { type: string; message: string } } })
const rows = (h: Harness): ModelCallAuditRow[] => h.relay.recentCalls()
const brief = (row: ModelCallAuditRow) => ({ sessionId: row.sessionId, caller: row.caller, provider: row.provider, gateway: row.gateway, model: row.model, end: row.end, reason: row.reason, bytesIn: row.bytesIn, bytesOut: row.bytesOut })
const MESSAGES = '/v1/messages'
const BODY = '{"model":"qwen4-max"}'

afterEach(async () => {
    for (const socket of live) {
        for (const relay of relays) relay.onClose(asSocket(socket), 1000, 'test over')
    }
    live.clear()
    for (const relay of relays.splice(0)) await relay.close()
    while (dirs.length > 0) rmSync(dirs.pop()!, { recursive: true, force: true })
})

describe('the relay: what it knows from the catalog, and the tokens it gives', () => {
    it('builds a gateway per agent from the catalog, with the machines that hold its key, and tells each holder of a token only the gateways it holds', async () => {
        const h = make()
        const home = h.connect('m-home')
        const work = h.connect('m-work')
        const dsBox = h.connect('m-ds')
        const token = h.token('s1', 'm-nowhere', [[HOME, 'claude'], [WORK, 'claude'], [WORK, 'dsh'], [DS, 'dsh'], [HOME, 'dsh']])
        const expectedHash = sha(token)
        // Every connected holder is told the token's hash and the gateways it holds a key for, with the protocol each agent speaks there.
        expect(said(home)).toEqual([{ t: 'register', session: 's1', tokenHash: expectedHash, sources: [
            { id: HOME, agent: 'claude', protocol: 'anthropic-messages', gatewayBase: 'https://home.example.com' },
            { id: HOME, agent: 'dsh', protocol: 'anthropic-messages', gatewayBase: 'https://home.example.com' },
        ] }])
        expect(said(work)).toEqual([{ t: 'register', session: 's1', tokenHash: expectedHash, sources: [
            { id: WORK, agent: 'claude', protocol: 'anthropic-messages', gatewayBase: 'https://work.example.com/api' },
        ] }])
        // dsh reaches the company gateway with the openai-responses protocol, through the machine whose route was filed under it.
        expect(said(dsBox)).toEqual([{ t: 'register', session: 's1', tokenHash: expectedHash, sources: [
            { id: WORK, agent: 'dsh', protocol: 'openai-responses', gatewayBase: 'https://work.example.com/api' },
            { id: DS, agent: 'dsh', protocol: 'google-generative-ai', gatewayBase: 'https://api.deepseek.com/anthropic' },
        ] }])
        // The token itself goes nowhere near a runner: only its hash.
        for (const socket of [home, work, dsBox]) expect(JSON.stringify(socket.sent)).not.toContain(token)
        expect(token.length).toBeGreaterThanOrEqual(16)

        // Without a catalog there are no gateways: a call, though its token is in order, names one that does not exist.
        h.relay.setCatalog(null)
        expect(await statusOf(await call(h, request(token, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toBe(404)
        // Told again, it knows them again.
        h.relay.setCatalog(catalog())
        expect(await statusOf(await call(h, request(token, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toBe(200)
    })

    it('gives a session one token per set of gateways, and keeps it while it covers them and the session is not idle; a wider set gets a new one and the old ones stay good', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const home = h.connect('m-home')
        const work = h.connect('m-work')
        const first = h.token('s1', 'm-home', [[HOME, 'claude']])
        expect(first).toMatch(/^[A-Za-z0-9_-]{32}$/)
        // Asked again for the same gateways: the same token, and the holders hear of it again (a runner that reconnected knows none).
        h.clock.now += 30_000
        expect(h.token('s1', 'm-home', [[HOME, 'claude']])).toBe(first)
        expect(said(home).map((frame) => frame.t)).toEqual(['register', 'register'])
        expect(said(work)).toEqual([])
        // Another gateway added: a new token, good for both; the first stays good for what it was given, and for nothing else.
        const both = h.token('s1', 'm-home', [[HOME, 'claude'], [WORK, 'claude']])
        expect(both).not.toBe(first)
        expect(said(work)).toEqual([{ t: 'register', session: 's1', tokenHash: sha(both), sources: [expect.objectContaining({ id: WORK, agent: 'claude' })] }])
        expect((await refusal(await call(h, request(first, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).status).toBe(403)
        expect(await statusOf(await call(h, request(first, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).toBe(200)
        expect(await statusOf(await call(h, request(both, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toBe(200)
        // A subset is covered too: no new token.
        expect(h.token('s1', 'm-home', [[HOME, 'claude']])).toBe(both)
        // A session used just now is not idle: a touch keeps its token past the idle time.
        h.clock.now += 50_000
        h.relay.touch('s1')
        h.clock.now += 50_000
        expect(h.token('s1', 'm-home', [[HOME, 'claude'], [WORK, 'claude']])).toBe(both)
    })

    it('gives a session that was idle a new token, and that token works', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        h.connect('m-work')
        const first = h.token('s1', 'm-home', [[WORK, 'claude']])
        h.clock.now += 60_000
        const second = h.token('s1', 'm-home', [[WORK, 'claude']])
        expect(second).not.toBe(first)
        expect(await statusOf(await call(h, request(second, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toBe(200)
    })

    it('keeps at most eight tokens per session: the oldest is withdrawn, and every runner is told its hash', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const home = h.connect('m-home')
        const work = h.connect('m-work')
        // Each ask for a set the latest token does not cover mints one.
        const tokens: string[] = []
        for (let index = 0; index < 9; index += 1) tokens.push(h.token('s1', 'm-home', [index % 2 === 0 ? [HOME, 'claude'] : [WORK, 'claude']]))
        expect(new Set(tokens).size).toBe(9)
        // The first of the nine is gone; the runners hold its hash no more.
        const revokes = said(home).filter((frame) => frame.t === 'revoke')
        expect(revokes).toEqual([{ t: 'revoke', session: 's1', tokenHash: sha(tokens[0]!) }])
        expect(said(work).filter((frame) => frame.t === 'revoke')).toEqual(revokes)
        expect((await refusal(await call(h, request(tokens[0]!, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).status).toBe(401)
        expect(await statusOf(await call(h, request(tokens[1]!, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toBe(200)
        expect(await statusOf(await call(h, request(tokens[8]!, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).toBe(200)
        // The session is one of the hub's still: ending it withdraws the rest.
        expect(h.relay.revokeSession('s1')).toBe(true)
    })

    it('ends a session\'s tokens with the session: refused from then on, here and on the runners', async () => {
        const h = make()
        const home = h.connect('m-home')
        h.connect('m-work')
        const token = h.token('s1', 'm-home', [[HOME, 'claude']])
        h.token('s2', 'm-home', [[HOME, 'claude']])
        expect(h.relay.revokeSession('s1')).toBe(true)
        expect(said(home).filter((frame) => frame.t === 'revoke')).toEqual([{ t: 'revoke', session: 's1' }])
        expect(await refusal(await call(h, request(token, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).toEqual({ status: 401, body: { type: 'error', error: { type: 'authentication_error', message: 'not a token of any live session' } } })
        // The refusal is written down without a session: the token named none any more.
        expect(brief(rows(h)[0]!)).toEqual({ sessionId: null, caller: null, provider: null, gateway: HOME, model: null, end: 'refused', reason: 'not a token of any live session', bytesIn: 0, bytesOut: 0 })
        // The other session's token is untouched; an unknown session is no session.
        expect(h.relay.revokeSession('s-unknown')).toBe(false)
        expect(h.relay.revokeSession('s2')).toBe(true)
        expect(h.relay.revokeSession('s2')).toBe(false)
    })

    it('drops the tokens of sessions nobody used for long enough, and only those', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const home = h.connect('m-home')
        const idle = h.token('idle', 'm-home', [[HOME, 'claude']])
        h.token('busy', 'm-home', [[HOME, 'claude']])
        h.clock.now += 30_000
        h.relay.touch('busy')
        h.clock.now += 29_999
        h.relay.sweep()
        expect(said(home).filter((frame) => frame.t === 'revoke')).toEqual([])
        // One millisecond more is the idle time exactly, and that is enough.
        h.clock.now += 1
        h.relay.sweep()
        expect(said(home).filter((frame) => frame.t === 'revoke')).toEqual([{ t: 'revoke', session: 'idle' }])
        expect((await refusal(await call(h, request(idle, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).status).toBe(401)
        expect(h.relay.revokeSession('idle')).toBe(false)
        expect(h.relay.revokeSession('busy')).toBe(true)
    })

    it('tells a runner that connects (or comes back) of every token of every session again, and closes an older connection of the same runner', () => {
        const h = make()
        const token = h.token('s1', 'm-home', [[HOME, 'claude'], [WORK, 'claude']])
        const home = h.connect('m-home')
        expect(said(home)).toEqual([{ t: 'register', session: 's1', tokenHash: sha(token), sources: [expect.objectContaining({ id: HOME, agent: 'claude' })] }])
        // A runner that holds nothing is told nothing.
        expect(said(h.connect('m-none'))).toEqual([])
        // The same runner connects again: the older connection is closed, the new one knows every token.
        const again = h.connect('m-home')
        expect(home.closed).toEqual({ code: 4001, reason: 'replaced by a newer connection of the same runner' })
        expect(said(again)).toEqual([{ t: 'register', session: 's1', tokenHash: sha(token), sources: [expect.objectContaining({ id: HOME, agent: 'claude' })] }])
        // The replaced connection closing is not the runner going away: the new one is the runner's.
        h.disconnect(home, 4001, 'replaced by a newer connection of the same runner')
        expect(said(again).filter((frame) => frame.t === 'revoke')).toEqual([])
    })

    it('keeps the hashes of session tokens in a file the hub restarts on, and never a token', async () => {
        const dir = dataDir()
        const file = join(dir, 'model-relay-tokens.json')
        const first = make({ dataDir: dir, tokenIdleMs: 60_000 })
        first.connect('m-work')
        const token = first.token('s1', 'm-home', [[WORK, 'claude'], [DS, 'dsh']])
        await first.relay.flush()
        expect(existsSync(file)).toBe(true)
        expect(statSync(file).mode & 0o777).toBe(0o600)
        expect(existsSync(`${file}.tmp`)).toBe(false)
        const stored = JSON.parse(readFileSync(file, 'utf8')) as { version: number; sessions: Array<{ id: string; machine: string; lastUsedAt: number; tokens: Array<{ hash: string; gateways: string[]; issuedAt: number }> }> }
        expect(stored).toEqual({ version: 1, sessions: [{ id: 's1', machine: 'm-home', lastUsedAt: first.clock.now, tokens: [{ hash: sha(token), gateways: [`claude:${WORK}`, `dsh:${DS}`], issuedAt: first.clock.now }] }] })
        expect(readFileSync(file, 'utf8')).not.toContain(token)
        expect(statSync(dir).mode & 0o777).toBe(0o700)

        // The hub restarts: a new relay on the same directory accepts the token, for the gateways it was given and no other.
        const restarted = make({ dataDir: dir, tokenIdleMs: 60_000 })
        restarted.clock.now = first.clock.now
        restarted.connect('m-work')
        restarted.connect('m-ds')
        expect(await statusOf(await call(restarted, request(token, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toBe(200)
        expect(await statusOf(await call(restarted, request(token, 'dsh', DS, '/v1beta/models/x:generateContent'), 'dsh', DS, '/v1beta/models/x:generateContent'))).toBe(200)
        expect((await refusal(await call(restarted, request(token, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).status).toBe(403)
        // And it is still the session's to end.
        expect(restarted.relay.revokeSession('s1')).toBe(true)
        await restarted.relay.flush()
        expect(JSON.parse(readFileSync(file, 'utf8'))).toEqual({ version: 1, sessions: [] })
        expect(restarted.relay.revokeSession('s1')).toBe(false)
    })

    it('skips rewriting the token file when sweep drops zero sessions (OPT-24d)', async () => {
        const dir = dataDir()
        const file = join(dir, 'model-relay-tokens.json')
        const h = make({ dataDir: dir, tokenIdleMs: 60_000 })
        h.token('active', 'm-home', [[HOME, 'claude']])
        await h.relay.flush()
        expect(existsSync(file)).toBe(true)

        // Remove the file so any unexpected rewrite during a 0-drop sweep becomes observable.
        rmSync(file)
        expect(existsSync(file)).toBe(false)

        h.clock.now += 10_000
        h.relay.sweep()
        await h.relay.flush()
        expect(existsSync(file)).toBe(false)

        // Once the session actually expires, sweep revokes it and schedules a write.
        h.clock.now += 60_000
        h.relay.sweep()
        await h.relay.flush()
        expect(existsSync(file)).toBe(true)
        expect(JSON.parse(readFileSync(file, 'utf8'))).toEqual({ version: 1, sessions: [] })
    })

    it('answers a runner that wants to open its relay socket: only with the hub\'s own token, and only for a machine of this hub', async () => {
        const h = make({ isKnownMachine: (machineId) => machineId === 'm-home' })
        const upgraded: unknown[] = []
        const server = { upgrade: (_req: Request, options: unknown) => { upgraded.push(options); return true } }
        const url = (machineId: string) => new URL(`https://hub.example.com/api/runner-relay?machineId=${machineId}`)
        const get = (address: URL, headers: Record<string, string>) => new Request(address.href, { headers })
        // Without the hub's token, nothing is asked of the configuration or of the hub's machines.
        expect(h.relay.upgrade(get(url('m-home'), {}), server, url('m-home'))?.status).toBe(401)
        expect(upgraded).toEqual([])

        const previousHome = process.env.HAPI_HOME
        process.env.HAPI_HOME = dataDir()
        try {
            const configuration = await createConfiguration()
            expect(h.relay.upgrade(get(url('m-home'), { authorization: 'Bearer not-the-hub-token' }), server, url('m-home'))?.status).toBe(401)
            // With the hub's token: a machine the hub does not know is refused, so is an id that cannot be one; one it knows is upgraded, marked as a relay socket.
            const asRunner = { authorization: `Bearer ${configuration.cliApiToken}` }
            expect(h.relay.upgrade(get(url('m-other'), asRunner), server, url('m-other'))?.status).toBe(403)
            expect(h.relay.upgrade(get(url('bad%20id!'), asRunner), server, url('bad%20id!'))?.status).toBe(403)
            expect(h.relay.upgrade(get(url('m-home'), asRunner), server, url('m-home'))).toBeUndefined()
            expect(upgraded).toEqual([{ data: { machineId: 'm-home', relay: true } }])
        } finally {
            _resetConfigurationForTests()
            if (previousHome === undefined) delete process.env.HAPI_HOME
            else process.env.HAPI_HOME = previousHome
        }
    })
})

describe('the entry a session calls', () => {
    it('refuses, and writes each refusal down: no token, an unknown one, an idle one, a gateway not given, a gateway unknown, no holder online, a body too large', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const idleToken = h.token('s2', 'm-home', [[WORK, 'claude']])
        h.clock.now += 60_000
        // The first session was used meanwhile (a prompt reached it); the second was not.
        h.relay.touch('s1')
        const unknown = 'not-a-token-anyone-was-given'

        expect(await refusal(await call(h, request(undefined, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toEqual({ status: 401, body: { type: 'error', error: { type: 'authentication_error', message: 'no session token' } } })
        // A token nobody was given, wherever it is put; a missing one beats an unknown gateway.
        expect(await refusal(await call(h, request(unknown, 'claude', WORK, MESSAGES, { place: 'x-api-key' }), 'claude', WORK, MESSAGES))).toEqual({ status: 401, body: { type: 'error', error: { type: 'authentication_error', message: 'not a token of any live session' } } })
        expect((await refusal(await call(h, request(undefined, 'claude', 'src_zzzzzzzz', MESSAGES), 'claude', 'src_zzzzzzzz', MESSAGES))).status).toBe(401)
        // A token of a session idle for too long: refused, and the session's tokens are gone for good.
        expect(await refusal(await call(h, request(idleToken, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toEqual({ status: 401, body: { type: 'error', error: { type: 'authentication_error', message: 'the session token expired' } } })
        expect(said(work).filter((frame) => frame.t === 'revoke')).toEqual([{ t: 'revoke', session: 's2' }])
        // A gateway the token was not given; an id that is no gateway at all is answered the same, as it is not one the token was given.
        expect(await refusal(await call(h, request(token, 'dsh', WORK, MESSAGES), 'dsh', WORK, MESSAGES))).toEqual({ status: 403, body: { type: 'error', error: { type: 'api_error', message: 'this session was not given this gateway' } } })
        expect(await refusal(await call(h, request(token, 'claude', 'src_zzzzzzzz', MESSAGES), 'claude', 'src_zzzzzzzz', MESSAGES))).toEqual({ status: 403, body: { type: 'error', error: { type: 'api_error', message: 'this session was not given this gateway' } } })
        // A gateway the token was given that the catalog no longer has.
        const whole = catalog()
        h.relay.setCatalog({ ...whole, sources: whole.sources.filter((source) => source.id !== WORK) })
        expect(await refusal(await call(h, request(token, 'claude', WORK, MESSAGES), 'claude', WORK, MESSAGES))).toEqual({ status: 404, body: { type: 'error', error: { type: 'api_error', message: 'no such gateway' } } })
        h.relay.setCatalog(whole)
        // A gateway whose holder is not connected (the session's token now covers the home gateway too).
        const wider = h.token('s1', 'm-home', [[WORK, 'claude'], [HOME, 'claude']])
        expect(await refusal(await call(h, request(wider, 'claude', HOME, MESSAGES), 'claude', HOME, MESSAGES))).toEqual({ status: 503, body: { type: 'error', error: { type: 'api_error', message: "the machine holding this gateway's key is not online" } } })
        // A body too large: said from its real size (and from the declared length before it is read).
        const tooBig = new Uint8Array(MODEL_RELAY_MAX_BODY_BYTES + 1)
        expect((await refusal(await call(h, request(token, 'claude', WORK, MESSAGES, { body: tooBig }), 'claude', WORK, MESSAGES))).status).toBe(413)
        expect((await refusal(await call(h, request(token, 'claude', WORK, MESSAGES, { body: '{}', headers: { 'content-length': String(MODEL_RELAY_MAX_BODY_BYTES + 1) } }), 'claude', WORK, MESSAGES))).status).toBe(413)
        // Nothing reached the holder: no call was opened for any of these.
        expect(said(work).filter((frame) => frame.t === 'open')).toEqual([])
        expect(sent(work)).toEqual([])

        // Each refusal is one row: the session and its machine when the token said which, never a provider, nothing moved, no time taken.
        expect(rows(h).map(brief)).toEqual([
            { sessionId: 's1', caller: 'm-home', provider: null, gateway: WORK, model: null, end: 'refused', reason: 'the request is larger than the hub takes', bytesIn: 0, bytesOut: 0 },
            { sessionId: 's1', caller: 'm-home', provider: null, gateway: WORK, model: null, end: 'refused', reason: 'the request is larger than the hub takes', bytesIn: 0, bytesOut: 0 },
            { sessionId: 's1', caller: 'm-home', provider: null, gateway: HOME, model: null, end: 'refused', reason: "the machine holding this gateway's key is not online", bytesIn: 0, bytesOut: 0 },
            { sessionId: 's1', caller: 'm-home', provider: null, gateway: WORK, model: null, end: 'refused', reason: 'no such gateway', bytesIn: 0, bytesOut: 0 },
            { sessionId: 's1', caller: 'm-home', provider: null, gateway: 'src_zzzzzzzz', model: null, end: 'refused', reason: 'this session was not given this gateway', bytesIn: 0, bytesOut: 0 },
            { sessionId: 's1', caller: 'm-home', provider: null, gateway: WORK, model: null, end: 'refused', reason: 'this session was not given this gateway', bytesIn: 0, bytesOut: 0 },
            { sessionId: 's2', caller: 'm-home', provider: null, gateway: WORK, model: null, end: 'refused', reason: 'the session token expired', bytesIn: 0, bytesOut: 0 },
            { sessionId: null, caller: null, provider: null, gateway: 'src_zzzzzzzz', model: null, end: 'refused', reason: 'no session token', bytesIn: 0, bytesOut: 0 },
            { sessionId: null, caller: null, provider: null, gateway: WORK, model: null, end: 'refused', reason: 'not a token of any live session', bytesIn: 0, bytesOut: 0 },
            { sessionId: null, caller: null, provider: null, gateway: WORK, model: null, end: 'refused', reason: 'no session token', bytesIn: 0, bytesOut: 0 },
        ])
        expect(rows(h).every((row) => row.end === 'refused' && row.ms === 0 && row.at === h.clock.now)).toBe(true)
        expect(JSON.stringify(rows(h))).not.toContain(token)
        expect(JSON.stringify(rows(h))).not.toContain(unknown)
    }, 30_000)

    it('hands an accepted call to a holder of the gateway\'s key, and answers the session with the gateway\'s answer in frames', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const body = JSON.stringify({ model: 'qwen4-max', messages: [{ role: 'user', content: 'hello' }] })
        const rest = '/v1/messages?beta=true'
        const response = await call(h, request(token, 'claude', WORK, rest, { body, headers: { 'content-type': 'application/json', 'x-request-id': 'abc', 'content-length': String(body.length) } }), 'claude', WORK, rest)
        expect(response.status).toBe(200)
        expect(response.headers.get('content-type')).toBe('application/vnd.hapi.model-relay')
        expect(response.headers.get('cache-control')).toBe('no-cache')

        // The holder is asked to make the call: with the token's hash, the place the caller kept its key in, the gateway, the path as it was sent, the headers minus the token places and the hop-by-hop ones, and the body's size.
        expect(said(work).filter((frame) => frame.t === 'open')).toEqual([{
            t: 'open',
            id: 1,
            session: 's1',
            tokenHash: sha(token),
            authStyle: 'bearer',
            source: { id: WORK, agent: 'claude', protocol: 'anthropic-messages', gatewayBase: 'https://work.example.com/api' },
            method: 'POST',
            path: '/v1/messages?beta=true',
            headers: { 'content-type': 'application/json', 'x-request-id': 'abc' },
            bodyBytes: body.length,
        }])
        expect(sent(work)).toEqual([binaryFrame(1, body)])
        expect(JSON.stringify(work.sent)).not.toContain(token)

        // The holder's answer: the head, then data, then the end; each a frame for the session.
        h.clock.now += 7
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'head', id: 1, status: 200, headers: { 'content-type': 'application/json', 'x-finish': 'stop' } }))
        h.relay.onMessage(asSocket(work), binaryFrame(1, '{"content":[{"type":"text"'))
        h.relay.onMessage(asSocket(work), binaryFrame(1, ',"text":"hi"}]}'))
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'end', id: 1 }))
        expect(await readAnswer(response.body!)).toEqual({
            frames: [
                { type: MODEL_RELAY_FRAME.HEAD, payload: { status: 200, headers: { 'content-type': 'application/json', 'x-finish': 'stop' } } },
                { type: MODEL_RELAY_FRAME.DATA, payload: '{"content":[{"type":"text"' },
                { type: MODEL_RELAY_FRAME.DATA, payload: ',"text":"hi"}]}' },
                { type: MODEL_RELAY_FRAME.END, payload: {} },
            ],
            ended: true,
        })
        // One row for the call: who asked, who answered, what for, how much, how long; never the token.
        expect(rows(h).map(brief)).toEqual([{ sessionId: 's1', caller: 'm-home', provider: 'm-work', gateway: WORK, model: 'qwen4-max', end: 'ok', reason: null, bytesIn: body.length, bytesOut: 41 }])
        expect(rows(h)[0]).toMatchObject({ ms: 7, at: h.clock.now })
        expect(JSON.stringify(rows(h))).not.toContain(token)
        // Over is over: nothing more is taken for that stream.
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'head', id: 1, status: 500 }))
        h.relay.onMessage(asSocket(work), binaryFrame(1, 'late'))
        expect(rows(h)).toHaveLength(1)
    })

    it('finds the token wherever the caller\'s protocol keeps its key, and names the model from the body or, for the google protocol, from the path', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const dsBox = h.connect('m-ds')
        const token = h.token('s1', 'm-home', [[WORK, 'claude'], [DS, 'dsh']])
        // x-api-key (OpenAI style) and x-goog-api-key (Gemini style) are the other places the entry takes the session token from.
        expect(await statusOf(await call(h, request(token, 'claude', WORK, MESSAGES, { place: 'x-api-key', body: BODY }), 'claude', WORK, MESSAGES))).toBe(200)
        expect(said(work).filter((frame) => frame.t === 'open').at(-1)).toMatchObject({ authStyle: 'x-api-key' })
        const google = '/v1beta/models/gemini-4-neon:streamGenerateContent?alt=sse'
        expect(await statusOf(await call(h, request(token, 'dsh', DS, google, { place: 'x-goog-api-key', body: '{"contents":[]}' }), 'dsh', DS, google))).toBe(200)
        expect(said(dsBox).filter((frame) => frame.t === 'open').at(-1)).toMatchObject({ authStyle: 'x-goog-api-key', source: expect.objectContaining({ protocol: 'google-generative-ai' }), path: google })
        // The model: from the body when it names one; else, for the google protocol, from the path; else none.
        expect(await statusOf(await call(h, request(token, 'dsh', DS, '/v1beta/models/x:generateContent', { body: 'not json' }), 'dsh', DS, '/v1beta/models/x:generateContent'))).toBe(200)
        expect(await statusOf(await call(h, request(token, 'claude', WORK, MESSAGES, { body: 'not json' }), 'claude', WORK, MESSAGES))).toBe(200)
        expect(await statusOf(await call(h, request(token, 'claude', WORK, MESSAGES, { body: '{"input":"hi"}' }), 'claude', WORK, MESSAGES))).toBe(200)
        // Newest first.
        expect(rows(h).map((row) => [row.gateway, row.model, row.end])).toEqual([[WORK, null, 'cancelled'], [WORK, null, 'cancelled'], [DS, 'x', 'cancelled'], [DS, 'gemini-4-neon', 'cancelled'], [WORK, 'qwen4-max', 'cancelled']])
        expect(rows(h).every((row) => row.caller === 'm-home')).toBe(true)
    })

    it('ends the answer with an error frame when the holder reports one, when the holder goes away, and when the catalog is switched off', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        // The holder reports an error.
        const failed = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'error', id: 1, message: 'upstream refused (401)' }))
        expect(await readAnswer(failed.body!)).toEqual({ frames: [{ type: MODEL_RELAY_FRAME.ERROR, payload: { message: 'upstream refused (401)' } }], ended: true })
        // The holder goes away mid-call.
        const cut = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        h.disconnect(work, 1006, '')
        expect(await readAnswer(cut.body!)).toEqual({ frames: [{ type: MODEL_RELAY_FRAME.ERROR, payload: { message: "the machine holding this gateway's key went away" } }], ended: true })
        // From then on there is no holder online.
        expect((await refusal(await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES))).status).toBe(503)
        // The catalog is switched off while a call is open: the stream is cut, and every token withdrawn.
        h.connect('m-work')
        const open = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(h.relay.revokeAll()).toBe(1)
        expect(await readAnswer(open.body!)).toEqual({ frames: [{ type: MODEL_RELAY_FRAME.ERROR, payload: { message: 'the model catalog was switched off' } }], ended: true })
        expect((await refusal(await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES))).status).toBe(401)
        expect(h.relay.revokeAll()).toBe(0)
        // Newest first.
        expect(rows(h).map((row) => [row.end, row.reason, row.provider])).toEqual([
            ['refused', 'not a token of any live session', null],
            ['error', 'the catalog was switched off', 'm-work'],
            ['refused', "the machine holding this gateway's key is not online", null],
            ['error', 'runner went away', 'm-work'],
            ['error', 'upstream refused (401)', 'm-work'],
        ])
    })

    it('tells the holder at once when the session cancels, and writes the call down as cancelled', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        // The session's proxy drops the answer.
        const dropped = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        await dropped.body!.cancel()
        expect(said(work).filter((frame) => frame.t === 'abort')).toEqual([{ t: 'abort', id: 1, reason: 'cancelled by the session' }])
        // The session's request itself is aborted (the user stopped the turn).
        const controller = new AbortController()
        await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY, signal: controller.signal }), 'claude', WORK, MESSAGES)
        controller.abort()
        expect(said(work).filter((frame) => frame.t === 'abort').at(-1)).toEqual({ t: 'abort', id: 2, reason: 'cancelled by the session' })
        // Newest first; the one cancelled by the request's abort came last.
        expect(rows(h).map((row) => brief(row))).toEqual([
            { sessionId: 's1', caller: 'm-home', provider: 'm-work', gateway: WORK, model: 'qwen4-max', end: 'cancelled', reason: null, bytesIn: BODY.length, bytesOut: 0 },
            { sessionId: 's1', caller: 'm-home', provider: 'm-work', gateway: WORK, model: 'qwen4-max', end: 'cancelled', reason: null, bytesIn: BODY.length, bytesOut: 0 },
        ])
        expect(rows(h).every((row) => row.ms === 0)).toBe(true)
    })

    it('cuts a call that runs past the hub\'s time limit: the error frame reaches the session before the answer closes, and the holder is told why', async () => {
        const maxCallMs = 300
        const h = make({ maxCallMs, tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const response = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        const { frames, ended } = await readAnswer(response.body!, { timeoutMs: 5_000 })
        expect(ended).toBe(true)
        // The keep-alives that may have come before are frames too; the last is the error, and it arrived before the end.
        expect(frames.filter((frame) => frame.type !== MODEL_RELAY_FRAME.KEEP_ALIVE)).toEqual([{ type: MODEL_RELAY_FRAME.ERROR, payload: { message: `the call ran past the hub's limit of ${Math.round(maxCallMs / 1000)} s` } }])
        expect(frames.at(-1)?.type).toBe(MODEL_RELAY_FRAME.ERROR)
        expect(said(work).filter((frame) => frame.t === 'abort')).toEqual([{ t: 'abort', id: 1, reason: `over the hub's limit of ${maxCallMs} ms` }])
        expect(rows(h).map((row) => [row.end, row.reason])).toEqual([['error', `over the hub's limit of ${maxCallMs} ms`]])
    })

    it('says "still here" on a stream that has nothing to deliver yet', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const response = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        const { frames, ended } = await readAnswer(response.body!, { until: (seen) => seen.some((frame) => frame.type === MODEL_RELAY_FRAME.KEEP_ALIVE), timeoutMs: MODEL_RELAY_KEEP_ALIVE_MS + 2_000 })
        expect(frames).toEqual([{ type: MODEL_RELAY_FRAME.KEEP_ALIVE, payload: {} }])
        expect(ended).toBe(false)
        await response.body!.cancel()
    }, MODEL_RELAY_KEEP_ALIVE_MS + 10_000)

    it('ignores what a runner says of a stream that is not its own, or that is over, or that carries no stream id', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const other = h.connect('m-ds')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const response = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        // Another runner's socket, an unknown stream id, and a frame too short to carry one: none of it reaches the session.
        h.relay.onMessage(asSocket(other), JSON.stringify({ t: 'head', id: 1, status: 500 }))
        h.relay.onMessage(asSocket(other), JSON.stringify({ t: 'end', id: 1 }))
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'head', id: 99, status: 500 }))
        h.relay.onMessage(asSocket(work), new Uint8Array(3))
        h.relay.onMessage(asSocket(work), binaryFrame(99, 'x'))
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'head', id: 1, status: 201 }))
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'end', id: 1 }))
        expect(await readAnswer(response.body!)).toEqual({ frames: [
            { type: MODEL_RELAY_FRAME.HEAD, payload: { status: 201 } },
            { type: MODEL_RELAY_FRAME.END, payload: {} },
        ], ended: true })
        // Over is over: a late frame for the ended stream is not counted.
        h.relay.onMessage(asSocket(work), binaryFrame(1, 'late'))
        expect(rows(h).map((row) => [row.end, row.bytesOut])).toEqual([['ok', 0]])
    })

    it('drains a replaced runner socket while in-flight streams finish, routes new calls to the new socket, and sends X-Accel-Buffering: no', async () => {
        const h = make({ tokenIdleMs: 60_000, drainTimeoutMs: 5_000 })
        const first = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])

        // Start stream 1 on the first socket.
        const res1 = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(res1.status).toBe(200)
        expect(res1.headers.get('x-accel-buffering')).toBe('no')

        // A newer connection for the same runner arrives while stream 1 is still in flight.
        const second = h.connect('m-work')
        // Previous socket must NOT be killed immediately while draining stream 1.
        expect(first.closed).toBeNull()

        // New calls route to the newer socket.
        const res2 = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(res2.status).toBe(200)
        expect(said(second).some((frame) => frame.t === 'open' && frame.id === 2)).toBe(true)

        // Stream 1 finishes normally on the draining socket -> previous socket closes immediately with 4001.
        h.relay.onMessage(asSocket(first), JSON.stringify({ t: 'head', id: 1, status: 200, headers: {} }))
        h.relay.onMessage(asSocket(first), binaryFrame(1, 'hello'))
        h.relay.onMessage(asSocket(first), JSON.stringify({ t: 'end', id: 1 }))
        expect(first.closed).toEqual({ code: 4001, reason: 'replaced by a newer connection of the same runner' })
        expect(await readAnswer(res1.body!)).toEqual({
            frames: [
                { type: MODEL_RELAY_FRAME.HEAD, payload: { status: 200, headers: {} } },
                { type: MODEL_RELAY_FRAME.DATA, payload: 'hello' },
                { type: MODEL_RELAY_FRAME.END, payload: {} },
            ],
            ended: true,
        })

        // Stream 2 finishes independently on the new socket.
        h.relay.onMessage(asSocket(second), JSON.stringify({ t: 'head', id: 2, status: 200, headers: {} }))
        h.relay.onMessage(asSocket(second), JSON.stringify({ t: 'end', id: 2 }))
        expect((await readAnswer(res2.body!)).ended).toBe(true)
        expect(second.closed).toBeNull()
    })

    it('force-closes a draining replaced socket with 4001 once drainTimeoutMs expires', async () => {
        const h = make({ tokenIdleMs: 60_000, drainTimeoutMs: 40 })
        const first = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const res1 = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(res1.status).toBe(200)

        h.connect('m-work')
        expect(first.closed).toBeNull()

        await new Promise((resolve) => setTimeout(resolve, 80))
        expect(first.closed).toEqual({ code: 4001, reason: 'replaced by a newer connection of the same runner' })
        await res1.body!.cancel()
    })

    it('chunks request bodies larger than 64 KiB into 64 KiB binary frames (OPT-14)', async () => {
        const h = make({ tokenIdleMs: 60_000 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const largeBody = 'x'.repeat(200 * 1024)
        const res = await call(h, request(token, 'claude', WORK, MESSAGES, { body: largeBody }), 'claude', WORK, MESSAGES)
        expect(res.status).toBe(200)
        const chunks = sent(work)
        expect(chunks).toHaveLength(4)
        expect(chunks.map((c) => c.byteLength - 4)).toEqual([65536, 65536, 65536, 8192])
        const reassembled = chunks.map((c) => new TextDecoder().decode(c.subarray(4))).join('')
        expect(reassembled).toBe(largeBody)
        await res.body!.cancel()
    })

    it('returns 503 immediately when ws.send returns <= 0 or throws or bufferedAmount exceeds cap (OPT-14)', async () => {
        const h = make({ tokenIdleMs: 60_000, maxWsBufferedBytes: 1024 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])

        // ws.send returns 0 -> 503
        const origSend = work.send
        work.send = (() => 0) as unknown as FakeSocket['send']
        const resZero = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(resZero.status).toBe(503)

        // ws.send throws -> 503
        work.send = (() => { throw new Error('broken pipe') }) as unknown as FakeSocket['send']
        const resThrow = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(resThrow.status).toBe(503)

        // getBufferedAmount > cap -> 503
        work.send = origSend
        ;(work as unknown as { getBufferedAmount?: () => number }).getBufferedAmount = () => 2048
        const resBackpressure = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        expect(resBackpressure.status).toBe(503)
    })

    it('enforces app-level ping/pong watchdog and replies pong to runner ping (OPT-14)', async () => {
        const h = make({ tokenIdleMs: 60_000, pingMs: 25, pongTimeoutMs: 60 })
        const work = h.connect('m-work')
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'ping', ts: 42 }))
        expect(said(work)).toContainEqual({ t: 'pong', ts: 42 })

        // Advance logical clock past pongTimeoutMs without receiving any pong -> watchdog closes with 4008.
        h.clock.now += 100
        await new Promise((resolve) => setTimeout(resolve, 60))
        expect(work.closed).toEqual({ code: 4008, reason: 'relay ping timeout' })
    })

    it('enforces tiered ack, ttfb, and dataIdle timeouts independently of keep-alive (OPT-14)', async () => {
        // 1) ACK timeout
        const h1 = make({ tokenIdleMs: 60_000, ackTimeoutMs: 40, ttfbTimeoutMs: 500, dataIdleTimeoutMs: 500 })
        const w1 = h1.connect('m-work')
        const t1 = h1.token('s1', 'm-home', [[WORK, 'claude']])
        const r1 = await call(h1, request(t1, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        const ans1 = await readAnswer(r1.body!, { timeoutMs: 1000 })
        expect(ans1.ended).toBe(true)
        expect(ans1.frames.at(-1)?.type).toBe(MODEL_RELAY_FRAME.ERROR)
        expect(said(w1).some((f) => f.t === 'abort' && f.reason === 'runner ack timeout')).toBe(true)

        // 2) ACK received cancels ackTimer; TTFB timeout still catches missing HEAD
        const h2 = make({ tokenIdleMs: 60_000, ackTimeoutMs: 30, ttfbTimeoutMs: 80, dataIdleTimeoutMs: 500 })
        const w2 = h2.connect('m-work')
        const t2 = h2.token('s1', 'm-home', [[WORK, 'claude']])
        const r2 = await call(h2, request(t2, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        h2.relay.onMessage(asSocket(w2), JSON.stringify({ t: 'ack', id: 1 }))
        const ans2 = await readAnswer(r2.body!, { timeoutMs: 1000 })
        expect(ans2.ended).toBe(true)
        expect(ans2.frames.at(-1)?.type).toBe(MODEL_RELAY_FRAME.ERROR)
        expect(said(w2).some((f) => f.t === 'abort' && String(f.reason).startsWith('ttfb timeout'))).toBe(true)

        // 3) HEAD received cancels ttfbTimer; DATA idle timeout catches stalled stream
        const h3 = make({ tokenIdleMs: 60_000, ackTimeoutMs: 30, ttfbTimeoutMs: 80, dataIdleTimeoutMs: 60 })
        const w3 = h3.connect('m-work')
        const t3 = h3.token('s1', 'm-home', [[WORK, 'claude']])
        const r3 = await call(h3, request(t3, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        h3.relay.onMessage(asSocket(w3), JSON.stringify({ t: 'head', id: 1, status: 200, headers: {} }))
        const ans3 = await readAnswer(r3.body!, { timeoutMs: 1000 })
        expect(ans3.ended).toBe(true)
        expect(ans3.frames.at(-1)?.type).toBe(MODEL_RELAY_FRAME.ERROR)
        expect(said(w3).some((f) => f.t === 'abort' && String(f.reason).startsWith('stream idle timeout'))).toBe(true)
    })

    it('aborts slow downstream stream when queued bytes breach streamHighWaterMarkBytes (OPT-14)', async () => {
        const h = make({ tokenIdleMs: 60_000, streamHighWaterMarkBytes: 128 })
        const work = h.connect('m-work')
        const token = h.token('s1', 'm-home', [[WORK, 'claude']])
        const res = await call(h, request(token, 'claude', WORK, MESSAGES, { body: BODY }), 'claude', WORK, MESSAGES)
        h.relay.onMessage(asSocket(work), JSON.stringify({ t: 'head', id: 1, status: 200, headers: {} }))
        // Push chunks without reading response.body so desiredSize goes below -128.
        h.relay.onMessage(asSocket(work), binaryFrame(1, 'a'.repeat(300)))
        h.relay.onMessage(asSocket(work), binaryFrame(1, 'b'.repeat(300)))
        expect(said(work).some((f) => f.t === 'abort' && String(f.reason).includes('backpressure'))).toBe(true)
        await res.body!.cancel().catch(() => {})
    })
})
