package app.hapi.companion.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.api.ModelCatalogApi
import app.hapi.protocol.wire.AddModelCatalogModelRequest
import app.hapi.protocol.wire.ModelCallAuditResponse
import app.hapi.protocol.wire.ModelCallAuditRow
import app.hapi.protocol.wire.ModelCatalogMachineAgentView
import app.hapi.protocol.wire.ModelCatalogMachineHolds
import app.hapi.protocol.wire.ModelCatalogMachineStatus
import app.hapi.protocol.wire.ModelCatalogModel
import app.hapi.protocol.wire.ModelCatalogSnapshot
import app.hapi.protocol.wire.ModelCatalogSourceClaude
import app.hapi.protocol.wire.ModelCatalogSourceView
import app.hapi.protocol.wire.ModelCatalogStatusResponse
import app.hapi.protocol.wire.SetModelCatalogModelsShownRequest
import app.hapi.protocol.wire.UpdateModelCatalogModelRequest
import app.hapi.protocol.wire.UpdateModelCatalogSourceRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class FakeModelCatalogApi(
    var status: ModelCatalogStatusResponse = sampleStatus(),
    var calls: ModelCallAuditResponse = ModelCallAuditResponse(
        retainedDays = 7,
        calls = listOf(
            ModelCallAuditRow(
                at = 1_700_000_000_000L,
                gateway = "Primary",
                model = "claude-sonnet-4",
                caller = "Office",
                provider = "Home",
                end = "ok",
                status = 200,
                durationMs = 420L,
            ),
        ),
    ),
) : ModelCatalogApi {
    var lastShownRequest: SetModelCatalogModelsShownRequest? = null
    var lastDiscoveredSourceId: String? = null
    var lastRecollectedMachineId: String? = null
    var disabledCalled: Boolean = false

    override suspend fun getModelCatalog(): ModelCatalogStatusResponse = status
    override suspend fun getModelCatalogCalls(machineId: String): ModelCallAuditResponse = calls
    override suspend fun updateModelCatalogSource(sourceId: String, request: UpdateModelCatalogSourceRequest): ModelCatalogStatusResponse = status
    override suspend fun addModelCatalogModel(request: AddModelCatalogModelRequest): ModelCatalogStatusResponse = status
    override suspend fun updateModelCatalogModel(modelId: String, request: UpdateModelCatalogModelRequest): ModelCatalogStatusResponse = status
    override suspend fun setModelCatalogModelsShown(request: SetModelCatalogModelsShownRequest): ModelCatalogStatusResponse {
        lastShownRequest = request
        val ids = request.ids.toSet()
        status = status.copy(
            catalog = status.catalog?.copy(
                models = status.catalog!!.models.map { m ->
                    if (m.id in ids) m.copy(shownInPicker = request.shown, tickChosen = true) else m
                },
            ),
        )
        return status
    }

    override suspend fun discoverModelCatalogSource(sourceId: String): ModelCatalogStatusResponse {
        lastDiscoveredSourceId = sourceId
        return status
    }

    override suspend fun recollectModelCatalogMachine(machineId: String): ModelCatalogStatusResponse {
        lastRecollectedMachineId = machineId
        return status
    }

    override suspend fun probeModelCatalogMachine(machineId: String): ModelCatalogStatusResponse = status
    override suspend fun deleteModelCatalogSource(sourceId: String): ModelCatalogStatusResponse = status
    override suspend fun deleteModelCatalogMachine(machineId: String): ModelCatalogStatusResponse = status
    override suspend fun acknowledgeModelCatalogUnreadable(): ModelCatalogStatusResponse = status
    override suspend fun deleteModelCatalogModel(modelId: String): ModelCatalogStatusResponse = status
    override suspend fun deleteModelCatalog(): ModelCatalogStatusResponse {
        disabledCalled = true
        status = ModelCatalogStatusResponse(disabled = true, unreadable = false, catalog = null, machines = status.machines)
        return status
    }
}

private fun sampleStatus(): ModelCatalogStatusResponse = ModelCatalogStatusResponse(
    disabled = false,
    broken = null,
    unreadable = false,
    catalog = ModelCatalogSnapshot(
        revision = 3L,
        updatedAt = 1_700_000_000_000L,
        sources = listOf(
            ModelCatalogSourceView(
                id = "src_11111111",
                name = "Primary Gateway",
                baseUrl = "https://llm.example.test/v1",
                claude = ModelCatalogSourceClaude(authEnvName = "ANTHROPIC_AUTH_TOKEN", fastModel = "haiku", context1m = false),
            ),
        ),
        models = listOf(
            ModelCatalogModel(
                id = "m_aaaaaaaa",
                sourceId = "src_11111111",
                model = "claude-sonnet-4",
                name = "Claude Sonnet 4",
                agents = listOf("claude"),
                shownInPicker = true,
            ),
        ),
    ),
    machines = listOf(
        ModelCatalogMachineStatus(
            machineId = "mach-home",
            name = "Home Mac",
            online = true,
            capable = true,
            collectedAt = 1_700_000_000_000L,
            relayConnected = true,
            claude = ModelCatalogMachineAgentView("managed"),
            dsh = ModelCatalogMachineAgentView("routes"),
            holds = ModelCatalogMachineHolds(claude = "src_11111111", dsh = emptyList()),
        ),
    ),
)

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ModelCatalogTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `viewmodel loads status toggles shown model discovers gateway and loads calls`(): Unit = runTest(UnconfinedTestDispatcher()) {
        val api = FakeModelCatalogApi()
        val vm = ModelCatalogViewModel(api, backgroundScope, loadOnInit = true)

        assertFalse(vm.state.value.loading)
        assertNotNull(vm.state.value.status?.catalog)
        assertEquals("mach-home", vm.state.value.selectedCallsMachineId)

        vm.toggleModelShown("m_aaaaaaaa", false)
        assertEquals(SetModelCatalogModelsShownRequest(listOf("m_aaaaaaaa"), false), api.lastShownRequest)
        assertFalse(vm.state.value.status!!.catalog!!.models.first().shownInPicker)

        vm.discoverSource("src_11111111")
        assertEquals("src_11111111", api.lastDiscoveredSourceId)

        vm.recollectMachine("mach-home")
        assertEquals("mach-home", api.lastRecollectedMachineId)

        vm.loadCalls("mach-home")
        assertEquals(1, vm.state.value.callsByMachine["mach-home"]?.response?.calls?.size)
        Unit
    }

    @Test
    fun `screen renders gateway models machine and triggers disable confirmation`() {
        val api = FakeModelCatalogApi()
        var disabled = false
        composeRule.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                SettingsModelsContent(
                    state = ModelCatalogScreenState(
                        loading = false,
                        status = api.status,
                        selectedCallsMachineId = "mach-home",
                        callsByMachine = mapOf("mach-home" to ModelCallsAuditState(loading = false, response = api.calls)),
                    ),
                    onBack = {},
                    onRetry = {},
                    onToggleModelShown = { _, _ -> },
                    onToggleManyShown = { _, _ -> },
                    onRenameSource = { _, _ -> },
                    onSetSourceAddress = { _, _ -> },
                    onSetSourceFastModel = { _, _ -> },
                    onSetSourceContext1m = { _, _ -> },
                    onDiscoverSource = {},
                    onDeleteSource = {},
                    onAddModel = { _, _, _ -> },
                    onRenameModel = { _, _ -> },
                    onDeleteModel = {},
                    onRecollectMachine = {},
                    onProbeMachine = {},
                    onForgetMachine = {},
                    onAcknowledgeUnreadable = {},
                    onDisableCatalog = { disabled = true },
                    onSelectCallsMachine = {},
                    onRefreshCalls = {},
                )
            }
        }

        composeRule.onNodeWithText("Primary Gateway").assertIsDisplayed()
        composeRule.onNodeWithText("Claude Sonnet 4").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Home Mac").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("models-disable-button").performScrollTo().performClick()
        composeRule.onNodeWithText("Turn off the shared model catalog? Machines will answer with their own model lists again.").assertIsDisplayed()
        composeRule.onAllNodesWithText("Turn off")[1].performClick()
        composeRule.waitForIdle()
        assertTrue(disabled)
    }
}
