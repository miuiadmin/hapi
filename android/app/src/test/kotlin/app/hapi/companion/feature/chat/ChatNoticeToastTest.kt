package app.hapi.companion.feature.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.hapi.companion.feature.sessions.DialogRefusal
import app.hapi.companion.ui.components.HapiToastWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a notice of the conversation says as a toast, against the web's words
 * (`addToast` at each site): a title, the hub's reason under it where the web
 * puts one, an action where the web offers one — and nothing for the notice
 * that is the failure dialog's instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class ChatNoticeToastTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** The toast says [title], and [body] under it, and offers nothing. */
    private fun says(title: String, body: String = "", toast: HapiToastWords?) {
        assertNotNull(toast, "a toast")
        assertEquals(title, toast.title)
        assertEquals(body, toast.body)
        assertNull(toast.action, "no action")
    }

    @Test
    fun `steer and send-now failures carry the reason under the web's title`() {
        // web `queuedMessages.steerFailed`: the title, and `result.error ?? ''` (or the request's message) under it.
        says("Steer failed — message stays queued", "runner gone", chatNoticeToast(context, ChatNotice.SteerFailed("runner gone")))
        says("Steer failed — message stays queued", toast = chatNoticeToast(context, ChatNotice.SteerFailed(null)))
        // web `queuedMessages.deliverNowUnavailable` / `deliverNowFailed`.
        says("Runner unavailable — message stays queued", toast = chatNoticeToast(context, ChatNotice.DeliverNowUnavailable))
        says("Send now failed — message stays queued", "HTTP 500: x", chatNoticeToast(context, ChatNotice.DeliverNowFailed("HTTP 500: x")))
    }

    @Test
    fun `an edit of a message the agent had taken is the web's one sentence`() {
        says("Message already sent — it can't be edited", toast = chatNoticeToast(context, ChatNotice.QueuedAlreadyDelivered))
    }

    @Test
    fun `a setting not confirmed names the reason and offers to try again`() {
        var again = 0
        val toast = assertNotNull(chatNoticeToast(context, ChatNotice.ChangeNotConfirmed(DialogRefusal.Said("apply_failed")) { again++ }))
        // web `session.configChange.unconfirmed` + `requestFailureMessage` + `button.retry`.
        assertEquals("Change not confirmed", toast.title)
        assertEquals("apply_failed", toast.body)
        assertEquals("Retry", toast.action?.label)
        toast.action?.onClick()
        assertEquals(1, again)

        val away = assertNotNull(chatNoticeToast(context, ChatNotice.ChangeNotConfirmed(DialogRefusal.HubUnreachable) {}))
        assertEquals("Could not reach the server. Check the connection and try again.", away.body)
        val nothing = assertNotNull(chatNoticeToast(context, ChatNotice.ChangeNotConfirmed(DialogRefusal.Said("")) {}))
        assertEquals("Operation failed. Please try again.", nothing.body)
    }

    @Test
    fun `a failed translation toggle and a shortcut that did not clear say operation failed with the reason`() {
        // web `handleToggleTranslateInput`: the title is `dialog.error.default`, the reason under it (or the same sentence).
        val toggle = assertNotNull(chatNoticeToast(context, ChatNotice.TranslateInputFailed("no provider")))
        assertEquals("Operation failed. Please try again.", toggle.title)
        assertEquals("no provider", toggle.body)
        val bare = assertNotNull(chatNoticeToast(context, ChatNotice.TranslateInputFailed(null)))
        assertEquals("Operation failed. Please try again.", bare.body)
        val clear = assertNotNull(chatNoticeToast(context, ChatNotice.ClearConversationFailed("HTTP 500: x")))
        assertEquals("Operation failed. Please try again.", clear.title)
        assertEquals("HTTP 500: x", clear.body)
    }

    @Test
    fun `a reopen the hub refused is not a toast`() {
        assertNull(chatNoticeToast(context, ChatNotice.ReopenRefused("Cannot reopen", neverAnswered = false)))
    }

    @Test
    fun `every notice has its words`() {
        // One of each kind that is a toast: none may be left without a branch.
        val all = listOf(
            ChatNotice.ResumeFailed, ChatNotice.QueuedEditKeptDraft, ChatNotice.QueuedAlreadyDelivered, ChatNotice.PermissionAlreadyHandled,
            ChatNotice.CancelQueuedFailed("x"), ChatNotice.SteerFailed("x"), ChatNotice.DeliverNowUnavailable, ChatNotice.DeliverNowFailed("x"),
            ChatNotice.PermissionRequestFailed("x"), ChatNotice.ChangeNotConfirmed(DialogRefusal.Said("")) {}, ChatNotice.CodexModelsLoadFailed("x"),
            ChatNotice.TranslateInputFailed("x"), ChatNotice.ClearConversationFailed("x"),
            ChatNotice.SendCancelled, ChatNotice.SendCancelPending, ChatNotice.SendCancelNotReached, ChatNotice.SendCancelTooLate,
            ChatNotice.SendCancelFailed, ChatNotice.SendCancelUnconfirmed, ChatNotice.SendEditDraftKept, ChatNotice.SendEditAlreadyInvoked,
            ChatNotice.SendEditBusyNotRestored, ChatNotice.SendEditKeptAsUnsent, ChatNotice.SendEditNotReachedKept,
        )
        for (notice in all) {
            assertNotNull(chatNoticeToast(context, notice), "$notice")
        }
    }
}
