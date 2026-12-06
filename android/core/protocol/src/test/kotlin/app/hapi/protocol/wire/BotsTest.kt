package app.hapi.protocol.wire

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class BotsTest {

    private fun sampleBot(
        id: String = "b1",
        name: String = "Ops",
        state: String = "active",
        machineOnline: Boolean = true,
        homeChatSessionId: String? = "s1",
        createdAt: Long = 100L,
    ) = BotSummary(
        id = id,
        name = name,
        machineId = "m1",
        homeDir = "~/.hapi/bots/ops",
        agent = "claude",
        homeChatSessionId = homeChatSessionId,
        state = state,
        createdAt = createdAt,
        updatedAt = createdAt,
        machineOnline = machineOnline,
    )

    @Test
    fun `botDisplayStatus and listableBots and botOwningSession mirror web rules`() {
        assertNull(botDisplayStatus(sampleBot(state = "archived")))
        assertEquals(BotStatusKey.RUNNING, botDisplayStatus(sampleBot(state = "active", machineOnline = true))?.key)
        assertEquals(BotStatusKey.MACHINE_OFFLINE, botDisplayStatus(sampleBot(state = "active", machineOnline = false))?.key)
        assertEquals(BotStatusKey.PAUSED, botDisplayStatus(sampleBot(state = "paused"))?.key)
        assertEquals(BotStatusKey.FAILED, botDisplayStatus(sampleBot(state = "failed"))?.key)

        val listed = listableBots(
            listOf(
                sampleBot(id = "old", createdAt = 10),
                sampleBot(id = "arch", state = "archived", createdAt = 999),
                sampleBot(id = "new", createdAt = 200),
            ),
        )
        assertEquals(listOf("new", "old"), listed.map { it.id })

        assertEquals("new", botOwningSession(listed + sampleBot(id = "fail", state = "failed", homeChatSessionId = "s-fail"), "s1")?.id)
        assertNull(botOwningSession(listOf(sampleBot(id = "fail", state = "failed", homeChatSessionId = "s-fail")), "s-fail"))
    }

    @Test
    fun `botHomeSlug and buildCreateBotRequest validate and construct payloads`() {
        assertEquals("release-manager", botHomeSlug("  Release Manager!  "))
        assertEquals("~/.hapi/bots/release-manager", previewBotHomeDir("Release Manager"))
        assertNull(previewBotHomeDir("!!!"))

        val errEmpty = assertIs<BuildCreateBotResult.Err>(buildCreateBotRequest(CreateBotDraft(name = "  ", machineId = "m1")))
        assertEquals(CreateBotDraftError.NAME_REQUIRED, errEmpty.error)

        val errNoSlug = assertIs<BuildCreateBotResult.Err>(buildCreateBotRequest(CreateBotDraft(name = "!!!", machineId = "m1")))
        assertEquals(CreateBotDraftError.NAME_SLUG, errNoSlug.error)

        val errHomeRoot = assertIs<BuildCreateBotResult.Err>(buildCreateBotRequest(CreateBotDraft(name = "Ops", machineId = "m1", homeDir = "~/")))
        assertEquals(CreateBotDraftError.HOME_DIR, errHomeRoot.error)

        val ok = assertIs<BuildCreateBotResult.Ok>(
            buildCreateBotRequest(
                CreateBotDraft(
                    name = "Release Manager",
                    purpose = "Watch CI",
                    machineId = "m1",
                    agent = "claude",
                    permissionMode = "bypassPermissions",
                    homeDir = "",
                ),
            ),
        )
        assertEquals("Release Manager", ok.request.name)
        assertEquals("Watch CI", ok.request.purpose)
        assertEquals("m1", ok.request.machineId)
        assertEquals("claude", ok.request.agent)
        assertEquals("bypassPermissions", ok.request.permissionMode)
        assertNull(ok.request.homeDir)
    }

    @Test
    fun `SyncEvents parses bots-changed and bot-items-changed and decodes responses`() {
        val changed = assertIs<SyncEvent.BotsChanged>(SyncEvents.parse("""{"type":"bots-changed","botId":"b1"}"""))
        assertEquals("b1", changed.botId)

        val items = assertIs<SyncEvent.BotItemsChanged>(
            SyncEvents.parse("""{"type":"bot-items-changed","sessionId":"s1","botId":"b1","itemId":"i2"}"""),
        )
        assertEquals("s1", items.sessionId)
        assertEquals("b1", items.botId)
        assertEquals("i2", items.itemId)

        val list = HapiJson.decodeFromString(
            BotListResponse.serializer(),
            """{"bots":[{"id":"b1","name":"Ops","machineId":"m1","homeDir":"~/.hapi/bots/ops","agent":"claude","state":"active","machineOnline":true,"counts":{"needsYou":2,"working":1,"workers":1}}]}""",
        )
        assertEquals(1, list.bots.size)
        assertEquals(2, list.bots.single().counts.needsYou)
    }
}
