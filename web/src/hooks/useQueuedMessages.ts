import { useCallback, useMemo, useSyncExternalStore } from 'react'
import type { DecryptedMessage } from '@/types/api'
import { getMessageWindowState, subscribeMessageWindow } from '@/lib/message-window-store'
import { EMPTY_STATE } from '@/hooks/queries/useMessages'
import { useScheduledReleaseTick } from '@/hooks/useScheduledReleaseTick'
import { getAbortedSendsVersion, subscribeAbortedSends } from '@/lib/abortedSends'
import {
    isParkedScheduled,
    isWaitingForAgent,
    sortQueuedMessages,
} from '@/lib/pending-messages'

type RowSelector = (messages: readonly DecryptedMessage[], now: number, sessionId: string) => DecryptedMessage[]

/** Every message the agent has not taken yet, in the order it takes them: what the thread draws. */
const selectWaiting: RowSelector = (messages, now, sessionId) => {
    return sortQueuedMessages(messages.filter((row) => isWaitingForAgent(row, now, sessionId)), sessionId)
}

/** The messages scheduled for a time still ahead, soonest first: what the pending panel holds. */
const selectParked: RowSelector = (messages, now, sessionId) => {
    return sortQueuedMessages(messages.filter((row) => isParkedScheduled(row, now, sessionId)), sessionId)
}

type WindowRows = {
    messages: readonly DecryptedMessage[]
    /** The moment scheduled rows are judged against. */
    now: number
}

/**
 * The session's message window: a new value whenever a row may move between the thread, the pending
 * panel and nowhere — the window changed, a send was cancelled in flight, or a scheduled row fell due.
 */
function useWindowRows(sessionId: string): WindowRows {
    const state = useSyncExternalStore(
        useCallback((listener) => subscribeMessageWindow(sessionId, listener), [sessionId]),
        useCallback(() => getMessageWindowState(sessionId), [sessionId]),
        () => EMPTY_STATE
    )
    const abortedSendsVersion = useSyncExternalStore(subscribeAbortedSends, getAbortedSendsVersion, getAbortedSendsVersion)
    // One clock for the session, read by the thread and the panel alike (see useScheduledReleaseTick).
    const now = useScheduledReleaseTick(sessionId, state.messages)
    return useMemo(() => ({ messages: state.messages, now }), [state, abortedSendsVersion, now])
}

/** The messages scheduled for a time still ahead: not sent yet, so only in the pending panel. */
export function useParkedScheduled(sessionId: string): DecryptedMessage[] {
    const window = useWindowRows(sessionId)
    return useMemo(() => selectParked(window.messages, window.now, sessionId), [window, sessionId])
}

/**
 * Every message waiting for the agent, in the order it takes them — all of them drawn in the
 * thread (PendingUserMessages), from the moment it leaves the composer until the agent takes it.
 * Whether the agent is working changes what a row says (it waits for the turn to end), not where
 * it is drawn.
 */
export function useWaitingMessages(sessionId: string): DecryptedMessage[] {
    const window = useWindowRows(sessionId)
    return useMemo(() => selectWaiting(window.messages, window.now, sessionId), [window, sessionId])
}
