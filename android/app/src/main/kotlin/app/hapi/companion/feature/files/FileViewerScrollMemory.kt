package app.hapi.companion.feature.files

/** Where one file's preview was left: first visible row and how far into it. */
data class FileViewerScrollPosition(val index: Int, val offset: Int)

/**
 * Remembers where each file's preview was left, so re-opening it lands where
 * the reader stopped — the Android twin of the web's `sessionStorage` entry
 * `hapi-file-scroll-<sessionId>:<encodeURIComponent(path)>:<staged|unstaged>`
 * (`web/src/routes/sessions/file.tsx`, `getFileScrollStorageKey`).
 *
 * Web `sessionStorage` lives exactly as long as the browsing session and dies
 * with the tab, so this is a process-lifetime map rather than a DataStore
 * preference: a fresh launch opens every file at the top again, but the phone
 * page ⇄ files panel remount and the `files` ⇄ `file` round trip both find the
 * position they left.
 *
 * Old entries are dropped once [capacity] files are remembered, least recently
 * read or written first (reading is what a restore does, so touched entries
 * survive).
 */
class FileViewerScrollMemory(private val capacity: Int = MAX_ENTRIES) {

    private val positions = object : LinkedHashMap<String, FileViewerScrollPosition>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FileViewerScrollPosition>): Boolean =
            size > capacity
    }

    /** Web key for one file. `staged` only distinguishes the two sides of a diff. */
    fun key(sessionId: String, path: String, staged: Boolean?): String =
        "$KEY_PREFIX$sessionId:${encodePath(path)}:${if (staged == true) "staged" else "unstaged"}"

    @Synchronized
    fun read(key: String): FileViewerScrollPosition? = positions[key]

    @Synchronized
    fun write(key: String, position: FileViewerScrollPosition) {
        positions[key] = position
    }

    @Synchronized
    fun clear() {
        positions.clear()
    }

    /**
     * `encodeURIComponent` of the path part alone: the separator is what has to
     * stay unambiguous, and a workspace path may legitimately contain `:`.
     * Encoding is done by hand because `URLEncoder` is form encoding (`+` for
     * a space), which would collide with a real `+` in a file name.
     */
    private fun encodePath(path: String): String = buildString(path.length) {
        for (char in path) {
            if (char == '%' || char == ':') {
                append('%')
                append(HEX[(char.code shr 4) and 0xF])
                append(HEX[char.code and 0xF])
            } else {
                append(char)
            }
        }
    }

    companion object {
        /** App-wide map, the stand-in for one browsing session's `sessionStorage`. */
        val shared = FileViewerScrollMemory()

        internal const val KEY_PREFIX = "hapi-file-scroll-"
        internal const val MAX_ENTRIES = 64

        private const val HEX = "0123456789ABCDEF"
    }
}