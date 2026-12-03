@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.hapi.data.sse

import app.hapi.data.api.ApiError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class VisibilityReporterTest {

    @Test
    fun `reports foreground and background flips to every tracked subscription`() = runTest {
        val calls = mutableListOf<Pair<String, String>>()
        val reporter = VisibilityReporter(
            setVisibility = { id, vis -> calls += id to vis },
            scope = backgroundScope,
        )
        reporter.onHandshake(SseSubscriptionKey.Global, "sub-g")
        reporter.onHandshake(SseSubscriptionKey.Session("s-1"), "sub-s")
        runCurrent()

        reporter.setForeground(false)
        runCurrent()
        assertEquals(setOf("sub-g" to "hidden", "sub-s" to "hidden"), calls.toSet())

        calls.clear()
        reporter.setForeground(true)
        runCurrent()
        assertEquals(setOf("sub-g" to "visible", "sub-s" to "visible"), calls.toSet())
    }

    @Test
    fun `reports hidden immediately when handshake lands after the app already backgrounded`() = runTest {
        val calls = mutableListOf<Pair<String, String>>()
        val reporter = VisibilityReporter(
            setVisibility = { id, vis -> calls += id to vis },
            scope = backgroundScope,
        )
        // App went to background before the in-flight connection handshaked
        // (its URL carried visibility=visible): without reporting hidden on
        // handshake, a hold=true stream would never start its hidden countdown.
        reporter.setForeground(false)
        runCurrent()
        assertEquals(emptyList(), calls)

        reporter.onHandshake(SseSubscriptionKey.Global, "sub-late")
        runCurrent()
        assertEquals(listOf("sub-late" to "hidden"), calls)
    }

    @Test
    fun `prunes dead subscriptions on 404`() = runTest {
        val calls = mutableListOf<Pair<String, String>>()
        val reporter = VisibilityReporter(
            setVisibility = { id, vis ->
                calls += id to vis
                if (id == "sub-dead") throw ApiError(404, "not found")
            },
            scope = backgroundScope,
        )
        reporter.onHandshake(SseSubscriptionKey.Global, "sub-dead")
        runCurrent()

        reporter.setForeground(false)
        runCurrent()
        assertEquals(listOf("sub-dead" to "hidden"), calls)

        calls.clear()
        reporter.setForeground(true)
        runCurrent()
        assertEquals(emptyList(), calls)
    }
}
