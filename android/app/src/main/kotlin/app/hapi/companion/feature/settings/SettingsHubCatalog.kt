package app.hapi.companion.feature.settings

import androidx.annotation.StringRes
import app.hapi.companion.R
import app.hapi.companion.Routes

/**
 * Inputs to hub-row visibility gates. Today only the owner gate
 * (`ns === 'default'`, the web twin of `OWNER_ONLY_CATEGORIES` in
 * `SettingsNav.tsx`); extend this class — not the entry shape — when a future
 * category needs more context (e.g. a feature flag).
 */
data class SettingsHubState(val isOwner: Boolean)

/**
 * One settings-hub row: a category destination. Rows render in list order as
 * a title and a one-line summary (the web's `SettingsNav`; no icons);
 * `route` is a navigation route handled by the hub screen's `onOpenCategory`.
 *
 * Adding a category (Display, Chat, Voice, Machines, a fork-only feature …)
 * is a single list element in [SettingsHubCatalog.entries] — no hub layout
 * surgery. Keep entries with no content on the current branch OUT of the
 * catalog rather than gating them to `false`: an empty subpage route is worse
 * than an absent row.
 */
class SettingsHubEntry(
    val route: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int? = null,
    val isVisible: (SettingsHubState) -> Boolean = { true },
    /**
     * The web phone index's live summary (`SettingsNav.tsx` `summaries`):
     * what the category is set to right now, in place of [descriptionRes]
     * where it has one. Reads only [SettingsHubSummaries]; null keeps the
     * static description.
     */
    val summary: ((SettingsHubSummaries) -> String?)? = null,
)

/**
 * What the dynamic hub summaries read: each the name of its setting as the
 * page shows it, resolved by the screen (strings need composition). A null
 * field means "not known here" — the row keeps its static description.
 */
data class SettingsHubSummaries(
    /** General: the current app language, named in its own language. */
    val language: String? = null,
    /** Display: `Light · 100%` — the appearance and the font scale. */
    val appearance: String? = null,
    val fontScalePercent: Int? = null,
    /** Chat: the Enter behavior's label. */
    val enterBehavior: String? = null,
    /** About: `v1.2.3`. */
    val versionName: String? = null,
) {
    val display: String? get() = appearance?.let { ap -> fontScalePercent?.let { "$ap · $it%" } }
    val about: String? get() = versionName?.let { "v$it" }
}

/**
 * Declarative category list behind the settings hub. Mirrors the web's
 * `web/src/routes/settings/categories.ts` where the branch has content, in
 * its order: general (appearance/language/notifications/Hub), passkeys (the
 * web nests it under General; a page of its own here), display (session-list
 * prefs, header metadata, font scale), chat (Enter behavior, collapse
 * defaults, surface colors), shortcuts, voice, machines, the owner-only
 * models, storage and usage dashboards, then about. */
object SettingsHubCatalog {

    val entries: List<SettingsHubEntry> = listOf(
        SettingsHubEntry(
            route = Routes.SETTINGS_GENERAL,
            titleRes = R.string.settings_category_general,
            descriptionRes = R.string.settings_category_general_summary,
            summary = { it.language },
        ),
        // Namespace-scoped, not owner-only: every signed-in namespace manages
        // its own passkeys (web twin: Settings → Passkeys).
        SettingsHubEntry(
            route = Routes.SETTINGS_PASSKEYS,
            titleRes = R.string.settings_passkeys,
            descriptionRes = R.string.settings_passkeys_summary,
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_DISPLAY,
            titleRes = R.string.settings_category_display,
            descriptionRes = R.string.settings_category_display_summary,
            summary = { it.display },
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_CHAT,
            titleRes = R.string.settings_category_chat,
            descriptionRes = R.string.settings_category_chat_summary,
            summary = { it.enterBehavior },
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_SHORTCUTS,
            titleRes = R.string.settings_shortcuts_title,
            descriptionRes = R.string.settings_shortcuts_summary,
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_VOICE,
            titleRes = R.string.settings_voice_title,
            descriptionRes = R.string.settings_voice_summary,
        ),
        // Web order: machines follow voice; the page is a top-level category.
        SettingsHubEntry(
            route = Routes.SETTINGS_MACHINES,
            titleRes = R.string.settings_machines,
            descriptionRes = R.string.settings_machines_summary,
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_MODELS,
            titleRes = R.string.settings_models_title,
            descriptionRes = R.string.settings_models_summary,
            isVisible = { state -> state.isOwner },
        ),
        // Web order: storage before usage (`categories.ts`).
        SettingsHubEntry(
            route = Routes.SETTINGS_STORAGE,
            titleRes = R.string.settings_storage,
            descriptionRes = R.string.settings_storage_summary,
            isVisible = { state -> state.isOwner },
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_USAGE,
            titleRes = R.string.settings_usage,
            descriptionRes = R.string.settings_usage_summary,
            isVisible = { state -> state.isOwner },
        ),
        SettingsHubEntry(
            route = Routes.SETTINGS_ABOUT,
            titleRes = R.string.settings_section_about,
            descriptionRes = R.string.settings_category_about_summary,
            summary = { it.about },
        ),
    )

    /** Rows to render for [state], in catalog order. */
    fun visibleEntries(state: SettingsHubState): List<SettingsHubEntry> =
        entries.filter { entry -> entry.isVisible(state) }
}
