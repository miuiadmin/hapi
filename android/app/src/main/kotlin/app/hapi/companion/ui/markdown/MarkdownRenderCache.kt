package app.hapi.companion.ui.markdown

import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalMarkdownRenderCache = staticCompositionLocalOf<MarkdownRenderCache?> { null }

/**
 * Per-chat LRU of parsed documents. Trees are normalized before publication,
 * then read-only. Call [document] off the UI thread; [cached] is a synchronous
 * ready hit.
 *
 * **Settled text is what it holds.** A message the agent is still writing is
 * re-parsed on every token, and every revision is a document of its own: an
 * entry per revision would (a) cost a copy of the growing message each time and
 * (b) evict every settled message the reader has scrolled past, so the long
 * conversation's rows come back as cache misses and are parsed again once per
 * return. A live revision is therefore parsed *without* being published
 * ([document]'s `publish = false`, which [Markdown] asks for while
 * [MarkdownStreaming.isStreaming] says the text is still arriving): the parse
 * still happens off the main thread and still replaces what is on screen, it
 * just does not survive as a revision of its own.
 */
internal class MarkdownRenderCache(private val maxCost: Long = 8L * 1024 * 1024) {
    private val entries = LinkedHashMap<String, ParsedMarkdown>(16, 0.75f, true)
    private var cost = 0L

    /** Parses actually run — a published document and a live one alike. */
    private var parses = 0L

    /** Look-ups that found a document without parsing it. */
    private var hits = 0L

    /** Publications that pushed an older entry out to stay inside the budget. */
    private var evictions = 0L

    @Synchronized fun cached(text: String): ParsedMarkdown? = entries[text].also { if (it != null) hits++ }

    /**
     * [text]'s document, parsing it when this cache does not hold it. With
     * [publish] false the parse is used but not kept: a live revision is worth
     * one frame, not a slot and not an eviction of the settled text around it.
     */
    fun document(text: String, publish: Boolean = true): ParsedMarkdown {
        cached(text)?.let { return it }
        val parsed = prepareDocument(text)
        synchronized(this) { parses += 1 }
        if (!publish) return parsed
        synchronized(this) {
            entries[text]?.let { return it }
            val size = costOf(text)
            if (size <= maxCost) {
                entries[text] = parsed
                cost += size
                while (cost > maxCost || entries.size > 800) {
                    val iterator = entries.iterator()
                    val oldest = iterator.next()
                    cost -= costOf(oldest.key)
                    iterator.remove()
                    evictions += 1
                }
            }
        }
        return parsed
    }

    fun prepare(sources: Set<String>) {
        for (text in sources) {
            if (costOf(text) <= maxCost) document(text)
        }
    }

    // Approximate AST + source cost, not a heap-size guarantee.
    private fun costOf(text: String): Long = maxOf(1, text.length.toLong() * 8)

    /**
     * Test seam: `(entries, parses, hits, evictions)` — so a test can say what a
     * stream of revisions costs the settled text it shares a cache with.
     */
    @Synchronized
    fun stats(): MarkdownCacheStats =
        MarkdownCacheStats(entries = entries.size, parses = parses, hits = hits, evictions = evictions)

    /** Test seam: forgets every entry and every counter. */
    @Synchronized
    fun clear() {
        entries.clear()
        cost = 0
        parses = 0
        hits = 0
        evictions = 0
    }
}

/** What [MarkdownRenderCache.stats] reports (see the test seam there). */
internal data class MarkdownCacheStats(
    val entries: Int,
    val parses: Long,
    val hits: Long,
    val evictions: Long,
)
