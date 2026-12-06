package app.hapi.companion.feature.sessions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the page says of a model it cannot use where the session runs — on a
 * refused switch and on a greyed row alike — in the device's language
 * (English here).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class ModelUnavailableWordsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a refused model switch is said in the page's words, by the hub's reason code`() {
        assertEquals("That machine is offline", DialogRefusal.ModelUnavailable("machine-offline").words(context))
        assertEquals(
            "This session was started before the model list existed. Reopen it once to switch to a model of another gateway.",
            DialogRefusal.ModelUnavailable("session-started-before-catalog").words(context),
        )
        assertEquals(
            "This session was resumed from a terminal. Reopen it once to switch to a model of another gateway.",
            DialogRefusal.ModelUnavailable("session-started-locally").words(context),
        )
        // A code the page does not know, or none: the general sentence — never the hub's English.
        assertEquals("This machine can't use it", DialogRefusal.ModelUnavailable("made-up").words(context))
        assertEquals("This machine can't use it", DialogRefusal.ModelUnavailable(null).words(context))
    }

    @Test
    fun `a greyed row carries the same sentence for the same code`() {
        assertEquals("That machine's hapi needs an update", modelUnavailableReason(context, "machine-old-runner"))
        assertEquals("Wrong key", modelUnavailableReason(context, "http-401"))
        assertEquals("This machine can't connect", modelUnavailableReason(context, "network"))
        assertEquals("This machine can't use it", modelUnavailableReason(context, "not-mounted"))
    }
}
