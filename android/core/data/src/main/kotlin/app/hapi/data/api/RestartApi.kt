package app.hapi.data.api

import app.hapi.protocol.wire.SessionRestartCodes
import app.hapi.protocol.wire.sessionRestartRunIdInProgress

/**
 * What the hub's answers to a restart mean to the page that asked
 * (`hub/src/web/routes/maintenance.ts`, `hub/src/web/routes/sessions.ts`,
 * 2026-12-10). The web twin is `runInProgressId` in
 * `web/src/hooks/useSessionRestartAll.ts` plus the `ApiError` branches of the
 * same hook; the codes themselves are in [SessionRestartCodes].
 */

/**
 * The run id a "one is already running" refusal (`409 run_in_progress`) points
 * at, or null when the refusal is another one — or names no readable run. The
 * page takes that run up instead of telling the operator their click failed:
 * the click's intent — these sessions restarted — is the running run's.
 */
fun sessionRestartRunInProgressId(error: Throwable): String? {
    if (error !is ApiError || error.status != 409 || error.code != SessionRestartCodes.RUN_IN_PROGRESS) return null
    return sessionRestartRunIdInProgress(error.body)
}

/**
 * `403`: restarting every session is the hub owner's call
 * (`namespace_forbidden`). The page says so in the operator's language rather
 * than as a generic failure — nothing is broken, this account is not the owner.
 */
fun isSessionRestartOwnerOnly(error: Throwable): Boolean =
    error is ApiError && error.status == 403

/** `409 run_not_running`: the run came to an end between the click and the cancel. */
fun isSessionRestartRunNotRunning(error: Throwable): Boolean =
    error is ApiError && error.status == 409 && error.code == SessionRestartCodes.RUN_NOT_RUNNING

/** `404 run_not_found`: the hub no longer keeps the run (a restart of the hub, or a run aged out). */
fun isSessionRestartRunNotFound(error: Throwable): Boolean =
    error is ApiError && error.status == 404

/**
 * A poll that asking again will not improve: signed out (401 — the answer is
 * the same until the token is back) or a hub that cannot say what it is
 * running (503, `restart_disabled` included). Every other failure is tried
 * again a few times before the page stops asking.
 */
fun isSessionRestartPollFatal(error: Throwable): Boolean =
    error is ApiError && (error.status == 401 || error.status == 503)
