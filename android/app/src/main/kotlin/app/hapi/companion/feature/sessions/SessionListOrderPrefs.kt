package app.hapi.companion.feature.sessions

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import app.hapi.protocol.wire.SessionListOrder
import app.hapi.protocol.wire.SessionListSort
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Session-list view persistence (sort key + Active first + the persisted
 * status/unread-only filters). The web stores all of these in one place
 * (`useSessionListView` localStorage keys, observed across tabs); Android
 * splits it into ordering plus the two persisted row filters — the remaining
 * sheet conditions stay transient on the ViewModel.
 */
interface SessionListOrderStore {
    val order: Flow<SessionListOrder>
    suspend fun setSort(sort: SessionListSort)
    suspend fun setActiveFirst(enabled: Boolean)

    /**
     * Web `hapi-session-list-status` twin: the stored "Show" filter, or null
     * for the default (All). Default implementation = not persisted
     * (transient, the pre-parity behavior).
     */
    val status: Flow<SessionListStatus?>
        get() = flowOf(null)

    /** Web `hapi-session-list-unread-only` twin: null = default (off). */
    val unreadOnly: Flow<Boolean?>
        get() = flowOf(null)

    suspend fun setStatus(status: SessionListStatus?) {}

    suspend fun setUnreadOnly(enabled: Boolean) {}
}

/** Not persisted: tests, previews and surfaces that keep a fixed order (share picker passes the base order). */
class InMemorySessionListOrderStore(initial: SessionListOrder = SessionListOrder.Default) : SessionListOrderStore {
    private val state = MutableStateFlow(initial)
    override val order: Flow<SessionListOrder> = state
    override suspend fun setSort(sort: SessionListSort) = state.update { it.copy(sort = sort) }
    override suspend fun setActiveFirst(enabled: Boolean) = state.update { it.copy(activeFirst = enabled) }
}

/**
 * App-wide persistence over the `hapi_prefs` DataStore. Defaults are stored
 * as absent keys (web removes its keys too), so a changed default reaches
 * users who never chose; unreadable prefs degrade to defaults. Scope is
 * app-wide like the web's localStorage: machine ids and session lists differ
 * per hub, but one view choice follows the operator (web never scoped it).
 */
class SessionListOrderPrefs(private val dataStore: DataStore<Preferences>) : SessionListOrderStore {

    override val order: Flow<SessionListOrder> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            SessionListOrder(
                sort = SessionListSort.fromStorageKey(prefs[SORT_KEY]),
                activeFirst = prefs[ACTIVE_FIRST_KEY] ?: SessionListOrder.Default.activeFirst,
            )
        }
        .distinctUntilChanged()

    override val status: Flow<SessionListStatus?> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> prefs[STATUS_KEY]?.let(SessionListStatus::fromStorageKey) }
        .distinctUntilChanged()

    override val unreadOnly: Flow<Boolean?> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> prefs[UNREAD_ONLY_KEY] }
        .distinctUntilChanged()

    override suspend fun setSort(sort: SessionListSort) {
        dataStore.edit {
            if (sort == SessionListOrder.Default.sort) it.remove(SORT_KEY) else it[SORT_KEY] = sort.storageKey
        }
    }

    override suspend fun setActiveFirst(enabled: Boolean) {
        dataStore.edit {
            if (enabled == SessionListOrder.Default.activeFirst) it.remove(ACTIVE_FIRST_KEY) else it[ACTIVE_FIRST_KEY] = enabled
        }
    }

    override suspend fun setStatus(status: SessionListStatus?) {
        dataStore.edit {
            if (status == null || status == SessionListStatus.All) it.remove(STATUS_KEY) else it[STATUS_KEY] = status.storageKey
        }
    }

    override suspend fun setUnreadOnly(enabled: Boolean) {
        dataStore.edit {
            if (!enabled) it.remove(UNREAD_ONLY_KEY) else it[UNREAD_ONLY_KEY] = true
        }
    }

    companion object {
        val SORT_KEY: Preferences.Key<String> = stringPreferencesKey("session_list_sort")
        val ACTIVE_FIRST_KEY: Preferences.Key<Boolean> = booleanPreferencesKey("session_list_active_first")
        val STATUS_KEY: Preferences.Key<String> = stringPreferencesKey("session_list_status")
        val UNREAD_ONLY_KEY: Preferences.Key<Boolean> = booleanPreferencesKey("session_list_unread_only")
    }
}
