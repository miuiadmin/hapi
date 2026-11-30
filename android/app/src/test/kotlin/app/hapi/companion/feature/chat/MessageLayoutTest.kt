package app.hapi.companion.feature.chat

import app.hapi.companion.feature.chat.blocks.previewToolCall
import app.hapi.protocol.chat.AgentEvent
import app.hapi.protocol.chat.AgentEventBlock
import app.hapi.protocol.chat.AgentTextBlock
import app.hapi.protocol.chat.ToolState
import app.hapi.protocol.chat.UserTextBlock
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * How the web's thread divides into messages (`messageLayout`): the runtime
 * joins consecutive blocks of one role into one message root, and an
 * assistant message of nothing but tool parts is the `toolOnly` root.
 */
class MessageLayoutTest {
    private fun user(id: String) = UserTextBlock(id, null, 0, null, "run it", null, null, null, null)
    private fun text(id: String) = AgentTextBlock(id, null, 0, null, text = "done", meta = null)
    private fun tool(id: String) = previewToolCall(id, "Read", ToolState.COMPLETED, mapOf("file_path" to "/repo/$id.ts"))
    private fun event(id: String) = AgentEventBlock(
        id = id, createdAt = 0, invokedAt = null, event = AgentEvent.of(JsonObject(mapOf("type" to JsonPrimitive("error")))), meta = null,
    )

    @Test fun `a message is a run of blocks under one role`() {
        val layout = messageLayout(listOf(user("u1"), text("a1"), tool("t1"), text("a2"), user("u2")))
        assertEquals(listOf(true, true, false, false, true), layout.starts.toList())
        assertEquals(listOf(true, false, false, true, true), layout.ends.toList())
        assertEquals(listOf(false, false, false, false, false), layout.toolOnly.toList())
    }

    @Test fun `only an assistant run of nothing but tool parts is tool-only`() {
        val layout = messageLayout(listOf(tool("t1"), tool("t2"), user("u1"), tool("t3")))
        assertEquals(listOf(true, false, true, true), layout.starts.toList())
        assertEquals(listOf(false, true, true, true), layout.ends.toList())
        assertEquals(listOf(true, true, false, true), layout.toolOnly.toList())
        // A word in between makes the whole run any other message.
        val mixed = messageLayout(listOf(tool("t1"), tool("t2"), text("a1"), tool("t3")))
        assertEquals(listOf(true, false, false, false), mixed.starts.toList())
        assertEquals(listOf(false, false, false, false), mixed.toolOnly.toList())
    }

    @Test fun `a system event is a message of its own between the assistant's parts`() {
        val layout = messageLayout(listOf(text("a1"), event("e1"), tool("t1")))
        assertEquals(listOf(true, true, true), layout.starts.toList())
        assertEquals(listOf(true, true, true), layout.ends.toList())
        assertEquals(listOf(false, false, true), layout.toolOnly.toList())
    }

    @Test fun `an empty thread has no messages`() {
        val layout = messageLayout(emptyList())
        assertEquals(0, layout.starts.size)
    }
}
