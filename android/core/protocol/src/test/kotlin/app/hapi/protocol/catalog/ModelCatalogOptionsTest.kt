package app.hapi.protocol.catalog

import app.hapi.protocol.wire.DshModelSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The picker rows of a list the hub's model catalog answered, as the web
 * builds them (`web/src/components/AssistantChat/modelOptions.ts`
 * `buildDshCatalogPickerOptions`): grouped by gateway, the unreachable rows
 * greyed out with the hub's code, the session's row marked. Names are made up.
 */
class ModelCatalogOptionsTest {

    private val home = DshModelSummary(
        modelId = """["hapi-11111111","made-up-model"]""", name = "Made-up",
        sourceId = "src_aaaaaaaa", sourceName = "gw-home", available = true,
    )
    private val away = DshModelSummary(
        modelId = """["hapi-22222222","made-up-model"]""", name = "Made-up",
        sourceId = "src_bbbbbbbb", sourceName = "gw-away", available = false, unavailableReason = "machine-offline",
    )
    private val awaySecond = DshModelSummary(
        modelId = """["hapi-22222222","made-up-small"]""", name = null,
        sourceId = "src_bbbbbbbb", sourceName = "gw-away", available = true,
    )

    @Test
    fun `a list the runner answered itself is Default and the flat rows`() {
        val options = ModelCatalog.dshModelOptions(listOf(home, away), catalogRevision = null, currentModel = away.modelId)!!
        assertEquals(
            listOf(
                CatalogOption(null, "Default"),
                CatalogOption(home.modelId, "Made-up"),
                CatalogOption(away.modelId, "Made-up"),
            ),
            options,
        )
        assertTrue(options.all { it.enabled })
        assertTrue(options.none { it.isCurrent })
    }

    @Test
    fun `a list from the catalog groups rows by gateway and greys out the unreachable ones with the hub's code`() {
        val options = ModelCatalog.dshModelOptions(listOf(home, away, awaySecond), catalogRevision = 7, currentModel = null)!!
        assertEquals(listOf(null, home.modelId, away.modelId, awaySecond.modelId), options.map { it.value })
        assertEquals(listOf("Default", "Made-up", "Made-up", awaySecond.modelId), options.map { it.label })
        assertEquals(listOf(null, "gw-home", "gw-away", "gw-away"), options.map { it.group })
        assertEquals(listOf(true, true, false, true), options.map { it.enabled })
        assertEquals(listOf(null, null, "machine-offline", null), options.map { it.unavailableReason })
        assertEquals(listOf(null, "src_aaaaaaaa", "src_bbbbbbbb", "src_bbbbbbbb"), options.map { it.sourceId })
    }

    @Test
    fun `the hub's own mark of the session's row is kept`() {
        val marked = awaySecond.copy(isCurrent = true)
        val options = ModelCatalog.dshModelOptions(listOf(home, away, marked), catalogRevision = 7, currentModel = "something-else")!!
        assertEquals(listOf(false, false, false, true), options.map { it.isCurrent })
    }

    @Test
    fun `without the hub's mark the session's value names the row`() {
        val options = ModelCatalog.dshModelOptions(listOf(home, away, awaySecond), catalogRevision = 7, currentModel = away.modelId)!!
        assertEquals(listOf(false, false, true, false), options.map { it.isCurrent })
        // The greyed row is still where the session is: marked, and not pickable.
        assertFalse(options[2].enabled)
    }

    @Test
    fun `a value under a route the list no longer uses is found through the session's gateway`() {
        val stored = """["deepseek-official","made-up-small"]"""
        val options = ModelCatalog.dshModelOptions(
            listOf(home, away, awaySecond), catalogRevision = 7, currentModel = stored, currentSourceId = "src_bbbbbbbb",
        )!!
        assertEquals(listOf(false, false, false, true), options.map { it.isCurrent })
        // Without the gateway it is a model no row lists: a row of its own under Default.
        val unowned = ModelCatalog.dshModelOptions(
            listOf(home, away, awaySecond), catalogRevision = 7, currentModel = stored, currentSourceId = null,
        )!!
        assertEquals(listOf(null, stored, home.modelId, away.modelId, awaySecond.modelId), unowned.map { it.value })
        assertEquals(listOf(false, true, false, false, false), unowned.map { it.isCurrent })
        assertEquals("made-up-small", unowned[1].label)
    }

    @Test
    fun `a session on a model no row lists keeps a row of its own under Default`() {
        val options = ModelCatalog.dshModelOptions(listOf(home), catalogRevision = 7, currentModel = "made-up-gone")!!
        assertEquals(listOf(null, "made-up-gone", home.modelId), options.map { it.value })
        assertEquals(listOf(false, true, false), options.map { it.isCurrent })
        assertTrue(options.all { it.enabled })
    }

    @Test
    fun `a session on the default model marks Default`() {
        val options = ModelCatalog.dshModelOptions(listOf(home), catalogRevision = 7, currentModel = "default")!!
        assertEquals(listOf(true, false), options.map { it.isCurrent })
    }

    @Test
    fun `an empty list is no list`() {
        assertNull(ModelCatalog.dshModelOptions(emptyList(), catalogRevision = 7, currentModel = null))
        assertNull(ModelCatalog.dshModelOptions(emptyList(), catalogRevision = null, currentModel = null))
    }

    @Test
    fun `a dsh value is the route and the model of a two-string tuple`() {
        assertEquals("deepseek-official" to "made-up-model", ModelCatalog.parseDshModelValue("""["deepseek-official","made-up-model"]"""))
        assertNull(ModelCatalog.parseDshModelValue("""["only-one"]"""))
        assertNull(ModelCatalog.parseDshModelValue("""["a","b","c"]"""))
        assertNull(ModelCatalog.parseDshModelValue("""["a",1]"""))
        assertNull(ModelCatalog.parseDshModelValue("""["","b"]"""))
        assertNull(ModelCatalog.parseDshModelValue("made-up-model"))
        assertNull(ModelCatalog.parseDshModelValue("not json"))
    }
}
