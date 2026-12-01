import { describe, expect, it } from 'bun:test'
import { Hono } from 'hono'
import { SSEManager } from '../../sse/sseManager'
import { VisibilityTracker } from '../../visibility/visibilityTracker'
import type { WebAppEnv } from '../middleware/auth'
import { createEventsRoutes } from './events'

type Frame = { id: string | null; data: Record<string, unknown> }

/**
 * Reads a live stream in the background until it ends. `wait(n)` returns once
 * `n` frames arrived, or after two seconds of silence, whichever is first.
 */
function pump(response: Response) {
    const frames: Frame[] = []
    let ended = false
    const reader = response.body!.getReader()
    const decoder = new TextDecoder()
    const done = (async () => {
        let buffer = ''
        try {
            while (true) {
                const { done: streamDone, value } = await reader.read()
                if (streamDone) {
                    break
                }
                buffer += decoder.decode(value, { stream: true })
                let boundary = buffer.indexOf('\n\n')
                while (boundary >= 0) {
                    const raw = buffer.slice(0, boundary)
                    buffer = buffer.slice(boundary + 2)
                    boundary = buffer.indexOf('\n\n')
                    let id: string | null = null
                    let data = ''
                    for (const line of raw.split('\n')) {
                        if (line.startsWith('id:')) {
                            id = line.slice(3).trim()
                        } else if (line.startsWith('data:')) {
                            data += line.slice(5).trim()
                        }
                    }
                    if (data) {
                        frames.push({ id, data: JSON.parse(data) as Record<string, unknown> })
                    }
                }
            }
        } catch {
            // cancelled
        } finally {
            ended = true
        }
    })()
    const wait = async (count: number): Promise<void> => {
        const until = Date.now() + 2000
        while (frames.length < count && Date.now() < until) {
            await new Promise((resolve) => setTimeout(resolve, 5))
        }
    }
    return { frames, wait, done, isEnded: () => ended, cancel: () => reader.cancel().catch(() => {}) }
}

function buildApp(manager: SSEManager, tracker: VisibilityTracker): Hono<WebAppEnv> {
    const app = new Hono<WebAppEnv>()
    app.use('*', async (c, next) => {
        c.set('namespace', 'ns-test')
        c.set('userId', 1)
        await next()
    })
    app.route('/api', createEventsRoutes(() => manager, () => null, () => tracker))
    return app
}

async function report(app: Hono<WebAppEnv>, subscriptionId: string, visibility: 'visible' | 'hidden'): Promise<Response> {
    return await app.request('/api/visibility', {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ subscriptionId, visibility })
    })
}

const update = (sessionId: string) => ({ type: 'session-updated', sessionId, namespace: 'ns-test' }) as const

const pause = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms))

describe('GET /api/events with hold', () => {
    it('is silent while the page is hidden and catches up on the same connection', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const app = buildApp(manager, tracker)

        const res = await app.request('/api/events?all=true&visibility=visible&hold=true')
        const stream = pump(res)
        await stream.wait(1)
        const handshake = stream.frames[0]!.data.data as { status: string; subscriptionId: string }
        expect(handshake.status).toBe('connected')
        const { subscriptionId } = handshake

        expect((await report(app, subscriptionId, 'hidden')).status).toBe(200)
        manager.broadcast(update('s1'))
        manager.broadcast(update('s2'))
        await pause(40)
        expect(stream.frames).toHaveLength(1)

        expect((await report(app, subscriptionId, 'visible')).status).toBe(200)
        await stream.wait(4)
        expect(stream.frames[1]).toMatchObject({
            id: null,
            data: { type: 'connection-changed', data: { status: 'resumed', subscriptionId, resume: 'ok' } }
        })
        expect(stream.frames.slice(2).map((frame) => [frame.id !== null, frame.data.sessionId])).toEqual([[true, 's1'], [true, 's2']])

        // Live again, on the same connection.
        manager.broadcast(update('s3'))
        await stream.wait(5)
        expect(stream.frames.slice(4).map((frame) => frame.data.sessionId)).toEqual(['s3'])
        stream.cancel()
    })

    it('says gap when the page was hidden for more than the replay ring holds', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const app = buildApp(manager, tracker)

        const res = await app.request('/api/events?all=true&visibility=visible&hold=true')
        const stream = pump(res)
        await stream.wait(1)
        const { subscriptionId } = stream.frames[0]!.data.data as { subscriptionId: string }

        expect((await report(app, subscriptionId, 'hidden')).status).toBe(200)
        for (let i = 0; i < 600; i++) {
            manager.broadcast(update(`s${i}`))
        }
        expect((await report(app, subscriptionId, 'visible')).status).toBe(200)
        await stream.wait(2)
        await pause(20)
        expect(stream.frames).toHaveLength(2)
        expect(stream.frames[1]!.data).toMatchObject({ type: 'connection-changed', data: { status: 'resumed', resume: 'gap' } })
        stream.cancel()
    })

    it('holds a page that is hidden when it connects', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const app = buildApp(manager, tracker)

        const res = await app.request('/api/events?all=true&visibility=hidden&hold=true')
        const stream = pump(res)
        await stream.wait(1)
        const { subscriptionId } = stream.frames[0]!.data.data as { subscriptionId: string }
        manager.broadcast(update('s1'))
        await pause(40)
        expect(stream.frames).toHaveLength(1)

        expect((await report(app, subscriptionId, 'visible')).status).toBe(200)
        await stream.wait(3)
        expect(stream.frames.slice(1).map((frame) => frame.data.sessionId ?? frame.data.type)).toEqual(['connection-changed', 's1'])
        stream.cancel()
    })

    it('a stream that did not ask to be held is written to while hidden, as before', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const app = buildApp(manager, tracker)

        const res = await app.request('/api/events?all=true&visibility=visible')
        const stream = pump(res)
        await stream.wait(1)
        const { subscriptionId } = stream.frames[0]!.data.data as { subscriptionId: string }

        expect((await report(app, subscriptionId, 'hidden')).status).toBe(200)
        manager.broadcast(update('s1'))
        await stream.wait(2)
        expect((await report(app, subscriptionId, 'visible')).status).toBe(200)
        await pause(20)
        expect(stream.frames.slice(1).map((frame) => frame.data.sessionId ?? frame.data.type)).toEqual(['s1'])
        stream.cancel()
    })

    it('ends a holding stream whose page never came back', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(5, tracker, { holdMaxMs: 40 })
        const app = buildApp(manager, tracker)

        const res = await app.request('/api/events?all=true&visibility=hidden&hold=true')
        const stream = pump(res)
        await stream.wait(1)
        await stream.done

        expect(stream.isEnded()).toBe(true)
        expect(stream.frames).toHaveLength(1)
        expect(manager.hasSubscription((stream.frames[0]!.data.data as { subscriptionId: string }).subscriptionId)).toBe(false)
    })
})
