package app.hapi.companion.specimens

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.hapi.companion.R
import app.hapi.companion.feature.chat.blocks.AgentEventBlockView
import app.hapi.companion.feature.chat.blocks.CodexReviewBlockView
import app.hapi.companion.feature.chat.blocks.ToolCallBlockView
import app.hapi.companion.feature.chat.blocks.ToolGroupBlockView
import app.hapi.companion.feature.chat.blocks.UserTextBlockView
import app.hapi.protocol.chat.AgentEvent
import app.hapi.protocol.chat.AgentEventBlock
import app.hapi.protocol.chat.ChatToolCall
import app.hapi.protocol.chat.CodexReview
import app.hapi.protocol.chat.CodexReviewBlock
import app.hapi.protocol.chat.CodexReviewFinding
import app.hapi.protocol.chat.ToolCallBlock
import app.hapi.protocol.chat.ToolGroupBlock
import app.hapi.protocol.chat.ToolGroupingOptions
import app.hapi.protocol.chat.ToolState
import app.hapi.protocol.chat.UserTextBlock
import app.hapi.protocol.chat.buildVisibleChatBlocks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The conversation page's cards against the web's measurements: the
 * compaction card and the system status line, a group of tools, the Codex
 * review, a to-do list, a prompt's `/command` chip. Fake data, no hub; the
 * page's own box is the thread's (12px), as the transcript gives its rows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ChatCardsSpecimenTest {
    @get:Rule val compose = createComposeRule()
    private val strings: Context = ApplicationProvider.getApplicationContext()

    @Test fun compactionLight() = compaction(SpecimenTheme.Light)
    @Test fun compactionDark() = compaction(SpecimenTheme.Dark)
    @Test fun compactionOled() = compaction(SpecimenTheme.Oled)
    @Test fun groupsLight() = groups(SpecimenTheme.Light)
    @Test fun groupsDark() = groups(SpecimenTheme.Dark)
    @Test fun reviewLight() = review(SpecimenTheme.Light)
    @Test fun reviewDark() = review(SpecimenTheme.Dark)
    @Test fun listsLight() = lists(SpecimenTheme.Light)
    @Test fun listsDark() = lists(SpecimenTheme.Dark)
    @Test fun promptsLight() = prompts(SpecimenTheme.Light)
    @Test fun promptsDark() = prompts(SpecimenTheme.Dark)

    // ------------------------------------------------------------- measuring --

    private fun DpRect.w() = right - left
    private fun DpRect.h() = bottom - top
    private fun DpRect.midX() = (left + right) / 2
    private fun DpRect.midY() = (top + bottom) / 2

    private fun rect(tag: String): DpRect = with(compose.density) {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        node.boundsInRoot.toDpRect()
    }

    private fun textRect(text: String, substring: Boolean = false): DpRect = with(compose.density) {
        compose.onNodeWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.toDpRect()
    }

    private fun chipRect(value: String): DpRect = with(compose.density) {
        compose.onNodeWithContentDescription(value, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.toDpRect()
    }

    private fun androidx.compose.ui.geometry.Rect.toDpRect(): DpRect = with(compose.density) {
        DpRect(left.toDp(), top.toDp(), right.toDp(), bottom.toDp())
    }

    /** Within a pixel: both sides place things on whole pixels, and halve odd remainders their own way. */
    private fun near(expected: Dp, actual: Dp, what: String) {
        val tolerance = with(compose.density) { (1f / density).dp }
        assertTrue(abs(expected.value - actual.value) <= tolerance.value, "$what: expected $expected, was $actual")
    }

    // --------------------------------------------------------------- the data --

    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(mapOf(*pairs))

    private fun compaction(id: String, summary: String = "", facts: Map<String, Long> = emptyMap()) = AgentEventBlock(
        id = id, createdAt = 8 * 3_600_000L, invokedAt = null,
        event = AgentEvent.of(
            JsonObject(
                mapOf("type" to JsonPrimitive("compact-summary"), "summary" to JsonPrimitive(summary)) +
                    facts.mapValues { JsonPrimitive(it.value) },
            ),
        ),
        meta = null,
    )

    private fun event(id: String, vararg pairs: Pair<String, String>) = AgentEventBlock(
        id = id, createdAt = 8 * 3_600_000L, invokedAt = null,
        event = AgentEvent.of(JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) })), meta = null,
    )

    private fun tool(id: String, name: String, input: JsonObject, description: String? = null) = ToolCallBlock(
        id = id, localId = null, createdAt = 1_000, invokedAt = null,
        tool = ChatToolCall(
            id = "c-$id", name = name, state = ToolState.COMPLETED, input = input, createdAt = 1_000L,
            startedAt = 1_000.0, completedAt = 3_600.0, description = description,
        ),
        children = emptyList(), meta = null,
    )

    private fun read(id: String, path: String, description: String? = null) = tool(id, "Read", obj("file_path" to JsonPrimitive(path)), description)
    private fun search(id: String, pattern: String) = tool(id, "Grep", obj("pattern" to JsonPrimitive(pattern)))
    private fun unknown(id: String) = tool(id, "read_image", obj("source" to JsonPrimitive(id)))

    private fun groupOf(open: Boolean, vararg tools: ToolCallBlock): ToolGroupBlock {
        val grouped = buildVisibleChatBlocks(tools.toList(), ToolGroupingOptions(hasMoreMessages = false, groupingMode = "grouped"))
            .filterIsInstance<ToolGroupBlock>().single()
        return ToolGroupBlock(
            id = grouped.id, createdAt = grouped.createdAt, invokedAt = grouped.invokedAt,
            firstToolId = grouped.firstToolId, lastToolId = grouped.lastToolId, tools = grouped.tools, defaultOpen = open,
            historyState = grouped.historyState, needsOlderHistory = grouped.needsOlderHistory,
            activityTitle = grouped.activityTitle, presentationMode = grouped.presentationMode,
            roundSummary = grouped.roundSummary, summary = grouped.summary,
        )
    }

    private val finding = CodexReviewFinding(
        title = "Remove retained sessions when sockets disconnect",
        body = "Retained sockets survive disconnects.",
        priority = 2.0,
        confidenceScore = 0.82,
        filePath = "/repo/hub/src/pairing/manager.ts",
        lineStart = 1614.0,
        lineEnd = 1619.0,
    )

    private fun reviewBlock(id: String, findings: List<CodexReviewFinding> = listOf(finding), explanation: String? = "The message-sending feature retains long-lived sockets but does not fully manage their lifecycle.") =
        CodexReviewBlock(
            id = id, localId = null, createdAt = 0, invokedAt = null,
            review = CodexReview(
                findings = findings, overallCorrectness = "patch is incorrect",
                overallExplanation = explanation, overallConfidenceScore = 0.8,
            ),
            meta = null,
        )

    private fun prompt(id: String, text: String) = UserTextBlock(id, null, 0, null, text, null, null, null, null)

    private fun plan(id: String, vararg steps: Pair<String, String>) = tool(
        id, "update_plan",
        obj("plan" to JsonArray(steps.map { (step, status) -> obj("step" to JsonPrimitive(step), "status" to JsonPrimitive(status)) })),
    )

    private fun todos(id: String, vararg items: Pair<String, String>) = tool(
        id, "TodoWrite",
        obj("todos" to JsonArray(items.map { (content, status) -> obj("content" to JsonPrimitive(content), "status" to JsonPrimitive(status)) })),
    )

    // -------------------------------------------------------------- specimens --

    private fun compaction(theme: SpecimenTheme) {
        compose.setContent {
            Specimen(theme, margins = 12.dp) {
                Column {
                    AgentEventBlockView(compaction("c1", summary = "# Checkpoint\n\nSaved **answer**.", facts = mapOf("tokensBefore" to 145_000L, "estimatedTokensAfter" to 12_000L)))
                    AgentEventBlockView(compaction("c2", summary = "# Only a summary"))
                    AgentEventBlockView(compaction("c3", facts = mapOf("tokensBefore" to 90_000L, "tokensAfter" to 12_000L)))
                    AgentEventBlockView(compaction("c4"))
                }
            }
        }
        compose.captureSpecimen("chat-compaction", theme)
    }

    private fun groups(theme: SpecimenTheme) {
        compose.setContent {
            Specimen(theme, margins = 12.dp) {
                Column {
                    ToolGroupBlockView(groupOf(false, read("g1", "/repo/package.json"), search("g2", "name")), basePath = null, modifier = Modifier.padding(vertical = 4.dp))
                    ToolGroupBlockView(groupOf(true, read("g3", "/repo/package.json", "Inspect package.json"), search("g4", "name")), basePath = null, modifier = Modifier.padding(vertical = 4.dp))
                    ToolGroupBlockView(groupOf(false, unknown("o1"), unknown("o2")), basePath = null, modifier = Modifier.padding(vertical = 4.dp))
                }
            }
        }
        compose.captureSpecimen("chat-groups", theme)
    }

    private fun review(theme: SpecimenTheme) {
        compose.setContent {
            Specimen(theme, margins = 12.dp) {
                Column {
                    // As the thread gives it: an assistant message's root is inset 4px.
                    CodexReviewBlockView(reviewBlock("r1"), modifier = Modifier.padding(horizontal = 4.dp))
                    CodexReviewBlockView(reviewBlock("r2", findings = emptyList(), explanation = null), modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
        }
        compose.captureSpecimen("chat-review", theme)
    }

    private fun lists(theme: SpecimenTheme) {
        compose.setContent {
            Specimen(theme, margins = 12.dp) {
                Column {
                    ToolCallBlockView(plan("p1", "Reproduce the crash" to "completed", "Fix the null check in session list" to "in_progress", "Add a regression test" to "pending"), basePath = null)
                    ToolCallBlockView(todos("t1", "Write the test" to "pending", "Run it" to "completed"), basePath = null)
                }
            }
        }
        compose.captureSpecimen("chat-lists", theme)
    }

    private fun prompts(theme: SpecimenTheme) {
        compose.setContent {
            Specimen(theme, margins = 12.dp) {
                Column {
                    UserTextBlockView(prompt("u1", "/goal Ship the pagination fix"))
                    UserTextBlockView(prompt("u2", "/compact"))
                    UserTextBlockView(prompt("u3", "/plan make it fast\nand keep it so"))
                    UserTextBlockView(prompt("u4", "5 / 2 is 2.5, a/b stays"))
                }
            }
        }
        compose.captureSpecimen("chat-prompts", theme)
    }

    // ------------------------------------------------------------ the numbers --

    /**
     * `CompactSummaryCard` on the web's reference: a block at most 92% of the
     * row wide, centred, 4px under the message's padding; inside it 12px of
     * padding and a row — 📦 in a 15px box, "Context compacted" in medium,
     * the time, and a 14px chevron ending 13px from the card's right edge when
     * there is a summary to open.
     */
    @Test fun `the compaction card is centred at 92 percent of the row and opens its summary`() {
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                Column { AgentEventBlockView(compaction("c1", summary = "# Checkpoint", facts = mapOf("tokensBefore" to 145_000L, "estimatedTokensAfter" to 12_000L))) }
            }
        }
        compose.waitForIdle()
        val card = rect("compaction-card-c1")
        val chevron = rect("compaction-chevron")
        near(20.dp + 4.dp, card.top, "the message's 4px above the card")
        assertTrue(abs(388.dp.value * 0.92f - card.w().value) < 0.5f, "92% of the 388px row: ${card.w()}")
        near(206.dp, card.midX(), "centred in the row")
        // The button is the header row, inside the card's padding — on the web
        // the `button` is the flex row; the summary under it is no part of it.
        val header = rect("compaction-header-c1")
        near(card.left + 1.dp + 12.dp, header.left, "12px in")
        near(card.top + 1.dp, header.top, "from the top of the padding")
        near(card.right - 1.dp - 12.dp, header.right, "12px in")
        near(header.top + 8.dp, textRect("Context compacted").top, "8px above the header's first line")
        near(card.bottom - 1.dp - 8.dp, header.bottom, "8px below it while the summary is closed")
        near(card.left + 1.dp + 12.dp + 15.dp + 6.dp, textRect("Context compacted").left, "border, padding, the emoji's box and 6px before the title")
        near(card.right - 13.dp, chevron.right, "the chevron 12px from the edge, inside its border")
        near(14.dp, chevron.w(), "a 14px chevron")
        near(card.midY(), chevron.midY(), "the chevron on the card's middle")
        compose.onNodeWithText("Checkpoint").assertDoesNotExist()
        compose.onNodeWithTag("compaction-header-c1", useUnmergedTree = true).assertHasClickAction().performClick()
        compose.onNodeWithText("Checkpoint").assertIsDisplayed()
        // The open summary is reading matter: a tap on it is not the button.
        compose.onNodeWithText("Checkpoint").performClick()
        compose.onNodeWithText("Checkpoint").assertIsDisplayed()
        // The header stays where it was, and is still the button.
        near(card.top + 1.dp, rect("compaction-header-c1").top, "the header does not move")
        compose.onNodeWithTag("compaction-header-c1", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Checkpoint").assertDoesNotExist()
    }

    @Test fun `token facts alone make a card without a chevron, and neither makes the status line`() {
        var block by mutableStateOf(compaction("c1", facts = mapOf("tokensBefore" to 90_000L, "tokensAfter" to 12_000L)))
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) { Column { AgentEventBlockView(block) } }
        }
        compose.waitForIdle()
        compose.onNodeWithText("90,000 → 12,000 tokens", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("compaction-header-c1", useUnmergedTree = true).assertHasNoClickAction()
        compose.onNodeWithTag("compaction-chevron").assertDoesNotExist()
        assertTrue(abs(388.dp.value * 0.92f - rect("compaction-card-c1").w().value) < 0.5f)
        compose.runOnIdle { block = compaction("c1", summary = " \n", facts = mapOf("tokensBefore" to -1L)) }
        compose.waitForIdle()
        compose.onNodeWithTag("compaction-card-c1").assertDoesNotExist()
        compose.onNodeWithText("Context compacted").assertIsDisplayed()
    }

    /**
     * `SystemStatusLine`: one centred row — the event's emoji in a 15px box,
     * the text 4px on, the time 4px on again — 4px under the message's
     * padding, as high as its 16px line.
     */
    @Test fun `a status line is one centred row of emoji, text and time`() {
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                Column { AgentEventBlockView(event("e1", "type" to "error", "message" to "Agent process exited unexpectedly")) }
            }
        }
        compose.waitForIdle()
        val emoji = rect("status-emoji")
        val text = textRect("Agent process exited unexpectedly")
        val time = rect("status-time")
        near(20.dp + 4.dp, text.top, "4px above")
        near(16.dp, text.h(), "a 16px line")
        near(15.dp, emoji.w(), "the emoji's 15px box")
        near(emoji.right + 4.dp, text.left, "4px between the emoji and the text")
        near(text.right + 4.dp, time.left, "4px before the time")
        near(206.dp, (emoji.left + time.right) / 2, "centred in the row")
        near(text.midY(), time.midY(), "the time on the line's middle")
    }

    /**
     * A group card's header (`ToolGroupCard`): 8px above; 8px below a 20px
     * row when there is a badge; the chevron 12px in, the title 8px after it,
     * the badge 12px from the right edge. The card is the thread's whole width:
     * a message of nothing but tools is not inset.
     */
    @Test fun `a group card's header has the chevron, the title, the time and the badge of the web's`() {
        // Two searches: a detail line (so, a badge) and no file to count after it.
        val group = groupOf(false, search("g1", "name"), search("g2", "tailRevision"))
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                ToolGroupBlockView(group, basePath = null, modifier = Modifier.padding(vertical = 4.dp))
            }
        }
        compose.waitForIdle()
        val header = rect("tool-group-header-${group.id}")
        val chevron = rect("tool-group-chevron")
        val badge = rect("tool-group-count-badge")
        near(20.dp + 4.dp, header.top, "the part's 4px above the card")
        near(36.dp, header.h(), "8px around a 20px row")
        near(12.dp, header.left, "out to the thread's margin")
        near(400.dp, header.right, "the thread's whole width")
        near(header.left + 12.dp, chevron.left, "the chevron 12px in")
        near(14.dp, chevron.w(), "a 14px chevron")
        near(header.midY(), chevron.midY(), "the chevron on the row's middle")
        near(chevron.right + 8.dp, textRect(strings.getString(R.string.chat_group_search_target, "name")).left, "the title 8px after the chevron")
        near(16.dp, textRect("2.6s").h(), "the time's 12/16 line")
        near(header.right - 12.dp, badge.right, "the badge 12px from the edge")
        near(20.dp, badge.h(), "a 20px badge")
        near(header.midY(), badge.midY(), "the badge on the row's middle")
        compose.onNodeWithTag("tool-group-row-g1").assertDoesNotExist()
        compose.onNodeWithTag("tool-group-header-${group.id}", useUnmergedTree = true).assertHasClickAction().performClick()
        compose.onNodeWithTag("tool-group-row-g1", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("tool-group-header-${group.id}", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("tool-group-row-g1").assertDoesNotExist()
    }

    @Test fun `a group with no detail line has no badge and 12px below its row, and one that starts open lists its tools`() {
        val plain = groupOf(false, unknown("o1"), unknown("o2"))
        val open = groupOf(true, read("g1", "/repo/package.json"), read("g2", "/repo/README.md"))
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                Column {
                    ToolGroupBlockView(plain, basePath = null, modifier = Modifier.padding(vertical = 4.dp))
                    ToolGroupBlockView(open, basePath = null, modifier = Modifier.padding(vertical = 4.dp))
                }
            }
        }
        compose.waitForIdle()
        val plainHeader = rect("tool-group-header-${plain.id}")
        compose.onNodeWithText(strings.getString(R.string.chat_group_title)).assertIsDisplayed()
        // No badge in that header (the open group below has its own).
        compose.onAllNodes(
            androidx.compose.ui.test.hasTestTag("tool-group-badge") and
                androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("tool-group-header-" + plain.id)),
            useUnmergedTree = true,
        ).assertCountEquals(0)
        // No badge: the row is the title's own 17.5px line, 12px below it.
        near(8.dp + 17.5f.dp + 12.dp, plainHeader.h(), "the header without a badge")
        val openHeader = rect("tool-group-header-${open.id}")
        val row = rect("tool-group-row-g1")
        // (A row's tag marks its title: after the border's pixel, the 12px of `px-3`, the
        // 12px status icon, 12px, the tool's 14px glyph and 8px — and 8px of `py-2` above.)
        near(openHeader.bottom + 4.dp + 1.dp + 8.dp, row.top, "the rows 4px under the header")
        near(openHeader.left + 12.dp + 1.dp + 12.dp + 12.dp + 12.dp + 14.dp + 8.dp, row.left, "the title where the web's row puts it")
        near(20.dp, row.h(), "a read's title, one 14/20 line")
        val next = rect("tool-group-row-g2")
        near(row.bottom + 8.dp + 1.dp + 8.dp + 1.dp + 8.dp, next.top, "8px between rows")
    }

    /**
     * `CodexReviewCard` on the web's reference: inset 8px in all (a message's
     * 4px and its own 4px), 4px under the message's padding; a header 39px
     * tall — 12px in, "Codex review" and two bordered badges 22px tall, 8px
     * apart, over a divider — and a body 12px in.
     */
    @Test fun `the review card has the web's header, badges and finding`() {
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                CodexReviewBlockView(reviewBlock("r1"), modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
        compose.waitForIdle()
        val card = rect("review-card-r1")
        val title = textRect("Codex review")
        val verdict = textRect("patch is incorrect")
        val confidence = textRect("80%")
        val explanation = textRect("The message-sending feature retains long-lived sockets but does not fully manage their lifecycle.")
        val count = textRect(strings.getString(R.string.chat_review_findings_one))
        val item = rect("review-finding")
        near(20.dp + 4.dp, card.top, "the card's own 4px above")
        near(12.dp + 4.dp + 4.dp, card.left, "inset 8px")
        near(400.dp - 8.dp, card.right, "inset 8px")
        near(card.left + 1.dp + 12.dp, title.left, "the title 12px in")
        near(card.top + 1.dp + 8.dp + 1.dp, title.top, "the title centred in the badge's 22px")
        near(20.dp, title.h(), "a 14/20 title")
        // (The measured nodes are the badges' text: 3px in — the border's pixel and 2px of padding.)
        near(16.dp, verdict.h(), "an 11/16 line")
        near(card.top + 1.dp + 8.dp, verdict.top - 3.dp, "8px above the badges")
        near(verdict.right + 7.dp + 8.dp, confidence.left - 7.dp, "8px between the badges")
        near(card.right - 1.dp - 12.dp, confidence.right + 7.dp, "12px from the edge")
        near(card.top + 1.dp + 39.dp + 12.dp, explanation.top, "the explanation 12px under the 39px header")
        // (Two lines of it fit the card on this font; each is a whole 24px line.)
        near(48.dp, explanation.h(), "two 14/24 lines")
        near(explanation.bottom + 12.dp, count.top, "the count 12px under the explanation")
        // (The finding's tag marks its content: 8px under the count, then the
        // finding's own border and its 12px of padding.)
        near(count.bottom + 8.dp + 1.dp + 12.dp, item.top, "the finding 8px under the count")
        near(card.left + 1.dp + 12.dp + 1.dp + 12.dp, item.left, "the finding 12px in")
        near(card.right - 1.dp - 12.dp - 1.dp - 12.dp, item.right, "the finding 12px in")
        compose.onNodeWithText(strings.getString(R.string.chat_review_confidence, "82%")).assertIsDisplayed()
        compose.onNodeWithText("/repo/hub/src/pairing/manager.ts:1614-1619").assertIsDisplayed()
    }

    @Test fun `a to-do or plan card counts its items in English and shows them in the card`() {
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                ToolCallBlockView(
                    plan("p1", "Reproduce the crash" to "completed", "Fix the null check in session list" to "in_progress", "Add a regression test" to "pending"),
                    basePath = null,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Plan").assertIsDisplayed()
        compose.onNodeWithText("3 steps").assertIsDisplayed()
        val first = textRect("Reproduce the crash")
        val second = textRect("Fix the null check in session list")
        val third = textRect("Add a regression test")
        near(20.dp, first.h(), "a 14/20 line")
        near(first.bottom + 4.dp, second.top, "4px between items")
        near(second.bottom + 4.dp, third.top, "4px between items")
        // No "input" and "result" sections around it: the checklist is the body.
        compose.onNodeWithText(strings.getString(R.string.settings_usage_input), useUnmergedTree = true).assertDoesNotExist()
    }

    /**
     * `DirectiveChip` on the web's reference: inside the bubble's 16px, 23px
     * tall — a 14px sparkle 8px in, the command's name 3px after it — and the
     * prompt's words 4px after the chip, on the same line.
     */
    @Test fun `a prompt's leading command is a chip before its words`() {
        compose.setContent {
            Specimen(SpecimenTheme.Light, margins = 12.dp) {
                Column {
                    UserTextBlockView(prompt("u1", "/goal Ship the pagination fix"))
                    UserTextBlockView(prompt("u2", "/compact"))
                    UserTextBlockView(prompt("u3", "/plan make it fast\nand keep it so"))
                }
            }
        }
        compose.waitForIdle()
        val bubbles = compose.onAllNodesWithTag("chat-user-bubble", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.toDpRect() }
        assertEquals(3, bubbles.size)
        val chip = chipPart("/goal", "directive-chip")
        val sparkle = chipPart("/goal", "directive-sparkle")
        val label = chipPart("/goal", "directive-label")
        val words = textRect("Ship the pagination fix")
        near(bubbles[0].left + 16.dp, chip.left, "16px in")
        near(23.dp, chip.h(), "a 23px chip")
        near(chip.left + 8.dp, sparkle.left, "the sparkle 8px in")
        near(13.8.dp, sparkle.w(), "a 14px sparkle (0.92em of 15px)")
        near(sparkle.right + 3.2.dp, label.left, "the name 3px after the sparkle")
        near(label.right + 8.dp, chip.right, "8px out")
        near(chip.right + 4.dp, words.left, "the words 4px after the chip")
        near(words.midY(), chip.midY(), "the chip on the line's middle")
        // A command on its own is the whole bubble, 16px around it.
        val alone = chipPart("/compact", "directive-chip")
        near(bubbles[1].left + 16.dp, alone.left, "16px in")
        near(bubbles[1].right - 16.dp, alone.right, "16px from the other side")
        compose.onNodeWithText("compact").assertIsDisplayed()
        compose.onNodeWithText("/compact").assertDoesNotExist()
        // Words on more than one line go under the chip, 8px below it.
        val stacked = chipPart("/plan", "directive-chip")
        near(stacked.bottom + 8.dp, textRect("make it fast", substring = true).top, "8px under the chip")
    }

    /** A part of the chip for [value]: the chip, its sparkle or its name. */
    private fun chipPart(value: String, tag: String): DpRect = with(compose.density) {
        val ofThisChip = androidx.compose.ui.test.hasContentDescription(value)
        val within = if (tag == "directive-chip") ofThisChip else androidx.compose.ui.test.hasAnyAncestor(ofThisChip)
        compose.onNode(androidx.compose.ui.test.hasTestTag(tag) and within, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.toDpRect()
    }
}
