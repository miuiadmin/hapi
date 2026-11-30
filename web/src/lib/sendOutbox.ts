import type { SendMessageInput } from '@/hooks/mutations/useSendMessage'

/**
 * Sends that left the composer and are not the hub's yet.
 *
 * A message is accepted the moment it is sent: its row goes up and the composer is free for the
 * next one. Until the hub has answered its request, this device is the only one holding it, and a
 * second message typed behind a slow first one has not even left. A reload — or a phone discarding
 * the tab — used to lose such a message: its text was in neither the composer nor the hub, and the
 * row the page restored was dropped as one the hub did not know.
 *
 * So a send is written here when it leaves the composer, and stays until its fate is this page's
 * no longer:
 *
 *  - the hub answered: the entry goes, the message is the hub's;
 *  - the request failed and the row stayed in the thread as a failed bubble: the entry stays,
 *    marked with the reason, and the bubble is brought back by a reload;
 *  - the text went back into the composer, the user cancelled the send, or dropped the failed
 *    row: the entry goes.
 *
 * A page mounted for the session finds what is still here and deals with it (see
 * `recoverSends` in useSendMessage): what was on its way goes out again under its own local id,
 * which the hub takes as the same message; what had failed comes back as a failed row.
 *
 * Kept for the tab, as the message window is: a reload finds it, another tab does not.
 */
const STORAGE_KEY = 'hapi:send-outbox:v1'
/** What one page can leave behind; the oldest beyond that are dropped. */
const MAX_SENDS = 50

export type OutboxedSend = {
    input: SendMessageInput
    /** Why the request failed, once it did; null while the send is on its way. */
    failed: string | null
}

let cache: OutboxedSend[] | null = null
/** Counts the writes, for what is derived from the entries (see `sendOrderRank`): an entry can change in place. */
let version = 0

function storage(): Storage | null {
    try {
        return typeof sessionStorage === 'undefined' ? null : sessionStorage
    } catch {
        return null
    }
}

function load(): OutboxedSend[] {
    if (cache) return cache
    let stored: unknown = null
    try {
        stored = JSON.parse(storage()?.getItem(STORAGE_KEY) ?? '[]')
    } catch {
        stored = null
    }
    cache = Array.isArray(stored)
        ? stored.filter((entry): entry is OutboxedSend => Boolean(
            entry && typeof entry === 'object'
            && typeof (entry as OutboxedSend).input?.localId === 'string'
            && typeof (entry as OutboxedSend).input?.sessionId === 'string'
            && typeof (entry as OutboxedSend).input?.text === 'string'
            && ((entry as OutboxedSend).failed === null || typeof (entry as OutboxedSend).failed === 'string')
        ))
        : []
    return cache
}

function write(entries: OutboxedSend[]): void {
    cache = entries
    version += 1
    try {
        storage()?.setItem(STORAGE_KEY, JSON.stringify(entries))
    } catch {
        // Full or blocked storage: the entry works for this page only.
    }
}

/** A send left the composer: it is the hub's once its request is answered, and this page's until then. */
export function rememberSend(input: SendMessageInput): void {
    const entries = load().filter((entry) => !(entry.input.sessionId === input.sessionId && entry.input.localId === input.localId))
    entries.push({ input, failed: null })
    write(entries.slice(-MAX_SENDS))
}

/** Its request failed and the row stayed in the thread: it must come back as that failed row. */
export function markSendFailed(sessionId: string, localId: string, reason: string): void {
    const entries = load()
    const entry = entries.find((item) => item.input.sessionId === sessionId && item.input.localId === localId)
    if (!entry) return
    entry.failed = reason
    write(entries)
}

/** Its fate is no longer this page's to carry: the hub has it, the composer has it, or it is dropped. */
export function forgetSend(sessionId: string, localId: string): void {
    const entries = load()
    const kept = entries.filter((entry) => !(entry.input.sessionId === sessionId && entry.input.localId === localId))
    if (kept.length === entries.length) return
    write(kept)
}

/** What this session still has here, oldest first. */
export function listSends(sessionId: string): OutboxedSend[] {
    return load().filter((entry) => entry.input.sessionId === sessionId).map((entry) => ({ ...entry, input: { ...entry.input } }))
}

/** What became of the sends of one session, as the outbox holds them: on their way (and where in the line), or failed. */
export type SendLine = {
    /** Each send on its way, by local id, and its place in the line to go out: the order they were posted in. */
    rank: ReadonlyMap<string, number>
    /** Each send whose request failed and that has not been said again since. */
    failed: ReadonlySet<string>
}

let lineCache: { version: number; sessionId: string; line: SendLine } | null = null

function sendLine(sessionId: string): SendLine {
    const entries = load()
    if (lineCache?.version === version && lineCache.sessionId === sessionId) return lineCache.line
    const rank = new Map<string, number>()
    const failed = new Set<string>()
    for (const entry of entries) {
        if (entry.input.sessionId !== sessionId) continue
        if (entry.failed !== null) failed.add(entry.input.localId)
        else rank.set(entry.input.localId, rank.size)
    }
    const line = { rank, failed }
    lineCache = { version, sessionId, line }
    return line
}

/**
 * Where each send this session still has on its way sits in the line to go out: the order they were
 * posted in, and will be posted again in after a reload. A send said again — a retry — was
 * remembered at the end, so that is where it is: it goes out behind what was typed since, whatever
 * time it was first sent at. The thread orders this device's waiting messages by it.
 *
 * An entry leaves the outbox when the hub answers its request, a moment before the hub's echo of
 * the row reaches the page with its sequence number; and it stays, saying it failed, when the
 * request failed (see `failedSends`). So a row still without a sequence number is in one of three
 * states as far as the outbox knows: answered and not echoed yet (no entry), on its way (an entry,
 * and a place here), or failed and not said again since (`failedSends`). The thread puts them in
 * that order.
 */
export function sendOrderRank(sessionId: string): ReadonlyMap<string, number> {
    return sendLine(sessionId).rank
}

/** The sends of this session whose request failed and that have not been said again since: not on their way. */
export function failedSends(sessionId: string): ReadonlySet<string> {
    return sendLine(sessionId).failed
}

/** Test seam: the page is reloaded, so the next read comes back from storage. */
export function reloadSendOutboxForTests(): void {
    cache = null
    version += 1
}

/** Test seam: nothing is waiting. */
export function resetSendOutbox(): void {
    write([])
}
