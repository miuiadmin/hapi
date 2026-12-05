import { afterEach, describe, expect, it, vi } from 'vitest'
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http'
import type { AddressInfo } from 'node:net'
import {
    SessionModelProxy,
    extractClaudeProxyUpstream,
    mergeLoopbackNoProxy,
} from './sessionProxy'

describe('SessionModelProxy', () => {
    const servers: Server[] = []
    const proxies: SessionModelProxy[] = []

    afterEach(async () => {
        while (proxies.length > 0) {
            await proxies.pop()!.close()
        }
        while (servers.length > 0) {
            const srv = servers.pop()!
            await new Promise<void>((resolve) => srv.close(() => resolve()))
        }
    })

    async function startUpstream(handler: (req: IncomingMessage, res: ServerResponse, body: string) => void): Promise<string> {
        const srv = createServer((req, res) => {
            const chunks: Buffer[] = []
            req.on('data', (c: Buffer) => chunks.push(c))
            req.on('end', () => handler(req, res, Buffer.concat(chunks).toString('utf8')))
        })
        await new Promise<void>((resolve) => srv.listen(0, '127.0.0.1', () => resolve()))
        servers.push(srv)
        const addr = srv.address() as AddressInfo
        return `http://127.0.0.1:${addr.port}`
    }

    it('rejects browser Origin headers (403) and missing/wrong tokens (401)', async () => {
        const upstreamUrl = await startUpstream((_req, res) => {
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({ ok: true }))
        })
        const proxy = await SessionModelProxy.start({
            claude: { baseUrl: upstreamUrl, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'sk-real-secret' },
        })
        proxies.push(proxy)

        const browserRes = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: {
                Origin: 'https://evil.example.com',
                Authorization: `Bearer ${proxy.token}`,
            },
            body: '{}',
        })
        expect(browserRes.status).toBe(403)

        const noAuthRes = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            body: '{}',
        })
        expect(noAuthRes.status).toBe(401)

        const wrongAuthRes = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: { Authorization: 'Bearer wrong-token' },
            body: '{}',
        })
        expect(wrongAuthRes.status).toBe(401)
    })

    it('swaps proxy token for the real upstream auth header, preserves headers, streams SSE, and hot-swaps upstream', async () => {
        const seenA: Array<{ url: string; auth?: string; xApiKey?: string; beta?: string; body: string }> = []
        const seenB: Array<{ url: string; auth?: string; xApiKey?: string; body: string }> = []

        const gwA = await startUpstream((req, res, body) => {
            seenA.push({
                url: req.url ?? '',
                auth: typeof req.headers.authorization === 'string' ? req.headers.authorization : undefined,
                xApiKey: typeof req.headers['x-api-key'] === 'string' ? req.headers['x-api-key'] : undefined,
                beta: typeof req.headers['anthropic-beta'] === 'string' ? req.headers['anthropic-beta'] : undefined,
                body,
            })
            res.writeHead(200, { 'content-type': 'text/event-stream', 'x-upstream': 'gw-a' })
            res.write('event: message_start\ndata: {"type":"message_start"}\n\n')
            setTimeout(() => {
                res.write('event: message_stop\ndata: {"type":"message_stop"}\n\n')
                res.end()
            }, 15)
        })
        const gwB = await startUpstream((req, res, body) => {
            seenB.push({
                url: req.url ?? '',
                auth: typeof req.headers.authorization === 'string' ? req.headers.authorization : undefined,
                xApiKey: typeof req.headers['x-api-key'] === 'string' ? req.headers['x-api-key'] : undefined,
                body,
            })
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({ upstream: 'gw-b' }))
        })

        const proxy = await SessionModelProxy.start({
            claude: { baseUrl: gwA, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'sk-real-a' },
        })
        proxies.push(proxy)

        // First request hits gwA with Bearer sk-real-a and preserves anthropic-beta.
        const res1 = await fetch(`${proxy.claudeBaseUrl}/v1/messages?beta=true`, {
            method: 'POST',
            headers: {
                Authorization: `Bearer ${proxy.token}`,
                'content-type': 'application/json',
                'anthropic-beta': 'context-1m-2025-08-07',
            },
            body: JSON.stringify({ model: 'glm-5.4' }),
        })
        expect(res1.status).toBe(200)
        expect(res1.headers.get('x-upstream')).toBe('gw-a')
        const sseText = await res1.text()
        expect(sseText).toContain('message_start')
        expect(sseText).toContain('message_stop')
        expect(seenA).toEqual([{
            url: '/v1/messages?beta=true',
            auth: 'Bearer sk-real-a',
            xApiKey: undefined,
            beta: 'context-1m-2025-08-07',
            body: JSON.stringify({ model: 'glm-5.4' }),
        }])

        // Hot-swap upstream in memory to gwB using x-api-key; same loopback URL & proxy token!
        proxy.setClaudeUpstream({ baseUrl: gwB, authEnvName: 'ANTHROPIC_API_KEY', apiKey: 'sk-real-b' })
        const res2 = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: {
                Authorization: `Bearer ${proxy.token}`,
                'content-type': 'application/json',
            },
            body: JSON.stringify({ model: 'qwen4-max' }),
        })
        expect(res2.status).toBe(200)
        expect(await res2.json()).toEqual({ upstream: 'gw-b' })
        expect(seenB).toEqual([{
            url: '/v1/messages',
            auth: undefined,
            xApiKey: 'sk-real-b',
            body: JSON.stringify({ model: 'qwen4-max' }),
        }])
    })

    it('routes multiple DSH catalog routes cleanly, mirrors auth header style, and keeps real keys out of rewritten routes', async () => {
        const seen: Array<{ gw: string; auth?: string; xApiKey?: string; url: string }> = []
        const gw1 = await startUpstream((req, res) => {
            seen.push({ gw: '1', auth: req.headers.authorization as string | undefined, xApiKey: req.headers['x-api-key'] as string | undefined, url: req.url ?? '' })
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({ gw: 1 }))
        })
        const gw2 = await startUpstream((req, res) => {
            seen.push({ gw: '2', auth: req.headers.authorization as string | undefined, xApiKey: req.headers['x-api-key'] as string | undefined, url: req.url ?? '' })
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({ gw: 2 }))
        })

        const rawRoutes = [
            { route: 'hapi-11111111', displayName: 'One', baseUrl: gw1, apiKeyEnv: 'HAPI_DSH_KEY_11111111', apiKey: 'sk-dsh-real-1', models: [{ id: 'm1' }] },
            { route: 'hapi-22222222', displayName: 'Two', baseUrl: gw2, apiKeyEnv: 'HAPI_DSH_KEY_22222222', apiKey: 'sk-dsh-real-2', models: [{ id: 'm2' }] },
        ]
        const proxy = await SessionModelProxy.start({ dshRoutes: rawRoutes })
        proxies.push(proxy)

        const rewritten = proxy.dshProxyRoutes(rawRoutes)
        expect(JSON.stringify(rewritten)).not.toContain('sk-dsh-real-1')
        expect(JSON.stringify(rewritten)).not.toContain('sk-dsh-real-2')
        expect(rewritten[0].apiKey).toBe(proxy.token)
        expect(rewritten[0].baseUrl).toBe(`http://127.0.0.1:${proxy.port}/dsh/hapi-11111111`)

        // Route 1 with x-api-key -> upstream gets x-api-key: sk-dsh-real-1.
        const r1 = await fetch(`${rewritten[0].baseUrl}/v1/messages`, {
            method: 'POST',
            headers: { 'x-api-key': rewritten[0].apiKey },
            body: '{}',
        })
        expect(r1.status).toBe(200)

        // Route 2 with Bearer -> upstream gets Authorization: Bearer sk-dsh-real-2.
        const r2 = await fetch(`${rewritten[1].baseUrl}/v1/messages`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${rewritten[1].apiKey}` },
            body: '{}',
        })
        expect(r2.status).toBe(200)

        // Unknown route -> 404.
        const r3 = await fetch(`http://127.0.0.1:${proxy.port}/dsh/hapi-99999999/v1/messages`, {
            method: 'POST',
            headers: { 'x-api-key': proxy.token },
            body: '{}',
        })
        expect(r3.status).toBe(404)

        expect(seen).toEqual([
            { gw: '1', auth: undefined, xApiKey: 'sk-dsh-real-1', url: '/v1/messages' },
            { gw: '2', auth: 'Bearer sk-dsh-real-2', xApiKey: undefined, url: '/v1/messages' },
        ])
    })

    it('blocks self-forwarding loops (502) and never leaks keys in 502 error bodies', async () => {
        const proxy = await SessionModelProxy.start()
        proxies.push(proxy)
        proxy.setClaudeUpstream({
            baseUrl: proxy.claudeBaseUrl,
            authEnvName: 'ANTHROPIC_AUTH_TOKEN',
            apiKey: 'sk-never-leak-this',
        })
        const selfRes = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${proxy.token}` },
            body: '{}',
        })
        expect(selfRes.status).toBe(502)
        const selfText = await selfRes.text()
        expect(selfText).not.toContain('sk-never-leak-this')

        proxy.setClaudeUpstream({
            baseUrl: 'http://127.0.0.1:1',
            authEnvName: 'ANTHROPIC_AUTH_TOKEN',
            apiKey: 'sk-never-leak-this',
        })
        const downRes = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${proxy.token}` },
            body: '{}',
        })
        expect(downRes.status).toBe(502)
        expect(await downRes.text()).not.toContain('sk-never-leak-this')
    })

    it('rewrites Claude settings env without putting any real key on disk and merges loopback NO_PROXY cleanly', async () => {
        const proxy = await SessionModelProxy.start()
        proxies.push(proxy)
        const rawEnv = {
            ANTHROPIC_BASE_URL: 'https://gw.example.com',
            ANTHROPIC_API_KEY: 'sk-real-secret-key',
            ANTHROPIC_AUTH_TOKEN: '',
            ANTHROPIC_MODEL: 'glm-5.4[1m]',
            CLAUDE_CODE_USE_BEDROCK: '',
        }
        expect(extractClaudeProxyUpstream(rawEnv)).toEqual({
            baseUrl: 'https://gw.example.com',
            authEnvName: 'ANTHROPIC_API_KEY',
            apiKey: 'sk-real-secret-key',
        })
        const forDisk = proxy.claudeEnvForSettings(rawEnv)
        expect(JSON.stringify(forDisk)).not.toContain('sk-real-secret-key')
        expect(forDisk).toEqual({
            ANTHROPIC_BASE_URL: proxy.claudeBaseUrl,
            ANTHROPIC_AUTH_TOKEN: proxy.token,
            ANTHROPIC_API_KEY: '',
            ANTHROPIC_MODEL: 'glm-5.4[1m]',
            CLAUDE_CODE_USE_BEDROCK: '',
        })

        expect(mergeLoopbackNoProxy(undefined)).toBe('127.0.0.1,localhost,::1')
        expect(mergeLoopbackNoProxy('internal.corp,LOCALHOST')).toBe('internal.corp,LOCALHOST,127.0.0.1,::1')
    })
    it('stops what it is fetching for the agent when asked, without closing: the agent\'s connection is cut and the gateway\'s request aborted; nothing else is disturbed', async () => {
        let gatewayAborted = false
        let releases = 0
        const upstreamUrl = await startUpstream((_req, res) => {
            releases += 1
            res.writeHead(200, { 'content-type': 'text/event-stream' })
            res.write('data: {"type":"message_start"}\n\n')
            // The answer never finishes.
            res.on('close', () => { gatewayAborted = true })
        })
        const proxy = await SessionModelProxy.start({
            claude: { baseUrl: upstreamUrl, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'sk-real-secret' },
        })
        proxies.push(proxy)
        const response = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${proxy.token}` },
            body: JSON.stringify({ model: 'a-model', stream: true }),
        })
        const reader = response.body!.getReader()
        await reader.read()
        await vi.waitFor(() => { expect(releases).toBe(1) })

        // Asked to stop: one request was in flight.
        expect(proxy.abortInFlight()).toBe(1)
        await vi.waitFor(() => { expect(gatewayAborted).toBe(true) })
        // The agent's side is cut rather than ended like a finished answer.
        await expect(reader.read()).rejects.toThrow()
        // Nothing in flight any more: nothing to stop, and the proxy still answers.
        expect(proxy.abortInFlight()).toBe(0)
        expect(response.status).toBe(200)
    })
})
