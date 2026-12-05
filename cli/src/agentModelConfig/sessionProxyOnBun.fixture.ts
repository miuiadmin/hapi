import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { SessionModelProxy } from './sessionProxy'

/**
 * Not a test: the session proxy started on Bun, for `sessionProxy.bun.test.ts`.
 *
 * The CLI's other tests run on Node; the proxy runs on Bun for real. Started
 * here with a gateway that begins an answer and never finishes it, it has a
 * client give up on that answer and says — in one line of JSON on stdout —
 * whether the proxy then stopped asking the gateway: first by itself, then
 * after `abortInFlight()` (what the wrapper calls when the hub says the turn
 * is aborted). The fact is read off the signal the proxy hands its own
 * request to the gateway, so it does not depend on how a stand-in gateway is
 * told of a client that gave up.
 */
async function main(): Promise<void> {
    const gateway = createServer((req, res) => {
        req.on('data', () => undefined)
        req.on('end', () => {
            res.writeHead(200, { 'content-type': 'text/event-stream' })
            res.write('event: message_start\ndata: {"type":"message_start"}\n\n')
            // The answer never finishes: the model "is still thinking".
        })
    })
    await new Promise<void>((resolve) => gateway.listen(0, '127.0.0.1', resolve))
    const gatewayUrl = `http://127.0.0.1:${(gateway.address() as AddressInfo).port}`

    // The signal the proxy hands its request to the gateway, kept where TypeScript can see it change.
    const upstream: { signal: AbortSignal | null } = { signal: null }
    const proxy = await SessionModelProxy.start({
        claude: { baseUrl: gatewayUrl, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'sk-made-up-for-this-run' },
        fetch: ((input: Parameters<typeof globalThis.fetch>[0], init?: Parameters<typeof globalThis.fetch>[1]) => {
            upstream.signal = init?.signal ?? null
            return fetch(input, init)
        }) as typeof globalThis.fetch,
    })
    const bun = (globalThis as { Bun?: { version: string } }).Bun
    const report = {
        runtime: bun ? `Bun ${bun.version}` : `Node ${process.versions.node}`,
        firstPieceArrived: false,
        /** Whether the proxy's request to the gateway was stopped after the client gave up, with nothing else done. */
        stoppedByItself: null as boolean | null,
        /** Whether it was stopped after `abortInFlight()`. */
        stoppedByAbortInFlight: null as boolean | null,
    }
    try {
        const client = new AbortController()
        const response = await fetch(`${proxy.claudeBaseUrl}/v1/messages`, {
            method: 'POST',
            headers: { authorization: `Bearer ${proxy.token}`, 'content-type': 'application/json' },
            body: JSON.stringify({ model: 'a-model', stream: true }),
            signal: client.signal,
        })
        const reader = response.body!.getReader()
        // The proxy has read the request's body, and the gateway's first piece came through.
        report.firstPieceArrived = new TextDecoder().decode((await reader.read()).value).includes('message_start')
        const signal: AbortSignal | null = upstream.signal
        // The client gives up: the user cancelled, or the agent process went away.
        client.abort()
        await reader.cancel().catch(() => undefined)
        await new Promise((resolve) => setTimeout(resolve, 1500))
        report.stoppedByItself = signal?.aborted === true
        // What the wrapper does when the hub says the turn is aborted.
        const stopped = proxy.abortInFlight()
        await new Promise((resolve) => setTimeout(resolve, 500))
        report.stoppedByAbortInFlight = signal?.aborted === true && stopped === 1
    } finally {
        console.log(JSON.stringify(report))
        await proxy.close()
        gateway.closeAllConnections()
        gateway.close()
    }
}

void main().then(
    () => process.exit(0),
    (error: unknown) => {
        console.log(JSON.stringify({ failure: String((error as Error | null)?.stack ?? error) }))
        process.exit(1)
    },
)
