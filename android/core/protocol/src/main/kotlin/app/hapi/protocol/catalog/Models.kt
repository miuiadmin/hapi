package app.hapi.protocol.catalog

import app.hapi.protocol.wire.DshModelSummary
import app.hapi.protocol.wire.HapiJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * Static model / effort catalogs — data port of `shared/src/models.ts`
 * (`CLAUDE_MODEL_LABELS`) and `shared/src/effort.ts` (`CLAUDE_EFFORT_LABELS`),
 * plus the composer option-list builders from
 * `web/src/components/AssistantChat/claudeModelOptions.ts` /
 * `claudeEffortOptions.ts`. Codex-family model lists are NOT static — they
 * come from `GET /api/sessions/:id/codex-models` per session.
 */
object ClaudeModels {
    /** `CLAUDE_MODEL_LABELS` — declaration order preserved (picker order). */
    val LABELS: Map<String, String> = linkedMapOf(
        "opus" to "Opus",
        "fable" to "Fable",
        "sonnet" to "Sonnet",
        "haiku" to "Haiku",
    )

    /** `CLAUDE_MODEL_PRESETS`. */
    val PRESETS: List<String> = LABELS.keys.toList()

    /** `getClaudeModelLabel`: trimmed lookup; unknown/blank → null. */
    fun label(model: String?): String? {
        val trimmed = model?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return LABELS[trimmed]
    }
}

object ClaudeEfforts {
    /** `CLAUDE_EFFORT_LABELS` — ascending order preserved. */
    val LABELS: Map<String, String> = linkedMapOf(
        "low" to "Low",
        "medium" to "Medium",
        "high" to "High",
        "xhigh" to "XHigh",
        "max" to "Max",
    )

    /** `CLAUDE_EFFORT_LEVELS`. */
    val LEVELS: List<String> = LABELS.keys.toList()
}

/**
 * One picker row: `value == null` means "clear back to the agent default"
 * (wire `model: null` / `effort: null`). The other fields are set by the
 * lists the hub's model catalog answers (Claude and dsh); a static list
 * leaves them at their defaults.
 */
data class CatalogOption(
    val value: String?,
    val label: String,
    /** The gateway the model lives on: rows of one gateway sit under its name. */
    val group: String? = null,
    /** `false` for a model this machine cannot use — shown, greyed out, not pickable, [unavailableReason] saying why. */
    val enabled: Boolean = true,
    /** The hub's code of why the row is not [enabled]; null while it is. The page puts it in words. */
    val unavailableReason: String? = null,
    /** The model the session is on right now: at most one row of a list has it. */
    val isCurrent: Boolean = false,
    /** The hub's id of [group]'s gateway, when the catalog listed the row. */
    val sourceId: String? = null,
)

object ModelCatalog {
    /**
     * `normalizeClaudeComposerModel`: `auto`/`default`/blank collapse to null
     * (the Default row).
     */
    fun normalizeClaudeModel(model: String?): String? {
        val trimmed = model?.trim()
        if (trimmed.isNullOrEmpty() || trimmed == "auto" || trimmed == "default") return null
        return trimmed
    }

    /**
     * `getClaudeComposerModelOptions`: Default first, then a synthetic row for
     * a current model outside the preset list, then the presets.
     */
    fun claudeModelOptions(currentModel: String?): List<CatalogOption> {
        val normalized = normalizeClaudeModel(currentModel)
        val options = mutableListOf(CatalogOption(value = null, label = "Default"))
        if (normalized != null && normalized !in ClaudeModels.PRESETS) {
            options += CatalogOption(normalized, ClaudeModels.label(normalized) ?: normalized)
        }
        ClaudeModels.PRESETS.forEach { preset ->
            options += CatalogOption(preset, ClaudeModels.label(preset) ?: preset)
        }
        return options
    }

    /**
     * `parseDshModelValue`: a DSH picker value is a JSON-encoded
     * `["route","model"]` pair; null for anything else.
     */
    fun parseDshModelValue(value: String): Pair<String, String>? {
        val parsed = try {
            HapiJson.parseToJsonElement(value)
        } catch (_: Exception) {
            return null
        } as? JsonArray ?: return null
        if (parsed.size != 2) return null
        val route = (parsed[0] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val model = (parsed[1] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (route.isNullOrEmpty() || model.isNullOrEmpty()) null else route to model
    }

    /**
     * `buildDshCatalogPickerOptions` (web `modelOptions.ts`): the rows of a
     * DSH session's model picker, or null for an empty list (the section
     * stays hidden, as the web builds none). A list the runner answered
     * itself is Default and the flat rows. One the hub's catalog answered
     * keeps the hub's gateway order with each row under its gateway, greys
     * out a row the machine cannot reach with the hub's code, and marks the
     * session's row: the hub's own mark when it gave one (a session-scoped
     * list knows the session), else found by the session's stored value —
     * the value itself, or its gateway ([currentSourceId]) and the model of
     * its tuple — else a row of its own under Default.
     */
    fun dshModelOptions(
        models: List<DshModelSummary>,
        catalogRevision: Long?,
        currentModel: String?,
        currentSourceId: String? = null,
    ): List<CatalogOption>? {
        if (models.isEmpty()) return null
        if (catalogRevision == null) {
            return listOf(CatalogOption(null, "Default")) +
                models.map { CatalogOption(it.modelId, it.name ?: it.modelId) }
        }
        val options = mutableListOf(CatalogOption(null, "Default"))
        options += models.map { row ->
            val disabled = row.available == false
            CatalogOption(
                value = row.modelId,
                label = row.name ?: row.modelId,
                group = row.sourceName,
                enabled = !disabled,
                unavailableReason = if (disabled) row.unavailableReason else null,
                isCurrent = row.isCurrent == true,
                sourceId = row.sourceId,
            )
        }
        if (!options.any { it.isCurrent }) {
            val normalized = normalizeClaudeModel(currentModel)
            if (normalized == null) {
                options[0] = options[0].copy(isCurrent = true)
            } else {
                val parsed = parseDshModelValue(normalized)
                var index = options.indexOfFirst { it.value == normalized }
                if (index < 0 && currentSourceId != null) {
                    index = options.indexOfFirst { option ->
                        parsed != null && option.sourceId == currentSourceId && option.value != null &&
                            parseDshModelValue(option.value!!)?.second == parsed.second
                    }
                }
                if (index >= 0) {
                    options[index] = options[index].copy(isCurrent = true)
                } else {
                    options.add(
                        1,
                        CatalogOption(normalized, parsed?.second ?: normalized, sourceId = currentSourceId, isCurrent = true),
                    )
                }
            }
        }
        return options
    }

    /** `normalizeClaudeComposerEffort`: lowercased; `auto`/`default`/blank → null. */
    fun normalizeClaudeEffort(effort: String?): String? {
        val trimmed = effort?.trim()?.lowercase()
        if (trimmed.isNullOrEmpty() || trimmed == "auto" || trimmed == "default") return null
        return trimmed
    }

    /** `getClaudeComposerEffortOptions`: Auto first, synthetic current, then levels. */
    fun claudeEffortOptions(currentEffort: String?): List<CatalogOption> {
        val normalized = normalizeClaudeEffort(currentEffort)
        val options = mutableListOf(CatalogOption(value = null, label = "Auto"))
        if (normalized != null && normalized !in ClaudeEfforts.LEVELS) {
            options += CatalogOption(
                normalized,
                ClaudeEfforts.LABELS[normalized]
                    ?: normalized.replaceFirstChar { it.uppercaseChar() },
            )
        }
        ClaudeEfforts.LEVELS.forEach { level ->
            options += CatalogOption(level, ClaudeEfforts.LABELS.getValue(level))
        }
        return options
    }
}
