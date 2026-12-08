package app.hapi.data.api

import app.hapi.protocol.wire.objOrNull
import app.hapi.protocol.wire.stringOrNull
import kotlinx.serialization.json.Json

/**
 * Non-2xx hub response (`docs/api/client-contract/errors.md`), the native twin
 * of the web `ApiError` (`web/src/api/client.ts`).
 *
 * Error bodies are `{error: string, code?: string}`. Branch on
 * `(status, code)` — [code] is the stable machine discriminator (e.g.
 * `session_inactive`, `rpc_target_missing`); when the body has no `code`, the
 * web reference falls back to the `error` string as a pseudo-code, mirrored
 * here — fine for logging, never for logic. [body] keeps the raw text for
 * detail views.
 */
class ApiError(
    val status: Int,
    val code: String? = null,
    val body: String? = null,
    message: String = "HTTP $status${if (body.isNullOrEmpty()) "" else ": $body"}",
) : Exception(message) {

    companion object {
        /** Builds an [ApiError] from a response's status + raw body text. */
        fun from(status: Int, body: String?): ApiError = ApiError(
            status = status,
            code = parseErrorCode(body),
            body = body?.takeIf { it.isNotEmpty() },
        )

        /**
         * `code` if present, else the `error` string as pseudo-code
         * (`parseErrorCode` in the web reference); null for non-JSON bodies.
         */
        fun parseErrorCode(body: String?): String? {
            if (body.isNullOrBlank()) return null
            val parsed = try {
                Json.parseToJsonElement(body)
            } catch (_: Exception) {
                return null
            }.objOrNull ?: return null
            return parsed["code"].stringOrNull ?: parsed["error"].stringOrNull
        }
    }
}

/**
 * The request went out and the client stopped waiting for its answer (web
 * `ApiTimeoutError`): thrown by [HapiApi] when an endpoint's graded
 * `callTimeout` expires, carrying how many seconds it waited.
 */
class RequestTimedOutException(val seconds: Long) :
    java.io.IOException("No answer from the hub within ${seconds}s")

/** The hub's stable code for "a running attached job outlives the session" (`DELETE /sessions/:id` 409). */
private const val ATTACHED_JOB_RUNNING_CODE = "attached_job_running"

/** "attached job", the phrase the hub's conflict sentences carry (web `/attached job/i`). */
private const val ATTACHED_JOB_PHRASE = "attached job"

/** The hub's own `error` sentence of an [ApiError] body (`{error: string}`), when it says one. */
private fun hubErrorSentence(body: String?): String? {
    if (body.isNullOrBlank()) return null
    val parsed = try {
        Json.parseToJsonElement(body)
    } catch (_: Exception) {
        return null
    }.objOrNull ?: return null
    return parsed["error"].stringOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * tiann/hapi#1404, the native twin of web `isAttachedJobDeleteConflict`
 * (`web/src/lib/deleteSessionError.ts`): the hub refuses
 * `DELETE /sessions/:id` with 409 while a running attached job outlives the
 * session — both in the route guard (`attached_job_running`) and in
 * `SyncEngine.deleteSession`, which maps the same sentence to a bare 409.
 *
 * The web tests the message `apiErrorMessage` would show — the hub's `error`
 * sentence, falling back to the code — for `attached job`. The code counts
 * wherever it lives ([ApiError.code], or the body of an error built by hand
 * that never derived one), with or without a `job.label`;
 * `session_active` never matches: that conflict is the archive flow's, and
 * its copy must not promise a job.
 */
fun isAttachedJobDeleteConflict(error: Throwable): Boolean {
    if (error !is ApiError || error.status != 409) return false
    val code = error.code ?: error.body?.let(ApiError::parseErrorCode)
    if (code == ATTACHED_JOB_RUNNING_CODE) return true
    val said = hubErrorSentence(error.body) ?: code
    return said?.contains(ATTACHED_JOB_PHRASE, ignoreCase = true) == true
}
