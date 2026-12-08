package app.hapi.companion.feature.sessions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.hapi.companion.feature.chat.HistoryActionConfirmDialog
import app.hapi.companion.feature.chat.PendingHistoryAction
import app.hapi.companion.feature.chat.RewindFallbackDialog
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.api.ApiError
import java.io.IOException
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The dialogs that wait for the hub's answer and keep a refusal inside
 * themselves (web `RenameSessionDialog`, `DeleteSessionDialog`,
 * `ConfirmDialog`): pending button wording, disabled states, the red block's
 * geometry against the web's, and retrying after a refusal.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class SessionOpsDialogsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `rename dialog waits while saving, keeps refusal inside with web geometry, and closes on retry`() {
        var gate = CompletableDeferred<Unit>()
        var failNext = true
        var dismissed = 0
        val calls = mutableListOf<String>()

        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                RenameSessionDialog(
                    initialName = "Old name",
                    onConfirm = { name ->
                        calls += name
                        gate.await()
                        if (failNext) throw ApiError(500, body = """{"error":"server busy"}""")
                    },
                    onDismiss = { dismissed++ },
                    onSuggestTitle = { "Suggested" },
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("rename-session-field-input").performTextReplacement("New name")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        // Waiting for the hub: Save reads "Saving…", every control is disabled, dialog stays.
        compose.onNodeWithText("Saving…").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
        compose.onNodeWithText("Generate").assertIsNotEnabled()
        assertEquals(0, dismissed)

        // Hub refuses: dialog stays, red block carries the web's sentence, geometry matches web (118 / 44 / 178 / 230).
        gate.complete(Unit)
        compose.waitForIdle()
        assertEquals(0, dismissed)
        compose.onNodeWithText("Failed to rename. Please try again.").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled()

        val dialog = tag("hapi-dialog")
        val field = tag("rename-session-field")
        val errorBox = tag("hapi-dialog-error")
        val cancel = compose.onNodeWithText("Cancel", useUnmergedTree = true).fetchSemanticsNode().rect()
        assertClose(384.dp, dialog.right - dialog.left, "dialog width")
        assertClose(56.dp, field.top - dialog.top, "field under title")
        assertClose(118.dp, errorBox.top - dialog.top, "red block 16dp under field")
        assertClose(352.dp, errorBox.right - errorBox.left, "red block fills the dialog content")
        assertClose(44.dp, errorBox.bottom - errorBox.top, "single-line red block 12+20+12")
        assertClose(178.dp + 8.dp, cancel.top - dialog.top, "buttons 16dp under red block")
        assertClose(230.dp, dialog.bottom - dialog.top, "total height matches web rename-failed")

        // Retrying succeeds and closes the dialog.
        failNext = false
        gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf("New name", "New name"), calls)
        assertEquals(1, dismissed)
    }

    @Test
    fun `rename dialog shows title-generation failure in the same red block`() {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                RenameSessionDialog(
                    initialName = "Old name",
                    onConfirm = {},
                    onDismiss = {},
                    onSuggestTitle = { throw IOException("no model") },
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Generate").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("hapi-dialog-error").assertIsDisplayed()
        compose.onNodeWithText("Failed to generate a title. Please try again.").assertIsDisplayed()
    }

    @Test
    fun `delete dialog waits while deleting, shows hub refusal inside with web geometry, and closes on retry`() {
        var gate = CompletableDeferred<Unit>()
        var nextFailure: Exception? = ApiError(500, body = """{"error":"Directory is busy"}""")
        var dismissed = 0

        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                DeleteSessionDialog(
                    sessionTitle = "fx: event-compact-summary",
                    onConfirm = {
                        gate.await()
                        nextFailure?.let { throw it }
                    },
                    onDismiss = { dismissed++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("hapi-dialog-error").assertCountEquals(0)

        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Deleting…").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
        assertEquals(0, dismissed)

        // Hub refuses: red block sits 12dp under the description, buttons 16dp under the red block.
        gate.complete(Unit)
        compose.waitForIdle()
        assertEquals(0, dismissed)
        compose.onNodeWithText("Directory is busy").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed().assertIsEnabled()

        val dialog = tag("hapi-dialog")
        val title = compose.onNodeWithText("Delete Session", useUnmergedTree = true).fetchSemanticsNode().rect()
        val description = compose.onAllNodes(hasText("fx: event-compact-summary", substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes().first { it.positionInRoot.y > title.bottom.value * compose.density.density }.rect()
        val errorBox = tag("hapi-dialog-error")
        val cancel = compose.onNodeWithText("Cancel", useUnmergedTree = true).fetchSemanticsNode().rect()
        assertClose(54.dp, description.top - dialog.top, "description 14dp under title")
        assertClose(12.dp, errorBox.top - description.bottom, "red block 12dp (mt-3) under description")
        assertClose(352.dp, errorBox.right - errorBox.left, "red block fills the dialog content")
        assertClose(44.dp, errorBox.bottom - errorBox.top, "single-line red block 12+20+12")
        assertClose(16.dp + 8.dp, cancel.top - errorBox.bottom, "buttons 16dp (mt-4) under red block")

        // Next failure: unreachable network shows the localized unreachable sentence.
        nextFailure = IOException("network down")
        gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        compose.settled("Could not reach the server. Check the connection and try again.")
        assertEquals(0, dismissed)

        // A real attached-job 409 carries a job label too, but still asks for a fresh confirmation.
        val attachedJobError = "Cannot delete a session while an attached job is running. Complete or clear it first."
        nextFailure = ApiError(
            status = 409,
            code = "attached_job_running",
            body = """{"code":"attached_job_running","job":{"label":"Nightly import"},"error":"$attachedJobError"}""",
        )
        compose.onNodeWithText("Delete").performClick()
        compose.settled(
            "Not deleted: this session still has a running job. Once the session list refreshes, " +
                "the delete prompt will mention the job — confirm again to clear it along with the session.",
        )
        compose.onNodeWithText(attachedJobError, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Nightly import", substring = true).assertDoesNotExist()
        assertEquals(0, dismissed)

        // Retrying succeeds and closes the dialog.
        nextFailure = null
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    @Config(qualifiers = "ru-rRU-w412dp-h915dp-xxhdpi")
    fun `delete dialog puts running job after the scratchlist and before the bot warning`() {
        val count = mutableIntStateOf(1)
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                DeleteSessionDialog(
                    sessionTitle = "Nightly import",
                    onConfirm = {},
                    onDismiss = {},
                    scratchlistCount = count.intValue,
                    botName = "Bot One",
                    hasRunningAttachedJob = true,
                )
            }
        }
        val base = "Вы уверены, что хотите удалить «Nightly import»? Это действие необратимо."
        val job = "В этой сессии всё ещё выполняется долгосрочная задача. При удалении сессии она тоже будет очищена."
        val bot = "Это главный диалог бота «Bot One». Его удаление архивирует и самого бота: " +
            "он перестаёт работать и исчезает из списка ботов. Отменить это нельзя."
        compose.settled("$base Также будет удалена 1 запись блокнота. $job $bot")
        compose.runOnIdle { count.intValue = 21 }
        compose.settled("$base Также будут удалены записи блокнота: 21. $job $bot")
    }

    @Test
    fun `history confirm and rewind fallback dialogs show refusals in the red block`() {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                HistoryActionConfirmDialog(
                    action = PendingHistoryAction.Rewind("u1"),
                    pending = false,
                    onConfirm = {},
                    onDismiss = {},
                    refusal = DialogRefusal.Said("Boundary not found"),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("hapi-dialog-error").assertIsDisplayed()
        compose.onNodeWithText("Boundary not found").assertIsDisplayed()
    }

    @Test
    fun `rewind fallback dialog shows default wording when refusal message is empty`() {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                RewindFallbackDialog(
                    pending = false,
                    onConfirm = {},
                    onDismiss = {},
                    refusal = DialogRefusal.Said(""),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("hapi-dialog-error").assertIsDisplayed()
        compose.onNodeWithText("Operation failed. Please try again.").assertIsDisplayed()
    }

    @Test
    fun `rename group dialog trims custom name and shows directory hint`() {
        val saved = mutableListOf<String?>()
        var dismissed = 0
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                RenameGroupDialog(
                    currentName = "repo/app",
                    directory = "/workspace/repo/app",
                    onConfirm = { saved += it },
                    onDismiss = { dismissed++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Only changes the display name; the directory (/workspace/repo/app) is unchanged. Clear the field to reset.").assertIsDisplayed()
        compose.onNodeWithTag("rename-group-field-input").performTextReplacement("  My Project  ")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf<String?>("My Project"), saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun `rename group dialog submits null when cleared to reset`() {
        val saved = mutableListOf<String?>()
        var dismissed = 0
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) }
                RenameGroupDialog(
                    currentName = "My Project",
                    directory = "/workspace/repo/app",
                    onConfirm = { saved += it },
                    onDismiss = { dismissed++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("rename-group-field-input").performTextReplacement("   ")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf<String?>(null), saved)
        assertEquals(1, dismissed)
    }

    /** The dialog's window lays out again as the block's words change: looked at once the new words are on screen (and then they must be). */
    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.settled(text: String) {
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() &&
                runCatching { onNodeWithText(text).assertIsDisplayed() }.isSuccess
        }
        onNodeWithText(text).assertIsDisplayed()
    }

    private fun assertClose(expected: Dp, actual: Dp, message: String) {
        assertTrue(abs(expected.value - actual.value) <= 0.8f, "$message: expected $expected, was $actual")
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.rect(): DpRect {
        val px = compose.density.density
        fun dp(v: Float) = Dp(v / px)
        val origin = positionInRoot
        return DpRect(dp(origin.x), dp(origin.y), dp(origin.x + size.width), dp(origin.y + size.height))
    }

    private fun tag(tag: String): DpRect =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().rect()
}
