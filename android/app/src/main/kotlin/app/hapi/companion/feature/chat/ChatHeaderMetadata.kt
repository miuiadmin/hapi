package app.hapi.companion.feature.chat

import app.hapi.companion.feature.newsession.FlavorModelOptions
import app.hapi.protocol.catalog.ClaudeModels
import app.hapi.protocol.catalog.Flavors
import app.hapi.protocol.catalog.ModelCatalog

/**
 * The one item the header's second line shows after the agent (web
 * `mobileSecondary` in `SessionHeader.tsx`): which it is, its text before any
 * field label — or, for the three times, the moment itself, formatted when it
 * is drawn.
 */
data class HeaderSecondary(
    val kind: Kind,
    val value: String? = null,
    val at: Long? = null,
) {
    /** In the web's phone order (`MOBILE_SECONDARY_PRIORITY`). */
    enum class Kind {
        PROJECT, MACHINE, LAST_ACTIVE, MODEL, REASONING, FAST_MODE, CREATED_AT, UPDATED_AT, WORKTREE,
    }
}

/** Web `selectMobileSessionHeaderSecondary`: the first item present in the web's order. */
internal fun selectHeaderSecondary(available: List<HeaderSecondary>): HeaderSecondary? =
    HeaderSecondary.Kind.entries.firstNotNullOfOrNull { kind -> available.firstOrNull { it.kind == kind } }

/**
 * Web `getSessionModelLabel`'s text: the model a stored value names — never
 * what only says where it runs. A dsh session stores its model as dsh's own
 * `(route, model)` pair and a Claude session sits on a catalog value
 * (`src_…:model`) until its process claims it, so the name is taken out first
 * (`sessionModelName`, web `sessionModelLabel.ts`) and only then looked up for
 * a friendly label; the raw encoding is what the header must not show.
 */
internal fun sessionModelLabel(model: String?): String? {
    val explicit = model?.trim().orEmpty()
    if (explicit.isEmpty()) return null
    val name = ModelCatalog.sessionModelName(explicit)
    return FlavorModelOptions.agyModelLabel(name) ?: ClaudeModels.label(name) ?: name
}

/**
 * Web `getReasoningEffortForFlavor`: the flavors that publish `modelReasoningEffort`
 * (Codex, OpenCode, DSH, Hermes) read that, the others with an effort axis read `effort`.
 */
internal fun headerReasoningEffort(flavor: String?, modelReasoningEffort: String?, effort: String?): String? = when (flavor) {
    "codex", "opencode", "dsh", "hermes" -> modelReasoningEffort?.trim()?.takeIf { it.isNotEmpty() }
    else -> effort?.trim()?.takeIf { it.isNotEmpty() && Flavors.supportsEffort(flavor) }
}

/** Web `formatReasoningLabel`: the level in lower case (`default` when unset), "effort" in front while labels are shown. */
internal fun reasoningLabel(effort: String?, showLabels: Boolean): String {
    val value = effort?.trim()?.lowercase().takeUnless { it.isNullOrEmpty() || it == "default" } ?: "default"
    return if (showLabels) "effort $value" else value
}
