package app.hapi.protocol.chat

import app.hapi.protocol.wire.HapiJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** Parsed `AGENT_NOTIFY_SUMMARY {...}` trailing status summary (web `NotifySummary`). */
data class NotifySummary(
    val version: Int? = null,
    val agent: String? = null,
    val project: String? = null,
    val status: String? = null,
    val action: String? = null,
    val summary: String? = null,
)

data class NotifySummaryDisplay(
    val visibleText: String,
    val summary: NotifySummary,
)

/**
 * Port of `shared/src/messages.ts` `splitNotifySummary` / `stripNotifySummaryFooter` /
 * `extractNotifySummary`: strips machine-readable `AGENT_NOTIFY_SUMMARY {...}` footers
 * (including truncated or malformed standalone final-line near misses) from display/copy
 * prose while preserving quoted examples and mid-body mentions.
 */
object NotifySummaryParser {
    private const val PREFIX = "AGENT_NOTIFY_SUMMARY"

    private data class LineMatch(val jsonPart: String, val start: Int)

    private data class LastLine(
        val lines: List<String>,
        val lastIdx: Int,
        val line: String,
    )

    fun extractNotifySummary(text: String?): NotifySummary? {
        if (text.isNullOrEmpty()) return null
        val last = lastNonEmptyLine(text) ?: return null
        val match = matchLine(last.line) ?: return null
        return parseJson(match.jsonPart)
    }

    fun splitNotifySummary(text: String?): NotifySummaryDisplay? {
        if (text.isNullOrEmpty()) return null
        val last = lastNonEmptyLine(text) ?: return null
        val match = matchLine(last.line) ?: return null
        val summary = parseJson(match.jsonPart) ?: return null
        return NotifySummaryDisplay(
            visibleText = visibleTextBefore(last, match.start),
            summary = summary,
        )
    }

    fun stripNotifySummaryFooter(text: String): String {
        if (text.isEmpty()) return text
        val last = lastNonEmptyLine(text) ?: return text
        val start = matchLine(last.line)?.start ?: strippableNearMissStart(last.line) ?: return text
        return visibleTextBefore(last, start)
    }

    private fun lastNonEmptyLine(text: String): LastLine? {
        val lines = text.split('\n')
        var idx = lines.lastIndex
        while (idx >= 0 && lines[idx].trim().isEmpty()) idx--
        if (idx < 0) return null
        return LastLine(lines = lines, lastIdx = idx, line = lines[idx].trimEnd())
    }

    private fun visibleTextBefore(last: LastLine, start: Int): String {
        val prefix = last.line.substring(0, start).trimEnd()
        val visible = last.lines.subList(0, last.lastIdx).toMutableList()
        if (prefix.isNotEmpty()) visible.add(prefix)
        return visible.joinToString("\n").trimEnd()
    }

    private fun eligibleTokenStarts(line: String): List<Int> {
        val starts = mutableListOf<Int>()
        var idx = line.indexOf(PREFIX)
        while (idx >= 0) {
            val prefix = line.substring(0, idx)
            if (prefix.trim().isEmpty() || !line[idx - 1].isWhitespace()) {
                starts.add(idx)
            }
            idx = line.indexOf(PREFIX, idx + PREFIX.length)
        }
        return starts
    }

    private fun matchLine(line: String): LineMatch? {
        for (idx in eligibleTokenStarts(line)) {
            val jsonPart = line.substring(idx + PREFIX.length).trim()
            if (!jsonPart.startsWith('{') || !jsonPart.endsWith('}')) continue
            val obj = runCatching { HapiJson.parseToJsonElement(jsonPart) as? JsonObject }.getOrNull()
            if (obj != null) return LineMatch(jsonPart, idx)
        }
        return null
    }

    private fun parseJson(jsonPart: String): NotifySummary? {
        val obj = runCatching { HapiJson.parseToJsonElement(jsonPart).jsonObject }.getOrNull() ?: return null
        fun str(key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val version = (obj["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        return NotifySummary(
            version = version,
            agent = str("agent"),
            project = str("project"),
            status = str("status"),
            action = str("action"),
            summary = str("summary"),
        )
    }

    private fun jsonObjectEnd(text: String): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
        }
        return -1
    }

    private fun strippableNearMissStart(line: String): Int? {
        if (matchLine(line) != null) return null
        for (start in eligibleTokenStarts(line)) {
            val jsonPart = line.substring(start + PREFIX.length).trim()
            if (jsonPart.isEmpty()) continue
            val isTrailingContent = if (jsonPart.startsWith('{')) {
                val end = jsonObjectEnd(jsonPart)
                end >= 0 && jsonPart.substring(end).trim().isNotEmpty()
            } else {
                false
            }
            if (!isTrailingContent && line.substring(0, start).trim().isEmpty()) {
                return start
            }
        }
        return null
    }
}
