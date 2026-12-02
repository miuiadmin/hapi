import { createHash, randomUUID } from 'node:crypto'
import { getLiveReasoningStreamId, getTextLiveStreamId } from '@hapi/protocol/messages'
import type { SyncEvent } from '../sync/syncEngine'
import type { VisibilityState } from '../visibility/visibilityTracker'
import type { VisibilityTracker } from '../visibility/visibilityTracker'

export type SSESubscription = {
    id: string
    namespace: string
    all: boolean
    sessionId: string | null
    machineId: string | null
}

type SSEConnection = SSESubscription & {
    send: (event: SyncEvent, eventId?: string, serializedEvent?: string) => void | Promise<void>
    sendHeartbeat: () => void | Promise<void>
    close?: () => void
    inflight: number
    inflightBytes: number
    pendingBytes: number
    /**
     * Non-null while events must be queued instead of written directly:
     * either a resumed connection is still writing its replay (live
     * broadcasts land here so replayed events keep their original order), a
     * live connection fell behind (`inflight` above the hold threshold) and
     * further events are held so same-stream snapshots can merge, or the page
     * is being caught up after being hidden. `drainPending` flushes and
     * clears it.
     *
     * A catch-up goes onto this queue, behind what the page had already
     * accepted. What a page gets in order is either written to it directly
     * or goes through this one queue, so a catch-up can neither overtake
     * what is still going out nor be interleaved with by live traffic.
     */
    pending: Array<{ event: SyncEvent; eventId: string; serialized: string }> | null
    /** Last visibility observed for this connection (lazily refreshed on snapshot broadcasts). */
    visible: boolean
    /** Sessions already sent a hidden-marker this hidden period. */
    invalidatedWhileHidden: Set<string>
    /**
     * Opted in to `hold`: while its page is hidden nothing at all is written
     * to this connection (no events, no heartbeats) and what it missed is
     * replayed on the same connection when the page is visible again.
     */
    hold: boolean
    /** Seq of the last event that reached the page before it went hidden; null while live. */
    heldFromSeq: number | null
    /**
     * A replay is on its way to the page — the one the caller writes after
     * `subscribe`, or a catch-up on this connection's queue — or the events
     * queued behind it are still going out. A page that hides and reports
     * itself visible again meanwhile is caught up only once that is done.
     */
    catchingUp: boolean
    /** Resolves when the `drainPending` already running for this connection is done. */
    drained: Promise<void> | null
    /** When the page last went hidden, by its report or by the first event held for it. */
    hiddenSince: number
}

/**
 * A holding connection whose page never came back is ended after this long.
 * Nothing else would ever notice it is gone: a page that is not there to read
 * gets no heartbeat whose loss could betray a dead socket.
 */
const HOLD_MAX_MS = 6 * 60 * 60 * 1000

export type SSEResumeResult = {
    /** 'ok': `replay` holds every missed event; client may skip its resync. */
    resume: 'ok' | 'gap'
    replay: Array<{ event: SyncEvent; eventId: string; serialized: string }>
}

/** How many broadcast events are kept for reconnect replay. */
const EVENT_BUFFER_CAPACITY = 512
/**
 * Byte budget for the replay buffer (sum of JSON-encoded events). Bounds
 * memory when large message payloads flow; evicting early just means older
 * cursors resync via REST like they always did.
 */
const EVENT_BUFFER_MAX_BYTES = 2 * 1024 * 1024
/**
 * Gap #4 fix: message-received events carry full message content and can
 * consume the entire replay ring during streaming bursts (one chatty session
 * evicts every other session's lifecycle events). Reserve at most half the
 * byte budget for message events; once the cap is hit, subsequent
 * message-received events are recorded as lightweight messages-invalidated
 * markers instead. A reconnecting client that replays a marker does a
 * targeted message refetch — far cheaper than the full REST resync a 'gap'
 * verdict triggers.
 */
const MESSAGE_EVENT_MAX_BYTES = EVENT_BUFFER_MAX_BYTES / 2

/**
 * Once a connection's pending queue grows past this many events (or bytes),
 * superseded live-stream snapshots in it are folded away: same streamId keeps
 * only the newest snapshot. Bounds a replay- or backlog-blocked connection's
 * memory and write volume during streaming bursts.
 */
const PENDING_COMPACT_MIN_EVENTS = 64
const PENDING_COMPACT_MIN_BYTES = 256 * 1024

/**
 * Identity of the live stream a message-received event snapshots, or null for
 * every other event. Streaming agents re-send the whole growing buffer under
 * a stable stream id every few hundred milliseconds; every snapshot but the
 * newest of a stream is dead weight on any path that can skip it (replay and
 * backlogged delivery) because a newer snapshot is a strict superset.
 */
function liveSnapshotStreamKey(event: SyncEvent): string | null {
    if (event.type !== 'message-received') {
        return null
    }
    const content = event.message?.content
    const textStreamId = getTextLiveStreamId(content)
    if (textStreamId !== null) {
        return `${event.sessionId}\u0000text\u0000${textStreamId}`
    }
    const reasoningStreamId = getLiveReasoningStreamId(content)
    if (reasoningStreamId !== null) {
        return `${event.sessionId}\u0000reasoning\u0000${reasoningStreamId}`
    }
    return null
}

/** Drop superseded live-stream snapshots from a batch, keeping the newest per stream. */
function foldSnapshotBatch<T extends { event: SyncEvent }>(items: T[]): T[] {
    if (items.length < 2) {
        return items
    }
    const newestPerStream = new Map<string, number>()
    for (let i = 0; i < items.length; i++) {
        const key = liveSnapshotStreamKey(items[i]!.event)
        if (key !== null) {
            newestPerStream.set(key, i)
        }
    }
    if (newestPerStream.size === 0) {
        return items
    }
    let dropped = false
    const kept = items.filter((item, index) => {
        const key = liveSnapshotStreamKey(item.event)
        if (key === null || newestPerStream.get(key) === index) {
            return true
        }
        dropped = true
        return false
    })
    return dropped ? kept : items
}

export class SSEManager {
    private readonly connections: Map<string, SSEConnection> = new Map()
    private heartbeatTimer: NodeJS.Timeout | null = null
    private readonly heartbeatMs: number
    private readonly visibilityTracker: VisibilityTracker
    private readonly holdMaxMs: number
    /**
     * Replay ring buffer. Event ids are `${epoch}:${seq}:${nsTag}`: the epoch
     * is per-process so a cursor from before a hub restart can never match a
     * fresh buffer, seq grows monotonically within the process, and nsTag
     * binds the cursor to the namespace it was issued under - a client whose
     * token swap changed its namespace must NOT resume from the old cursor
     * (its verdict would skip the resync the new namespace needs), even
     * though replay filtering alone would never leak foreign events.
     */
    private readonly epoch = randomUUID().slice(0, 8)
    private nextSeq = 1
    private readonly eventBuffer: Array<{ seq: number; event: SyncEvent; serialized: string; bytes: number }> = []
    private eventBufferBytes = 0
    /** Running byte total of message-received entries currently in the ring. */
    private messageEventBytes = 0
    private readonly namespaceTags = new Map<string, string>()

    constructor(
        heartbeatMs = 30_000,
        visibilityTracker: VisibilityTracker,
        options: { holdMaxMs?: number } = {}
    ) {
        this.heartbeatMs = heartbeatMs
        this.visibilityTracker = visibilityTracker
        this.holdMaxMs = options.holdMaxMs ?? HOLD_MAX_MS
    }

    subscribe(options: {
        id: string
        namespace: string
        all?: boolean
        sessionId?: string | null
        machineId?: string | null
        visibility?: VisibilityState
        /**
         * Hold this connection while its page is hidden. A phone that has put
         * its browser away stops acknowledging what is sent to it; whatever
         * the hub writes to it then waits in the socket, unacknowledged, and
         * the page's first request on waking queues behind it. A holding
         * connection is written to nothing until the page reports that it is
         * visible again (see `noteVisibility`).
         */
        hold?: boolean
        /** Last event id the client saw; enables replay instead of resync. */
        resumeFrom?: string | null
        send: (event: SyncEvent, eventId?: string, serializedEvent?: string) => void | Promise<void>
        sendHeartbeat: () => void | Promise<void>
        close?: () => void
    }): SSESubscription & SSEResumeResult {
        const subscription: SSEConnection = {
            id: options.id,
            namespace: options.namespace,
            all: Boolean(options.all),
            sessionId: options.sessionId ?? null,
            machineId: options.machineId ?? null,
            send: options.send,
            sendHeartbeat: options.sendHeartbeat,
            close: options.close,
            inflight: 0,
            inflightBytes: 0,
            pendingBytes: 0,
            pending: null,
            visible: options.visibility === 'visible',
            invalidatedWhileHidden: new Set(),
            hold: Boolean(options.hold),
            heldFromSeq: null,
            catchingUp: false,
            drained: null,
            hiddenSince: 0
        }
        if (subscription.hold && !subscription.visible) {
            this.startHolding(subscription)
        }

        const { resume, replay } = this.resolveResume(subscription, options.resumeFrom ?? null)
        if (replay.length > 0) {
            // Live broadcasts must not overtake the replay the caller is about
            // to write; queue them until drainPending. A page that is hidden
            // stays in this state until that drain too: back before it, and
            // its catch-up would overtake the replay.
            subscription.pending = []
            subscription.catchingUp = true
        }

        this.connections.set(subscription.id, subscription)
        this.visibilityTracker.registerConnection(
            subscription.id,
            subscription.namespace,
            options.visibility ?? 'hidden'
        )
        this.ensureHeartbeat()
        return {
            id: subscription.id,
            namespace: subscription.namespace,
            all: subscription.all,
            sessionId: subscription.sessionId,
            machineId: subscription.machineId,
            resume,
            replay
        }
    }

    /**
     * Flush events queued while the caller was writing a replay (or while the
     * connection was held back as a laggard), then switch the connection to
     * direct delivery. Must be awaited after the replay has been written; a
     * no-op for connections that never queued. Each batch folds superseded
     * same-stream snapshots before it goes on the wire.
     *
     * Called while a drain is already running, it returns once that one is
     * done: the running drain takes whatever is queued in the meantime.
     */
    async drainPending(id: string): Promise<void> {
        const connection = this.connections.get(id)
        if (!connection) {
            return
        }
        if (connection.drained) {
            await connection.drained
            return
        }
        let release!: () => void
        connection.drained = new Promise<void>((resolve) => {
            release = resolve
        })
        let settle = false
        try {
            while (connection.pending) {
                const batch = foldSnapshotBatch(connection.pending.splice(0))
                connection.pendingBytes = 0
                if (batch.length === 0) {
                    // No await between this check and the assignment, so no
                    // broadcast can slip into the queue and be dropped.
                    connection.pending = null
                    break
                }
                for (const item of batch) {
                    try {
                        await connection.send(item.event, item.eventId, item.serialized)
                    } catch {
                        this.unsubscribe(connection.id)
                        connection.close?.()
                        return
                    }
                }
            }
            settle = connection.catchingUp
        } finally {
            connection.drained = null
            release()
        }
        // Settled only once no drain is running any more: a page that hid and
        // came back in the meantime is caught up by a drain of its own.
        if (settle) {
            this.replaySettled(connection)
        }
    }

    private namespaceTag(namespace: string): string {
        const cached = this.namespaceTags.get(namespace)
        if (cached) {
            return cached
        }
        const tag = createHash('sha256').update(`${this.epoch}|${namespace}`).digest('hex').slice(0, 8)
        this.namespaceTags.set(namespace, tag)
        return tag
    }

    private eventIdFor(seq: number, namespace: string): string {
        return `${this.epoch}:${seq}:${this.namespaceTag(namespace)}`
    }

    private resolveResume(connection: SSEConnection, resumeFrom: string | null): SSEResumeResult {
        if (!resumeFrom) {
            return { resume: 'gap', replay: [] }
        }
        const parts = resumeFrom.split(':')
        if (parts.length !== 3 || parts[0] !== this.epoch) {
            return { resume: 'gap', replay: [] }
        }
        if (parts[2] !== this.namespaceTag(connection.namespace)) {
            // Cursor was issued under a different namespace (token swap on the
            // same hub): its position says nothing about what THIS namespace
            // has missed, so force the full resync.
            return { resume: 'gap', replay: [] }
        }
        const seq = Number(parts[1])
        if (!Number.isSafeInteger(seq) || seq < 1 || seq >= this.nextSeq) {
            return { resume: 'gap', replay: [] }
        }
        return this.replayAfter(connection, seq)
    }

    /**
     * Everything this connection is sent to that was recorded after `seq`, or
     * a gap when some of it was evicted from the ring. `seq` 0 asks for all
     * of it (a page hidden before the first event).
     */
    private replayAfter(connection: SSEConnection, seq: number): SSEResumeResult {
        if (seq >= this.nextSeq - 1) {
            return { resume: 'ok', replay: [] }
        }
        const oldestBuffered = this.eventBuffer[0]?.seq ?? this.nextSeq
        if (seq < oldestBuffered - 1) {
            // Events between the cursor and the buffer were evicted.
            return { resume: 'gap', replay: [] }
        }
        const replay: Array<{ event: SyncEvent; eventId: string; serialized: string }> = []
        // Replay folding: a reconnecting client that missed a streaming burst
        // does not need every intermediate snapshot of a stream — the newest
        // one is a strict superset of the older ones and the client collapses
        // rows by stream id anyway. Keep the newest per stream; the cursor
        // boundary above is computed from the untouched ring, so folding can
        // never turn an 'ok' into a silent gap (evicted events still force
        // the REST resync exactly as before).
        const supersededSlots = new Set<number>()
        const newestSnapshotSlot = new Map<string, number>()
        for (const entry of this.eventBuffer) {
            if (entry.seq > seq && this.shouldSend(connection, entry.event)) {
                const snapshotKey = liveSnapshotStreamKey(entry.event)
                if (snapshotKey !== null) {
                    const previousSlot = newestSnapshotSlot.get(snapshotKey)
                    if (previousSlot !== undefined) {
                        supersededSlots.add(previousSlot)
                    }
                    newestSnapshotSlot.set(snapshotKey, replay.length)
                }
                replay.push({
                    event: entry.event,
                    eventId: this.eventIdFor(entry.seq, connection.namespace),
                    serialized: entry.serialized
                })
            }
        }
        if (supersededSlots.size > 0) {
            return {
                resume: 'ok',
                replay: replay.filter((_item, index) => !supersededSlots.has(index))
            }
        }
        return { resume: 'ok', replay }
    }

    private recordEvent(event: SyncEvent, serialized: string): number {
        const seq = this.nextSeq++
        let ringEvent = event
        let ringSerialized = serialized
        if (event.type === 'message-received') {
            if (this.messageEventBytes + serialized.length > MESSAGE_EVENT_MAX_BYTES) {
                // Message events consumed their byte budget share (streaming
                // burst). Record a lightweight marker so other sessions'
                // lifecycle events survive in the replay ring; a reconnecting
                // client does a targeted message refetch for the marker.
                ringEvent = {
                    type: 'messages-invalidated' as const,
                    sessionId: event.sessionId,
                    namespace: event.namespace
                }
                ringSerialized = JSON.stringify(ringEvent)
            }
        }
        const bytes = ringSerialized.length
        this.eventBuffer.push({ seq, event: ringEvent, serialized: ringSerialized, bytes })

        this.eventBufferBytes += bytes
        if (ringEvent.type === 'message-received') {
            this.messageEventBytes += bytes
        }
        while (
            this.eventBuffer.length > EVENT_BUFFER_CAPACITY
            || (this.eventBufferBytes > EVENT_BUFFER_MAX_BYTES && this.eventBuffer.length > 1)
        ) {
            const evicted = this.eventBuffer.shift()
            if (evicted) {
                this.eventBufferBytes -= evicted.bytes
                if (evicted.event.type === 'message-received') {
                    this.messageEventBytes -= evicted.bytes
                }
            }
        }
        return seq
    }

    unsubscribe(id: string): void {
        this.connections.delete(id)
        this.visibilityTracker.removeConnection(id)
        if (this.connections.size === 0) {
            this.stopHeartbeat()
        }
    }

    hasSubscription(id: string): boolean {
        return this.connections.has(id)
    }

    /**
     * A holding connection's page reported its visibility. Hidden: from this
     * moment nothing is written to it. Visible again: what it missed is
     * replayed to it on the same connection — a `connection-changed` handshake
     * with its verdict (`status: 'resumed'`), then the events — and live
     * traffic follows. Any other connection is left alone.
     *
     * Nothing here waits on a promise to move again. A page that is back
     * while its own queue is still going out is caught up by the drain that
     * is already running: what it missed joins the back of that queue.
     */
    noteVisibility(id: string, state: VisibilityState): void {
        const connection = this.connections.get(id)
        if (!connection || !connection.hold) {
            return
        }
        if (state === 'hidden') {
            if (connection.heldFromSeq === null) {
                this.startHolding(connection)
            }
            return
        }
        if (connection.heldFromSeq === null || connection.catchingUp) {
            return
        }
        this.catchUp(connection)
    }

    /** From now on nothing is written to this connection until its page is visible again. */
    private startHolding(connection: SSEConnection, lastReachedSeq = this.nextSeq - 1): void {
        connection.heldFromSeq = lastReachedSeq
        connection.hiddenSince = Date.now()
    }

    /**
     * Queue what a page missed while it was hidden, behind whatever it had
     * already accepted: a `connection-changed` handshake with the verdict,
     * then the missed events. Until the queue has gone out the connection is
     * `catchingUp`, so live traffic queues behind it and no heartbeat cuts in.
     */
    private catchUp(connection: SSEConnection): void {
        const heldFrom = connection.heldFromSeq
        if (heldFrom === null || heldFrom >= this.nextSeq - 1) {
            // Nothing was missed: there is nothing to say either.
            connection.heldFromSeq = null
            return
        }
        connection.heldFromSeq = null
        const { resume, replay } = this.replayAfter(connection, heldFrom)
        const handshake: SyncEvent = {
            type: 'connection-changed',
            data: { status: 'resumed', subscriptionId: connection.id, resume }
        }
        const handshakeSerialized = JSON.stringify(handshake)
        connection.pending ??= []
        // The handshake is not an event from the ring and moves no cursor.
        connection.pending.push({ event: handshake, eventId: '', serialized: handshakeSerialized }, ...replay)
        connection.pendingBytes += (handshakeSerialized.length + replay.reduce((sum, item) => sum + item.serialized.length, 0)) * 2
        connection.catchingUp = true
        void this.drainPending(connection.id)
    }

    /**
     * The queue has gone out (`drainPending`, once it has emptied it) and
     * held a replay. A page that is hidden is held from here on; one that hid
     * and came back meanwhile is caught up on what was held for it since.
     */
    private replaySettled(connection: SSEConnection): void {
        if (this.connections.get(connection.id) !== connection) {
            return
        }
        // No await from here on: nothing can land between the check and what follows.
        connection.catchingUp = false
        if (!this.refreshVisibility(connection)) {
            if (connection.heldFromSeq === null) {
                this.startHolding(connection)
            }
            return
        }
        if (connection.heldFromSeq !== null) {
            this.catchUp(connection)
        }
    }

    async sendToast(namespace: string, event: Extract<SyncEvent, { type: 'toast' }>): Promise<number> {
        let serialized: string | undefined
        const deliveries: Array<Promise<{ id: string; ok: boolean }>> = []
        for (const connection of this.connections.values()) {
            if (connection.namespace !== namespace) {
                continue
            }
            if (!this.visibilityTracker.isVisibleConnection(connection.id)) {
                continue
            }

            serialized ??= JSON.stringify(event)
            deliveries.push(
                Promise.resolve(connection.send(event, undefined, serialized))
                    .then(() => ({ id: connection.id, ok: true }))
                    .catch(() => ({ id: connection.id, ok: false }))
            )
        }

        if (deliveries.length === 0) {
            return 0
        }

        const results = await Promise.all(deliveries)
        let successCount = 0
        for (const result of results) {
            if (result.ok) {
                successCount += 1
                continue
            }
            this.unsubscribe(result.id)
        }

        return successCount
    }

    broadcast(event: SyncEvent): void {
        const serialized = JSON.stringify(event)
        const seq = this.recordEvent(event, serialized)
        const eventBytes = serialized.length * 2
        // Computed once per broadcast: the live stream this event snapshots,
        // if any. Drives the hidden-connection and laggard policies below.
        const snapshotKey = liveSnapshotStreamKey(event)
        let hiddenMarker: SyncEvent | null = null
        let hiddenMarkerSerialized = ''
        for (const connection of this.connections.values()) {
            if (connection.hold && !this.refreshVisibility(connection)) {
                // Held. Nothing goes to a page that is not looking: the event
                // stays in the replay ring for when the page comes back.
                if (connection.heldFromSeq === null) {
                    this.startHolding(connection, seq - 1)
                }
                continue
            }
            if (!this.shouldSend(connection, event)) {
                continue
            }

            // The id is per-connection: same epoch and seq, but tagged with
            // the receiving namespace so the cursor stays bound to it.
            const eventId = this.eventIdFor(seq, connection.namespace)

            if (event.type === 'message-received' && snapshotKey !== null && !this.refreshVisibility(connection)) {
                // Hidden connections get no live snapshots — nobody is
                // watching. One lightweight messages-invalidated marker per
                // session per hidden period tells the client its window went
                // stale (targeted refetch); the client's own visibility
                // resync closes the gap when the tab comes back, and settled
                // lines keep flowing as regular message-received events.
                if (connection.invalidatedWhileHidden.has(event.sessionId)) {
                    continue
                }
                connection.invalidatedWhileHidden.add(event.sessionId)
                if (hiddenMarker === null) {
                    hiddenMarker = {
                        type: 'messages-invalidated',
                        sessionId: event.sessionId,
                        namespace: event.namespace
                    }
                    hiddenMarkerSerialized = JSON.stringify(hiddenMarker)
                }
                this.deliverTo(
                    connection,
                    hiddenMarker,
                    eventId,
                    hiddenMarkerSerialized,
                    hiddenMarkerSerialized.length * 2
                )
                continue
            }

            // Laggard live connection: earlier writes are still unresolved, so
            // this snapshot would pile onto a backlog. Hold this and further
            // events in the pending queue (order-preserving) where same-stream
            // snapshots can merge instead of amplifying; the last in-flight
            // write's completion drains the queue.
            if (
                snapshotKey !== null
                && connection.pending === null
                && (connection.inflight >= PENDING_COMPACT_MIN_EVENTS
                    || connection.inflightBytes >= PENDING_COMPACT_MIN_BYTES)
            ) {
                connection.pending = []
            }

            this.deliverTo(connection, event, eventId, serialized, eventBytes)
        }
    }

    /**
     * Route one event to a connection: onto its pending queue while one is
     * active (replay or laggard hold, with backpressure compaction), else as
     * a direct write tracked against the in-flight caps.
     */
    private deliverTo(
        connection: SSEConnection,
        event: SyncEvent,
        eventId: string,
        serialized: string,
        eventBytes: number
    ): void {
        if (connection.pending) {
            if (connection.pending.length >= 4096 || connection.pendingBytes + eventBytes > 8 * 1024 * 1024) {
                this.unsubscribe(connection.id)
                connection.close?.()
                return
            }
            connection.pending.push({ event, eventId, serialized })
            connection.pendingBytes += eventBytes
            if (
                connection.pending.length >= PENDING_COMPACT_MIN_EVENTS
                || connection.pendingBytes >= PENDING_COMPACT_MIN_BYTES
            ) {
                this.compactPending(connection)
            }
            return
        }

        if (connection.inflight >= 4096 || connection.inflightBytes + eventBytes > 8 * 1024 * 1024) {
            this.unsubscribe(connection.id)
            connection.close?.()
            return
        }
        try {
            const result = connection.send(event, eventId, serialized)
            if (result) {
                connection.inflight++
                connection.inflightBytes += eventBytes
                void Promise.resolve(result).catch(() => {
                    this.unsubscribe(connection.id)
                    connection.close?.()
                }).finally(() => {
                    connection.inflight--
                    connection.inflightBytes -= eventBytes
                    // A laggard hold opened while writes were outstanding:
                    // the queue drains once the last one settles.
                    if (connection.inflight === 0 && connection.pending && connection.pending.length > 0) {
                        void this.drainPending(connection.id)
                    }
                })
            }
        } catch {
            this.unsubscribe(connection.id)
            connection.close?.()
        }
    }

    /** Fold superseded same-stream snapshots in a backlogged connection's pending queue. */
    private compactPending(connection: SSEConnection): void {
        const pending = connection.pending
        if (!pending || pending.length < 2) {
            return
        }
        const compacted = foldSnapshotBatch(pending)
        if (compacted === pending) {
            return
        }
        let bytesAfter = 0
        for (const item of compacted) {
            bytesAfter += item.serialized.length * 2
        }
        connection.pending = compacted
        connection.pendingBytes = bytesAfter
    }

    /**
     * Lazily sync the connection's cached visibility with the tracker. A
     * transition (either direction) starts a fresh hidden-marker budget: one
     * messages-invalidated per session per hidden period.
     */
    private refreshVisibility(connection: SSEConnection): boolean {
        const visible = this.visibilityTracker.isVisibleConnection(connection.id)
        if (visible !== connection.visible) {
            connection.visible = visible
            connection.invalidatedWhileHidden.clear()
        }
        return visible
    }

    stop(): void {
        this.stopHeartbeat()
        for (const id of this.connections.keys()) {
            this.visibilityTracker.removeConnection(id)
        }
        this.connections.clear()
    }

    private ensureHeartbeat(): void {
        if (this.heartbeatTimer || this.heartbeatMs <= 0) {
            return
        }

        this.heartbeatTimer = setInterval(() => {
            const now = Date.now()
            for (const connection of this.connections.values()) {
                if (connection.hold) {
                    const visible = this.refreshVisibility(connection)
                    if (!visible && now - connection.hiddenSince >= this.holdMaxMs) {
                        // The page went hidden too long ago to still be coming back.
                        this.unsubscribe(connection.id)
                        connection.close?.()
                        continue
                    }
                    if (connection.catchingUp) {
                        continue
                    }
                    if (!visible) {
                        // Held: no heartbeat.
                        if (connection.heldFromSeq === null) {
                            this.startHolding(connection)
                        }
                        continue
                    }
                }
                void Promise.resolve(connection.sendHeartbeat()).catch(() => {
                    this.unsubscribe(connection.id)
                })
            }
        }, this.heartbeatMs)
    }

    private stopHeartbeat(): void {
        if (!this.heartbeatTimer) {
            return
        }

        clearInterval(this.heartbeatTimer)
        this.heartbeatTimer = null
    }

    private shouldSend(connection: SSEConnection, event: SyncEvent): boolean {
        if (event.type !== 'connection-changed') {
            const eventNamespace = event.namespace
            if (!eventNamespace || eventNamespace !== connection.namespace) {
                return false
            }
        }

        if (event.type === 'message-received' || event.type === 'scheduled-matured') {
            return connection.all || connection.sessionId === event.sessionId
        }

        if (event.type === 'connection-changed') {
            return true
        }

        if (connection.all) {
            return true
        }

        if ('sessionId' in event && connection.sessionId === event.sessionId) {
            return true
        }

        if ('machineId' in event && connection.machineId === event.machineId) {
            return true
        }

        return false
    }
}
