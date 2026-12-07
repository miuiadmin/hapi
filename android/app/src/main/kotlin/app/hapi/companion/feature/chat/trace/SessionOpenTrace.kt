package app.hapi.companion.feature.chat.trace

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OpenTraceLegKind {
    LATEST,
    CATCH_UP,
    MANIFEST,
    DETAIL,
}

data class SessionOpenTraceLeg(
    val kind: OpenTraceLegKind,
    val startMs: Long,
    val totalMs: Long,
    val rows: Int? = null,
    val failed: Boolean = false,
)

data class SessionOpenTrace(
    val sessionId: String,
    val openedAtMs: Long,
    val fromCache: Boolean,
    val firstRowMs: Long? = null,
    val settledMs: Long? = null,
    val rowCount: Int = 0,
    val legs: List<SessionOpenTraceLeg> = emptyList(),
    val done: Boolean = false,
)

class SessionOpenTraceTracker(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val mutableTrace = MutableStateFlow<SessionOpenTrace?>(null)
    val trace: StateFlow<SessionOpenTrace?> = mutableTrace.asStateFlow()

    private var t0Ms: Long = 0L

    fun beginOpen(sessionId: String, fromCache: Boolean, initialRows: Int) {
        val start = nowMs()
        t0Ms = start
        mutableTrace.value = SessionOpenTrace(
            sessionId = sessionId,
            openedAtMs = start,
            fromCache = fromCache,
            firstRowMs = if (fromCache && initialRows > 0) 0L else null,
            rowCount = initialRows,
        )
    }

    fun markFirstRow(rowCount: Int) {
        val current = mutableTrace.value ?: return
        if (current.firstRowMs != null || rowCount <= 0) return
        val elapsed = (nowMs() - t0Ms).coerceAtLeast(0L)
        mutableTrace.value = current.copy(firstRowMs = elapsed, rowCount = rowCount)
    }

    fun recordLeg(
        kind: OpenTraceLegKind,
        startTimestampMs: Long,
        endTimestampMs: Long = nowMs(),
        rows: Int? = null,
        failed: Boolean = false,
    ) {
        val current = mutableTrace.value ?: return
        val startOffset = (startTimestampMs - t0Ms).coerceAtLeast(0L)
        val total = (endTimestampMs - startTimestampMs).coerceAtLeast(0L)
        val leg = SessionOpenTraceLeg(
            kind = kind,
            startMs = startOffset,
            totalMs = total,
            rows = rows,
            failed = failed,
        )
        mutableTrace.value = current.copy(legs = current.legs + leg)
    }

    fun finish(rowCount: Int) {
        val current = mutableTrace.value ?: return
        if (current.done) return
        val settled = (nowMs() - t0Ms).coerceAtLeast(0L)
        mutableTrace.value = current.copy(
            firstRowMs = current.firstRowMs ?: if (rowCount > 0) settled else null,
            settledMs = settled,
            rowCount = rowCount,
            done = true,
        )
    }
}

fun formatOpenTraceMs(ms: Long): String =
    if (ms < 1_000L) "${ms}ms" else String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
