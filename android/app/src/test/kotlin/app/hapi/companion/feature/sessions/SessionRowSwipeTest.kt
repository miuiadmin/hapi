package app.hapi.companion.feature.sessions

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.wire.SessionSummary
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The swipe actions of a session row: aside pins it in its project, back
 * archives a live one or asks to delete an idle one, and neither opens the
 * conversation. Only the rows above the directories have them (the pinned
 * and the in-progress sections); a row inside a directory is opened by a
 * swipe, as by any touch that is not a long press.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class SessionRowSwipeTest {
    @get:Rule val compose = createComposeRule()

    private fun row(id: String, active: Boolean) = SessionRowUi(
        summary = SessionSummary(id = id, active = active),
        title = "Row $id",
        projectLabel = "repo/app",
        worktreeLabel = null,
        flavor = "claude",
        unread = false,
    )

    private fun mount(pinned: MutableList<String>, ended: MutableList<String>, opened: MutableList<String>, inDirectory: Boolean) {
        val rows = listOf(row("live", active = true), row("gone", active = false))
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize()) {
                    SessionRows(
                        sections = listOf(
                            if (inDirectory) {
                                SessionSectionUi(SessionSectionKind.DIRECTORY, rows, title = "code/row-states", key = "k", collapsed = false)
                            } else {
                                SessionSectionUi(SessionSectionKind.PINNED, rows)
                            },
                        ),
                        previewLimit = 8,
                        detailedStatus = false,
                        nowMs = 0L,
                        onOpen = { opened += it },
                        onLongPress = { _, _: Offset -> },
                        onToggleGroup = {},
                        onSwipePin = { pinned += it.id },
                        onSwipeEnd = { ended += it.id },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** The box settles, and the action runs, after the finger is lifted: let that time pass. */
    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test
    fun `a swipe aside pins a row above the directories and a swipe back acts on it`() {
        val pinned = ArrayList<String>()
        val ended = ArrayList<String>()
        val opened = ArrayList<String>()
        mount(pinned, ended, opened, inDirectory = false)

        compose.onNodeWithTag("session-row-live").performTouchInput { swipeRight() }
        settle()
        compose.onNodeWithTag("session-row-gone").performTouchInput { swipeLeft() }
        settle()

        assertEquals(listOf("live"), pinned)
        assertEquals(listOf("gone"), ended, "an idle row swiped back is asked to be deleted")
        assertEquals(emptyList<String>(), opened, "and no conversation is opened")
    }

    @Test
    fun `a row inside a directory has no swipe actions and a swipe opens it`() {
        val pinned = ArrayList<String>()
        val ended = ArrayList<String>()
        val opened = ArrayList<String>()
        mount(pinned, ended, opened, inDirectory = true)

        compose.onNodeWithTag("session-row-live").performTouchInput { swipeRight() }
        settle()

        assertEquals(emptyList<String>(), pinned)
        assertEquals(emptyList<String>(), ended)
        assertEquals(listOf("live"), opened)
    }
}
