package app.hapi.protocol.wire

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Serializable
data class ModelCatalogSourceClaude(
    val authEnvName: String,
    val fastModel: String? = null,
    val context1m: Boolean = false,
)

@Serializable
data class ModelCatalogSourceDsh(
    val protocol: String? = null,
)

@Serializable
data class ModelCatalogSourceView(
    val id: String,
    val name: String,
    val baseUrl: String,
    val machineId: String? = null,
    val formerIds: List<String>? = null,
    val claude: ModelCatalogSourceClaude? = null,
    val dsh: ModelCatalogSourceDsh? = null,
    val discoveredAt: Long? = null,
)

@Serializable
data class ModelCatalogModel(
    val id: String,
    val sourceId: String,
    val model: String,
    val name: String? = null,
    val claudeModel: String? = null,
    val dshModel: JsonObject? = null,
    val agents: List<String> = emptyList(),
    val shownInPicker: Boolean = false,
    val tickChosen: Boolean? = null,
    val missing: Boolean? = null,
    val origin: String = "discovered",
)

@Serializable
data class ModelCatalogSnapshot(
    val revision: Long = 0L,
    val updatedAt: Long = 0L,
    val sources: List<ModelCatalogSourceView> = emptyList(),
    val models: List<ModelCatalogModel> = emptyList(),
)

@Serializable
data class ModelCatalogMachineAgentView(
    val status: String,
    val note: String? = null,
)

@Serializable
data class ProbeModelSourceResult(
    val state: String,
    val reasonCode: String? = null,
    val status: Int? = null,
    val latencyMs: Long? = null,
)

@Serializable
data class ModelCatalogReachabilityView(
    val claude: ProbeModelSourceResult,
    val dsh: ProbeModelSourceResult,
    val checkedAt: Long? = null,
)

@Serializable
data class ModelCatalogLastReadError(
    val at: Long,
    val code: String,
)

@Serializable
data class ModelCatalogMachineHolds(
    val claude: String? = null,
    val dsh: List<String> = emptyList(),
)

@Serializable
data class ModelCatalogMachineStatus(
    val machineId: String,
    val name: String,
    val online: Boolean,
    val capable: Boolean,
    val collectedAt: Long? = null,
    val lastReadError: ModelCatalogLastReadError? = null,
    val gone: Boolean? = null,
    val relayConnected: Boolean = false,
    val claude: ModelCatalogMachineAgentView,
    val dsh: ModelCatalogMachineAgentView,
    val reachability: Map<String, ModelCatalogReachabilityView> = emptyMap(),
    val holds: ModelCatalogMachineHolds = ModelCatalogMachineHolds(),
)

@Serializable
data class ModelCatalogStatusResponse(
    val disabled: Boolean? = null,
    val broken: String? = null,
    val unreadable: Boolean = false,
    val catalog: ModelCatalogSnapshot? = null,
    val machines: List<ModelCatalogMachineStatus> = emptyList(),
)

/**
 * One call that went through the hub's entry (`ModelCallAuditRowSchema` in
 * `shared/src/modelCatalog.ts`), as the settings page reads it: which machine
 * asked, which held the key, which gateway and model, how it ended, why, what
 * the gateway answered, and how much went both ways.
 *
 * The field names are the hub's own (`bytesIn` / `bytesOut` / `ms`): a client
 * that renamed them in its DTO read null and 0 for every call, and the page said
 * "0 B" about a call that moved a megabyte (P6s).
 */
@Serializable
data class ModelCallAuditRow(
    val at: Long,
    val sessionId: String? = null,
    /** The machine whose session asked. */
    val caller: String? = null,
    /** The machine that holds the gateway's key and made the call. */
    val provider: String? = null,
    val gateway: String = "",
    val model: String? = null,
    /** `ok` | `cancelled` | `error` | `refused`. */
    val end: String = "ok",
    /** What the gateway answered, when anything was heard from it. */
    val status: Int? = null,
    /**
     * The hub's code for why the call did not end well (`MODEL_CALL_REASON_CODES`,
     * or `gateway-<status>`), which is what the page can say in its own language.
     * Absent in rows the hub kept before it had codes.
     */
    val reasonCode: String? = null,
    /** The hub's own sentence for the same thing, in English: shown only where a code has no words here. */
    val reason: String? = null,
    /** How long the call took. */
    val ms: Long = 0L,
    /** What the session sent the gateway (its request), in bytes. */
    val bytesIn: Long? = null,
    /** What came back (the answer), in bytes. */
    val bytesOut: Long? = null,
)

@Serializable
data class ModelCallCounters(
    val total: Long = 0L,
    val lastAt: Long? = null,
)

@Serializable
data class ModelCallAuditResponse(
    val retainedDays: Int = 7,
    val calls: List<ModelCallAuditRow> = emptyList(),
    val refusedWithoutToken: ModelCallCounters? = null,
    val rateLimited: ModelCallCounters? = null,
)

data class UpdateModelCatalogSourceRequest(
    val name: String? = null,
    val baseUrl: String? = null,
    val fastModel: OptionalField<String?> = OptionalField.Absent,
    val context1m: Boolean? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        name?.let { put("name", JsonPrimitive(it)) }
        baseUrl?.let { put("baseUrl", JsonPrimitive(it)) }
        when (fastModel) {
            OptionalField.Absent -> Unit
            is OptionalField.Present -> {
                val trimmed = fastModel.value?.trim()?.takeIf { it.isNotEmpty() }
                put("fastModel", trimmed?.let(::JsonPrimitive) ?: JsonNull)
            }
        }
        context1m?.let { put("context1m", JsonPrimitive(it)) }
    }
}

@Serializable
data class AddModelCatalogModelRequest(
    val sourceId: String,
    val model: String,
    val name: String? = null,
    val claudeModel: String? = null,
)

data class UpdateModelCatalogModelRequest(
    val name: OptionalField<String?> = OptionalField.Absent,
    val claudeModel: OptionalField<String?> = OptionalField.Absent,
    val shownInPicker: Boolean? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        when (name) {
            OptionalField.Absent -> Unit
            is OptionalField.Present -> {
                val trimmed = name.value?.trim()?.takeIf { it.isNotEmpty() }
                put("name", trimmed?.let(::JsonPrimitive) ?: JsonNull)
            }
        }
        when (claudeModel) {
            OptionalField.Absent -> Unit
            is OptionalField.Present -> {
                val trimmed = claudeModel.value?.trim()?.takeIf { it.isNotEmpty() }
                put("claudeModel", trimmed?.let(::JsonPrimitive) ?: JsonNull)
            }
        }
        shownInPicker?.let { put("shownInPicker", JsonPrimitive(it)) }
    }
}

@Serializable
data class SetModelCatalogModelsShownRequest(
    val ids: List<String>,
    val shown: Boolean,
)

enum class ModelCatalogUiKind {
    BROKEN,
    UNREADABLE,
    LIST,
    OFF,
    EMPTY,
    UNKNOWN,
}

fun classifyModelCatalogState(status: ModelCatalogStatusResponse?): ModelCatalogUiKind? {
    if (status == null) return null
    if (!status.broken.isNullOrBlank()) return ModelCatalogUiKind.BROKEN
    if (status.unreadable) return ModelCatalogUiKind.UNREADABLE
    if (status.catalog != null) return ModelCatalogUiKind.LIST
    return when (status.disabled) {
        true -> ModelCatalogUiKind.OFF
        false -> ModelCatalogUiKind.EMPTY
        null -> ModelCatalogUiKind.UNKNOWN
    }
}

fun modelCatalogMachinesNotReady(machines: List<ModelCatalogMachineStatus>): List<String> =
    machines
        .filter { it.gone != true && (!it.online || !it.capable || it.collectedAt == null) }
        .map { it.name }

fun modelCatalogCallTone(call: ModelCallAuditRow): String =
    if ((call.status ?: 0) >= 400) "error" else call.end
