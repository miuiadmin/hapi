package app.hapi.companion.feature.chat

import app.hapi.data.api.ApiError


/**
 * Pure menu state machine for the conversation-history actions (fork
 * current / fork from message / rewind) — a port of the web gating in
 * `UserMessage.tsx` / `AssistantMessage.tsx`:
 *
 * - assistant rows: fork-current only, and only on the latest completed
 *   boundary block — plus, for the DSH-derived view only, fork-at-message
 *   through the next-user anchor ([ChatHistoryGate.assistantForkAnchors]);
 * - user rows: fork-current when the row IS the latest boundary, fork-at-
 *   message when it is an older native boundary
 *   (`conversationHistoryPoints[localId] === true`), rewind on any native
 *   boundary row;
 * - everything hides while an action is pending or the agent is running
 *   (web `actionsLocked`), for terminal-controlled sessions (web withholds
 *   the handlers), and for inactive sessions (web `ctx.disabled`) — except
 *   the DSH-derived view, which the web keeps available on an archived
 *   session while the source runner is online.
 */

/** Which fork flavor a row offers (rewind is a plain boolean flag). */
enum class HistoryActionKind { ForkCurrent, ForkAtMessage }

/** The actions one message row may offer. */
data class MessageHistoryActions(
    val fork: HistoryActionKind? = null,
    val rewind: Boolean = false,
) {
    val isEmpty: Boolean get() = fork == null && !rewind

    companion object {
        val NONE = MessageHistoryActions()
    }
}

/**
 * Session-level inputs every row shares (computed once per pipeline run in
 * [ChatViewModel.buildUiState]). Defaults render the actions off — used by
 * non-chat hosts (inspection cards) and before the detail loads.
 */
data class ChatHistoryGate(
    val forkCurrent: Boolean = false,
    val forkAtMessage: Boolean = false,
    val rewindToMessage: Boolean = false,
    /** `metadata.conversationHistoryPoints` — per-`localId` boundary flags. */
    val historyPoints: Map<String, Boolean> = emptyMap(),
    /** Latest safe-to-fork boundary block key (`kind:id`), null when none. */
    val latestBoundaryKey: String? = null,
    /**
     * DSH live-derived view (web `dshHistoricalFork`): old wrappers persist
     * no conversationHistory capability or points, so the entry opens from the
     * DSH flavor + native id + the same machine being online with the
     * `dsh-historical-fork-v1` capability. Historical message fork only, and
     * available on an archived session while the source runner is online.
     */
    val dshHistorical: Boolean = false,
    /**
     * Assistant run block key → the next user `localId` that anchors its
     * fork (web `assistantForkPoints`). Populated only for the DSH-derived
     * view, so other flavors' assistant rows keep fork-current only.
     */
    val assistantForkAnchors: Map<String, String> = emptyMap(),
    /** Session active, remote-controllable, and not history-diverged. */
    val available: Boolean = false,
    /** Web `actionsLocked`: an action is pending or the agent is running. */
    val locked: Boolean = false,
) {
    val enabled: Boolean get() = available && !locked
}

/**
 * Per-row gating. [role] is the visible thread role (`visibleBlockRole`),
 * [localId] the row's wire local id (null for synthesized blocks),
 * [blockKey] the row's thread key (`VisibleChatBlock.threadKey`).
 */
fun messageHistoryActions(
    role: String,
    localId: String?,
    blockKey: String,
    gate: ChatHistoryGate,
): MessageHistoryActions {
    if (!gate.enabled) return MessageHistoryActions.NONE
    val hasNativePoint = !localId.isNullOrEmpty() && gate.historyPoints[localId] == true
    val isLatestBoundary = gate.latestBoundaryKey != null && blockKey == gate.latestBoundaryKey
    return when (role) {
        "user" -> MessageHistoryActions(
            fork = when {
                gate.forkCurrent && isLatestBoundary -> HistoryActionKind.ForkCurrent
                gate.forkAtMessage && hasNativePoint && !isLatestBoundary -> HistoryActionKind.ForkAtMessage
                else -> null
            },
            rewind = gate.rewindToMessage && hasNativePoint,
        )
        "assistant" -> {
            // Web `AssistantMessage.tsx`: an assistant row can offer the
            // historical fork through the next-user anchor; the anchor map is
            // only populated for the DSH-derived view, so other flavors keep
            // their fork-current-only assistant rows.
            val anchor = if (gate.forkAtMessage) gate.assistantForkAnchors[blockKey] else null
            MessageHistoryActions(
                fork = when {
                    gate.forkCurrent && isLatestBoundary -> HistoryActionKind.ForkCurrent
                    anchor != null -> HistoryActionKind.ForkAtMessage
                    else -> null
                },
                rewind = false,
            )
        }
        else -> MessageHistoryActions.NONE
    }
}

/**
 * The only machine error code a rewind 409 carries that clients act on
 * (`RewindConversationErrorCode`): the rewind was refused because the
 * native boundary is ambiguous, but forking at the requested point is
 * known-safe — web offers a "Fork here" fallback dialog for it.
 */
const val REWIND_FALLBACK_CODE = "ambiguous_native_boundary_fork_safe"

/**
 * 409 refusals an older hub answers a DSH historical fork with: those hubs
 * already ship the `/fork-preview` and `/fork` routes but not the DSH branch,
 * so an active DSH session gets the codex-only message-fork guard and an
 * archived one the codex-only inactive-fork guard. Matched exactly via
 * [ApiError.code] (the hub sends no `code` field, so it carries the `error`
 * string) — a hub that has the DSH branch never answers a DSH session with
 * them, and every other 409 (boundary_moved, runner offline, busy) must
 * stay visible.
 */
val DSH_FORK_UNAVAILABLE_REFUSALS: List<String> = listOf(
    "Historical fork is not supported for this session",
    "Inactive fork requires a Codex session with native history and a machine binding",
)

/** True when the hub's 409 says this hub has no DSH historical fork at all. */
fun isDshHistoricalForkUnavailable(error: ApiError): Boolean =
    error.status == 409 && DSH_FORK_UNAVAILABLE_REFUSALS.contains(error.code)
