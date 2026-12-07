package app.hapi.companion.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class ComposerToolbarLayoutTest {

    @Test
    fun `normalize preserves order and appends missing defaults`() {
        val layout = ComposerToolbarLayout.normalize(
            mode = ComposerToolbarLayoutMode.SPLIT,
            rawLeft = listOf(ComposerToolbarItemId.SETTINGS),
            rawRight = listOf(ComposerToolbarItemId.ABORT, ComposerToolbarItemId.SETTINGS),
            rawHidden = listOf(ComposerToolbarItemId.SCHEDULE),
        )
        assertEquals(ComposerToolbarLayoutMode.SPLIT, layout.mode)
        assertEquals(
            listOf(
                ComposerToolbarItemId.SETTINGS,
                ComposerToolbarItemId.ATTACHMENT,
                ComposerToolbarItemId.SCRATCHLIST,
            ),
            layout.left,
        )
        assertEquals(listOf(ComposerToolbarItemId.ABORT), layout.right)
        assertEquals(listOf(ComposerToolbarItemId.SCHEDULE), layout.hidden)
    }

    @Test
    fun `json round trip and moveItem update group cleanly`() {
        val moved = ComposerToolbarLayout.DEFAULT
            .copy(mode = ComposerToolbarLayoutMode.SPLIT)
            .moveItem(ComposerToolbarItemId.ABORT, ComposerToolbarGroup.RIGHT)
            .moveItem(ComposerToolbarItemId.SCHEDULE, ComposerToolbarGroup.HIDDEN)

        val decoded = ComposerToolbarLayout.decodeJson(moved.encodeJson())
        assertEquals(moved, decoded)
        assertEquals(ComposerToolbarGroup.RIGHT, decoded.groupOf(ComposerToolbarItemId.ABORT))
        assertEquals(ComposerToolbarGroup.HIDDEN, decoded.groupOf(ComposerToolbarItemId.SCHEDULE))
    }

    @Test
    fun `a single toolbar can reorder across the split boundary`() {
        val settings = ComposerToolbarItemId.SETTINGS
        val abort = ComposerToolbarItemId.ABORT
        val layout = ComposerToolbarLayout.DEFAULT.moveItem(abort, ComposerToolbarGroup.RIGHT)
        val lastIndex = layout.left.lastIndex
        val reordered = layout.moveByOffset(abort, -1)
        assertEquals(layout.left.take(lastIndex) + abort, reordered.left)
        assertEquals(listOf(layout.left.last()), reordered.right)
        assertEquals(layout, reordered.moveByOffset(abort, 1))
        assertEquals(layout, layout.moveByOffset(abort, 1))
        assertEquals(layout, layout.moveByOffset(settings, 0))
    }

    @Test
    fun `split and hidden items only reorder within their group`() {
        val abort = ComposerToolbarItemId.ABORT
        val schedule = ComposerToolbarItemId.SCHEDULE
        val scratchlist = ComposerToolbarItemId.SCRATCHLIST
        val layout = ComposerToolbarLayout.DEFAULT.copy(mode = ComposerToolbarLayoutMode.SPLIT)
            .moveItem(abort, ComposerToolbarGroup.RIGHT)
            .moveItem(schedule, ComposerToolbarGroup.HIDDEN)
            .moveItem(scratchlist, ComposerToolbarGroup.HIDDEN)

        assertEquals(layout, layout.moveByOffset(abort, -1))
        val reordered = layout.moveByOffset(scratchlist, -1)
        assertEquals(listOf(scratchlist, schedule), reordered.hidden)
        assertEquals(layout.left, reordered.left)
        assertEquals(layout.right, reordered.right)
    }
}
