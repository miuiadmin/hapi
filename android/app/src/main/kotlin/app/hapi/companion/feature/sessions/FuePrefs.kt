package app.hapi.companion.feature.sessions

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * The features that advertise themselves on first sight (web `useFue`,
 * `web/src/lib/use-fue.ts`): a pulsing dot on the affordance, then — once it
 * is used — one explainer that the operator dismisses; acknowledged is
 * forever (until storage is cleared).
 *
 * The ids are the web's own feature ids, and [storageKey] is the whole
 * localStorage key the web writes (`'1'` once acknowledged, absent otherwise),
 * so a settings backup carries a dismissed explainer across clients instead of
 * showing it again on the other one.
 */
enum class FueFeature(val storageKey: String) {
    /** The session list's sort & filter button — web `SessionListViewMenu.tsx`. */
    SESSION_LIST_VIEW_MENU("hapi.fue.v1.session-list-view-menu"),

    /** The search field's scope endcap — web `SessionList.tsx:1028`. */
    SESSION_LIST_SEARCH_SCOPE("hapi.fue.v1.session-list-search-scope");

    companion object {
        fun fromStorageKey(key: String): FueFeature? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Web `useFue`'s three states: the badge is drawn for everything but
 * [ACKNOWLEDGED], it pulses only while [UNSEEN], and the explainer is shown
 * while [ENGAGING] — from the first use of the affordance until the operator
 * dismisses it. No timer: reading speed varies.
 */
enum class FueStatus { UNSEEN, ENGAGING, ACKNOWLEDGED }

/**
 * One feature's state on this device: acknowledged beats everything (the web's
 * `dismiss` is terminal and writes the key in the same step), then a live
 * engagement, else unseen.
 */
fun FueFeature.status(acknowledged: Set<FueFeature>, engaging: FueFeature?): FueStatus = when {
    this in acknowledged -> FueStatus.ACKNOWLEDGED
    engaging == this -> FueStatus.ENGAGING
    else -> FueStatus.UNSEEN
}

/**
 * First-sighting acknowledgements (web `useFue`'s `acknowledged` state).
 * Independent of every upstream onboarding: [FueFeature]s name their own
 * features, and nothing else reads these.
 */
interface FuePrefs {
    /** The acknowledged features; emits again on every change (web's storage event twin). */
    val acknowledged: Flow<Set<FueFeature>>

    /** Terminal for [feature]: its dot and its explainer are gone for good. */
    suspend fun acknowledge(feature: FueFeature)
}

/** Pure-state fake for tests and previews. */
class InMemoryFuePrefs(initial: Set<FueFeature> = emptySet()) : FuePrefs {
    private val state = MutableStateFlow(initial)
    override val acknowledged: Flow<Set<FueFeature>> = state
    override suspend fun acknowledge(feature: FueFeature) {
        state.update { it + feature }
    }
}

/**
 * App-wide persistence over the `hapi_prefs` DataStore. An absent key is
 * "unseen" (the web's own encoding: only an acknowledged feature has a value),
 * so a feature reset — or a default that changes — reaches everyone.
 */
class DataStoreFuePrefs(private val dataStore: DataStore<Preferences>) : FuePrefs {

    override val acknowledged: Flow<Set<FueFeature>> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map(::read)
        .distinctUntilChanged()

    override suspend fun acknowledge(feature: FueFeature) {
        dataStore.edit { prefs -> prefs[key(feature)] = true }
    }

    companion object {
        /** The DataStore key of one feature's acknowledgement. */
        fun key(feature: FueFeature): Preferences.Key<Boolean> = booleanPreferencesKey(feature.storageKey)

        /** Every acknowledged feature in [prefs] (one read for the whole set). */
        fun read(prefs: Preferences): Set<FueFeature> =
            FueFeature.entries.filterTo(LinkedHashSet()) { prefs[key(it)] == true }

        /** Writes the whole set — the settings backup's side (nothing else writes two keys at once). */
        fun write(prefs: MutablePreferences, features: Set<FueFeature>) {
            for (feature in FueFeature.entries) {
                val key = key(feature)
                if (feature in features) prefs[key] = true else prefs.remove(key)
            }
        }
    }
}
