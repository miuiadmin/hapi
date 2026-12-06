package app.hapi.companion.ui.markdown

import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.CodeHighlight
import dev.snipme.highlights.model.PhraseLocation
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxTheme

/**
 * The colours the web draws code in — shiki's `github-light` / `github-dark`
 * — by what a token is.
 *
 * @property text the code's own colour (`--app-fg`): what has no class of its own.
 */
internal class CodeColors(val dark: Boolean, val text: Int) {
    val keyword: Int = pick(dark, 0xD73A49, 0xF97583)
    val string: Int = pick(dark, 0x032F62, 0x9ECBFF)
    /** Numbers, booleans, built-ins and options. */
    val constant: Int = pick(dark, 0x005CC5, 0x79B8FF)
    val comment: Int = pick(dark, 0x6A737D, 0x6A737D)
    /** Function, class and command names. */
    val entity: Int = pick(dark, 0x6F42C1, 0xB392F0)

    private companion object {
        fun pick(dark: Boolean, light: Int, darkValue: Int) = 0xFF000000.toInt() or (if (dark) darkValue else light)
    }
}

/**
 * What colour each token of a code block gets, to read as the web's
 * (shiki, `github-light` / `github-dark`).
 *
 * Shiki knows whole grammars; this has the `highlights` library for the
 * C-like languages and two small scanners of its own — shell (the command
 * on a line, its built-ins, arguments, heredocs) and JSON. The library
 * leaves the operators and the names of functions and classes in the text's
 * own colour; both are coloured here as the web colours them. Still plain
 * here and coloured there: types the C-like languages write in lower case,
 * object properties, template strings, generics' angle brackets, and every
 * language the library does not know (YAML, SQL, HTML, CSS, diffs…).
 * Highlighting is cosmetic: nothing in here may throw at the caller.
 */
internal object CodeHighlighter {
    /** The web's `langAlias`, plus the ones the app had before. */
    private val ALIASES = mapOf(
        "sh" to "shellscript", "bash" to "shellscript", "zsh" to "shellscript", "shell" to "shellscript",
        "shellsession" to "shellscript",
        "ps1" to "powershell", "ps" to "powershell", "properties" to "ini", "kts" to "kotlin", "kt" to "kotlin",
        "c#" to "csharp", "dockerfile" to "docker", "js" to "javascript", "jsx" to "javascript", "mjs" to "javascript",
        "cjs" to "javascript", "ts" to "typescript", "tsx" to "typescript", "mts" to "typescript", "cts" to "typescript",
        "yml" to "yaml", "md" to "markdown", "htm" to "html", "pgsql" to "sql", "mysql" to "sql", "postgres" to "sql",
        "gql" to "graphql", "py" to "python", "rb" to "ruby", "rs" to "rust", "cs" to "csharp", "c++" to "cpp",
        "golang" to "go", "makefile" to "make",
    )

    private val LIBRARY_LANGUAGES = mapOf(
        "c" to SyntaxLanguage.C, "cpp" to SyntaxLanguage.CPP, "dart" to SyntaxLanguage.DART,
        "java" to SyntaxLanguage.JAVA, "kotlin" to SyntaxLanguage.KOTLIN, "rust" to SyntaxLanguage.RUST,
        "csharp" to SyntaxLanguage.CSHARP, "coffeescript" to SyntaxLanguage.COFFEESCRIPT,
        "javascript" to SyntaxLanguage.JAVASCRIPT, "perl" to SyntaxLanguage.PERL, "python" to SyntaxLanguage.PYTHON,
        "ruby" to SyntaxLanguage.RUBY, "swift" to SyntaxLanguage.SWIFT, "typescript" to SyntaxLanguage.TYPESCRIPT,
        "go" to SyntaxLanguage.GO, "php" to SyntaxLanguage.PHP,
    )

    private val LITERAL_WORDS = setOf(
        "true", "false", "null", "undefined", "None", "True", "False", "nil", "Nil", "YES", "NO",
    )

    private val SCRIPT_TYPES = setOf(
        "number", "string", "boolean", "any", "unknown", "never", "void", "object", "symbol", "bigint",
    )

    /** The word before a function or a type's name. */
    private val DEFINITION_KEYWORDS = setOf(
        "def", "class", "fun", "function", "struct", "enum", "interface", "trait", "typealias", "type",
        "new", "extends", "implements", "fn", "protocol", "namespace", "record", "object",
    )

    /** Called like a function, drawn as a constant: the language's own. */
    private val SCRIPT_BUILTINS = setOf(
        "require", "parseInt", "parseFloat", "isNaN", "isFinite", "setTimeout", "setInterval", "clearTimeout",
        "clearInterval", "fetch", "encodeURIComponent", "decodeURIComponent", "encodeURI", "decodeURI",
        "structuredClone", "queueMicrotask", "String", "Number", "Boolean", "Array", "Object", "Promise", "JSON",
        "Math", "Date", "Map", "Set", "WeakMap", "WeakSet", "Symbol", "Error", "TypeError", "RegExp", "Intl",
        "Buffer", "URL", "URLSearchParams", "Headers", "Request", "Response", "AbortController", "Event",
        "EventTarget", "Function", "BigInt", "Reflect", "Proxy",
    )

    private val PYTHON_BUILTINS = setOf(
        "print", "len", "range", "str", "int", "float", "list", "dict", "set", "tuple", "bool", "isinstance",
        "issubclass", "open", "enumerate", "zip", "map", "filter", "sorted", "sum", "min", "max", "abs", "any",
        "all", "repr", "type", "super", "getattr", "setattr", "hasattr", "delattr", "input", "format", "iter",
        "next", "vars", "dir", "id", "hash", "callable", "bytes", "bytearray", "frozenset", "object", "property",
        "staticmethod", "classmethod", "exit", "round", "divmod", "pow", "chr", "ord", "bin", "hex", "oct",
        "complex", "slice", "reversed",
    )

    private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

    /**
     * Operators, which every grammar the web uses draws in the keyword
     * colour: assignment, comparison, arrows, arithmetic. A colon is one in
     * the scripts (a type follows it there) and punctuation elsewhere.
     * Pre-compiled once instead of recompiling on every highlight call.
     */
    private val OPERATORS_SCRIPT = Regex("===|!==|==|!=|<=|>=|&&|\\|\\||=>|->|:=|\\+=|-=|\\*=|/=|%=|[=+*/%&!?:-]")
    private val OPERATORS_OTHER = Regex("===|!==|==|!=|<=|>=|&&|\\|\\||=>|->|:=|\\+=|-=|\\*=|/=|%=|[=+*/%&!?-]")

    internal fun operators(script: Boolean): Regex = if (script) OPERATORS_SCRIPT else OPERATORS_OTHER

    /** The web's `resolveLanguage`: the name a fence's language goes by; `null` for plain text. */
    fun resolve(raw: String?): String? {
        if (raw == null) return null
        var lower = raw.lowercase().trim()
        if (lower.startsWith("language-")) lower = lower.removePrefix("language-")
        if (lower == "text" || lower == "plaintext" || lower == "txt") return null
        return ALIASES[lower] ?: lower
    }

    /** Whether [language] is one this can colour at all. */
    fun knows(language: String?): Boolean = when (val name = resolve(language)) {
        null -> false
        "shellscript", "json" -> true
        else -> name in LIBRARY_LANGUAGES
    }

    fun highlight(code: String, language: String?, colors: CodeColors): List<CodeHighlight> {
        if (code.isBlank() || !knows(language)) return emptyList()
        // Nothing in here is waited on, so an error is as safe to keep to itself as an exception
        // is: a scanner that fails to initialise, or one that runs out of stack on a pathological
        // line, leaves the code plain. (2026-12-03: a pattern the JVM took and Android did not
        // brought the app down, here, on every shell block that was opened.)
        return try {
            when (val name = resolve(language)) {
                "shellscript" -> Shell.highlight(code, colors)
                "json" -> Json.highlight(code, colors)
                else -> cLike(code, name!!, colors)
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun cLike(code: String, name: String, colors: CodeColors): List<CodeHighlight> {
        val language = LIBRARY_LANGUAGES.getValue(name)
        val script = name == "javascript" || name == "typescript"
        val builtins = when {
            script -> SCRIPT_BUILTINS
            name == "python" -> PYTHON_BUILTINS
            else -> emptySet()
        }
        val library = Highlights.Builder()
            .code(code)
            .language(language)
            .theme(
                SyntaxTheme(
                    key = "github" + if (colors.dark) "-dark" else "-light",
                    code = colors.text,
                    keyword = colors.keyword,
                    string = colors.string,
                    literal = colors.constant,
                    comment = colors.comment,
                    metadata = colors.entity,
                    multilineComment = colors.comment,
                    punctuation = colors.text,
                    mark = colors.text,
                ),
            )
            .build()
            .getHighlights()
            .toList()

        val out = ArrayList<CodeHighlight>(library.size)
        val covered = BooleanArray(code.length)
        /** Where the library's keyword tokens start. */
        val keywordStarts = HashSet<Int>()
        for (highlight in library) {
            when (highlight) {
                is ColorHighlight -> {
                    val start = highlight.location.start.coerceIn(0, code.length)
                    val end = highlight.location.end.coerceIn(0, code.length)
                    if (end <= start) continue
                    var rgb = 0xFF000000.toInt() or highlight.rgb
                    when (rgb) {
                        colors.keyword -> {
                            // `true` is a constant, not a keyword; so are the script's own types.
                            val token = code.substring(start, end).trim()
                            keywordStarts += start
                            if (token in LITERAL_WORDS || (script && token in SCRIPT_TYPES)) rgb = colors.constant
                        }
                        colors.constant, colors.string, colors.comment -> Unit
                        // A decorator: a name in Python, the text's own colour in the scripts.
                        colors.entity -> if (script) continue
                        // Brackets and separators carry the text's own colour: nothing to paint.
                        else -> continue
                    }
                    covered.fill(true, start, end)
                    out += ColorHighlight(PhraseLocation(start, end), rgb)
                }
                is BoldHighlight -> out += highlight
            }
        }

        // Names the library has no class for: functions, classes, built-ins.
        for (match in IDENTIFIER.findAll(code)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (covered[start] || covered[end - 1]) continue
            val word = match.value
            val rgb = when {
                // The library's classes miss some constants; the web's do not.
                word in LITERAL_WORDS || (script && word in SCRIPT_TYPES) -> colors.constant
                // `name(` — a call or a definition.
                code.getOrNull(end) == '(' && !covered[end] ->
                    if (word in builtins) colors.constant else colors.entity
                // `fun name`, `class Name`, `new Name`.
                definesName(code, start, keywordStarts) -> colors.entity
                // `x: Int`, `const a: Foo` — a name that starts a capital after a colon is a type.
                word[0].isUpperCase() && followsColon(code, start, covered) -> colors.entity
                else -> 0
            }
            if (rgb != 0) {
                covered.fill(true, start, end)
                out += ColorHighlight(PhraseLocation(start, end), rgb)
            }
        }
        for (match in operators(script).findAll(code)) {
            val start = match.range.first
            val end = match.range.last + 1
            if ((start until end).any { covered[it] }) continue
            out += ColorHighlight(PhraseLocation(start, end), colors.keyword)
        }
        return out
    }

    /** Whether the keyword right before [start] announces a name: `fun name`, `class Name`, `new Name`. */
    private fun definesName(code: String, start: Int, keywordStarts: Set<Int>): Boolean {
        val before = wordBefore(code, start)
        return before >= 0 && keywordStarts.contains(before) &&
            code.substring(before, start).trim() in DEFINITION_KEYWORDS
    }

    /** Where the word right before [start] begins: -1 when there is none. */
    private fun wordBefore(code: String, start: Int): Int {
        var index = start - 1
        while (index >= 0 && code[index].isWhitespace()) index--
        val end = index + 1
        while (index >= 0 && (code[index].isLetterOrDigit() || code[index] == '_')) index--
        return if (index + 1 < end) index + 1 else -1
    }

    private fun followsColon(code: String, start: Int, covered: BooleanArray): Boolean {
        var index = start - 1
        while (index >= 0 && code[index].isWhitespace()) index--
        return index >= 0 && code[index] == ':' && !covered[index]
    }

    /**
     * Shell scripts — and the CLI output card, which the web passes off as
     * one. Follows the web's grammar where it is regular: the word that
     * starts a command is a command name (its built-ins are constants, its
     * control words keywords), what follows is an argument (options and
     * integers are constants), `NAME=` is an assignment, `|`, redirects and
     * heredoc marks are keywords, a `#` that starts a word comments the line
     * out, heredoc text is a string.
     */
    private object Shell {
        private val KEYWORDS = setOf(
            "continue", "return", "break", "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done",
            "case", "esac", "in", "select", "time", "coproc", "function", "export", "local", "readonly", "nocorrect",
            "foreach", "logout", "repeat", "pushd", "popd", "end",
        )

        /** Keywords that announce a command rather than end one: `then rm …`. */
        private val COMMAND_KEYWORDS = setOf("then", "do", "else", "elif", "if", "while", "until", "time", "coproc")

        /** The grammar's `support.function.builtin.shell`. */
        private val BUILTINS = setOf(
            "unfunction", "autoload", "unsetopt", "bindkey", "builtin", "getopts", "command", "declare", "unalias",
            "history", "unlimit", "typeset", "suspend", "source", "printf", "unhash", "disown", "ulimit", "which",
            "alias", "print", "shift", "times", "umask", "unset", "read", "type", "exec", "eval", "wait", "echo",
            "dirs", "jobs", "kill", "hash", "stat", "exit", "test", "trap", "true", "false", "let", "set", "pwd",
            "cd", "fg", "bg", "fc",
        )

        // A `}` that closes nothing is a syntax error on Android, whose regex engine is ICU's
        // and not the JVM's the unit tests run on: `${…}` needs it written `\}` (2026-12-03).
        private val ASSIGNMENT = Regex("([A-Za-z_][A-Za-z0-9_]*)(=)(.*)", RegexOption.DOT_MATCHES_ALL)
        private val INTEGER = Regex("[0-9]+")
        private val VARIABLE = Regex("""\$\{[^}\n]*\}|\$[A-Za-z_][A-Za-z0-9_]*|\$[0-9@#?*!-]""")

        fun highlight(code: String, c: CodeColors): List<ColorHighlight> {
            val out = mutableListOf<ColorHighlight>()
            fun add(rgb: Int, start: Int, end: Int) {
                if (rgb != 0 && end > start) out += ColorHighlight(PhraseLocation(start, end), rgb)
            }

            fun lineEnd(from: Int): Int = code.indexOf('\n', from).let { if (it < 0) code.length else it }

            val heredocs = ArrayDeque<String>()
            var i = 0
            var command = true
            while (i < code.length) {
                if (heredocs.isNotEmpty() && (i == 0 || code[i - 1] == '\n')) {
                    // The heredoc's text, a line at a time, up to its closing word.
                    val end = lineEnd(i)
                    if (code.substring(i, end).trim() == heredocs.last()) heredocs.removeLast()
                    add(c.string, i, end)
                    i = end
                    continue
                }
                val ch = code[i]
                when {
                    ch == '\n' -> {
                        i++
                        command = true
                    }
                    ch.isWhitespace() -> i++
                    ch == '#' -> {
                        val end = lineEnd(i)
                        add(c.comment, i, end)
                        i = end
                    }
                    ch == '"' || ch == '\'' || ch == '`' -> {
                        // A quote closes on its own line; one that does not is an apostrophe in prose.
                        val end = lineEnd(i)
                        val close = code.indexOf(ch, i + 1).let { if (it < 0 || it > end) -1 else it }
                        if (close < 0) {
                            i++
                        } else {
                            add(c.string, i, close + 1)
                            // `$HOME` inside keeps the variable's own colour.
                            for (match in VARIABLE.findAll(code, i + 1)) {
                                if (match.range.last >= close) break
                                add(c.text, match.range.first, match.range.last + 1)
                            }
                            i = close + 1
                        }
                    }
                    code.startsWith("<<", i) -> {
                        add(c.keyword, i, i + 2)
                        i += 2
                        if (code.getOrNull(i) == '-') i++
                        val start = i
                        while (i < code.length && !code[i].isWhitespace() && code[i] != ';' && code[i] != ')') i++
                        heredocs += code.substring(start, i).trim('"', '\'')
                        add(c.string, start, i)
                        command = false
                    }
                    ch == ';' || ch == '|' || ch == '&' -> {
                        // `|`, `||` are operators; `;`, `;;`, `&&`, `&` just end the command.
                        val two = code.startsWith(";;", i) || (ch != ';' && code.getOrNull(i + 1) == ch)
                        if (ch == '|') add(c.keyword, i, i + if (two) 2 else 1)
                        i += if (two) 2 else 1
                        command = true
                    }
                    ch == '<' || ch == '>' -> {
                        // A redirect: `>`, `>>`, `<>`.
                        var end = i
                        while (end < code.length && code[end] in "<>") end++
                        add(c.keyword, i, end)
                        i = end
                        command = false
                    }
                    ch == '[' || ch == ']' -> i++
                    ch == '(' -> {
                        // `(42%)` in output is just brackets; a sub-shell starts a command.
                        val end = lineEnd(i)
                        val close = code.indexOf(')', i + 1).let { if (it < 0 || it > end) -1 else it }
                        val inner = if (close < 0) null else code.substring(i + 1, close)
                        if (inner != null && inner.none { it.isWhitespace() || it in ";|&" }) {
                            add(c.text, i, close + 1)
                            i = close + 1
                            command = false
                        } else {
                            i++
                            command = true
                        }
                    }
                    ch == '{' -> {
                        i++
                        command = true
                    }
                    ch == ')' || ch == '}' -> {
                        i++
                        command = false
                    }
                    else -> {
                        val start = i
                        while (i < code.length && !code[i].isWhitespace() && code[i] !in ";|&<>()\n") i++
                        val word = code.substring(start, i)
                        val assignment = if (word.startsWith("-")) null else ASSIGNMENT.matchEntire(word)
                        if (assignment != null) {
                            // `NAME=value`: the name keeps the text colour, the sign is a keyword.
                            val value = start + assignment.groupValues[1].length + 1
                            add(c.keyword, value - 1, value)
                            val rest = code.substring(value, i)
                            if (rest.startsWith("\"") || rest.startsWith("'")) {
                                i = value // the quoted value is read by the quote rule next
                            } else {
                                add(c.string, value, i)
                            }
                        } else if (command) {
                            val rgb = when {
                                word in KEYWORDS -> c.keyword
                                word in BUILTINS -> c.constant
                                else -> c.entity
                            }
                            add(rgb, start, i)
                            command = word in COMMAND_KEYWORDS
                        } else {
                            val rgb = when {
                                // `2>` is a redirect, not a number.
                                INTEGER.matches(word) && (code.getOrNull(i) == '>' || code.getOrNull(i) == '<') -> c.keyword
                                // A variable keeps the text colour.
                                word.startsWith("$") -> 0
                                word.startsWith("-") || INTEGER.matches(word) || word == "true" || word == "false" -> c.constant
                                else -> c.string
                            }
                            add(rgb, start, i)
                        }
                    }
                }
            }
            return out
        }
    }

    /** JSON, as the web's theme draws it: keys, numbers and the three constants in the constant colour, strings as strings. */
    private object Json {
        private val TOKEN = Regex("\"(?:[^\"\\\\]|\\\\.)*\"|-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|\\b(?:true|false|null)\\b")

        fun highlight(code: String, c: CodeColors): List<ColorHighlight> {
            val out = mutableListOf<ColorHighlight>()
            for (match in TOKEN.findAll(code)) {
                val start = match.range.first
                val end = match.range.last + 1
                val rgb = when {
                    code[start] == '"' && !precedesKey(code, end) -> c.string
                    else -> c.constant
                }
                out += ColorHighlight(PhraseLocation(start, end), rgb)
            }
            return out
        }

        private fun precedesKey(code: String, from: Int): Boolean {
            var index = from
            while (index < code.length && code[index].isWhitespace()) index++
            return index < code.length && code[index] == ':'
        }
    }
}
