package app.hapi.data.api

import app.hapi.protocol.wire.SessionTaskDeleteResponse
import app.hapi.protocol.wire.SessionTaskListResponse
import app.hapi.protocol.wire.SessionTaskResponse
import app.hapi.protocol.wire.UpdateSessionTaskRequest

/**
 * The session tasks surface of the hub (`/api/sessions/:id/tasks…`, the web
 * `ApiClient`'s `listSessionTasks` … `runSessionTask`), apart from
 * [ChatSessionApi] so that the chat's fakes need none of it: only
 * [app.hapi.data.store.SessionTaskStore] talks to it.
 */
interface SessionTasksApi {
    /** `GET /api/sessions/:id/tasks`. A hub without the task routes answers 404 ([ApiError]). */
    suspend fun listSessionTasks(sessionId: String): SessionTaskListResponse

    /** `PATCH /api/sessions/:id/tasks/:taskId` — pause or resume a task (and, with the editor, change it). */
    suspend fun updateSessionTask(sessionId: String, taskId: String, request: UpdateSessionTaskRequest): SessionTaskResponse

    /** Sends the task's next prompt now. The hub answers 409 `prompt_pending` while one of its prompts waits. */
    suspend fun runSessionTaskNow(sessionId: String, taskId: String): SessionTaskResponse

    /** `DELETE /api/sessions/:id/tasks/:taskId` — what became of a prompt the task had out is in the answer. */
    suspend fun deleteSessionTask(sessionId: String, taskId: String): SessionTaskDeleteResponse
}
