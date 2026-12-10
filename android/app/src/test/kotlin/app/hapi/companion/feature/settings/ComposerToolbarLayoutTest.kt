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
                ComposerToolbarItemId.EXPAND,
                ComposerToolbarItemId.TERMINAL,
                ComposerToolbarItemId.SCRATCHLIST,
            ),
            layout.left,
        )
        assertEquals(listOf(ComposerToolbarItemId.ABORT), layout.right)
        assertEquals(listOf(ComposerToolbarItemId.SCHEDULE), layout.hidden)
    }

    @Test
    fun `the default row has expand between settings and scratchlist`() {
        assertEquals(
            listOf(
                ComposerToolbarItemId.ATTACHMENT,
                ComposerToolbarItemId.SETTINGS,
                ComposerToolbarItemId.EXPAND,
                ComposerToolbarItemId.TERMINAL,
                ComposerToolbarItemId.SCRATCHLIST,
                ComposerToolbarItemId.SCHEDULE,
                ComposerToolbarItemId.ABORT,
            ),
            ComposerToolbarLayout.DEFAULT.visibleLeftItems(),
        )
        assertEquals("expand", ComposerToolbarItemId.EXPAND.storageKey)
        assertEquals(ComposerToolbarItemId.EXPAND, ComposerToolbarItemId.fromStorageKey("expand"))
    }

    @Test
    fun `the terminal item is the web's id and is appended to a layout stored before it`() {
        assertEquals("terminal", ComposerToolbarItemId.TERMINAL.storageKey)
        assertEquals(ComposerToolbarItemId.TERMINAL, ComposerToolbarItemId.fromStorageKey("terminal"))
        // What this client wrote in P6i: attachment, settings, expand, scratchlist, schedule, abort.
        val legacy = """{"mode":"left","left":["attachment","settings","expand","scratchlist","schedule","abort"],"right":[],"hidden":[]}"""
        val layout = ComposerToolbarLayout.decodeJson(legacy)
        assertEquals(
            listOf(
                ComposerToolbarItemId.ATTACHMENT,
                ComposerToolbarItemId.SETTINGS,
                ComposerToolbarItemId.EXPAND,
                ComposerToolbarItemId.SCRATCHLIST,
                ComposerToolbarItemId.SCHEDULE,
                ComposerToolbarItemId.ABORT,
                // Appended at the end, as the Web's normalize appends an item it has never seen.
                ComposerToolbarItemId.TERMINAL,
            ),
            layout.left,
        )
        assertEquals(ComposerToolbarGroup.LEFT, layout.groupOf(ComposerToolbarItemId.TERMINAL))
        // And it round-trips as a native item from then on.
        val moved = layout.moveItem(ComposerToolbarItemId.TERMINAL, ComposerToolbarGroup.RIGHT)
        assertEquals(moved, ComposerToolbarLayout.decodeJson(moved.encodeJson()))
        assertEquals(listOf(ComposerToolbarItemId.TERMINAL), moved.right)
    }

    @Test
    fun `a web layout that has the terminal item imports it without a residual copy`() {
        // The Web's own stored layout: `terminal` sits after its model/effort
        // pickers, which this client keeps opaque (`fast`, `model`, `effort`).
        val web = """{"mode":"split","left":["attachment","fast","model","settings"],"right":["expand","effort"],"hidden":["terminal","abort"]}"""
        val layout = SettingsBackupValueCodecs.decodeToolbar(web)
        assertEquals(ComposerToolbarItemId.TERMINAL, layout.hidden.first())
        // `terminal` is native now: the residual is only the items this client
        // has no button for, and exporting merges the two without writing it twice.
        val residual = SettingsBackupValueCodecs.toolbarResidual(web)
        // Only the pickers this client has no button for are left opaque.
        assertEquals(true, residual?.contains("\"fast\""))
        val exported = SettingsBackupValueCodecs.encodeToolbar(layout, residual)!!
        val hidden = exported.substringAfter("\"hidden\":[").substringBefore("]")
        assertEquals(1, hidden.split("terminal").size - 1, "terminal is written once")
    }

    @Test
    fun `a layout stored before expand existed gets the item appended`() {
        // What the client wrote before P6i: no `expand` anywhere.
        val legacy = """{"mode":"left","left":["attachment","settings","scratchlist","schedule","abort"],"right":[],"hidden":[]}"""
        val layout = ComposerToolbarLayout.decodeJson(legacy)
        assertEquals(
            listOf(
                ComposerToolbarItemId.ATTACHMENT,
                ComposerToolbarItemId.SETTINGS,
                ComposerToolbarItemId.SCRATCHLIST,
                ComposerToolbarItemId.SCHEDULE,
                ComposerToolbarItemId.ABORT,
                // Appended in the default row's order, as the Web's normalize appends an
                // item its stored layout lacks — P6i's expand, then P6l's terminal.
                ComposerToolbarItemId.EXPAND,
                ComposerToolbarItemId.TERMINAL,
            ),
            layout.left,
        )
        assertEquals(ComposerToolbarGroup.LEFT, layout.groupOf(ComposerToolbarItemId.EXPAND))
        // And it round-trips as part of the layout from then on, so a Web/client
        // hand-off keeps it where the operator moved it.
        val moved = layout.moveItem(ComposerToolbarItemId.EXPAND, ComposerToolbarGroup.RIGHT)
        assertEquals(moved, ComposerToolbarLayout.decodeJson(moved.encodeJson()))
        assertEquals(listOf(ComposerToolbarItemId.EXPAND), moved.right)
    }

    @Test
    fun `an expanded-layout backup keeps the expand item native`() {
        // The Web's stored layout: `expand` sits third, as its default row has it.
        val web = """{"mode":"left","left":["attachment","settings","expand","scratchlist","schedule","abort"],"right":[],"hidden":[]}"""
        val layout = ComposerToolbarLayout.decodeJson(web)
        assertEquals(ComposerToolbarItemId.EXPAND, layout.left[2])
        // Nothing about it is left over as an opaque Web-only item any more.
        assertEquals(null, SettingsBackupValueCodecs.toolbarResidual(web))
        assertEquals(layout, SettingsBackupValueCodecs.decodeToolbar(web))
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
