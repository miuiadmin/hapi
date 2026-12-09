package app.hapi.companion.feature.sessions

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import app.hapi.companion.feature.settings.DataStoreDisplayPrefs
import app.hapi.protocol.wire.SessionListOrder
import app.hapi.protocol.wire.SessionListSort
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Sort + Active first persist app-wide; defaults are absent keys. */
class SessionListOrderPrefsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `choices round-trip across a cold start and defaults stay absent`() = runTest {
        val file = File(tmp.root, "order.preferences_pb")
        val firstScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = firstScope) { file }
            val prefs = SessionListOrderPrefs(dataStore)
            assertEquals(SessionListOrder.Default, prefs.order.first())
            prefs.setSort(SessionListSort.Created)
            prefs.setActiveFirst(false)
            assertEquals(SessionListOrder(SessionListSort.Created, activeFirst = false), prefs.order.first())
            prefs.setActiveFirst(true)
            assertNull(dataStore.data.first()[SessionListOrderPrefs.ACTIVE_FIRST_KEY], "Defaults are stored as absent keys")
        } finally {
            firstScope.coroutineContext[Job]?.cancelAndJoin()
        }

        val secondScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val prefs = SessionListOrderPrefs(PreferenceDataStoreFactory.create(scope = secondScope) { file })
            assertEquals(SessionListOrder(SessionListSort.Created, activeFirst = true), prefs.order.first())
        } finally {
            secondScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `status and unread filters persist with absent-key defaults`() = runTest {
        val file = File(tmp.root, "order-filters.preferences_pb")
        val firstScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = firstScope) { file }
            val prefs = SessionListOrderPrefs(dataStore)
            assertEquals(SessionListStatus.All, prefs.status.first())
            assertEquals(false, prefs.unreadOnly.first())

            dataStore.edit { it[DataStoreDisplayPrefs.SHOW_ACTIVE_ONLY_KEY] = true }
            assertEquals(SessionListStatus.Active, prefs.status.first())
            dataStore.edit { it[SessionListOrderPrefs.STATUS_KEY] = "all" }
            assertEquals(SessionListStatus.All, prefs.status.first(), "explicit modern All beats legacy active-only")

            prefs.setStatus(SessionListStatus.Archived)
            prefs.setUnreadOnly(true)
            assertEquals(SessionListStatus.Archived, prefs.status.first())
            assertEquals(true, prefs.unreadOnly.first())

            // Reset semantics: the default is the absent key again.
            prefs.setStatus(SessionListStatus.All)
            prefs.setUnreadOnly(false)
            assertNull(dataStore.data.first()[SessionListOrderPrefs.STATUS_KEY], "All is the absent default")
            assertNull(dataStore.data.first()[SessionListOrderPrefs.UNREAD_ONLY_KEY], "off is the absent default")
            assertNull(dataStore.data.first()[DataStoreDisplayPrefs.SHOW_ACTIVE_ONLY_KEY], "writing modern status removes legacy")
            assertEquals(SessionListStatus.All, prefs.status.first())
            assertEquals(false, prefs.unreadOnly.first())

            // Corrupt values degrade to the default, like the web's guard.
            dataStore.edit { it[SessionListOrderPrefs.STATUS_KEY] = "bogus" }
            assertEquals(SessionListStatus.All, prefs.status.first())
        } finally {
            firstScope.coroutineContext[Job]?.cancelAndJoin()
        }

        val secondScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = secondScope) { file }
            dataStore.edit {
                it[SessionListOrderPrefs.STATUS_KEY] = "archived"
                it[SessionListOrderPrefs.UNREAD_ONLY_KEY] = true
            }
            val prefs = SessionListOrderPrefs(dataStore)
            assertEquals(SessionListStatus.Archived, prefs.status.first())
            assertEquals(true, prefs.unreadOnly.first())
        } finally {
            secondScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}
