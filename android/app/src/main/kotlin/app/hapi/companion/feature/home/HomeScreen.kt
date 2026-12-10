package app.hapi.companion.feature.home

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.hapi.companion.R
import app.hapi.companion.feature.sessions.ChatOpenTarget
import app.hapi.companion.feature.sessions.CreateBotDialog
import app.hapi.companion.feature.sessions.FueFeature
import app.hapi.companion.feature.sessions.FuePrefs
import app.hapi.companion.feature.sessions.FueStatus
import app.hapi.companion.feature.sessions.MachineStrip
import app.hapi.companion.feature.sessions.MarkAllReadDialog
import app.hapi.companion.feature.sessions.SessionExportSupport
import app.hapi.companion.feature.sessions.SessionListScreen
import app.hapi.companion.feature.sessions.SessionListUiState
import app.hapi.companion.feature.sessions.SessionListViewModel
import app.hapi.companion.feature.sessions.SessionViewMenu
import app.hapi.protocol.wire.SessionRestartResponse
import app.hapi.protocol.wire.SessionRestartRun
import app.hapi.companion.feature.sessions.machineStripFor
import app.hapi.companion.feature.sessions.status
import app.hapi.data.store.BotListState
import app.hapi.companion.ui.components.FueCalloutTexts
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton
import kotlinx.coroutines.launch


/**
 * The header's machine line (web `MachineSummaryRow`'s name and count): the
 * machine a filter selects, or the hub's only one — null when several machines
 * are listed unfiltered (naming one would be a guess), and null while the list
 * itself names it, which its chips and summary row do from 768dp of pane width
 * ([machineStripFor]). The phone keeps the line; the wide layout does not say
 * the same thing twice.
 */
internal fun headerMachineLine(widthDp: Int, state: SessionListUiState): Pair<String, Int>? {
    if (machineStripFor(widthDp, state) != MachineStrip.NONE) return null
    val named = state.activeMachineFilter?.let { id -> state.machineFilters.firstOrNull { it.id == id } }
        ?: state.machineFilters.singleOrNull()
        ?: state.machineSummary
    return named?.let { it.label to it.sessionCount }
}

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
    /**
     * First-sighting acknowledgements (web `useFue`: the sort & filter menu and
     * the search scope endcap). Null — tests and previews without an app graph
     * — simply draws no badges.
     */
    fuePrefs: FuePrefs? = null,
    /**
     * `POST /api/sessions/:id/restart` (web `api.restartSession`), for an active
     * row's "Restart session": its process ended and the session opened again on
     * the build its machine's runner starts now. Null ⇒ the row menu has no such
     * row (tests and previews without a hub's routes).
     */
    restartSession: (suspend (String) -> SessionRestartResponse)? = null,
    /** `GET /api/maintenance/sessions/restart-all`: the run of the moment, which the restart row stands down for. */
    currentRestartRun: (suspend () -> SessionRestartRun?)? = null,
) {
    val state by viewModel.uiState.collectAsState()
    val botListState by viewModel.botListState.collectAsState()
    val machines by viewModel.machinesList.collectAsState()
    val botsSupported = botListState is BotListState.Loaded
    var searchExpanded by rememberSaveable(activeHubUrl) { mutableStateOf(state.searchQuery.isNotEmpty()) }
    var viewMenuOpen by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    var showSignOutConfirm by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    var showMarkAllReadConfirm by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    var createBotOpen by rememberSaveable(activeHubUrl) { mutableStateOf(false) }
    // Which of the two affordances are still to be introduced (web `useFue`'s
    // status), and the one being introduced right now: its dot stops pulsing
    // and its explainer shows until the operator dismisses it — then the store
    // remembers, for good.
    var fueAcknowledged by remember { mutableStateOf(emptySet<FueFeature>()) }
    var fueEngaging by rememberSaveable(activeHubUrl) { mutableStateOf<String?>(null) }
    val fueScope = rememberCoroutineScope()
    LaunchedEffect(fuePrefs) {
        fuePrefs?.acknowledged?.collect { fueAcknowledged = it }
    }
    val acknowledgeFue: (FueFeature) -> Unit = { feature ->
        fueEngaging = null
        if (fuePrefs != null) fueScope.launch { fuePrefs.acknowledge(feature) }
    }
    val fueEngaged = fueEngaging?.let(FueFeature::fromStorageKey)
    // The sort & filter menu's own explainer (web `FueCallout`): while its badge
    // is unseen or being introduced — opened once — and never after.
    val viewMenuFue = if (
        fuePrefs != null && FueFeature.SESSION_LIST_VIEW_MENU.status(fueAcknowledged, fueEngaged) != FueStatus.ACKNOWLEDGED
    ) {
        FueCalloutTexts(
            title = stringResource(R.string.sessions_view_fue_title),
            body = stringResource(R.string.sessions_view_fue_body),
            dismissLabel = stringResource(R.string.fue_got_it),
            closeLabel = stringResource(R.string.fue_close_aria_label),
            onDismiss = { acknowledgeFue(FueFeature.SESSION_LIST_VIEW_MENU) },
        )
    } else {
        null
    }

    // The list names the machine itself from 768dp (its chips, or the single
    // machine's summary row); below it the header carries the name and count
    // instead. The box is measured as this pane is, which is what the list gets.
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val machineLine = headerMachineLine(maxWidth.value.toInt(), state)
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
                    // First-sighting badges on the sort & filter button and, inside the
                    // search field, on the scope endcap (web `useFue`).
                    fueAcknowledged = fueAcknowledged,
                    fueEngaging = fueEngaged,
                    onFueEngage = { feature -> fueEngaging = feature.storageKey },
                    onFueAcknowledge = acknowledgeFue,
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
                            // Web `sessions.view.activeOnly`: the transient "Active
                            // now" lens, right under "Unread only". Reset clears it
                            // with the other filters (`hasActiveFilters` counts it,
                            // so the toolbar carries its dot).
                            onSetActiveOnly = viewModel::setActiveOnly,
                            onSelectMachine = viewModel::setMachineFilter,
                            onDateRangeChange = viewModel::setDateRange,
                            onClearDates = viewModel::clearDateRange,
                            onDismissRequest = { viewMenuOpen = false },
                            onReset = viewModel::resetView,
                            onSetWorkingOnly = viewModel::setWorkingOnly,
                            onSetScratchlistOnly = viewModel::setScratchlistOnly,
                            fueCallout = viewMenuFue,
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
                    restartSession = restartSession,
                    currentRestartRun = currentRestartRun,
                )
            }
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
