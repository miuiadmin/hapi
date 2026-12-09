package app.hapi.companion.di

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import app.hapi.companion.feature.sessions.GroupDisplaySettings
import app.hapi.companion.feature.sessions.SessionGroupDisplayPrefs
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * [SessionGroupDisplayPrefs] over the group DataStore (the collapse overrides'
 * store, a different key per hub): one JSON blob per hub, `display:$hubKey`.
 * Unreadable prefs degrade to no settings (ThemePrefs precedent).
 */
internal class DataStoreSessionGroupDisplayPrefs(
    private val dataStore: DataStore<Preferences>,
) : SessionGroupDisplayPrefs {

    override fun settings(hubKey: String): Flow<GroupDisplaySettings> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> SessionGroupDisplayPrefs.decode(prefs[key(hubKey)]) }
        .distinctUntilChanged()

    override suspend fun setName(hubKey: String, groupKey: String, name: String?) {
        update(hubKey) { current ->
            val names = current.names.toMutableMap()
            if (name.isNullOrBlank()) names.remove(groupKey) else names[groupKey] = name.trim()
            current.copy(names = names)
        }
    }

    override suspend fun setPinned(hubKey: String, groupKey: String, pinned: Boolean) {
        update(hubKey) { current ->
            val pinnedKeys = current.pinned.toMutableSet()
            if (pinned) pinnedKeys += groupKey else pinnedKeys -= groupKey
            current.copy(pinned = pinnedKeys)
        }
    }

    override suspend fun replace(hubKey: String, settings: GroupDisplaySettings) {
        dataStore.edit { prefs ->
            if (settings.names.isEmpty() && settings.pinned.isEmpty()) prefs.remove(key(hubKey))
            else prefs[key(hubKey)] = SessionGroupDisplayPrefs.encode(settings)
        }
    }

    private suspend fun update(hubKey: String, edit: (GroupDisplaySettings) -> GroupDisplaySettings) {
        dataStore.edit { prefs ->
            prefs[key(hubKey)] = SessionGroupDisplayPrefs.encode(edit(SessionGroupDisplayPrefs.decode(prefs[key(hubKey)])))
        }
    }

    private fun key(hubKey: String): Preferences.Key<String> = stringPreferencesKey("display:$hubKey")
}
