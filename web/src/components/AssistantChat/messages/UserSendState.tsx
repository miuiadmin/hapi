import { useCallback, useSyncExternalStore } from 'react'
import type { DecryptedMessage } from '@/types/api'
import { getMessageWindowState, subscribeMessageWindow } from '@/lib/message-window-store'
import { getSendFailure } from '@/lib/sendFailures'
import { useTranslation } from '@/lib/use-translation'
import type { QueuedRowActions } from '@/components/AssistantChat/queuedMessageActions'
import {
    BUBBLE_BUTTON_CLASS,
    BUBBLE_CANCEL_BUTTON_CLASS,
    ClockIcon,
    CrossIcon,
    EditIcon,
    SteerIcon,
} from '@/components/AssistantChat/queuedRowParts'

const NOOP_UNSUBSCRIBE = () => {}

/**
 * The row as the window holds it now, for as long as it is on its way to the agent or failed.
 * Subscribes only meanwhile: a delivered row costs nothing.
 */
export function usePendingMessageRow(
    sessionId: string | undefined,
    localId: string | null,
    active: boolean,
): DecryptedMessage | null {
    const subscribe = useCallback((listener: () => void) => (
        active && sessionId ? subscribeMessageWindow(sessionId, listener) : NOOP_UNSUBSCRIBE
    ), [sessionId, active])
    const getSnapshot = useCallback(() => {
        if (!active || !sessionId || !localId) return null
        for (const message of getMessageWindowState(sessionId).messages) {
            if (message.localId === localId) return message
        }
        return null
    }, [sessionId, localId, active])
    return useSyncExternalStore(subscribe, getSnapshot, () => null)
}

export type UserSendPhase = 'failed' | 'sending' | 'waiting'

/**
 * How long a message the hub holds is given to be on its way into the agent.
 *
 * The hub reports a session as thinking from the moment a prompt is queued on it (`markMessageQueued`),
 * so a message sent while the agent was free makes the session look busy the instant its request
 * arrives, and the CLI takes it within a second or two. One the hub has held for longer than this,
 * with the agent still working, is waiting for the turn to end.
 */
export const HUB_HOLD_GRACE_MS = 5_000

/**
 * What the user needs to know about a row the agent does not have yet.
 *
 * A row is `sending` while its POST is on the wire, and still `sending` once the hub has it: until
 * the agent takes it, "sending" is the honest word. It is `waiting` while the agent is working on
 * a turn that was already under way when the hub took it: then it does wait for that turn to end.
 *
 * The agent's being busy alone does not make a row wait: nothing is ahead of a message sent while
 * the agent was free, and to call it queued would be to say it waits when it does not.
 *
 * Whether the turn was under way is read two ways. A row the page has its own word on — its status,
 * set as its request was answered (`useSendMessage`) or as it was retried — goes by that: `queued`
 * waits, anything else is on its way. A row with no word of the page's own is judged by the hub's
 * times: that is a row loaded with the conversation (after a reload), or served again by a tail
 * sync, which carries no status (the hub stores none). It waits when the turn the agent is on began
 * before the hub took it, or when the hub has held it for longer than `HUB_HOLD_GRACE_MS`; a turn
 * that began with the message itself is not older than it. The page reads such a row again when
 * that time is up (PendingUserMessages).
 *
 * A row behind another waiting one waits all the same, whatever its own request is doing: it is not
 * going anywhere until the ones ahead of it are taken.
 */
export function getUserSendPhase(
    row: DecryptedMessage,
    agentBusy: boolean,
    position = 1,
    turnStartedAt: number | null = null,
    now: number = Date.now(),
): UserSendPhase {
    if (row.status === 'failed') return 'failed'
    if (position > 1) return 'waiting'
    if (!agentBusy) return 'sending'
    if (row.status === 'queued') return 'waiting'
    // The page's own word on its own send: its request is out, or the agent was free to take it.
    if (row.status != null) return 'sending'
    // Still on this device only: its own request is what is out, and nothing is ahead of it.
    if (row.seq == null) return 'sending'
    // The hub has it, and the page has no word of its own: the hub's times say.
    if (turnStartedAt !== null && (row.createdAt ?? 0) > turnStartedAt) return 'waiting'
    return now - (row.createdAt ?? 0) > HUB_HOLD_GRACE_MS ? 'waiting' : 'sending'
}

/**
 * The sentence under the text of a row the agent does not have yet.
 *
 * `position` is where the row stands in the line of those waiting for the agent. The first keeps
 * the words of a message on its way; the others say where they stand.
 */
export function getUserSendStatusKey(
    row: DecryptedMessage,
    actions: QueuedRowActions,
    agentBusy: boolean,
    position = 1,
    turnStartedAt: number | null = null,
    now: number = Date.now(),
): string {
    if (row.status === 'failed') return 'queuedMessages.failed'
    if (row.status !== 'sending') {
        // The hub has it. What is still unsettled about its delivery comes before where it waits.
        if (actions.waitingForCompaction) return 'queuedMessages.compactionPending'
        if (actions.deliveryPending) return 'queuedMessages.deliveryPending'
        if (actions.needsResolution) return 'queuedMessages.steerOutcomeUnknown'
        if (actions.steerPending) return 'queuedMessages.steerRequesting'
    }
    if (position > 1) return 'queuedMessages.queuedPosition'
    return getUserSendPhase(row, agentBusy, position, turnStartedAt, now) === 'waiting'
        ? 'queuedMessages.waiting'
        : 'queuedMessages.sending'
}

export type UserSendStateProps = {
    sessionId: string
    row: DecryptedMessage
    actions: QueuedRowActions
    /** The agent is working: a message the hub took while it already was waits for its turn. */
    agentBusy: boolean
    /** Where the row stands in the line of those waiting for the agent; the first is 1. */
    position?: number
    /** When the turn the agent is on began, if one is; see `getUserSendPhase`. */
    turnStartedAt?: number | null
    /** Retries the failed send from its row. */
    onRetry?: () => void
}

/** Inside the bubble, under the text: what is happening to the message and, at the end of the same line, what
 *  can still be done with it. The line is as wide as the bubble, so the buttons cost the text no room: a long
 *  message wraps at the width of the bubble and not at the width of what is left beside it. */
export function UserSendLine(props: UserSendStateProps) {
    return (
        <div data-testid="user-send-line" className="mt-1 flex min-w-0 items-center gap-2 text-[11px] leading-4">
            <UserSendStatus {...props} />
            <UserSendActions {...props} />
        </div>
    )
}

/** A spinner while the message is on its way, the clock once it waits — for the agent, or for its turn
 *  behind the ones ahead of it — and the failure with its retry. It gives way first when the line is too narrow,
 *  so that the buttons stay within reach. */
export function UserSendStatus(props: UserSendStateProps) {
    const { t } = useTranslation()
    const phase = getUserSendPhase(props.row, props.agentBusy, props.position, props.turnStartedAt ?? null, Date.now())
    const { actions } = props
    const reason = phase === 'failed' ? getSendFailure(props.sessionId, props.row.localId) : null
    const key = getUserSendStatusKey(props.row, actions, props.agentBusy, props.position, props.turnStartedAt ?? null)
    const settledWords = key === 'queuedMessages.waiting'
        || key === 'queuedMessages.queuedPosition'
        || key === 'queuedMessages.compactionPending'
        || key === 'queuedMessages.deliveryPending'
        || key === 'queuedMessages.steerOutcomeUnknown'
    return (
        <div
            data-testid="user-send-status"
            data-phase={phase}
            title={reason ?? undefined}
            className={`flex min-w-0 items-center gap-1.5 ${phase === 'failed' ? 'text-red-500' : 'text-[var(--app-chat-user-fg)] opacity-60'}`}
        >
            {phase === 'failed' ? (
                <svg className="block h-3.5 w-3.5 shrink-0" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                    <circle cx="8" cy="8" r="6.25" stroke="currentColor" strokeWidth="1.5" />
                    <path d="M8 4.75v4" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
                    <circle cx="8" cy="11.25" r="0.8" fill="currentColor" />
                </svg>
            ) : settledWords ? <ClockIcon className="h-3.5 w-3.5" /> : (
                <svg
                    className="h-3 w-3 shrink-0 animate-spin motion-reduce:animate-none"
                    viewBox="0 0 16 16"
                    fill="none"
                    aria-hidden="true"
                >
                    <circle cx="8" cy="8" r="6" stroke="currentColor" strokeWidth="1.5" opacity="0.3" />
                    <path d="M14 8a6 6 0 0 0-6-6" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
                </svg>
            )}
            <span className="min-w-0 truncate">
                {t(key, key === 'queuedMessages.queuedPosition' ? { position: props.position ?? 1 } : undefined)}
                {reason ? <span className="opacity-70"> · {reason}</span> : null}
            </span>
            {phase === 'failed' && props.onRetry ? (
                <button
                    type="button"
                    onClick={props.onRetry}
                    className="shrink-0 font-medium text-red-500 underline underline-offset-2 hover:opacity-80"
                >
                    {t('queuedMessages.retry')}
                </button>
            ) : null}
        </div>
    )
}

/**
 * At the end of the line under the text: what can still be done with a message the agent does not have yet (or
 * one that failed on the way). Cancel is always last, at the edge of the bubble, and red.
 *
 * They are the same size and shape as the ones in the pending panel, in the bubble's own colours. Each overhangs
 * the 16 px line above and below, so the hit area is a full 24 px, 32 px under a finger, while the line a sent
 * message adds to its bubble stays one line high.
 */
export function UserSendActions(props: UserSendStateProps) {
    const { t } = useTranslation()
    const { actions } = props
    const cancelLabel = actions.failed
        ? t('queuedMessages.dismissFailed')
        : actions.fromTask
            ? t('queuedMessages.skipTaskPrompt')
            : actions.sending ? t('queuedMessages.cancelSending') : t('queuedMessages.cancel')
    return (
        <div
            data-testid="user-send-actions"
            className="ml-auto flex shrink-0 items-center gap-1 pointer-coarse:gap-1.5"
        >
            {actions.needsResolution && !actions.waitingForCompaction ? (
                <button
                    type="button"
                    aria-label={t('queuedMessages.retryOutcome')}
                    title={t('queuedMessages.retryOutcome')}
                    disabled={actions.retryPending}
                    onClick={actions.retryOutcome}
                    className={BUBBLE_BUTTON_CLASS}
                >
                    <span aria-hidden="true" className="text-sm leading-none font-semibold">↻</span>
                </button>
            ) : null}
            {actions.canSteer ? (
                <button
                    type="button"
                    aria-label={t('queuedMessages.steer')}
                    title={t('queuedMessages.steer')}
                    disabled={actions.steerPending}
                    onClick={actions.steer}
                    className={BUBBLE_BUTTON_CLASS}
                >
                    <SteerIcon />
                </button>
            ) : null}
            {actions.canDeliverNow ? (
                <button
                    type="button"
                    aria-label={t('queuedMessages.deliverNow')}
                    title={t('queuedMessages.deliverNow')}
                    disabled={actions.deliverNowPending}
                    onClick={actions.deliverNow}
                    className={BUBBLE_BUTTON_CLASS}
                >
                    <span aria-hidden="true" className="text-sm leading-none font-semibold">↑</span>
                </button>
            ) : null}
            {/* Edit and cancel keep their place while a request for this row is on its way: a control that comes
                and goes makes the line lurch. The task-specific ones only exist when they apply. */}
            {actions.fromTask ? null : (
                <button
                    type="button"
                    aria-label={t('queuedMessages.edit')}
                    title={t('queuedMessages.edit')}
                    disabled={!actions.canEdit}
                    onClick={actions.edit}
                    className={BUBBLE_BUTTON_CLASS}
                >
                    <EditIcon />
                </button>
            )}
            {actions.failed && actions.fromTask ? null : (
                <button
                    type="button"
                    aria-label={cancelLabel}
                    title={cancelLabel}
                    disabled={actions.failed ? !actions.canDismiss : !actions.canCancel}
                    onClick={actions.failed ? actions.dismiss : actions.cancel}
                    className={BUBBLE_CANCEL_BUTTON_CLASS}
                    data-testid="user-send-cancel"
                >
                    <CrossIcon />
                </button>
            )}
        </div>
    )
}
