package app.hapi.companion.ui.components

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The web client's own tests of where it puts its date picker
 * (`SessionDateFilter.test.ts`), on its numbers; and how a range is picked
 * (`selectDate` of `SessionDateRangePicker`).
 */
class HapiDatePickerTest {
    private fun position(
        top: Int,
        bottom: Int,
        right: Int,
        center: Int? = null,
        width: Int = 288,
        height: Int = 360,
        viewportWidth: Int = 400,
        viewportHeight: Int = 800,
    ) = datePickerPosition(top, bottom, right, center, width, height, viewportWidth, viewportHeight)

    @Test
    fun itStaysInsideTheScreenAndUnderTheRowWhenThereIsRoom() {
        assertEquals(DatePickerPosition(left = 92, top = 140, width = 288, maxHeight = 360), position(100, 132, 380))
    }

    @Test
    fun itOpensAboveTheRowWhenThereIsNoRoomBelow() {
        assertEquals(DatePickerPosition(left = 92, top = 282, width = 288, maxHeight = 360), position(650, 682, 380))
    }

    @Test
    fun itShrinksAndKeepsOffTheEdgesOnASmallScreen() {
        assertEquals(
            DatePickerPosition(left = 8, top = 8, width = 224, maxHeight = 384),
            position(100, 132, 40, width = 288, height = 720, viewportWidth = 240, viewportHeight = 400),
        )
    }

    @Test
    fun itIsCenteredOnTheListRatherThanOnTheRow() {
        assertEquals(DatePickerPosition(left = 56, top = 140, width = 288, maxHeight = 360), position(100, 132, 380, center = 200, viewportWidth = 800))
    }

    @Test
    fun aCenteredPickerKeepsOffANarrowScreensEdges() {
        assertEquals(8, position(100, 132, 380, center = 50).left)
    }

    @Test
    fun withNoListToCenterOnItEndsByTheRowsRightEdge() {
        assertEquals(92, position(100, 132, 380).left)
    }

    /** The home header's menu on a 412-wide screen: the row ends at 404, the picker (298 tall) is at 62,412 as in the web's shot. */
    @Test
    fun theMenuDateRowOnAPhone() {
        assertEquals(DatePickerPosition(left = 62, top = 412, width = 288, maxHeight = 298), position(368, 404, 146, center = 206, height = 298, viewportWidth = 412, viewportHeight = 915))
    }

    @Test
    fun aRangeIsPickedWithTwoDaysInEitherOrder() {
        val selection = DateRangeSelection(null, null)
        assertNull(selection.start)
        // The first day is the start; the range is not complete.
        assertFalse(selection.pick(30))
        assertEquals(30L, selection.start)
        assertNull(selection.end)
        // The second is the end, whichever came first.
        assertTrue(selection.pick(24))
        assertEquals(24L, selection.start)
        assertEquals(30L, selection.end)
        // A third day starts over: the range that was there is gone.
        assertFalse(selection.pick(20))
        assertEquals(20L, selection.start)
        assertNull(selection.end)
        assertTrue(selection.pick(22))
        assertEquals(22L, selection.end)
        selection.clear()
        assertNull(selection.start)
        assertNull(selection.end)
    }
}
