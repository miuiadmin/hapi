import { afterEach, describe, expect, it } from 'vitest'
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http'
import type { AddressInfo } from 'node:net'
import { ProbeModelSourcesResponseSchema } from '@hapi/protocol/modelCatalog'
import { probeModelSources } from './probe'

type RouteHandler = (req: IncomingMessage, res: ServerResponse, body: string) => void | Promise<void>

describe('probeModelSources', () => {
    const servers: Server[] = []

    async function startServer(handler: RouteHandler): Promise<{ url: string; server: Server }> {
        const server = createServer((req, res) => {
            const chunks: Buffer[] = []
            req.on('data', (chunk: Buffer) => chunks.push(chunk))
            req.on('end', () => {
                const body = Buffer.concat(chunks).toString('utf8')
                void Promise.resolve(handler(req, res, body))
            })
        })
        await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', () => resolve()))
        servers.push(server)
        const port = (server.address() as AddressInfo).port
        return { url: `http://127.0.0.1:${port}`, server }
    }

    const url0 = (server: Server) => `http://127.0.0.1:${(server.address() as AddressInfo).port}`

    afterEach(async () => {
        while (servers.length > 0) {
            const server = servers.pop()!
            await new Promise<void>((resolve) => server.close(() => resolve()))
        }
    })

    it('probes /v1/models with both auth headers, lists models, and skips missing agent keys', async () => {
        const seenHeaders: Array<{ auth?: string; xApiKey?: string; url?: string }> = []
        const { url } = await startServer((req, res) => {
            seenHeaders.push({
                auth: req.headers.authorization,
                xApiKey: req.headers['x-api-key'] as string | undefined,
                url: req.url,
            })
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({
                data: [{ id: 'glm-5.4' }, { id: 'glm-5.3' }, { id: 'glm-5.4' }],
            }))
        })

        const response = await probeModelSources({
            sources: [{
                id: 'src_aaaaaaaa',
                baseUrl: `${url}/`,
                claudeKey: 'sk-claude-fake',
            }],
        })

        expect(ProbeModelSourcesResponseSchema.parse(response)).toEqual(response)
        expect(seenHeaders).toEqual([{
            auth: 'Bearer sk-claude-fake',
            xApiKey: 'sk-claude-fake',
            url: '/v1/models',
        }])
        expect(response.results[0].claude).toMatchObject({
            state: 'reachable',
            reasonCode: 'ok',
            httpStatus: 200,
            listedModelIds: ['glm-5.4', 'glm-5.3'],
        })
        expect(response.results[0].dsh).toEqual({ state: 'skipped', reasonCode: 'no-key' })
    })

    it('falls back from 404 /v1/models to /models and extracts models[].id|name', async () => {
        const paths: string[] = []
        const { url } = await startServer((req, res) => {
            paths.push(req.url ?? '')
            if (req.url === '/v1/models') {
                res.writeHead(404)
                res.end('not found')
                return
            }
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({
                models: [{ name: 'deepseek-v4-pro' }, { id: 'deepseek-flash' }],
            }))
        })

        const response = await probeModelSources({
            sources: [{
                id: 'src_bbbbbbbb',
                baseUrl: url,
                dshKey: 'sk-dsh-fake',
            }],
        })

        expect(paths).toEqual(['/v1/models', '/models'])
        expect(response.results[0].dsh).toMatchObject({
            state: 'reachable',
            reasonCode: 'ok',
            httpStatus: 200,
            listedModelIds: ['deepseek-v4-pro', 'deepseek-flash'],
        })
    })

    it('falls back to POST /v1/messages when both model listing paths return 404/405', async () => {
        const calls: Array<{ method?: string; url?: string; body: string }> = []
        const { url } = await startServer((req, res, body) => {
            calls.push({ method: req.method, url: req.url, body })
            if (req.url === '/v1/models') {
                res.writeHead(404)
                res.end()
                return
            }
            if (req.url === '/models') {
                res.writeHead(405)
                res.end()
                return
            }
            if (req.url === '/v1/messages' && req.method === 'POST') {
                if (req.headers['x-api-key'] === 'sk-bad-key') {
                    res.writeHead(401, { 'content-type': 'application/json' })
                    res.end(JSON.stringify({ error: 'invalid key sk-bad-key' }))
                    return
                }
                res.writeHead(200, { 'content-type': 'application/json' })
                res.end(JSON.stringify({ id: 'msg_1', content: [] }))
                return
            }
            res.writeHead(500)
            res.end()
        })

        const response = await probeModelSources({
            sources: [{
                id: 'src_cccccccc',
                baseUrl: url,
                claudeKey: 'sk-good-key',
                dshKey: 'sk-bad-key',
                probeModel: 'glm-5.4',
            }],
        })

        expect(response.results[0].claude).toMatchObject({ state: 'reachable', reasonCode: 'ok', httpStatus: 200 })
        expect(response.results[0].dsh).toMatchObject({ state: 'unauthorized', reasonCode: 'http-401', httpStatus: 401 })
        const postCall = calls.find((call) => call.url === '/v1/messages')
        expect(postCall?.method).toBe('POST')
        expect(JSON.parse(postCall!.body)).toEqual({
            model: 'glm-5.4',
            max_tokens: 1,
            messages: [{ role: 'user', content: 'hi' }],
        })
        expect(JSON.stringify(response)).not.toContain('sk-bad-key')
        expect(JSON.stringify(response)).not.toContain('sk-good-key')
    })

    it('classifies 401/403, non-JSON 200, timeout, and network errors without returning bodies', async () => {
        const secretEcho = 'RAW-BODY-NEVER-RETURN'
        const { url } = await startServer((req, res) => {
            if (req.url?.startsWith('/unauth')) {
                res.writeHead(403)
                res.end(secretEcho)
                return
            }
            if (req.url?.startsWith('/html')) {
                res.writeHead(200, { 'content-type': 'text/html' })
                res.end(`<html>${secretEcho}</html>`)
                return
            }
            if (req.url?.startsWith('/slow')) {
                // Intentionally hang until aborted
                return
            }
            res.writeHead(502)
            res.end(secretEcho)
        })

        const response = await probeModelSources(
            {
                sources: [
                    { id: 'src_11111111', baseUrl: `${url}/unauth`, claudeKey: 'sk-1' },
                    { id: 'src_22222222', baseUrl: `${url}/html`, claudeKey: 'sk-2' },
                    { id: 'src_33333333', baseUrl: `${url}/slow`, claudeKey: 'sk-3' },
                    { id: 'src_44444444', baseUrl: `${url}/err`, claudeKey: 'sk-4' },
                    { id: 'src_55555555', baseUrl: 'http://127.0.0.1:1', claudeKey: 'sk-5' },
                ],
            },
            { timeoutMs: 80 }
        )

        expect(JSON.stringify(response)).not.toContain(secretEcho)
        expect(response.results[0].claude).toMatchObject({ state: 'unauthorized', reasonCode: 'http-403', httpStatus: 403 })
        expect(response.results[1].claude).toMatchObject({ state: 'reachable', reasonCode: 'bad-response', httpStatus: 200 })
        expect(response.results[2].claude).toMatchObject({ state: 'unreachable', reasonCode: 'timeout' })
        expect(response.results[3].claude).toMatchObject({ state: 'reachable', reasonCode: 'http-502', httpStatus: 502 })
        expect(response.results[4].claude).toMatchObject({ state: 'unreachable', reasonCode: 'network' })
    })

    it('asks a google-generative-ai route the way dsh does: the key in x-goog-api-key, the list at /models, models named "models/<id>"', async () => {
        const seen: Array<{ url?: string; goog?: string; xApiKey?: string; auth?: string }> = []
        const { url } = await startServer((req, res) => {
            seen.push({ url: req.url, goog: req.headers['x-goog-api-key'] as string | undefined, xApiKey: req.headers['x-api-key'] as string | undefined, auth: req.headers.authorization })
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({ models: [{ name: 'models/gemini-4-neon' }, { name: 'models/gemini-3.1-flash' }] }))
        })

        const response = await probeModelSources({
            sources: [{ id: 'src_aaaaaaaa', baseUrl: `${url}/v1beta`, dshKey: 'goog-route-key', protocol: 'google-generative-ai' }],
        })

        expect(seen).toEqual([{ url: '/v1beta/models', goog: 'goog-route-key', xApiKey: undefined, auth: 'Bearer goog-route-key' }])
        expect(response.results[0]?.dsh).toMatchObject({ state: 'reachable', reasonCode: 'ok', listedModelIds: ['gemini-4-neon', 'gemini-3.1-flash'] })
    })

    it('asks a google-generative-ai route for one turn when it lists nothing', async () => {
        const seen: Array<{ method?: string; url?: string; goog?: string; body: unknown }> = []
        const { url } = await startServer((req, res, requestBody) => {
            if (req.method === 'GET') {
                res.writeHead(404)
                res.end()
                return
            }
            seen.push({ method: req.method, url: req.url, goog: req.headers['x-goog-api-key'] as string | undefined, body: JSON.parse(requestBody || 'null') })
            res.writeHead(200, { 'content-type': 'application/json' })
            res.end(JSON.stringify({ candidates: [] }))
        })

        const response = await probeModelSources({
            sources: [{ id: 'src_aaaaaaaa', baseUrl: `${url}/v1beta`, dshKey: 'goog-route-key', protocol: 'google-generative-ai', probeModel: 'gemini-4-neon' }],
        })

        expect(seen).toEqual([{
            method: 'POST',
            url: '/v1beta/models/gemini-4-neon:generateContent',
            goog: 'goog-route-key',
            body: { contents: [{ role: 'user', parts: [{ text: 'hi' }] }], generationConfig: { maxOutputTokens: 1 } },
        }])
        expect(response.results[0]?.dsh).toMatchObject({ state: 'reachable', reasonCode: 'ok' })
    })

    it('asks the OpenAI protocols as a bearer token: the list at /models (the route\'s root ends in /v1), then /responses or /chat/completions', async () => {
        for (const [protocol, path, expectedBody] of [
            ['openai-responses', '/v1/responses', { model: 'gpt-x', input: 'hi', max_output_tokens: 1 }],
            ['openai-completions', '/v1/chat/completions', { model: 'gpt-x', messages: [{ role: 'user', content: 'hi' }], max_tokens: 1 }],
        ] as const) {
            const seen: Array<{ method?: string; url?: string; auth?: string; xApiKey?: string; body: unknown }> = []
            const { server } = await startServer((req, res, requestBody) => {
                seen.push({ method: req.method, url: req.url, auth: req.headers.authorization, xApiKey: req.headers['x-api-key'] as string | undefined, body: requestBody ? JSON.parse(requestBody) : null })
                if (req.method === 'GET' && req.url === '/v1/models') {
                    res.writeHead(200, { 'content-type': 'application/json' })
                    res.end(JSON.stringify({ data: [{ id: 'gpt-x' }, { id: 'text-embedding-3-large', supported_endpoint_types: ['embeddings'] }] }))
                    return
                }
                res.writeHead(404)
                res.end()
            })
            servers.push(server)

            const listed = await probeModelSources({ sources: [{ id: 'src_aaaaaaaa', baseUrl: `${url0(server)}/v1`, dshKey: 'openai-route-key', protocol }] })
            expect(listed.results[0]?.dsh, protocol).toMatchObject({ state: 'reachable', reasonCode: 'ok', listedModelIds: ['gpt-x'] })
            expect(seen.map((s) => `${s.method} ${s.url}`), protocol).toEqual(['GET /v1/models'])
            expect(seen[0]?.auth, protocol).toBe('Bearer openai-route-key')
            expect(seen[0]?.xApiKey, protocol).toBeUndefined()

            const noList = await startServer((req, res, requestBody) => {
                if (req.method === 'GET') {
                    res.writeHead(404)
                    res.end()
                    return
                }
                seen.push({ method: req.method, url: req.url, auth: req.headers.authorization, body: JSON.parse(requestBody || 'null') })
                res.writeHead(401)
                res.end()
            })
            servers.push(noList.server)
            const one = await probeModelSources({ sources: [{ id: 'src_aaaaaaaa', baseUrl: `${url0(noList.server)}/v1`, dshKey: 'openai-route-key', protocol, probeModel: 'gpt-x' }] })
            expect(one.results[0]?.dsh, protocol).toMatchObject({ state: 'unauthorized', reasonCode: 'http-401' })
            expect(seen[seen.length - 1], protocol).toMatchObject({ method: 'POST', url: path, auth: 'Bearer openai-route-key', body: expectedBody })
        }
    })

    it('keeps asking an anthropic-messages route with both header forms (a route without a protocol is one)', async () => {
        const seen: Array<{ url?: string; auth?: string; xApiKey?: string }> = []
        const { url } = await startServer((req, res) => {
            seen.push({ url: req.url, auth: req.headers.authorization, xApiKey: req.headers['x-api-key'] as string | undefined })
            res.writeHead(404)
            res.end()
        })
        await probeModelSources({ sources: [{ id: 'src_aaaaaaaa', baseUrl: `${url}/v1`, dshKey: 'k', protocol: 'anthropic-messages', probeModel: 'm' }] })
        expect(seen.map((s) => s.url)).toEqual(['/v1/models', '/v1/v1/models', '/v1/v1/messages'])
        expect(seen[0]).toMatchObject({ auth: 'Bearer k', xApiKey: 'k' })
    })

    it('caps concurrent requests at 4', async () => {
        let inFlight = 0
        let maxInFlight = 0
        const fakeFetch = (async () => {
            inFlight += 1
            maxInFlight = Math.max(maxInFlight, inFlight)
            await new Promise((resolve) => setTimeout(resolve, 20))
            inFlight -= 1
            return new Response(JSON.stringify({ data: [{ id: 'm1' }] }), {
                status: 200,
                headers: { 'content-type': 'application/json' },
            })
        }) as unknown as typeof globalThis.fetch

        const sources = Array.from({ length: 6 }, (_, index) => ({
            id: `src_0000000${index}`,
            baseUrl: `https://gw-${index}.example.com`,
            claudeKey: `sk-c-${index}`,
            dshKey: `sk-d-${index}`,
        }))

        const response = await probeModelSources({ sources }, { fetch: fakeFetch })
        expect(response.results).toHaveLength(6)
        expect(maxInFlight).toBeLessThanOrEqual(4)
        expect(maxInFlight).toBeGreaterThan(1)
    })

    it('rejects invalid requests without leaking secrets in the error', async () => {
        const secret = 'sk-never-leak-in-zod-error'
        let thrown: unknown
        try {
            await probeModelSources({ sources: [{ id: 'bad', baseUrl: 'not-a-url', claudeKey: secret }] })
        } catch (error) {
            thrown = error
        }
        expect(thrown).toBeInstanceOf(Error)
        expect((thrown as Error).message).toBe('Invalid probe-model-sources request')
        expect((thrown as Error).message).not.toContain(secret)
    })

    it('strips compat path suffixes (like /anthropic), sends User-Agent, and filters new-api non-chat models', async () => {
        const seenPaths: string[] = []
        let seenUserAgent: string | undefined
        const { url } = await startServer((req, res) => {
            seenPaths.push(req.url ?? '')
            seenUserAgent = typeof req.headers['user-agent'] === 'string' ? req.headers['user-agent'] : undefined
            if (req.url === '/v1/models') {
                res.writeHead(200, { 'content-type': 'application/json' })
                res.end(JSON.stringify({
                    data: [
                        { id: 'deepseek-chat', supported_endpoint_types: ['openai', 'anthropic'] },
                        { id: 'text-embedding-3-large', supported_endpoint_types: ['embeddings'] },
                        { id: 'flux-pro', supported_endpoint_types: ['image-generation'] },
                        { id: 'plain-model' },
                    ],
                }))
                return
            }
            res.writeHead(404)
            res.end()
        })

        const response = await probeModelSources({
            sources: [{
                id: 'src_aaaaaaaa',
                baseUrl: `${url}/anthropic`,
                dshKey: 'sk-deepseek-key',
            }],
        })

        expect(seenUserAgent).toBe('hapi-model-probe')
        expect(seenPaths).toEqual(['/anthropic/v1/models', '/anthropic/models', '/v1/models'])
        expect(response.results[0].dsh).toMatchObject({
            state: 'reachable',
            reasonCode: 'ok',
            listedModelIds: ['deepseek-chat', 'plain-model'],
        })
    })
})
