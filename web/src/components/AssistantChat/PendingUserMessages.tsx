import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { isSessionTaskMessageLocalId } from '@hapi/protocol'
import type { AttachmentMetadata, DecryptedMessage } from '@/types/api'
import type { QueuedRowActions } from '@/components/AssistantChat/queuedMessageActions'
import { useWaitingMessages } from '@/hooks/useQueuedMessages'
import { waitingRowKey } from '@/lib/pending-messages'
import { normalizeDecryptedMessage } from '@/chat/normalize'
import { useTranslation } from '@/lib/use-translation'
import { useOptionalQueuedMessageActions } from '@/components/AssistantChat/queuedMessageActions'
import { FromTaskChip, getUserBubbleClassName, UserBubbleContent } from '@/components/AssistantChat/messages/user-bubble'
import { MessageAttachments } from '@/components/AssistantChat/messages/MessageAttachments'
import { getUserSendPhase, HUB_HOLD_GRACE_MS, UserSendLine } from '@/components/AssistantChat/messages/UserSendState'

/** What a row offers outside a session (a test that renders it on its own): its state, and nothing to click. */
const NO_ACTIONS: QueuedRowActions = {
    fromTask: false,
    sending: true,
    failed: false,
    canCancel: false,
    cancel: () => {},
    canDismiss: false,
    dismiss: () => {},
    canEdit: false,
    edit: () => {},
    canSteer: false,
    steer: () => {},
    steerPending: false,
    canDeliverNow: false,
    deliverNow: () => {},
    deliverNowPending: false,
    needsResolution: false,
    waitingForCompaction: false,
    deliveryPending: false,
    retryOutcome: () => {},
    retryPending: false,
}

/** Every message the user sends passes through this list; this only keeps the remembered ones from growing for ever. */
const DRAWN_KEEP = 32

/** Whether this row says it is sending only because the hub has not held it for long yet (see `getUserSendPhase`). */
function isInHoldGrace(row: DecryptedMessage, turnStartedAt: number | null): boolean {
    // A row without a word of the page's own and with a sequence number is the hub's; of those, one that is
    // sending is so only for as long as the hub has held it.
    return row.status == null && row.seq != null && getUserSendPhase(row, true, 1, turnStartedAt) === 'sending'
}

/**
 * Reads the rows again when the first of those has been held as long as it is given to be on its
 * way: from then on it waits, and says so.
 */
function useHoldGraceExpiry(rows: readonly DecryptedMessage[], agentBusy: boolean, turnStartedAt: number | null): void {
    const [, setTick] = useState(0)
    const expiry = useMemo(() => {
        let first: number | null = null
        if (agentBusy) {
            for (const row of rows) {
                if (!isInHoldGrace(row, turnStartedAt)) continue
                const at = (row.createdAt ?? 0) + HUB_HOLD_GRACE_MS
                if (first === null || at < first) first = at
            }
        }
        return first
    }, [rows, agentBusy, turnStartedAt])
    useEffect(() => {
        if (expiry === null) return
        const timer = window.setTimeout(() => setTick((tick) => tick + 1), Math.max(0, expiry - Date.now()) + 16)
        return () => window.clearTimeout(timer)
    }, [expiry])
}

/** The last `keep` of them, in the order they came. */
function keepLast(keys: Set<string>, keep: number): Set<string> {
    for (const key of keys) {
        if (keys.size <= keep) break
        keys.delete(key)
    }
    return keys
}

function PendingUserMessage(props: {
    row: DecryptedMessage
    /** Where the message stands in the line of those waiting for the agent: the first is on its way into the agent now. */
    position: number
    sessionId: string
    agentBusy: boolean
    arrived: boolean
    /** When the turn the agent is on began, if one is: a message the hub took after that waits for it. */
    turnStartedAt: number | null
    actions: QueuedRowActions
    /** Set once the row is in the list: the thread follows its tail and plays the row's arrival. */
    onShown: (row: HTMLDivElement) => void
}) {
    const rowRef = useRef<HTMLDivElement>(null)
    useLayoutEffect(() => {
        if (rowRef.current) props.onShown(rowRef.current)
    }, [props.onShown])
    const { row, actions } = props
    const { t } = useTranslation()
    const { text, attachments } = readUserContent(row)
    const fromTask = isSessionTaskMessageLocalId(row.localId)
    const sendState = {
        sessionId: props.sessionId, row, actions, agentBusy: props.agentBusy, position: props.position, turnStartedAt: props.turnStartedAt,
    }
    // Whether the message arrived, decided once, as this row was first drawn: the thread animates it
    // through this attribute (see HappyThread), which stays for as long as the row does.
    const [arrived] = useState(() => props.arrived)
    return (
        <div
            ref={rowRef}
            className="happy-message flex flex-col items-end scroll-mt-4"
            data-hapi-message-role="user"
            data-hapi-pending-row="true"
            data-hapi-local-send={arrived ? 'true' : undefined}
            data-hapi-send-phase={getUserSendPhase(row, props.agentBusy, props.position, props.turnStartedAt)}
        >
            <div className={getUserBubbleClassName(row.status)}>
                {fromTask ? (
                    <div className="mb-1.5">
                        <FromTaskChip label={t('queuedMessages.fromTask')} />
                    </div>
                ) : null}
                <div className="min-w-0">
                    {text.length > 0 ? <UserBubbleContent text={text} /> : null}
                    {attachments.length > 0 ? (
                        // A preview the page left out is fetched by the hub's row id, which a send still on this device has not got.
                        <MessageAttachments
                            attachments={attachments}
                            messageId={row.id === row.localId ? undefined : row.id}
                        />
                    ) : null}
                </div>
                {/* Under the text, inside the bubble: the line with the state on the left and the buttons at its end. */}
                <UserSendLine {...sendState} />
            </div>
        </div>
    )
}

/** The words and files of a user row, whatever shape the hub stores them in. */
function readUserContent(row: DecryptedMessage): { text: string; attachments: AttachmentMetadata[] } {
    const normalized = normalizeDecryptedMessage(row)
    if (normalized?.role !== 'user') return { text: '', attachments: [] }
    return { text: normalized.content.text ?? '', attachments: normalized.content.attachments ?? [] }
}

/**
 * The messages the agent does not have yet, drawn after the thread's own messages in the same list:
 * every one of them, in the order the agent takes them.
 *
 * From the moment a message leaves the composer it is part of the conversation, the last thing said,
 * until the agent takes it. The first in line is on its way into the agent now; while the agent is
 * working on a turn that was already under way, it waits for that turn to end, and says so. The
 * others wait their turn behind it, and say where they stand ("Queued · 2nd to send").
 *
 * They are not thread messages. The thread holds what the agent already has; a message still on its
 * way would otherwise be taken for the last thing said while the agent works, and read as the
 * start of the next answer.
 *
 * A message that was not waiting when the conversation opened, and has not been drawn here before,
 * has just arrived: it rises out of the composer. What was already waiting, or was drawn here before
 * (a row the window drops for a tick and puts back), does not.
 */
export function PendingUserMessages(props: {
    sessionId: string
    agentBusy: boolean
    /** When the turn the agent is on began, if one is (the session's `activeTurnStartedAt`). */
    turnStartedAt?: number | null
    /** A waiting row was just drawn in the thread. */
    onRowShown?: (row: HTMLElement) => void
}) {
    const waiting = useWaitingMessages(props.sessionId)
    useHoldGraceExpiry(waiting, props.agentBusy, props.turnStartedAt ?? null)
    // Read here, in the component that also reads the rows, so a change to either re-reads both:
    // a row acted on and its actions must never be a render apart.
    const queuedActions = useOptionalQueuedMessageActions()

    // Which messages have been drawn here, and whether any commit has happened yet. Kept through
    // an effect, not written while rendering, so a render that is run again gives the same answer.
    const drawnRef = useRef<{ committed: boolean; keys: ReadonlySet<string> }>({ committed: false, keys: new Set() })
    const drawn = drawnRef.current
    const keys = waiting.map(waitingRowKey)
    const drawnSoFar = keys.join('\u0000')
    useEffect(() => {
        drawnRef.current = { committed: true, keys: keepLast(new Set([...drawn.keys, ...keys]), DRAWN_KEEP) }
    }, [drawnSoFar])

    return (
        <>
            {waiting.map((row, index) => {
                const key = waitingRowKey(row)
                return (
                    <PendingUserMessage
                        key={key}
                        row={row}
                        position={index + 1}
                        sessionId={props.sessionId}
                        agentBusy={props.agentBusy}
                        arrived={drawn.committed && !drawn.keys.has(key)}
                        turnStartedAt={props.turnStartedAt ?? null}
                        actions={queuedActions?.row(row) ?? NO_ACTIONS}
                        onShown={props.onRowShown ?? noop}
                    />
                )
            })}
        </>
    )
}

function noop() {}
