import { MODEL_RELAY_FRAME } from '@hapi/protocol/modelCatalog'

/** The content type the hub's entry answers with: the gateway's answer in frames, not its bytes as they are. */
export const MODEL_RELAY_CONTENT_TYPE = 'application/vnd.hapi.model-relay'

const HEADER = 'content-type'
const u32At = (bytes: Uint8Array, at: number): number => new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(at)

/**
 * A fetch that understands the hub's framed answer, for the session's proxy.
 *
 * The hub answers a call at once and frames what follows — the gateway's
 * head, its bytes, "still here" notes on a long silence, and how the call
 * ended — because the hub's server closes anything silent for 30 s, and a
 * stream that is cut must never pass for a finished one. This turns such an
 * answer back into an ordinary response: the gateway's bytes come through
 * untouched, the response's status and headers are the gateway's own, a
 * stream that ends without the hub saying it ended well is an error (which
 * makes the proxy cut the agent's connection), and a failure told of before
 * any answer began is an ordinary HTTP error, which agents report at once.
 * Any other response — from the hub or from anywhere else — passes as it is.
 */
export function deframingFetch(real: typeof fetch = fetch): typeof fetch {
    return (async (input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        const response = await real(input, init)
        if (response.status !== 200 || (response.headers.get(HEADER) ?? '').toLowerCase() !== MODEL_RELAY_CONTENT_TYPE || !response.body) return response
        const reader = response.body.getReader()
        const decoder = new TextDecoder()
        let pending = new Uint8Array(0)
        let ended = false
        let failure: string | null = null
        let controller!: ReadableStreamDefaultController<Uint8Array>
        const head = Promise.withResolvers<{ status: number; headers: Record<string, string> }>()
        const failed = Promise.withResolvers<never>()
        const body = new ReadableStream<Uint8Array>({
            start(c) { controller = c },
            // The agent gave up: stop asking the hub.
            cancel: () => reader.cancel().catch(() => undefined),
        })
        void (async () => {
            try {
                for (;;) {
                    const { done, value } = await reader.read()
                    if (done) break
                    const merged = new Uint8Array(pending.byteLength + value.byteLength)
                    merged.set(pending, 0)
                    merged.set(value, pending.byteLength)
                    pending = merged
                    for (;;) {
                        if (pending.byteLength < 5) break
                        const length = u32At(pending, 1)
                        if (pending.byteLength < 5 + length) break
                        const type = pending[0]
                        const payload = pending.slice(5, 5 + length)
                        pending = pending.slice(5 + length)
                        if (type === MODEL_RELAY_FRAME.HEAD) head.resolve(JSON.parse(decoder.decode(payload)) as { status: number; headers: Record<string, string> })
                        else if (type === MODEL_RELAY_FRAME.DATA) controller.enqueue(payload)
                        else if (type === MODEL_RELAY_FRAME.END) ended = true
                        else if (type === MODEL_RELAY_FRAME.ERROR) {
                            failure = String((JSON.parse(decoder.decode(payload)) as { message?: unknown }).message ?? 'the hub said the call failed')
                            failed.reject(failure)
                        }
                    }
                }
                // An answer that ends before the gateway's head came to nothing: said as a failure, so that nobody waits for a head that will not come.
                if (!ended && !failure) failed.reject('the call through the hub ended before the gateway answered')
                if (failure) controller.error(new Error(`the gateway could not be reached through the hub: ${failure}`))
                else if (!ended) controller.error(new Error('the call through the hub was cut before the gateway said it was done'))
                else controller.close()
            } catch (error) {
                const message = String((error as Error)?.message ?? error)
                head.reject(error)
                failed.reject(message)
                try { controller.error(error) } catch { /* already closed */ }
            }
        })()
        // Whichever comes first: the answer's head, or the hub saying the call is over before it began.
        const first = await new Promise<{ status: number; headers: Record<string, string> } | { failed: string }>((resolve) => {
            head.promise.then(resolve, () => undefined)
            failed.promise.then(() => undefined, (message: unknown) => resolve({ failed: String(message) }))
        })
        if ('failed' in first) {
            reader.cancel().catch(() => undefined)
            return Response.json({ type: 'error', error: { type: 'api_error', message: `the gateway could not be reached through the hub: ${first.failed}` } }, { status: 502 })
        }
        return new Response(body, { status: first.status, headers: first.headers })
    }) as typeof fetch
}
