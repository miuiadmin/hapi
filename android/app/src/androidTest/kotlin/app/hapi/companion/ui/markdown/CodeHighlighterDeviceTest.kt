package app.hapi.companion.ui.markdown

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.snipme.highlights.model.ColorHighlight
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every scanner the highlighter has, run once on a device. Android compiles
 * regular expressions with ICU's engine, whose syntax is not the JVM's that
 * the unit tests and Robolectric run on: `${…}` written with a bare closing
 * brace is a pattern error there, and from v29.88 to v29.105 it was one —
 * every shell block that was opened (a terminal tool card's command, a
 * `bash` fence) took the whole app down, on devices only, and nothing in the
 * gates saw it. The scanner keeps such a failure to itself now; so what is
 * checked here is that each language still colours something.
 */
@RunWith(AndroidJUnit4::class)
class CodeHighlighterDeviceTest {
    /** A few lines of each of the highlighter's grammars. */
    private val sample = listOf(
        "#!/bin/sh",
        "# the whole of the shell grammar on a few lines",
        "export HOME_DIR=\"\${HOME}/project\" LOG=/dev/null",
        "for file in \${HOME_DIR}/*.kt; do",
        "  if [ -n \"\${file}\" ] && echo \"\$file\" | grep -q 'class'; then",
        "    printf '%s\\n' \"\$file\" >> \"\$LOG\" 2>&1",
        "  fi",
        "done",
        "cat <<EOF",
        "\${HOME_DIR}",
        "EOF",
        "{\"files\": 42, \"ok\": true, \"path\": \"\${HOME_DIR}\"}",
        "val home = \"\${HOME}\" // comment",
        "fun main() { println(listOf(1, 2, 3).map { it * 2 }.filter { it > 2 }) }",
    ).joinToString("\n")

    @Test
    fun everyLanguageTheHighlighterKnowsColoursSomethingOnThisDevice() {
        val colors = CodeColors(dark = false, text = 0xFF000000.toInt())
        val languages = listOf(
            "sh", "bash", "zsh", "shell", "shellscript", "shellsession",
            "json",
            "kotlin", "kt", "kts", "java", "python", "py", "typescript", "ts", "tsx", "javascript", "js",
            "go", "golang", "rust", "rs", "c", "cpp", "c++", "csharp", "c#", "cs", "dart", "swift", "ruby",
            "php", "perl", "coffeescript",
        )
        val plain = ArrayList<String>()
        for (language in languages) {
            assertTrue("the highlighter is meant to know $language", CodeHighlighter.knows(language))
            if (CodeHighlighter.highlight(sample, language, colors).isEmpty()) plain += language
        }
        assertTrue("coloured nothing on this device (a pattern Android's engine does not take?): $plain", plain.isEmpty())
    }

    @Test
    fun aShellBlockWithVariablesInBracesIsColoured() {
        val colors = CodeColors(dark = true, text = 0xFFFFFFFF.toInt())
        // The rule that crashed the app: `${HOME}` inside quotes.
        val code = "echo \"\${HOME}/project\" \"\$HOME\" \"\$1\" \"\$?\" \"\${x}\""
        assertTrue(CodeHighlighter.highlight(code, "bash", colors).any { it is ColorHighlight })
    }
}
