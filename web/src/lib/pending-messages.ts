import type { DecryptedMessage } from '@/types/api'
import { isQueuedForInvocation } from '@/lib/messages'
import { isSendAborted } from '@/lib/abortedSends'
import { failedSends, sendOrderRank, type SendLine } from '@/lib/sendOutbox'

/**
 * Orders queued messages so the list reads top-down as a single timeline:
 *   1. Immediate-queued messages first, in the order the agent will take them.
 *   2. Scheduled messages after, ordered by their fire time (soonest first).
 *
 * Without this the list follows insertion order, which mixes immediate and
 * scheduled rows arbitrarily and makes the "what fires next" question
 * harder to answer at a glance.
 *
 * Given the session, the messages still on this device are ordered as this device
 * will post them (see `compareTurnOrder`).
 */
export function sortQueuedMessages(msgs: DecryptedMessage[], sessionId?: string): DecryptedMessage[] {
    const line = sessionId === undefined ? undefined : { rank: sendOrderRank(sessionId), failed: failedSends(sessionId) }
    return [...msgs].sort((a, b) => {
        const aSched = a.scheduledAt != null
        const bSched = b.scheduledAt != null
        if (aSched !== bSched) return aSched ? 1 : -1
        // Both scheduledAt values are non-null here (aSched && bSched is true above).
        if (aSched && bSched) return a.scheduledAt! - b.scheduledAt!
        return compareTurnOrder(a, b, line)
    })
}

/** A message the hub has answered but not yet echoed: ahead of every send of this device still on its way, whenever it was typed. */
const ANSWERED = -1
/** A send that failed and has not been said again since: behind everything, which is where it will be posted from. */
const NOT_ON_ITS_WAY = Number.MAX_SAFE_INTEGER

/** Where a message still without a sequence number stands in the line this device posts from; smaller is earlier. */
function placeInLine(localId: string | null | undefined, line: SendLine | undefined): number {
    // Asked without the session, nothing knows of the line: one place for all, and creation time decides.
    if (!line) return 0
    if (!localId || line.failed.has(localId)) return NOT_ON_ITS_WAY
    return line.rank.get(localId) ?? ANSWERED
}

/**
 * The order the agent takes waiting messages in: the order they reached the hub.
 *
 * A row the hub has carries the sequence number it was given there. One still on this device has
 * none, and comes after them whatever the clocks say: it was typed behind the others. By creation
 * time alone a later one would jump the queue: the first message's request can still be on its
 * way when the second is typed, and the hub stamps the first with the later time.
 *
 * Among the ones still here the order is the line this device posts them in, read from the outbox
 * (`sendOrderRank`, `failedSends`), not creation time:
 *
 *  - answered by the hub, echo not yet landed (no entry): first, by creation time among themselves.
 *    The hub took them before anything still waiting here, and their sequence numbers are a moment away.
 *  - on their way, queued on this device or in flight (an entry): by their place in the outbox.
 *  - failed and not said again since (a retry about to be dispatched): last. A failed message retried
 *    goes out again behind what was typed since, and keeps the time it was first sent at.
 *
 * Rows of none of these kinds, as in a test, fall back to creation time.
 */
function compareTurnOrder(
    a: DecryptedMessage,
    b: DecryptedMessage,
    line?: SendLine,
): number {
    const aSeq = a.seq ?? null
    const bSeq = b.seq ?? null
    if (aSeq !== null && bSeq !== null) return aSeq !== bSeq ? aSeq - bSeq : (a.createdAt ?? 0) - (b.createdAt ?? 0)
    if (aSeq !== bSeq) return aSeq === null ? 1 : -1
    const place = placeInLine(a.localId, line) - placeInLine(b.localId, line)
    if (place !== 0) return place
    return (a.createdAt ?? 0) - (b.createdAt ?? 0)
}

/**
 * A queued row whose time has not come yet: it has not been sent.
 */
export function isScheduledForLater(msg: DecryptedMessage, now: number): boolean {
    return isQueuedForInvocation(msg) && msg.scheduledAt != null && msg.scheduledAt > now
}

/**
 * A queued row the pending panel holds on to: due at a time still ahead, not
 * dismissed, and not a send the user cancelled while it was in flight.
 */
export function isParkedScheduled(msg: DecryptedMessage, now: number, sessionId: string): boolean {
    return isScheduledForLater(msg, now) && !msg.queueDismissed && !isSendAborted(sessionId, msg.localId)
}

/**
 * A queued row that is waiting for the agent: sent now or at a time that has passed, not
 * dismissed, and not a send the user cancelled while it was in flight. Every one of them is drawn
 * in the thread (PendingUserMessages), in the order the agent takes them, whatever the agent is
 * doing meanwhile.
 */
export function isWaitingForAgent(msg: DecryptedMessage, now: number, sessionId: string): boolean {
    return isQueuedForInvocation(msg)
        && !isScheduledForLater(msg, now)
        && !msg.queueDismissed
        && !isSendAborted(sessionId, msg.localId)
}

/** The earliest moment a queued row of this list is due, or null when none is still ahead. */
export function nextScheduledRelease(messages: readonly DecryptedMessage[], now: number): number | null {
    let next: number | null = null
    for (const message of messages) {
        if (message.scheduledAt == null || !isQueuedForInvocation(message)) continue
        if (message.scheduledAt > now && (next === null || message.scheduledAt < next)) next = message.scheduledAt
    }
    return next
}

export function waitingRowKey(row: DecryptedMessage): string {
    return row.localId ?? row.id
}
