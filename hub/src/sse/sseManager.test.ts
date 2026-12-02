import { describe, expect, it } from 'bun:test'
import { SSEManager } from './sseManager'
import type { SyncEvent } from '../sync/syncEngine'

it('closes a stalled subscriber once pending writes reach the bound', () => {
    const manager = new SSEManager(0, new VisibilityTracker())
    let closed = 0
    manager.subscribe({ id: 'slow', namespace: 'default', all: true,
        send: () => new Promise<void>(() => {}), sendHeartbeat: () => {}, close: () => { closed++ } })
    for (let i = 0; i < 4200; i++) manager.broadcast({ type: 'session-updated', sessionId: 's', namespace: 'default' })
    expect(closed).toBe(1)
    expect(manager.hasSubscription('slow')).toBe(false)
})

it('also bounds stalled subscriber writes by bytes', () => {
    const manager = new SSEManager(0, new VisibilityTracker())
    let closed = 0
    manager.subscribe({ id: 'slow-bytes', namespace: 'default', all: true,
        send: () => new Promise<void>(() => {}), sendHeartbeat: () => {}, close: () => { closed++ } })
    for (let i = 0; i < 10; i++) manager.broadcast({ type: 'session-updated', sessionId: 'x'.repeat(512 * 1024), namespace: 'default' })
    expect(closed).toBe(1)
    expect(manager.hasSubscription('slow-bytes')).toBe(false)
})
import { VisibilityTracker } from '../visibility/visibilityTracker'

describe('SSEManager namespace filtering', () => {
    it('routes events to matching namespace', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const receivedAlpha: SyncEvent[] = []
        const receivedBeta: SyncEvent[] = []

        manager.subscribe({
            id: 'alpha',
            namespace: 'alpha',
            all: true,
            send: (event) => {
                receivedAlpha.push(event)
            },
            sendHeartbeat: () => {}
        })

        manager.subscribe({
            id: 'beta',
            namespace: 'beta',
            all: true,
            send: (event) => {
                receivedBeta.push(event)
            },
            sendHeartbeat: () => {}
        })

        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })

        expect(receivedAlpha).toHaveLength(1)
        expect(receivedBeta).toHaveLength(0)
    })

    it('broadcasts connection-changed to all namespaces', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const received: Array<{ id: string; event: SyncEvent }> = []

        manager.subscribe({
            id: 'alpha',
            namespace: 'alpha',
            all: true,
            send: (event) => {
                received.push({ id: 'alpha', event })
            },
            sendHeartbeat: () => {}
        })

        manager.subscribe({
            id: 'beta',
            namespace: 'beta',
            all: true,
            send: (event) => {
                received.push({ id: 'beta', event })
            },
            sendHeartbeat: () => {}
        })

        manager.broadcast({ type: 'connection-changed', data: { status: 'connected' } })

        expect(received).toHaveLength(2)
        expect(received.map((entry) => entry.id).sort()).toEqual(['alpha', 'beta'])
    })

    it('sends toast only to visible connections in a namespace', async () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const received: Array<{ id: string; event: SyncEvent }> = []

        manager.subscribe({
            id: 'visible',
            namespace: 'alpha',
            all: true,
            visibility: 'visible',
            send: (event) => {
                received.push({ id: 'visible', event })
            },
            sendHeartbeat: () => {}
        })

        manager.subscribe({
            id: 'hidden',
            namespace: 'alpha',
            all: true,
            visibility: 'hidden',
            send: (event) => {
                received.push({ id: 'hidden', event })
            },
            sendHeartbeat: () => {}
        })

        manager.subscribe({
            id: 'other',
            namespace: 'beta',
            all: true,
            visibility: 'visible',
            send: (event) => {
                received.push({ id: 'other', event })
            },
            sendHeartbeat: () => {}
        })

        const toastEvent: Extract<SyncEvent, { type: 'toast' }> = {
            type: 'toast',
            data: {
                title: 'Test',
                body: 'Toast body',
                sessionId: 'session-1',
                url: '/sessions/session-1'
            }
        }

        const delivered = await manager.sendToast('alpha', toastEvent)

        expect(delivered).toBe(1)
        expect(received).toHaveLength(1)
        expect(received[0]?.id).toBe('visible')
    })
})

describe('SSEManager reconnect replay', () => {
    type Sent = { event: SyncEvent; eventId: string | undefined }

    function subscribeCollecting(
        manager: SSEManager,
        id: string,
        options: { namespace?: string; sessionId?: string | null; all?: boolean; resumeFrom?: string | null } = {}
    ): { sent: Sent[]; resume: 'ok' | 'gap'; replay: Array<{ event: SyncEvent; eventId: string }> } {
        const sent: Sent[] = []
        const result = manager.subscribe({
            id,
            namespace: options.namespace ?? 'alpha',
            all: options.all ?? !options.sessionId,
            sessionId: options.sessionId ?? null,
            resumeFrom: options.resumeFrom ?? null,
            send: (event, eventId) => {
                sent.push({ event, eventId })
            },
            sendHeartbeat: () => {}
        })
        return { sent, resume: result.resume, replay: result.replay }
    }

    it('assigns monotonic ids to broadcast events', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')

        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })

        expect(sent).toHaveLength(2)
        const [first, second] = sent
        expect(first?.eventId).toMatch(/^[0-9a-f-]{8}:1:[0-9a-f]{8}$/)
        expect(second?.eventId).toMatch(/^[0-9a-f-]{8}:2:[0-9a-f]{8}$/)
        expect(first?.eventId?.split(':')[0]).toBe(second?.eventId?.split(':')[0])
        expect(first?.eventId?.split(':')[2]).toBe(second?.eventId?.split(':')[2])
    })

    it('resumes with a filtered replay of missed events', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')

        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's2', namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'beta' })
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        const cursor = sent[0]?.eventId
        manager.unsubscribe('a')

        const reconnect = subscribeCollecting(manager, 'b', { sessionId: 's1', resumeFrom: cursor })

        expect(reconnect.resume).toBe('ok')
        // s2 filtered out (session mismatch), beta filtered out (namespace)
        expect(reconnect.replay).toHaveLength(1)
        expect(reconnect.replay[0]?.event).toMatchObject({ sessionId: 's1', namespace: 'alpha' })
        expect(reconnect.replay[0]?.eventId?.split(':')[1]).toBe('4')
    })

    it('resumes ok with empty replay when nothing was missed', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.unsubscribe('a')

        const reconnect = subscribeCollecting(manager, 'b', { resumeFrom: sent[0]?.eventId })

        expect(reconnect.resume).toBe('ok')
        expect(reconnect.replay).toHaveLength(0)

        // no pending queue: live events flow immediately
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        expect(reconnect.sent).toHaveLength(1)
    })

    it('reports a gap for foreign or malformed cursors', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })

        for (const cursor of ['deadbeef:1', 'not-a-cursor', ':', 'deadbeef:', '']) {
            const { resume, replay } = subscribeCollecting(manager, `c-${cursor}`, { resumeFrom: cursor || null })
            expect(resume).toBe('gap')
            expect(replay).toHaveLength(0)
        }
    })

    it('reports a gap for cursors from the future', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        const [epoch, , tag] = sent[0]?.eventId?.split(':') ?? []
        manager.unsubscribe('a')

        const reconnect = subscribeCollecting(manager, 'b', { resumeFrom: `${epoch}:999:${tag}` })
        expect(reconnect.resume).toBe('gap')
    })

    it('rejects a cursor issued under a different namespace', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a', { namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        const cursor = sent[0]?.eventId
        manager.unsubscribe('a')

        // Same subscription shape, different authenticated namespace (token
        // swap on the same hub): the alpha cursor must not vouch for beta.
        const foreign = subscribeCollecting(manager, 'b', { namespace: 'beta', resumeFrom: cursor })
        expect(foreign.resume).toBe('gap')
        expect(foreign.replay).toHaveLength(0)

        // The same cursor is still valid for its own namespace.
        const home = subscribeCollecting(manager, 'c', { namespace: 'alpha', resumeFrom: cursor })
        expect(home.resume).toBe('ok')
        expect(home.replay).toHaveLength(1)
    })

    it('reports a gap when the cursor has been evicted from the ring', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')
        // Overflow the 512-entry ring so the first event is evicted
        for (let i = 0; i < 550; i++) {
            manager.broadcast({ type: 'session-updated', sessionId: `s${i}`, namespace: 'alpha' })
        }
        manager.unsubscribe('a')

        const stale = subscribeCollecting(manager, 'b', { resumeFrom: sent[0]?.eventId })
        expect(stale.resume).toBe('gap')

        const fresh = subscribeCollecting(manager, 'c', { resumeFrom: sent[548]?.eventId })
        expect(fresh.resume).toBe('ok')
        expect(fresh.replay).toHaveLength(1)
        expect(fresh.replay[0]?.event).toMatchObject({ sessionId: 's549' })
    })

    it('queues live broadcasts during replay and drains them in order', async () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's2', namespace: 'alpha' })
        manager.unsubscribe('a')

        const reconnect = subscribeCollecting(manager, 'b', { resumeFrom: sent[0]?.eventId })
        expect(reconnect.replay).toHaveLength(1)

        // Fires while the caller is still writing the replay: must be queued,
        // not delivered.
        manager.broadcast({ type: 'session-updated', sessionId: 's3', namespace: 'alpha' })
        expect(reconnect.sent).toHaveLength(0)

        await manager.drainPending('b')
        expect(reconnect.sent).toHaveLength(1)
        expect(reconnect.sent[0]?.event).toMatchObject({ sessionId: 's3' })
        expect(reconnect.sent[0]?.eventId?.split(':')[1]).toBe('3')

        // After the drain the connection is live
        manager.broadcast({ type: 'session-updated', sessionId: 's4', namespace: 'alpha' })
        expect(reconnect.sent).toHaveLength(2)
    })

    it('drains events that arrive while the drain itself is awaiting', async () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.broadcast({ type: 'session-updated', sessionId: 's2', namespace: 'alpha' })
        manager.unsubscribe('a')

        const order: string[] = []
        let injected = false
        manager.subscribe({
            id: 'b',
            namespace: 'alpha',
            all: true,
            resumeFrom: sent[0]?.eventId,
            send: async (event) => {
                const sessionId = 'sessionId' in event ? event.sessionId : '?'
                order.push(String(sessionId))
                if (!injected) {
                    injected = true
                    // Simulates a broadcast racing in mid-drain
                    manager.broadcast({ type: 'session-updated', sessionId: 's-mid', namespace: 'alpha' })
                    await Promise.resolve()
                }
            },
            sendHeartbeat: () => {}
        })
        manager.broadcast({ type: 'session-updated', sessionId: 's3', namespace: 'alpha' })

        await manager.drainPending('b')

        expect(order).toEqual(['s3', 's-mid'])
    })

    it('evicts by byte budget while keeping at least one event', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const { sent } = subscribeCollecting(manager, 'a')
        const bigMetadata = 'x'.repeat(1_500_000)
        manager.broadcast({ type: 'session-updated', sessionId: 'big-1', namespace: 'alpha', data: { summary: bigMetadata } as never })
        manager.broadcast({ type: 'session-updated', sessionId: 'big-2', namespace: 'alpha', data: { summary: bigMetadata } as never })
        manager.broadcast({ type: 'session-updated', sessionId: 'big-3', namespace: 'alpha', data: { summary: bigMetadata } as never })
        manager.unsubscribe('a')

        // Only big-3 fits the 2MB budget, so big-2 was evicted UNSEEN by a
        // cursor pointing at big-1 - that cursor cannot resume...
        const stale = subscribeCollecting(manager, 'b', { resumeFrom: sent[0]?.eventId })
        expect(stale.resume).toBe('gap')

        // ...while a cursor at big-2 only needs big-3, which survives. An
        // evicted event the client has already seen never blocks resume.
        const fresh = subscribeCollecting(manager, 'c', { resumeFrom: sent[1]?.eventId })
        expect(fresh.resume).toBe('ok')
        expect(fresh.replay).toHaveLength(1)
        expect(fresh.replay[0]?.event).toMatchObject({ sessionId: 'big-3' })
    })
})

describe('SSEManager agy catalog announcements', () => {
    it('reaches the global connection the app always keeps open, and no other namespace', () => {
        // The app runs one `all` connection plus a session-scoped one
        // (web/src/lib/appSseSubscriptions.ts), so this is what decides whether
        // an open in-session picker hears about a new catalog.
        const manager = new SSEManager(0, new VisibilityTracker())
        const globalAlpha: SyncEvent[] = []
        const sessionAlpha: SyncEvent[] = []
        const machineAlpha: SyncEvent[] = []
        const globalBeta: SyncEvent[] = []

        manager.subscribe({
            id: 'alpha-global', namespace: 'alpha', all: true,
            send: (event) => { globalAlpha.push(event) }, sendHeartbeat: () => {}
        })
        manager.subscribe({
            id: 'alpha-session', namespace: 'alpha', all: false, sessionId: 's1',
            send: (event) => { sessionAlpha.push(event) }, sendHeartbeat: () => {}
        })
        manager.subscribe({
            id: 'alpha-machine', namespace: 'alpha', all: false, machineId: 'm1',
            send: (event) => { machineAlpha.push(event) }, sendHeartbeat: () => {}
        })
        manager.subscribe({
            id: 'beta-global', namespace: 'beta', all: true,
            send: (event) => { globalBeta.push(event) }, sendHeartbeat: () => {}
        })

        manager.broadcast({ type: 'machine-agy-models-updated', machineId: 'm1', namespace: 'alpha' })

        expect(globalAlpha).toHaveLength(1)
        expect(machineAlpha).toHaveLength(1)
        // A session-scoped connection carries no machineId, so it is not the
        // route: the global connection is.
        expect(sessionAlpha).toHaveLength(0)
        expect(globalBeta).toHaveLength(0)
    })

    it('serializes each broadcast once and shares the encoded payload across live and replayed subscribers', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const payloadsA: Array<string | undefined> = []
        const payloadsB: Array<string | undefined> = []

        const sub1 = manager.subscribe({
            id: 'a',
            namespace: 'alpha',
            all: true,
            send: (_event, _eventId, serialized) => { payloadsA.push(serialized) },
            sendHeartbeat: () => {}
        })
        manager.subscribe({
            id: 'b',
            namespace: 'alpha',
            all: true,
            send: (_event, _eventId, serialized) => { payloadsB.push(serialized) },
            sendHeartbeat: () => {}
        })
        expect(sub1.resume).toBe('gap')

        const stringifyCallsBefore = JSON.stringify
        let calls = 0
        JSON.stringify = ((...args: Parameters<typeof JSON.stringify>) => {
            calls += 1
            return stringifyCallsBefore(...args)
        }) as typeof JSON.stringify
        try {
            const seenCursorIds: string[] = []
            manager.subscribe({
                id: 'c',
                namespace: 'alpha',
                all: true,
                send: (_event, id) => { if (id) seenCursorIds.push(id) },
                sendHeartbeat: () => {}
            })
            const event1: SyncEvent = { type: 'session-updated', sessionId: 's-1', namespace: 'alpha' }
            const event2: SyncEvent = { type: 'session-updated', sessionId: 's-2', namespace: 'alpha' }
            manager.broadcast(event1)
            manager.broadcast(event2)

            expect(calls).toBe(2)
            expect(payloadsA).toEqual([stringifyCallsBefore(event1), stringifyCallsBefore(event2)])
            expect(payloadsB).toEqual([stringifyCallsBefore(event1), stringifyCallsBefore(event2)])

            const reconnect = manager.subscribe({
                id: 'd',
                namespace: 'alpha',
                all: true,
                resumeFrom: seenCursorIds[0],
                send: () => {},
                sendHeartbeat: () => {}
            })
            expect(calls).toBe(2)
            expect(reconnect.resume).toBe('ok')
            expect(reconnect.replay.map((entry) => entry.serialized)).toEqual([stringifyCallsBefore(event2)])
        } finally {
            JSON.stringify = stringifyCallsBefore
        }
    })
})

// Gap #4 regression: message-received events that exceed the message byte
// budget are recorded as lightweight messages-invalidated markers, so a
// streaming burst cannot evict other sessions' lifecycle events from the ring.
describe('SSEManager message byte budget (Gap #4)', () => {
    it('replaces oversized message-received with a marker once the budget is consumed', () => {
        const manager = new SSEManager(0, new VisibilityTracker())

        // Subscribe first to get a cursor
        const firstSent: Array<{ event: SyncEvent; eventId?: string }> = []
        const firstResult = manager.subscribe({
            id: 'budget-a',
            namespace: 'alpha',
            all: true,
            send: (event, eventId) => { firstSent.push({ event, eventId }) },
            sendHeartbeat: () => {},
        })

        // Streaming burst: many large message-received events for session A.
        const largeContent = 'x'.repeat(50_000)
        for (let i = 0; i < 30; i++) {
            manager.broadcast({
                type: 'message-received',
                sessionId: 'session-a',
                namespace: 'alpha',
                message: {
                    id: `msg-${i}`,
                    seq: i,
                    localId: null,
                    role: 'assistant',
                    content: largeContent,
                    createdAt: Date.now(),
                },
            } as SyncEvent)
        }

        // A session-updated event for session B must survive in the ring.
        manager.broadcast({
            type: 'session-updated',
            sessionId: 'session-b',
            namespace: 'alpha',
        } as SyncEvent)

        // Capture the cursor from the first connection's last event
        // Use an early cursor (after the first few messages) so the replay
        // must span the remaining burst AND session-b's update.
        const cursor = firstSent[0]?.eventId ?? null
        expect(cursor).toBeDefined()

        // Reconnect with resume: session-b's update must be replayable,
        // and session-a's messages must appear as markers.
        manager.unsubscribe('budget-a')
        const replayEvents: SyncEvent[] = []
        const reconnect = manager.subscribe({
            id: 'budget-b',
            namespace: 'alpha',
            all: true,
            resumeFrom: cursor,
            send: (event) => { replayEvents.push(event) },
            sendHeartbeat: () => {},
        })
        expect(reconnect.resume).toBe('ok')

        const hasSessionB = reconnect.replay.some(e => e.event.type === 'session-updated' && e.event.sessionId === 'session-b')
        expect(hasSessionB).toBe(true)

        const hasMarker = reconnect.replay.some(e => e.event.type === 'messages-invalidated' && e.event.sessionId === 'session-a')
        expect(hasMarker).toBe(true)
    })
})

// Live-stream snapshots (streaming agents re-send the whole growing buffer
// under a stable stream id) dominate reconnect replays and backlogged
// delivery during bursts. Only the newest snapshot of a stream carries
// information the older ones do not.
describe('SSEManager live-snapshot folding', () => {
    const AGENT_PAYLOAD = 'codex'

    function snapshotMessage(streamId: string, text: string, n: number) {
        return {
            id: `snap-${streamId}-${n}`,
            seq: n,
            localId: null,
            content: {
                role: 'agent',
                content: {
                    type: AGENT_PAYLOAD,
                    data: { type: 'message', message: text, id: streamId, streamSnapshot: true, live: true }
                }
            },
            createdAt: 1_700_000_000_000 + n
        }
    }

    function snapshotEvent(sessionId: string, streamId: string, text: string, n: number): SyncEvent {
        return {
            type: 'message-received',
            sessionId,
            namespace: 'alpha',
            message: snapshotMessage(streamId, text, n)
        } as unknown as SyncEvent
    }

    /** A settled (non-live) line of the same stream: never foldable. */
    function settledEvent(sessionId: string, streamId: string, text: string, n: number): SyncEvent {
        const message = snapshotMessage(streamId, text, n)
        const data = (message.content as { content: { data: Record<string, unknown> } }).content.data
        delete data.live
        return {
            type: 'message-received',
            sessionId,
            namespace: 'alpha',
            message
        } as unknown as SyncEvent
    }

    function subscribeVisible(
        manager: SSEManager,
        id: string,
        options: { visibility?: 'visible' | 'hidden'; resumeFrom?: string | null; send?: (event: SyncEvent, eventId?: string, serialized?: string) => void | Promise<void> } = {}
    ) {
        return manager.subscribe({
            id,
            namespace: 'alpha',
            all: true,
            visibility: options.visibility ?? 'visible',
            resumeFrom: options.resumeFrom ?? null,
            send: options.send ?? (() => {}),
            sendHeartbeat: () => {}
        })
    }

    function messageIdOf(event: SyncEvent): string | undefined {
        return event.type === 'message-received' ? event.message.id : undefined
    }

    it('replay folds same-stream snapshots to the newest and keeps other events in order', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const sent: Array<{ event: SyncEvent; eventId?: string }> = []
        subscribeVisible(manager, 'a', { send: (event, eventId) => { sent.push({ event, eventId }) } })

        manager.broadcast(snapshotEvent('s1', 'stream-1', 'a', 1))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'ab', 2))
        manager.broadcast({ type: 'session-updated', sessionId: 's1', namespace: 'alpha' })
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abc', 3))
        const cursor = sent[0]?.eventId
        expect(cursor).toBeTruthy()
        manager.unsubscribe('a')

        const reconnect = subscribeVisible(manager, 'b', { resumeFrom: cursor })
        expect(reconnect.resume).toBe('ok')

        const replayed = reconnect.replay.map((entry) => entry.event)
        expect(replayed).toHaveLength(2)
        expect(replayed[0]).toMatchObject({ type: 'session-updated', sessionId: 's1' })
        expect(messageIdOf(replayed[1]!)).toBe('snap-stream-1-3')
    })

    it('replay folds streams independently and never folds settled lines', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const sent: Array<{ event: SyncEvent; eventId?: string }> = []
        subscribeVisible(manager, 'a', { send: (event, eventId) => { sent.push({ event, eventId }) } })

        manager.broadcast(snapshotEvent('s1', 'stream-a', 'a1', 1))
        manager.broadcast(snapshotEvent('s1', 'stream-b', 'b1', 2))
        manager.broadcast(snapshotEvent('s1', 'stream-a', 'a1a2', 3))
        manager.broadcast(settledEvent('s1', 'stream-b', 'b-final', 4))
        const cursor = sent[0]?.eventId
        manager.unsubscribe('a')

        const reconnect = subscribeVisible(manager, 'b', { resumeFrom: cursor })
        expect(reconnect.resume).toBe('ok')

        const ids = reconnect.replay.map((entry) => messageIdOf(entry.event) ?? entry.event.type)
        // stream-a keeps its newest snapshot; stream-b keeps its newest
        // snapshot AND its settled line (never folded).
        expect(ids).toEqual(['snap-stream-b-2', 'snap-stream-a-3', 'snap-stream-b-4'])
    })

    it('events queued behind a replay are folded before they are drained', async () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const sent: Array<{ event: SyncEvent; eventId?: string }> = []
        subscribeVisible(manager, 'a', { send: (event, eventId) => { sent.push({ event, eventId }) } })
        manager.broadcast({ type: 'session-updated', sessionId: 'anchor', namespace: 'alpha' })
        const cursor = sent[0]?.eventId
        manager.unsubscribe('a')

        // One buffered event the reconnect will replay, so its pending queue
        // is active and live broadcasts queue behind the replay.
        manager.broadcast({ type: 'session-updated', sessionId: 'missed', namespace: 'alpha' })

        const drained: SyncEvent[] = []
        const reconnect = subscribeVisible(manager, 'b', {
            resumeFrom: cursor,
            send: (event) => { drained.push(event) }
        })
        expect(reconnect.replay).toHaveLength(1)

        // Fires while the caller is still "writing the replay": queued, then
        // folded at drain time to one snapshot per stream.
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'a', 1))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'ab', 2))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abc', 3))
        manager.broadcast({ type: 'session-updated', sessionId: 'after', namespace: 'alpha' })

        await manager.drainPending('b')

        expect(drained).toHaveLength(2)
        expect(messageIdOf(drained[0]!)).toBe('snap-stream-1-3')
        expect(drained[1]).toMatchObject({ type: 'session-updated', sessionId: 'after' })
    })

    it('a backlogged live connection holds and merges snapshots until its writes drain', async () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const received: SyncEvent[] = []
        const resolvers: Array<() => void> = []
        subscribeVisible(manager, 'slow', {
            send: (event) => {
                received.push(event)
                if (received.length <= 64) {
                    // First 64 writes stay unresolved: the connection is behind.
                    return new Promise<void>((resolve) => { resolvers.push(resolve) })
                }
                return undefined
            }
        })

        // 64 non-snapshot events pile up unresolved in flight.
        for (let i = 0; i < 64; i++) {
            manager.broadcast({ type: 'session-updated', sessionId: `bulk-${i}`, namespace: 'alpha' })
        }
        expect(received).toHaveLength(64)

        // Snapshots now arrive while the connection is behind: they must be
        // held (not written) and folded to the newest per stream.
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'a', 1))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'ab', 2))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abc', 3))
        manager.broadcast({ type: 'session-updated', sessionId: 'tail', namespace: 'alpha' })
        expect(received).toHaveLength(64)

        for (const resolve of resolvers) {
            resolve()
        }
        // The last in-flight write's completion drains the held queue.
        const deadline = Date.now() + 2_000
        while (received.length < 66 && Date.now() < deadline) {
            await new Promise((resolve) => setTimeout(resolve, 5))
        }

        expect(received).toHaveLength(66)
        expect(messageIdOf(received[64]!)).toBe('snap-stream-1-3')
        expect(received[65]).toMatchObject({ type: 'session-updated', sessionId: 'tail' })
        expect(manager.hasSubscription('slow')).toBe(true)
    })

    it('hidden connections get one marker per session instead of live snapshots', () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const hiddenReceived: SyncEvent[] = []
        const visibleReceived: SyncEvent[] = []
        subscribeVisible(manager, 'h', { visibility: 'hidden', send: (event) => { hiddenReceived.push(event) } })
        subscribeVisible(manager, 'v', { send: (event) => { visibleReceived.push(event) } })

        manager.broadcast(snapshotEvent('s1', 'stream-1', 'a', 1))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'ab', 2))
        // Same session keeps silent; a different session gets its own marker.
        manager.broadcast(snapshotEvent('s2', 'stream-2', 'x', 3))
        // Settled lines keep flowing to hidden connections untouched.
        manager.broadcast(settledEvent('s1', 'stream-1', 'final', 4))

        expect(hiddenReceived).toHaveLength(3)
        expect(hiddenReceived[0]).toMatchObject({ type: 'messages-invalidated', sessionId: 's1' })
        expect(hiddenReceived[1]).toMatchObject({ type: 'messages-invalidated', sessionId: 's2' })
        expect(messageIdOf(hiddenReceived[2]!)).toBe('snap-stream-1-4')

        // The visible sibling saw every snapshot live.
        expect(visibleReceived).toHaveLength(4)

        // Becoming visible again resumes snapshot delivery.
        tracker.setVisibility('h', 'alpha', 'visible')
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abc', 5))
        expect(hiddenReceived).toHaveLength(4)
        expect(messageIdOf(hiddenReceived[3]!)).toBe('snap-stream-1-5')

        // Hidden again starts a fresh marker budget for the session.
        tracker.setVisibility('h', 'alpha', 'hidden')
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abcd', 6))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abcde', 7))
        expect(hiddenReceived).toHaveLength(5)
        expect(hiddenReceived[4]).toMatchObject({ type: 'messages-invalidated', sessionId: 's1' })
    })

    it('a healthy visible connection still receives every snapshot live', () => {
        const manager = new SSEManager(0, new VisibilityTracker())
        const received: SyncEvent[] = []
        subscribeVisible(manager, 'fresh', { send: (event) => { received.push(event) } })

        manager.broadcast(snapshotEvent('s1', 'stream-1', 'a', 1))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'ab', 2))
        manager.broadcast(snapshotEvent('s1', 'stream-1', 'abc', 3))

        expect(received).toHaveLength(3)
        expect(received.map((event) => messageIdOf(event))).toEqual([
            'snap-stream-1-1',
            'snap-stream-1-2',
            'snap-stream-1-3'
        ])
    })
})

describe('SSEManager hold while hidden', () => {
    type Sent = { event: SyncEvent; eventId?: string }

    /** Mirrors the route: the tracker first, then the manager. */
    function report(manager: SSEManager, tracker: VisibilityTracker, id: string, state: 'visible' | 'hidden'): void {
        tracker.setVisibility(id, 'alpha', state)
        manager.noteVisibility(id, state)
    }

    function subscribe(
        manager: SSEManager,
        id: string,
        options: {
            visibility?: 'visible' | 'hidden'
            hold?: boolean
            send?: (event: SyncEvent, eventId?: string) => void | Promise<void>
            sendHeartbeat?: () => void
            close?: () => void
        } = {}
    ): Sent[] {
        const sent: Sent[] = []
        manager.subscribe({
            id,
            namespace: 'alpha',
            all: true,
            visibility: options.visibility ?? 'visible',
            hold: options.hold,
            send: options.send ?? ((event, eventId) => { sent.push({ event, eventId }) }),
            sendHeartbeat: options.sendHeartbeat ?? (() => {}),
            close: options.close
        })
        return sent
    }

    const update = (sessionId: string): SyncEvent => ({ type: 'session-updated', sessionId, namespace: 'alpha' }) as SyncEvent
    const flush = (): Promise<void> => new Promise((resolve) => setTimeout(resolve, 0))
    /** A live snapshot of one stream: every one of them is a strict subset of the next. */
    const snapshot = (n: number): SyncEvent => ({
        type: 'message-received',
        sessionId: 's1',
        namespace: 'alpha',
        message: {
            id: `snap-stream-${n}`,
            seq: n,
            localId: null,
            content: {
                role: 'agent',
                content: { type: 'codex', data: { type: 'message', message: `t${n}`, id: 'stream', streamSnapshot: true, live: true } }
            },
            createdAt: 1_700_000_000_000 + n
        }
    } as unknown as SyncEvent)
    /** What a connection was written: handshakes, and the session of every other event. */
    const nameOf = (event: SyncEvent): string => {
        if (event.type === 'connection-changed') {
            return (event.data as { status?: string } | undefined)?.status ?? 'connection-changed'
        }
        return 'sessionId' in event ? `${event.type}:${event.sessionId}` : event.type
    }
    /** A snapshot named by its stream, so two of them can be told apart. */
    const snapshotName = (event: SyncEvent): string => (event.type === 'message-received' ? `snapshot:${event.message?.id}` : nameOf(event))
    /**
     * A connection whose writes do not go through until the test lets them, one call at a
     * time — as the route's stream is: what is written first is written in the order it was
     * asked for. `calls` is that order.
     */
    function slowConnection(manager: SSEManager, id: string) {
        const calls: Array<{ name: string; done: () => void }> = []
        manager.subscribe({
            id,
            namespace: 'alpha',
            all: true,
            visibility: 'visible',
            hold: true,
            send: (event) => {
                let done: () => void = () => {}
                calls.push({ name: snapshotName(event), done: () => { done() } })
                return new Promise<void>((resolve) => { done = resolve })
            },
            sendHeartbeat: () => {}
        })
        /** Let every write through, first asked first. */
        const releaseAll = async (): Promise<void> => {
            for (let index = 0; ; index++) {
                const call = calls[index]
                if (!call) {
                    await flush()
                    if (!calls[index]) {
                        return
                    }
                    continue
                }
                call.done()
                await flush()
            }
        }
        return { calls, releaseAll }
    }

    it('writes nothing to a page that is hidden, and replays what it missed when it is back', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        let heartbeats = 0
        const sent = subscribe(manager, 'phone', { hold: true, sendHeartbeat: () => { heartbeats++ } })
        const sibling = subscribe(manager, 'other')

        manager.broadcast(update('s1'))
        expect(sent).toHaveLength(1)

        report(manager, tracker, 'phone', 'hidden')
        manager.broadcast(update('s2'))
        manager.broadcast(update('s3'))
        manager.broadcast(update('s4'))
        // The sibling is written to as before.
        expect(sibling).toHaveLength(4)
        expect(sent).toHaveLength(1)
        // Direct writes the manager makes to a connection skip it too.
        await manager.sendToast('alpha', { type: 'toast', namespace: 'alpha', data: { title: 't' } } as unknown as Extract<SyncEvent, { type: 'toast' }>)
        expect(sent).toHaveLength(1)

        report(manager, tracker, 'phone', 'visible')
        await flush()

        expect(sent.slice(1).map((item) => [item.event.type, 'sessionId' in item.event ? item.event.sessionId : null])).toEqual([
            ['connection-changed', null],
            ['session-updated', 's2'],
            ['session-updated', 's3'],
            ['session-updated', 's4']
        ])
        expect(sent[1]!.event).toMatchObject({
            type: 'connection-changed',
            data: { status: 'resumed', subscriptionId: 'phone', resume: 'ok' }
        })
        // Replayed under the ids they were broadcast with, as the sibling got them.
        expect(sent.slice(2).map((item) => item.eventId)).toEqual(sibling.slice(1, 4).map((item) => item.eventId))

        // Live again, without another handshake.
        manager.broadcast(update('s5'))
        expect(sent.slice(5).map((item) => ('sessionId' in item.event ? item.event.sessionId : null))).toEqual(['s5'])
        expect(heartbeats).toBe(0)
    })

    it('holds a page that is hidden from the start', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent = subscribe(manager, 'bg', { hold: true, visibility: 'hidden' })

        manager.broadcast(update('s1'))
        manager.broadcast(update('s2'))
        expect(sent).toHaveLength(0)

        report(manager, tracker, 'bg', 'visible')
        await flush()
        expect(sent.map((item) => (item.event.type === 'connection-changed' ? item.event.type : 'sessionId' in item.event ? item.event.sessionId : null))).toEqual([
            'connection-changed', 's1', 's2'
        ])
    })

    it('writes nothing to a page that was hidden for no event', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent = subscribe(manager, 'p', { hold: true })

        report(manager, tracker, 'p', 'hidden')
        report(manager, tracker, 'p', 'visible')
        await flush()
        expect(sent).toHaveLength(0)

        manager.broadcast(update('s1'))
        expect(sent.map((item) => item.event.type)).toEqual(['session-updated'])
    })

    it('reports a gap when the page was hidden for longer than the replay ring', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent = subscribe(manager, 'p', { hold: true })

        report(manager, tracker, 'p', 'hidden')
        for (let i = 0; i < 600; i++) {
            manager.broadcast(update(`s${i}`))
        }
        report(manager, tracker, 'p', 'visible')
        await flush()
        expect(sent).toMatchObject([{ event: { type: 'connection-changed', data: { status: 'resumed', resume: 'gap' } } }])
    })

    it('holds a page that hides again while its replay is being written', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent: Sent[] = []
        let gate: Promise<void> = Promise.resolve()
        subscribe(manager, 'p', {
            hold: true,
            send: async (event, eventId) => {
                await gate
                sent.push({ event, eventId })
            }
        })

        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        manager.broadcast(update('s3'))
        let open: () => void = () => {}
        gate = new Promise<void>((resolve) => { open = resolve })
        report(manager, tracker, 'p', 'visible')
        // The replay is stuck on its first write; this lands behind it.
        manager.broadcast(update('s4'))
        // The page hides again before the replay gets through.
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s5'))
        open()
        await flush()

        const names = sent.map((item) => (item.event.type === 'connection-changed' ? 'handshake' : 'sessionId' in item.event ? item.event.sessionId : null))
        expect(names).toEqual(['handshake', 's2', 's3', 's4'])
        // s5 arrived after the replay was done, so it is held for the next return.
        expect(sent[0]!.event).toMatchObject({ type: 'connection-changed', data: { status: 'resumed', resume: 'ok' } })

        report(manager, tracker, 'p', 'visible')
        await flush()
        expect(sent.slice(4).map((item) => (item.event.type === 'connection-changed' ? 'handshake' : 'sessionId' in item.event ? item.event.sessionId : null))).toEqual(['handshake', 's5'])
    })

    it('stays live when the page is back before its replay is done', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent: Sent[] = []
        let gate: Promise<void> = Promise.resolve()
        subscribe(manager, 'p', {
            hold: true,
            send: async (event, eventId) => {
                await gate
                sent.push({ event, eventId })
            }
        })

        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        let open: () => void = () => {}
        gate = new Promise<void>((resolve) => { open = resolve })
        report(manager, tracker, 'p', 'visible')
        report(manager, tracker, 'p', 'hidden')
        report(manager, tracker, 'p', 'visible')
        open()
        await flush()
        expect(sent.map((item) => (item.event.type === 'connection-changed' ? 'handshake' : 'sessionId' in item.event ? item.event.sessionId : null))).toEqual(['handshake', 's2'])

        manager.broadcast(update('s3'))
        await flush()
        expect(sent.map((item) => (item.event.type === 'connection-changed' ? 'handshake' : 'sessionId' in item.event ? item.event.sessionId : null))).toEqual(['handshake', 's2', 's3'])
    })

    it('catches up again when the page is back before the drain holding its first catch-up is done', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent: Sent[] = []
        let gate: Promise<void> = Promise.resolve()
        subscribe(manager, 'p', {
            hold: true,
            send: async (event, eventId) => {
                await gate
                sent.push({ event, eventId })
            }
        })

        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        let open: () => void = () => {}
        gate = new Promise<void>((resolve) => { open = resolve })
        // Back: the catch-up is queued and stuck on its first write.
        report(manager, tracker, 'p', 'visible')
        // It hides again, misses s3, and is back before one byte of the catch-up has gone out.
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s3'))
        report(manager, tracker, 'p', 'visible')
        open()
        await flush()

        // The first catch-up, then — with no further word from the page — the second.
        expect(sent.map((item) => nameOf(item.event))).toEqual(['resumed', 'session-updated:s2', 'resumed', 'session-updated:s3'])

        // Live again, straight to the page.
        manager.broadcast(update('s4'))
        await flush()
        expect(sent.slice(4).map((item) => nameOf(item.event))).toEqual(['session-updated:s4'])
    })

    it('sends no heartbeat over a catch-up, and heartbeats again once it is through', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(5, tracker, { holdMaxMs: 60_000 })
        let heartbeats = 0
        let gate: Promise<void> = Promise.resolve()
        subscribe(manager, 'p', {
            hold: true,
            sendHeartbeat: () => { heartbeats++ },
            send: async (event) => { await gate }
        })

        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        let open: () => void = () => {}
        gate = new Promise<void>((resolve) => { open = resolve })
        report(manager, tracker, 'p', 'visible')
        // The page is visible and its catch-up is stuck on a write: a heartbeat would cut into it.
        await new Promise((resolve) => setTimeout(resolve, 60))
        expect(manager.hasSubscription('p')).toBe(true)
        expect(heartbeats).toBe(0)

        open()
        await flush()
        await new Promise((resolve) => setTimeout(resolve, 40))
        expect(heartbeats).toBeGreaterThan(0)
        manager.stop()
    })

    it('drops a holding connection whose page cannot be written to any more', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        let closed = 0
        subscribe(manager, 'p', { hold: true, send: () => { throw new Error('gone') } })

        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        report(manager, tracker, 'p', 'visible')
        await flush()
        expect(manager.hasSubscription('p')).toBe(false)
        expect(tracker.isVisibleConnection('p')).toBe(false)
        expect(closed).toBe(0)
    })

    it('closes a holding connection whose replay cannot be written', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        let closed = 0
        let fail = false
        subscribe(manager, 'p', {
            hold: true,
            close: () => { closed++ },
            send: () => {
                if (fail) {
                    throw new Error('gone')
                }
            }
        })
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        fail = true
        report(manager, tracker, 'p', 'visible')
        await flush()
        expect(manager.hasSubscription('p')).toBe(false)
        expect(closed).toBe(1)
    })

    it('catches up behind the events accepted before the page hid', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const written: string[] = []
        const waiting: Array<() => void> = []
        let block = true
        subscribe(manager, 'p', {
            hold: true,
            send: async (event) => {
                if (block) {
                    await new Promise<void>((resolve) => { waiting.push(resolve) })
                }
                written.push(event.type === 'connection-changed' ? 'handshake' : 'sessionId' in event ? `${event.type}:${event.sessionId}:${(event as { message?: { id?: string } }).message?.id ?? ''}` : event.type)
            }
        })

        // 64 snapshots are in flight, each behind the one before: the manager holds the rest in the queue.
        for (let n = 1; n <= 66; n++) {
            manager.broadcast(snapshot(n))
        }
        // 67 folds on top of the queue's own fold (66 waits for it); 68 lands behind it in the queue.
        manager.broadcast(update('u1'))
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('u2'))

        report(manager, tracker, 'p', 'visible')
        // Nothing is replayed while the queue is still waiting on its first writes.
        expect(written).toHaveLength(0)

        block = false
        for (const release of waiting.splice(0)) {
            release()
        }
        await flush()

        // What was accepted before the page hid goes out first (the queue folded to its newest snapshot), then the replay.
        const names = written.map((name) => name.replace(/^message-received:s1:(snap-stream-\d+)$/, 'snapshot'))
        expect(names.slice(0, -4)).toEqual(Array(64).fill('snapshot'))
        expect(names.slice(-4)).toEqual(['snapshot', 'session-updated:u1:', 'handshake', 'session-updated:u2:'])
    })

    it('waits for a drain already running when the page is back mid-drain', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const written: string[] = []
        const waiting: Array<() => void> = []
        let block = true
        subscribe(manager, 'p', {
            hold: true,
            send: async (event) => {
                if (block) {
                    await new Promise<void>((resolve) => { waiting.push(resolve) })
                }
                written.push(nameOf(event))
            }
        })
        for (let n = 1; n <= 66; n++) {
            manager.broadcast(snapshot(n))
        }
        manager.broadcast(update('u1'))
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('held'))

        // The in-flight writes settle, the queue starts draining, and that drain is slow too.
        block = true
        for (const release of waiting.splice(0)) {
            release()
        }
        await flush()

        // The page is back while that drain is still waiting on a write.
        let drains = 0
        const drain = manager.drainPending.bind(manager)
        manager.drainPending = (id: string) => {
            drains += 1
            if (drains > 20) {
                throw new Error('drainPending is being called in a loop')
            }
            return drain(id)
        }
        report(manager, tracker, 'p', 'visible')
        expect(written).toHaveLength(64)

        block = false
        for (const release of waiting.splice(0)) {
            release()
        }
        await flush()

        // What was accepted before the page hid, then the catch-up; each written once.
        expect(written.slice(64)).toEqual(['message-received:s1', 'session-updated:u1', 'resumed', 'session-updated:held'])
        expect(drains).toBeLessThan(5)
    })

    it('catches up only after the replay a hidden page is connecting with', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sibling = subscribe(manager, 'w')
        manager.broadcast(update('s1'))
        manager.broadcast(update('s2'))
        const cursor = sibling[1]!.eventId
        manager.broadcast(update('s3'))

        const sent: Sent[] = []
        let gate: Promise<void> = Promise.resolve()
        const send = async (event: SyncEvent, eventId?: string) => {
            await gate
            sent.push({ event, eventId })
        }
        const { replay } = manager.subscribe({
            id: 'p', namespace: 'alpha', all: true, hold: true, visibility: 'hidden', resumeFrom: cursor,
            send, sendHeartbeat: () => {}
        })
        expect(replay.map((item) => nameOf(item.event))).toEqual(['session-updated:s3'])

        // What the route does: handshake, the replay, then the drain. Stuck on its first write.
        let open: () => void = () => {}
        gate = new Promise<void>((resolve) => { open = resolve })
        const route = (async () => {
            await send({ type: 'connection-changed', data: { status: 'connected', subscriptionId: 'p', resume: 'ok' } } as SyncEvent)
            for (const item of replay) {
                await send(item.event, item.eventId)
            }
            await manager.drainPending('p')
        })()
        manager.broadcast(update('s4'))
        report(manager, tracker, 'p', 'visible')
        open()
        await route
        await flush()

        // The replay first, the catch-up after it: never the other way round.
        expect(sent.map((item) => nameOf(item.event))).toEqual(['connected', 'session-updated:s3', 'resumed', 'session-updated:s4'])
    })

    it('lets go of a page that never came back', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(5, tracker, { holdMaxMs: 40 })
        let closed = 0
        let hiddenHeartbeats = 0
        let awakeHeartbeats = 0
        let plainHiddenHeartbeats = 0
        subscribe(manager, 'gone', { visibility: 'hidden', hold: true, sendHeartbeat: () => { hiddenHeartbeats++ }, close: () => { closed++ } })
        subscribe(manager, 'awake', { hold: true, sendHeartbeat: () => { awakeHeartbeats++ }, close: () => { closed++ } })
        // A connection that did not ask to be held keeps its heartbeat while hidden.
        subscribe(manager, 'plain', { visibility: 'hidden', sendHeartbeat: () => { plainHiddenHeartbeats++ }, close: () => { closed++ } })

        await new Promise((resolve) => setTimeout(resolve, 160))

        expect(manager.hasSubscription('gone')).toBe(false)
        expect(closed).toBe(1)
        expect(hiddenHeartbeats).toBe(0)
        expect(manager.hasSubscription('awake')).toBe(true)
        expect(awakeHeartbeats).toBeGreaterThan(0)
        expect(manager.hasSubscription('plain')).toBe(true)
        expect(plainHiddenHeartbeats).toBeGreaterThan(0)
        manager.stop()
    })

    it('lets go of a page that hid in the middle of its catch-up and never came back', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(5, tracker, { holdMaxMs: 40 })
        let closed = 0
        let gate: Promise<void> = Promise.resolve()
        subscribe(manager, 'p', {
            hold: true,
            close: () => { closed++ },
            send: async () => {
                await gate
            }
        })
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('s2'))
        // Back: the catch-up starts and sticks on its first write.
        let open: () => void = () => {}
        gate = new Promise<void>((resolve) => { open = resolve })
        report(manager, tracker, 'p', 'visible')
        report(manager, tracker, 'p', 'hidden')

        await new Promise((resolve) => setTimeout(resolve, 160))
        expect(manager.hasSubscription('p')).toBe(false)
        expect(closed).toBe(1)
        open()
        manager.stop()
    })

    it('keeps what arrives after the page is back behind its catch-up, with a backlog still going out', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const { calls, releaseAll } = slowConnection(manager, 'p')
        // A backlog the page had accepted before it hid: 64 snapshots asked for, two and an update queued.
        for (let n = 1; n <= 66; n++) {
            manager.broadcast(snapshot(n))
        }
        manager.broadcast(update('u1'))
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('held'))

        report(manager, tracker, 'p', 'visible')
        // Live again, while that backlog is still going out.
        manager.broadcast(update('late'))
        await releaseAll()

        const names = calls.map((call) => call.name)
        expect(names.slice(0, 64).every((name) => name.startsWith('snapshot:'))).toBe(true)
        // What the page had accepted, then what it missed while hidden, then what came after it was back. Each once.
        expect(names.slice(64)).toEqual(['snapshot:snap-stream-66', 'session-updated:u1', 'resumed', 'session-updated:held', 'session-updated:late'])
    })

    it('keeps a catch-up ahead of live traffic while writes from before the page hid are still going out', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const { calls, releaseAll } = slowConnection(manager, 'p')
        manager.broadcast(update('a1'))
        manager.broadcast(update('a2'))
        manager.broadcast(update('a3'))
        report(manager, tracker, 'p', 'hidden')
        manager.broadcast(update('held1'))
        manager.broadcast(update('held2'))

        // Back before the three writes above have gone through.
        report(manager, tracker, 'p', 'visible')
        manager.broadcast(update('live1'))
        manager.broadcast(update('live2'))
        await releaseAll()

        // Older than the hide, the catch-up, then live traffic: nothing slips in beside the replay.
        expect(calls.map((call) => call.name)).toEqual([
            'session-updated:a1',
            'session-updated:a2',
            'session-updated:a3',
            'resumed',
            'session-updated:held1',
            'session-updated:held2',
            'session-updated:live1',
            'session-updated:live2'
        ])
        manager.broadcast(update('after'))
        expect(calls.slice(-1).map((call) => call.name)).toEqual(['session-updated:after'])
    })

    it('leaves a connection that did not ask to be held alone', async () => {
        const tracker = new VisibilityTracker()
        const manager = new SSEManager(0, tracker)
        const sent = subscribe(manager, 'plain', { visibility: 'hidden' })

        report(manager, tracker, 'plain', 'hidden')
        manager.broadcast(update('s2'))
        report(manager, tracker, 'plain', 'visible')
        await flush()
        // s2 live, and no handshake: the page never missed anything.
        expect(sent.map((item) => item.event.type)).toEqual(['session-updated'])
    })
})
