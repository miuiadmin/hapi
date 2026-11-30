package app.hapi.companion.feature.chat

import app.hapi.companion.feature.newsession.FlavorModelOptions
import app.hapi.protocol.catalog.ClaudeModels
import app.hapi.protocol.catalog.Flavors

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

/** Web `getSessionModelLabel`'s text: a known model's name, else its id. */
internal fun sessionModelLabel(model: String?): String? {
    val explicit = model?.trim().orEmpty()
    if (explicit.isEmpty()) return null
    return FlavorModelOptions.agyModelLabel(explicit) ?: ClaudeModels.label(explicit) ?: explicit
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
