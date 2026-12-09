package app.hapi.companion.feature.terminal

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * [TerminalFontPrefs] over SharedPreferences ("terminal_prefs"/"font_size_sp"):
 * font stepping survives app restarts, mirroring the web route's localStorage
 * persistence. A missing key restores the shared default size.
 */
class SharedPrefsTerminalFontPrefs(context: Context) : TerminalFontPrefs {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val sizeSp: Flow<Int> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_FONT_SIZE_SP || key == null) trySend(load() ?: TerminalFontSizes.DEFAULT)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(load() ?: TerminalFontSizes.DEFAULT)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    override fun load(): Int? = prefs.getInt(KEY_FONT_SIZE_SP, 0).takeIf { it in TerminalFontSizes.values }

    override fun save(sizeSp: Int) {
        if (sizeSp in TerminalFontSizes.values) prefs.edit().putInt(KEY_FONT_SIZE_SP, sizeSp).apply()
    }

    override fun reset() {
        prefs.edit().remove(KEY_FONT_SIZE_SP).apply()
    }

    private companion object {
        const val PREFS_NAME = "terminal_prefs"
        const val KEY_FONT_SIZE_SP = "font_size_sp"
    }
}
