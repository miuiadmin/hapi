import { randomBytes, timingSafeEqual } from 'node:crypto'
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http'
import type { AddressInfo } from 'node:net'
import { logger } from '@/ui/logger'
import type { CatalogDshRoute } from './sessionLaunch'

export type ClaudeProxyUpstream = {
    baseUrl: string
    authEnvName: 'ANTHROPIC_AUTH_TOKEN' | 'ANTHROPIC_API_KEY'
    apiKey: string
}

export type DshProxyUpstream = {
    baseUrl: string
    apiKey: string
}

export type SessionModelProxyOptions = {
    claude?: ClaudeProxyUpstream | null
    dshRoutes?: readonly CatalogDshRoute[]
    fetch?: typeof globalThis.fetch
    maxRequestBodyBytes?: number
}

const DEFAULT_MAX_REQUEST_BODY_BYTES = 64 * 1024 * 1024 // 64 MiB (covers base64 image turns)

const HOP_BY_HOP_REQUEST_HEADERS: ReadonlySet<string> = new Set([
    'host',
    'connection',
    'keep-alive',
    'proxy-authenticate',
    'proxy-authorization',
    'proxy-connection',
    'te',
    'trailer',
    'transfer-encoding',
    'upgrade',
    'content-length',
    'authorization',
    'x-api-key',
])

// `fetch()` transparently decompresses gzip/br/zstd response bodies, so
// forwarding the upstream `content-encoding` / `content-length` would make the
// client double-decompress or misread stream length.
const STRIPPED_RESPONSE_HEADERS: ReadonlySet<string> = new Set([
    'connection',
    'keep-alive',
    'proxy-authenticate',
    'proxy-authorization',
    'te',
    'trailer',
    'transfer-encoding',
    'upgrade',
    'content-encoding',
    'content-length',
])

function safeTokenEquals(candidate: string | undefined, expected: string): boolean {
    if (!candidate) return false
    const a = Buffer.from(candidate, 'utf8')
    const b = Buffer.from(expected, 'utf8')
    if (a.length !== b.length) return false
    return timingSafeEqual(a, b)
}

function normalizeRoot(baseUrl: string): string {
    return baseUrl.trim().replace(/\/+$/, '')
}

function isLoopbackHost(hostname: string): boolean {
    const bare = hostname.toLowerCase().replace(/^\[|\]$/g, '')
    return bare === '127.0.0.1' || bare === 'localhost' || bare === '::1'
}

function isSelfUpstream(baseUrl: string, proxyPort: number): boolean {
    try {
        const parsed = new URL(baseUrl)
        const port = parsed.port
            ? Number(parsed.port)
            : parsed.protocol === 'https:'
                ? 443
                : 80
        return isLoopbackHost(parsed.hostname) && port === proxyPort
    } catch {
        return false
    }
}

function writeJsonError(res: ServerResponse, status: number, type: string, message: string): void {
    if (res.headersSent || res.writableEnded) return
    const body = Buffer.from(JSON.stringify({ type: 'error', error: { type, message } }), 'utf8')
    res.writeHead(status, {
        'content-type': 'application/json; charset=utf-8',
        'content-length': String(body.length),
        'cache-control': 'no-store',
    })
    res.end(body)
}

async function readRequestBody(req: IncomingMessage, maxBytes: number): Promise<Buffer | null> {
    const method = (req.method ?? 'GET').toUpperCase()
    if (method === 'GET' || method === 'HEAD') {
        return null
    }
    const chunks: Buffer[] = []
    let total = 0
    for await (const chunk of req) {
        const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk)
        total += buf.length
        if (total > maxBytes) {
            throw Object.assign(new Error('Request body too large'), { statusCode: 413 })
        }
        chunks.push(buf)
    }
    return chunks.length > 0 ? Buffer.concat(chunks, total) : Buffer.alloc(0)
}

function extractIncomingAuth(req: IncomingMessage): { style: 'bearer' | 'x-api-key'; token: string } | null {
    const authHeader = req.headers.authorization
    if (typeof authHeader === 'string' && authHeader.toLowerCase().startsWith('bearer ')) {
        return { style: 'bearer', token: authHeader.slice(7).trim() }
    }
    const apiKeyHeader = req.headers['x-api-key']
    if (typeof apiKeyHeader === 'string' && apiKeyHeader.trim().length > 0) {
        return { style: 'x-api-key', token: apiKeyHeader.trim() }
    }
    return null
}

function copyRequestHeaders(req: IncomingMessage): Record<string, string> {
    const out: Record<string, string> = {}
    for (const [rawKey, rawValue] of Object.entries(req.headers)) {
        const key = rawKey.toLowerCase()
        if (HOP_BY_HOP_REQUEST_HEADERS.has(key)) continue
        if (rawValue === undefined) continue
        out[rawKey] = Array.isArray(rawValue) ? rawValue.join(', ') : rawValue
    }
    return out
}

/**
 * Ensure `127.0.0.1`, `localhost`, and `::1` are present in a comma-separated
 * `NO_PROXY` value so system/corporate HTTP proxies (Clash, aTrust, etc.) do
 * not hijack per-session loopback proxy requests.
 */
export function mergeLoopbackNoProxy(existing: string | undefined): string {
    const entries = (existing ?? '')
        .split(',')
        .map((part) => part.trim())
        .filter((part) => part.length > 0)
    const lower = new Set(entries.map((part) => part.toLowerCase()))
    for (const host of ['127.0.0.1', 'localhost', '::1']) {
        if (!lower.has(host)) {
            entries.push(host)
            lower.add(host)
        }
    }
    return entries.join(',')
}

/** Mutates `NO_PROXY` and `no_proxy` on `env` to guarantee loopback bypass. */
export function applyLoopbackNoProxyToEnv(env: NodeJS.ProcessEnv = process.env): void {
    const merged = mergeLoopbackNoProxy(env.NO_PROXY ?? env.no_proxy)
    env.NO_PROXY = merged
    env.no_proxy = merged
}

/**
 * Extract the real upstream endpoint & key from a Claude launch env block
 * before rewriting that block to point at the per-session loopback proxy.
 */
export function extractClaudeProxyUpstream(env: Record<string, string>): ClaudeProxyUpstream | null {
    const baseUrl = env.ANTHROPIC_BASE_URL?.trim()
    if (!baseUrl) return null
    const authToken = env.ANTHROPIC_AUTH_TOKEN?.trim()
    if (authToken) {
        return { baseUrl, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: authToken }
    }
    const apiKey = env.ANTHROPIC_API_KEY?.trim()
    if (apiKey) {
        return { baseUrl, authEnvName: 'ANTHROPIC_API_KEY', apiKey }
    }
    return null
}

/**
 * Per-session embedded pass-through loopback proxy.
 *
 * Lives strictly inside one session wrapper process (Claude Code or DSH) on
 * `127.0.0.1:0` with a random per-session bearer token:
 * - Zero writes to user config files (`~/.claude/settings.json`, `~/.dsh/`).
 * - Zero real API keys on disk (even the 0600 `--settings` file only carries
 *   the random session token) and zero real keys in child process `env`.
 * - Independent of the runner lifecycle: upgrading or restarting the runner
 *   never disrupts active sessions.
 * - Exits automatically with the session wrapper, leaving zero residue.
 */
export class SessionModelProxy {
    readonly port: number
    readonly token: string
    private readonly server: Server
    private readonly fetchImpl: typeof globalThis.fetch
    private readonly maxRequestBodyBytes: number
    private readonly activeAborts = new Set<AbortController>()
    private claudeUpstream: ClaudeProxyUpstream | null
    private dshUpstreams = new Map<string, DshProxyUpstream>()
    private closed = false

    private constructor(
        server: Server,
        port: number,
        token: string,
        options: SessionModelProxyOptions
    ) {
        this.server = server
        this.port = port
        this.token = token
        this.fetchImpl = options.fetch ?? globalThis.fetch
        this.maxRequestBodyBytes = options.maxRequestBodyBytes ?? DEFAULT_MAX_REQUEST_BODY_BYTES
        this.claudeUpstream = options.claude ? { ...options.claude } : null
        if (options.dshRoutes) {
            this.setDshRoutes(options.dshRoutes)
        }
    }

    static async start(options: SessionModelProxyOptions = {}): Promise<SessionModelProxy> {
        const token = `hapi-proxy-${randomBytes(24).toString('hex')}`
        let instance: SessionModelProxy | null = null
        const server = createServer((req, res) => {
            if (!instance) {
                writeJsonError(res, 503, 'api_error', 'Session model proxy is starting')
                return
            }
            void instance.handleRequest(req, res)
        })

        await new Promise<void>((resolve, reject) => {
            const onError = (error: Error) => {
                server.off('listening', onListening)
                reject(error)
            }
            const onListening = () => {
                server.off('error', onError)
                resolve()
            }
            server.once('error', onError)
            server.once('listening', onListening)
            server.listen(0, '127.0.0.1')
        })

        const address = server.address() as AddressInfo | null
        if (!address || typeof address.port !== 'number') {
            server.close()
            throw new Error('Failed to bind per-session model proxy')
        }

        instance = new SessionModelProxy(server, address.port, token, options)
        return instance
    }

    get claudeBaseUrl(): string {
        return `http://127.0.0.1:${this.port}/claude`
    }

    dshRouteBaseUrl(route: string): string {
        return `http://127.0.0.1:${this.port}/dsh/${encodeURIComponent(route)}`
    }

    /** Hot-swap the Claude upstream gateway & key in memory (no file rewrite required for the key itself). */
    setClaudeUpstream(upstream: ClaudeProxyUpstream | null): void {
        this.claudeUpstream = upstream ? { ...upstream } : null
    }

    /** Hot-swap all DSH catalog route upstreams & keys in memory. */
    setDshRoutes(routes: readonly CatalogDshRoute[]): void {
        const next = new Map<string, DshProxyUpstream>()
        for (const route of routes) {
            next.set(route.route, {
                baseUrl: route.baseUrl,
                apiKey: route.apiKey,
            })
        }
        this.dshUpstreams = next
    }

    /**
     * Rewrite a Claude launch env block so the 0600 `--settings` file points at
     * this loopback proxy with the per-session random token and NEVER writes a
     * real API key to disk. Always uses `ANTHROPIC_AUTH_TOKEN` and blanks
     * `ANTHROPIC_API_KEY` so Claude Code never pops a custom-key prompt or dual-
     * key warning.
     */
    claudeEnvForSettings(rawEnv: Record<string, string>): Record<string, string> {
        const rewritten: Record<string, string> = { ...rawEnv }
        rewritten.ANTHROPIC_BASE_URL = this.claudeBaseUrl
        rewritten.ANTHROPIC_AUTH_TOKEN = this.token
        rewritten.ANTHROPIC_API_KEY = ''
        return rewritten
    }

    /**
     * Rewrite DSH catalog routes so the per-session overlay points at this
     * loopback proxy and the child process env only carries the per-session
     * random token (never real upstream keys).
     */
    dshProxyRoutes(routes: readonly CatalogDshRoute[]): CatalogDshRoute[] {
        return routes.map((route) => ({
            ...route,
            baseUrl: this.dshRouteBaseUrl(route.route),
            apiKey: this.token,
        }))
    }

    /**
     * Stop every request this proxy is making to a gateway for the agent
     * right now — what a cancelled turn is still waiting on. Says how many
     * were stopped.
     *
     * This has to be asked for: the proxy runs on `node:http`, which under
     * Bun 1.3.14 on macOS (where hapi's runners run) is not told that its
     * client gave up once the request's body has been read (measured
     * 2026-12-05; other builds of Bun are told), so a cancel would otherwise
     * never reach the gateway and the whole answer be pulled for nobody.
     */
    abortInFlight(): number {
        let stopped = 0
        for (const controller of this.activeAborts) {
            controller.abort()
            stopped += 1
        }
        this.activeAborts.clear()
        // Says in the log that a cancel reached the gateway. Never says what was being fetched.
        if (stopped > 0) logger.info(`[session-proxy] stopped ${stopped} request(s) of a cancelled turn`)
        return stopped
    }

    async close(): Promise<void> {
        if (this.closed) return
        this.closed = true
        for (const controller of this.activeAborts) {
            controller.abort()
        }
        this.activeAborts.clear()
        await new Promise<void>((resolve) => {
            this.server.close(() => resolve())
            if (typeof this.server.closeAllConnections === 'function') {
                this.server.closeAllConnections()
            }
        })
    }

    private resolveUpstream(pathname: string, incomingAuthStyle: 'bearer' | 'x-api-key'): {
        upstreamUrl: string
        authHeaderName: 'Authorization' | 'x-api-key'
        authHeaderValue: string
    } | { errorStatus: number; errorType: string; errorMessage: string } {
        if (pathname === '/claude' || pathname.startsWith('/claude/')) {
            const upstream = this.claudeUpstream
            if (!upstream) {
                return { errorStatus: 503, errorType: 'api_error', errorMessage: 'No Claude gateway is configured for this session' }
            }
            if (isSelfUpstream(upstream.baseUrl, this.port)) {
                return { errorStatus: 502, errorType: 'api_error', errorMessage: 'Refusing to forward session proxy back to itself' }
            }
            const rest = pathname.slice('/claude'.length)
            const authHeaderName = upstream.authEnvName === 'ANTHROPIC_API_KEY' ? 'x-api-key' : 'Authorization'
            const authHeaderValue = authHeaderName === 'Authorization' ? `Bearer ${upstream.apiKey}` : upstream.apiKey
            return {
                upstreamUrl: `${normalizeRoot(upstream.baseUrl)}${rest}`,
                authHeaderName,
                authHeaderValue,
            }
        }

        if (pathname.startsWith('/dsh/')) {
            const afterPrefix = pathname.slice('/dsh/'.length)
            const slashIdx = afterPrefix.indexOf('/')
            const rawRoute = slashIdx === -1 ? afterPrefix : afterPrefix.slice(0, slashIdx)
            const rest = slashIdx === -1 ? '' : afterPrefix.slice(slashIdx)
            let route: string
            try {
                route = decodeURIComponent(rawRoute)
            } catch {
                return { errorStatus: 400, errorType: 'invalid_request_error', errorMessage: 'Malformed route name' }
            }
            const upstream = this.dshUpstreams.get(route)
            if (!upstream) {
                return { errorStatus: 404, errorType: 'not_found_error', errorMessage: 'Unknown session model route' }
            }
            if (isSelfUpstream(upstream.baseUrl, this.port)) {
                return { errorStatus: 502, errorType: 'api_error', errorMessage: 'Refusing to forward session proxy back to itself' }
            }
            const authHeaderName = incomingAuthStyle === 'bearer' ? 'Authorization' : 'x-api-key'
            const authHeaderValue = authHeaderName === 'Authorization' ? `Bearer ${upstream.apiKey}` : upstream.apiKey
            return {
                upstreamUrl: `${normalizeRoot(upstream.baseUrl)}${rest}`,
                authHeaderName,
                authHeaderValue,
            }
        }

        return { errorStatus: 404, errorType: 'not_found_error', errorMessage: 'Unknown session proxy path' }
    }

    private async handleRequest(req: IncomingMessage, res: ServerResponse): Promise<void> {
        // Reject browser-originated requests (DNS rebinding / cross-site defense).
        if (req.headers.origin !== undefined) {
            writeJsonError(res, 403, 'permission_error', 'Browser requests are not allowed on the session model proxy')
            return
        }

        const incomingAuth = extractIncomingAuth(req)
        if (!incomingAuth || !safeTokenEquals(incomingAuth.token, this.token)) {
            writeJsonError(res, 401, 'authentication_error', 'Invalid session proxy token')
            return
        }

        const rawUrl = req.url ?? '/'
        const queryIdx = rawUrl.indexOf('?')
        const pathname = queryIdx === -1 ? rawUrl : rawUrl.slice(0, queryIdx)
        const search = queryIdx === -1 ? '' : rawUrl.slice(queryIdx)

        const resolved = this.resolveUpstream(pathname, incomingAuth.style)
        if ('errorStatus' in resolved) {
            writeJsonError(res, resolved.errorStatus, resolved.errorType, resolved.errorMessage)
            return
        }

        let body: Buffer | null
        try {
            body = await readRequestBody(req, this.maxRequestBodyBytes)
        } catch (error) {
            const status = (error as { statusCode?: number }).statusCode === 413 ? 413 : 400
            writeJsonError(res, status, 'invalid_request_error', status === 413 ? 'Request body too large' : 'Failed to read request body')
            return
        }

        const headers = copyRequestHeaders(req)
        headers[resolved.authHeaderName] = resolved.authHeaderValue

        const abortController = new AbortController()
        this.activeAborts.add(abortController)
        const onClientClose = () => {
            if (!res.writableEnded) {
                abortController.abort()
            }
        }
        res.on('close', onClientClose)

        try {
            const targetUrl = `${resolved.upstreamUrl}${search}`
            const upstreamRes = await this.fetchImpl(targetUrl, {
                method: req.method ?? 'POST',
                headers,
                body: body === null ? undefined : new Uint8Array(body),
                signal: abortController.signal,
                redirect: 'manual',
            })

            const responseHeaders: Record<string, string | string[]> = {}
            upstreamRes.headers.forEach((value, key) => {
                if (STRIPPED_RESPONSE_HEADERS.has(key.toLowerCase())) return
                const existing = responseHeaders[key]
                if (existing === undefined) {
                    responseHeaders[key] = value
                } else if (Array.isArray(existing)) {
                    existing.push(value)
                } else {
                    responseHeaders[key] = [existing, value]
                }
            })

            res.writeHead(upstreamRes.status, responseHeaders)

            if (!upstreamRes.body) {
                res.end()
                return
            }

            const reader = upstreamRes.body.getReader()
            try {
                while (true) {
                    const { done, value } = await reader.read()
                    if (done) break
                    if (res.destroyed || res.writableEnded) {
                        await reader.cancel().catch(() => undefined)
                        break
                    }
                    if (!res.write(value)) {
                        await new Promise<void>((resolve) => {
                            const onDone = () => {
                                res.off('drain', onDone)
                                res.off('close', onDone)
                                resolve()
                            }
                            res.once('drain', onDone)
                            res.once('close', onDone)
                        })
                    }
                }
            } finally {
                reader.releaseLock()
            }

            if (!res.writableEnded) {
                res.end()
            }
        } catch (error) {
            if (abortController.signal.aborted) {
                if (!res.writableEnded) {
                    res.destroy()
                }
                return
            }
            // Never log upstream keys or raw request/response bodies.
            const code = (error as { code?: unknown } | null)?.code
            logger.debug(`[session-proxy] Upstream request failed (${pathname}${typeof code === 'string' ? ` ${code}` : ''})`)
            if (!res.headersSent) {
                writeJsonError(res, 502, 'api_error', 'Upstream model gateway request failed')
            } else if (!res.writableEnded) {
                res.destroy()
            }
        } finally {
            res.off('close', onClientClose)
            this.activeAborts.delete(abortController)
        }
    }
}
