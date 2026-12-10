package app.hapi.companion.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.hapi.companion.R
import app.hapi.companion.feature.sessions.ChatOpenTarget
import app.hapi.companion.feature.sessions.CreateBotDialog
import app.hapi.companion.feature.sessions.MarkAllReadDialog
import app.hapi.companion.feature.sessions.SessionExportSupport
import app.hapi.companion.feature.sessions.SessionViewMenu
import app.hapi.companion.feature.sessions.SessionListScreen
import app.hapi.companion.feature.sessions.SessionListViewModel
import app.hapi.data.store.BotListState
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton


/** Session list with a full-width search mode and the sort and filter menu under the header's button. */
@Composable
fun HomeScreen(
    viewModel: SessionListViewModel,
    activeHubUrl: String,
    pairedHubs: List<String>,
    onSwitchHub: (String) -> Unit,
    onPairAnotherHub: () -> Unit,
    onSignOut: () -> Unit,
    onOpenSession: (sessionId: String, target: ChatOpenTarget?) -> Unit,
    /** "+" FAB on the session list → new-session form (B-M3d). */
    onNewSession: (() -> Unit)? = null,
    onNewSessionInGroup: ((machineId: String?, directory: String) -> Unit)? = null,
    /** Hub menu → settings scaffold (B-M4e). */
    onOpenSettings: (() -> Unit)? = null,
    /** null ⇒ no export entry in the session's menu (tests / previews). */
    sessionExport: SessionExportSupport? = null,
    /** Global connection banner state; null hides the banner (slice C-①). */
    connectionChrome: ConnectionChrome? = null,
    /** Runner version-skew banner state; null hides the banner (slice C-②). */
    runnerSkewChrome: RunnerSkewChrome? = null,
    /** Browse workspace roots; hidden when the parent route has none. */
    onBrowse: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsState()
    val botListState by viewModel.botListState.collectAsState()
    val machines by viewModel.machinesList.collectAsState()
    val botsSupported = botListState is BotListState.Loaded
    // The web header's summary line (`MachineSummaryRow`): the machine's name
    // and session count — the one a filter selects, or the hub's only machine.
    val machineLine = remember(state.machineFilters, state.activeMachineFilter) {
        val filters = state.machineFilters
        (state.activeMachineFilter?.let { id -> filters.firstOrNull { it.id == id } } ?: filters.singleOrNull())
            ?.let { it.label to it.sessionCount }
    }
    var searchExpanded by rememberSaveable(activeHubUrl) { mutableStateOf(state.searchQuery.isNotEmpty()) }
    var viewMenuOpen by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    var showSignOutConfirm by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    var showMarkAllReadConfirm by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    var createBotOpen by rememberSaveable(activeHubUrl) { mutableStateOf(false) }

    Scaffold(
        topBar = {
            HomeTopBar(
                activeHubUrl = activeHubUrl,
                pairedHubs = pairedHubs,
                // Web's dot: any filter or a non-default order.
                hasActiveFilters = state.isCustomized,
                connectionStatus = state.connectionStatus,
                searchExpanded = searchExpanded,
                searchQuery = state.searchQuery,
                onOpenSearch = { searchExpanded = true },
                onSearchQueryChange = viewModel::setSearchQuery,
                // The search's scope toggle (web's metadata/content switch):
                // the mode rides in uiState, switching keeps the query text.
                searchMode = state.searchMode,
                onSearchModeChange = viewModel::setSearchMode,
                // Include/exclude for the metadata search (web `searchMatchMode`):
                // the leading menu beside the scope endcap.
                searchMatchMode = state.searchMatchMode,
                onSearchMatchModeChange = viewModel::setSearchMatchMode,
                contentSearchAvailable = viewModel.contentSearchAvailable,
                onCloseSearch = {
                    viewModel.setSearchQuery("")
                    searchExpanded = false
                },
                onOpenFilters = { viewMenuOpen = true },
                onSwitchHub = onSwitchHub,
                onPairAnotherHub = onPairAnotherHub,
                onOpenSettings = onOpenSettings,
                onSignOut = { showSignOutConfirm = true },
                onNewSession = onNewSession,
                onBrowse = onBrowse,
                onNewBot = if (botsSupported) { { createBotOpen = true } } else null,
                machine = machineLine,
                viewMenuOpen = viewMenuOpen,
                // A touch outside the menu, or outside the date picker it opens, closes it.
                onViewMenuDismiss = { viewMenuOpen = false },
                // Only while something is unread, as on the web.
                markAllRead = if (state.unreadCount > 0) {
                    state.unreadCount to { showMarkAllReadConfirm = true }
                } else {
                    null
                },
                viewMenu = {
                    SessionViewMenu(
                        state = state,
                        onSelectSort = viewModel::setSort,
                        onSetActiveFirst = viewModel::setActiveFirst,
                        onSelectStatus = viewModel::setStatusFilter,
                        onSetUnreadOnly = viewModel::setUnreadOnly,
                        onSelectMachine = viewModel::setMachineFilter,
                        onDateRangeChange = viewModel::setDateRange,
                        onClearDates = viewModel::clearDateRange,
                        onDismissRequest = { viewMenuOpen = false },
                        onReset = viewModel::resetView,
                        onSetWorkingOnly = viewModel::setWorkingOnly,
                        onSetScratchlistOnly = viewModel::setScratchlistOnly,
                    )
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            connectionChrome?.let { GlobalConnectionBanner(it) }
            runnerSkewChrome?.let { RunnerSkewBanner(it) }
            SessionListScreen(
                viewModel = viewModel,
                onOpenSession = onOpenSession,
                modifier = Modifier.fillMaxSize(),
                sessionExport = sessionExport,
                onNewSessionInGroup = onNewSessionInGroup,
                // The web's empty state has the same two buttons its header does.
                onNewSession = onNewSession,
                onBrowse = onBrowse,
                onForkSession = if (viewModel.sessionForkAvailable) viewModel::requestSessionFork else null,
            )
        }
    }

    if (showMarkAllReadConfirm) {
        MarkAllReadDialog(
            count = state.unreadCount,
            onConfirm = {
                viewModel.markAllSessionsRead()
                showMarkAllReadConfirm = false
            },
            onDismiss = { showMarkAllReadConfirm = false },
        )
    }

    if (createBotOpen) {
        CreateBotDialog(
            machines = machines,
            checkAgentAvailability = viewModel::checkBotAgentAvailability,
            onCreateBot = viewModel::createBot,
            onCreated = { bot ->
                createBotOpen = false
                bot.homeChatSessionId?.let { onOpenSession(it, null) }
            },
            onDismiss = { createBotOpen = false },
        )
    }

    if (showSignOutConfirm) {
        HapiAlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            title = { Text(stringResource(R.string.home_sign_out)) },
            text = { Text(stringResource(R.string.home_sign_out_message)) },
            confirmButton = {
                HapiDialogConfirmButton(
                    stringResource(R.string.home_sign_out),
                    onClick = {
                        showSignOutConfirm = false
                        onSignOut()
                    },
                    variant = HapiButtonVariant.Destructive,
                )
            },
            dismissButton = {
                HapiDialogDismissButton(stringResource(R.string.home_cancel), onClick = { showSignOutConfirm = false })
            },
        )
    }
}
