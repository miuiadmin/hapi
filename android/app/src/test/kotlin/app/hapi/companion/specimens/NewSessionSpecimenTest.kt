package app.hapi.companion.specimens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.feature.newsession.CodexImportSectionUi
import app.hapi.companion.feature.newsession.DirectoryStatusUi
import app.hapi.companion.feature.newsession.MachineOptionUi
import app.hapi.companion.feature.newsession.NewSessionCatalogs
import app.hapi.companion.feature.newsession.NewSessionContent
import app.hapi.companion.feature.newsession.NewSessionForm
import app.hapi.companion.feature.newsession.NewSessionPage
import app.hapi.companion.feature.newsession.NewSessionUiState
import app.hapi.companion.feature.newsession.OptionItem
import app.hapi.companion.feature.newsession.PermissionUi
import app.hapi.companion.feature.newsession.SESSION_TYPE_SIMPLE
import app.hapi.companion.feature.newsession.SESSION_TYPE_WORKTREE
import app.hapi.companion.feature.newsession.UnavailableAgentUi
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.catalog.PermissionModes
import com.github.takahirom.roborazzi.captureRoboImage
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The create form as Android draws it next to the web client's own shots of
 * the same form (`_style-parity/web-ref-usage/<language>-<theme>/newsession-*`: a machine
 * online, Claude chosen, two recent paths), with the web's measurements
 * asserted — the same 412×915 viewport, so every row lines up. The web shows
 * an import strip for Claude too; the app has no such import, so what follows
 * the agents stands 57.5 higher here. Fake data, no hub; see `Specimen.kt`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-xxhdpi")
class NewSessionSpecimenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pageLight() = page("new-session", SpecimenTheme.Light, mainState())
    @Test fun pageDark() = page("new-session", SpecimenTheme.Dark, mainState())
    @Test fun codexLight() = page("new-session-codex", SpecimenTheme.Light, codexState())
    @Test fun worktreeLight() = page("new-session-worktree", SpecimenTheme.Light, worktreeState())

    @Test
    @Config(qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
    fun pageEnglishLight() = page("new-session-en", SpecimenTheme.Light, mainState())

    /**
     * The web's rows (`newsession-main.styles.json`, Chinese, light): the header 57 with its hairline; a machine
     * row 85 tall, a directory row 139 (two recent paths), the session type 127, the agents 73, then a select row
     * of 85 for the model, the effort and the permission, and the buttons' 64 at the end. Every row starts where
     * the one before ended and its hairline.
     */
    @Test
    fun theRowsAreTheWebRows() {
        show(SpecimenTheme.Light, mainState())
        val header = box(tag("new-session-header"))
        assertClose(57.dp, header.height(), "the header: 56 over a hairline")
        assertClose(52.dp, box(text("创建会话")).left, "the title 8px after the 32px back button")
        assertClose(24.dp, box(text("创建会话")).height(), "16/24")
        assertRow("new-session-machine", top = 57f, height = 85f)
        assertRow("new-session-directory", top = 142f, height = 139f)
        assertRow("new-session-type", top = 281f, height = 127f)
        assertRow("new-session-agent", top = 408f, height = 73f)
        assertRow("new-session-model", top = 481f, height = 85f)
        assertRow("new-session-effort", top = 566f, height = 85f)
        assertRow("new-session-permission", top = 651f, height = 85f)
        assertRow("new-session-actions", top = 736f, height = 64f)
    }

    /** Every label: 12 in, 12 under its row's top, a whole 16px line in the medium weight. */
    @Test
    fun theLabelsAreTheWebLabels() {
        show(SpecimenTheme.Light, mainState())
        for ((word, top) in listOf("机器" to 69f, "目录" to 154f, "会话类型" to 293f, "代理" to 420f, "模型" to 493f, "权限模式" to 663f)) {
            val label = box(text(word))
            assertClose(12.dp, label.left, "\"$word\" left")
            assertClose(top.dp, label.top, "\"$word\" top")
            assertClose(16.dp, label.height(), "\"$word\" is one 16px line")
        }
        // "(optional)" is a span of its own to the semantics tree: the effort's label is found by the tag every select row's label has (the second one).
        val effort = compose.onAllNodesWithTag("new-session-label", useUnmergedTree = true)[1].fetchSemanticsNode().rect()
        assertClose(12.dp, effort.left, "the effort's label left")
        assertClose(578.dp, effort.top, "the effort's label top")
        assertClose(16.dp, effort.height(), "the effort's label is one 16px line")
    }

    /**
     * The controls: the machine's select `[12, 91, 390, 38]` with its text 9 in; the directory field
     * `[12, 176, 322, 38]` and Browse 38 tall ending at 402; the caption and the chips; the selects of the
     * model, effort and permission `[12, …, 390, 38]` with their text 13 in; Cancel and Create 36 tall, 8 apart,
     * the last ending at 402.
     */
    @Test
    fun theControlsAreTheWebBoxes() {
        show(SpecimenTheme.Light, mainState())
        val selects = compose.onAllNodesWithTag("new-session-select", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(4, selects.size, "machine, model, effort, permission")
        fun rectOf(index: Int) = compose.onAllNodesWithTag("new-session-select", useUnmergedTree = true)[index].fetchSemanticsNode().rect()
        assertBox(rectOf(0), left = 12f, top = 91f, width = 390f, height = 38f, "the machine's select")
        assertBox(rectOf(1), left = 12f, top = 515f, width = 390f, height = 38f, "the model's select")
        assertBox(rectOf(2), left = 12f, top = 600f, width = 390f, height = 38f, "the effort's select")
        assertBox(rectOf(3), left = 12f, top = 685f, width = 390f, height = 38f, "the permission's select")
        assertClose(21.dp, box(text("Ref Mac (darwin) · CLI 0.36.5")).left, "the machine's text: pl-2")
        assertClose(25.dp, compose.onAllNodesWithText("Default", useUnmergedTree = true)[0].fetchSemanticsNode().rect().left, "a select's text: pl-3")
        for (chevron in compose.onAllNodesWithTag("new-session-chevron", useUnmergedTree = true).fetchSemanticsNodes()) {
            val rect = chevron.rect()
            assertClose(16.dp, rect.height(), "the chevron is 16px")
            assertClose(16.dp, rect.width(), "the chevron is 16px")
            assertClose(390.dp, rect.right, "the chevron ends 12px before the select does")
        }

        val field = box(tag("new-session-directory-field"))
        assertBox(field, left = 12f, top = 176f, width = 322f, height = 38f, "the directory field")
        val browse = box(tag("new-session-browse"))
        assertBox(browse, left = 342f, top = 176f, width = 60f, height = 38f, "Browse", slack = 3f)
        val caption = box(text("最近路径:"))
        assertClose(12.dp, caption.left, "the caption left")
        assertClose(224.dp, caption.top, "the caption top")
        assertClose(16.dp, caption.height(), "the caption is one 16px line")
        // The chip is 8px round its words: `[12, 244, 79.7, 24]` on the web, the words a whole 16px line 4 inside it.
        val firstChip = box(text("github/hapi"))
        assertClose(20.dp, firstChip.left, "the first chip's words left", 3f)
        assertClose(248.dp, firstChip.top, "the first chip's words top", 3f)
        assertClose(16.dp, firstChip.height(), "the first chip's words are one 16px line")
        assertClose(248.dp, box(text("github/notes")).top, "the chips are on one line")

        val cancel = compose.onAllNodesWithTag("hapi-button", useUnmergedTree = true)[0].fetchSemanticsNode().rect()
        val create = compose.onAllNodesWithTag("hapi-button", useUnmergedTree = true)[1].fetchSemanticsNode().rect()
        assertBox(cancel, left = 274f, top = 748f, width = 60f, height = 36f, "Cancel", slack = 3f)
        assertBox(create, left = 342f, top = 748f, width = 60f, height = 36f, "Create", slack = 3f)
        assertClose(8.dp, create.left - cancel.right, "the buttons are 8px apart")
    }

    /**
     * The session type and the agents as the web draws them: a 13px radio 13px in, centred in its 34px row
     * (`[12, 325.5, 13, 13]`); "简单" at 33 and its description at 69, both centred on the radio; the worktree's
     * name broken over two 20px lines beside a description of two 16px ones — it is how the web's flex line
     * shares 369px — and the radio centred on their 40px; the agents 12 apart with "Claude" at 53.
     */
    @Test
    fun theTypeAndTheAgentsAreTheWebOnes() {
        show(SpecimenTheme.Light, mainState())
        fun radio(index: Int): DpRect = compose.onAllNodesWithTag("new-session-radio", useUnmergedTree = true)[index].fetchSemanticsNode().rect()
        assertEquals(5, compose.onAllNodesWithTag("new-session-radio", useUnmergedTree = true).fetchSemanticsNodes().size, "two types, three agents")
        assertBox(radio(0), left = 12f, top = 325.5f, width = 13f, height = 13f, "Simple's radio")
        assertBox(radio(1), left = 12f, top = 368.5f, width = 13f, height = 13f, "Worktree's radio")
        val simple = box(text("简单"))
        assertBox(simple, left = 33f, top = 322f, width = 28f, height = 20f, "Simple", slack = 2f)
        assertClose(69.dp, box(text("直接使用选定的目录")).left, "Simple's description: 8px after the name", slack = 2f)
        assertClose(324.dp, box(text("直接使用选定的目录")).top, "the description's line is centred on the name's")
        val worktree = box(text("工作树"))
        assertClose(33.dp, worktree.left, "Worktree left")
        assertClose(40.dp, worktree.height(), "the three-character name over two lines", slack = 1.5f)
        assertClose(355.dp, worktree.top, "Worktree's line starts at the row's top", slack = 1f)
        assertClose(80.dp, box(text("在仓库旁创建新工作树（Cursor 使用原生 ~/.cursor/worktrees）")).left, "its description: the name's share of the line and 8", slack = 3f)

        // Where a name starts is after the widths of the names before it, and fonts differ a little: 3px of slack.
        for ((index, name, left) in listOf(Triple(2, "Claude", 53f), Triple(3, "Codex", 151.2f), Triple(4, "Cursor", 245.4f))) {
            assertClose(left.dp, box(text(name)).left, "$name: after its radio, a 16px icon and 6px twice", slack = 5f)
            assertClose(445.dp, box(text(name)).top, "$name is centred in a 26px line")
            assertClose(448.5.dp, radio(index).top, "$name's radio")
        }
        assertBox(box(tag("new-session-more-agents")), left = 300.8f, top = 442f, width = 96.6f, height = 26f, "More Agents", slack = 8f)
    }

    /** In English the More Agents button does not fit the agents' line: it stands 8px under it, and the rows below move down by 6. */
    @Test
    @Config(qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
    fun englishBreaksTheLinesAsTheWebDoes() {
        show(SpecimenTheme.Light, mainState())
        assertRow("new-session-type", top = 281f, height = 121f, slack = 1.5f)
        // On the web the three names and More Agents are 396.6px, four too many for the line: the button stands 8px
        // under it and every item of the line is 20px. The test's Roboto is a little narrower than the web's font,
        // so which of the two happens here is read off the button, and what follows it is checked either way.
        val more = box(tag("new-session-more-agents"))
        val claude = box(text("Claude"))
        val onItsOwnLine = more.top > claude.bottom
        if (onItsOwnLine) {
            assertRow("new-session-agent", top = 402f, height = 101f, slack = 1.5f)
            assertBox(more, left = 12f, top = 464f, width = 107.6f, height = 26f, "More Agents on its own line", slack = 2f)
            assertClose(20.dp, claude.height(), "the agents' line is 20px with nothing taller on it")
            assertRow("new-session-model", top = 503f, height = 85f, slack = 1.5f)
            assertRow("new-session-actions", top = 758f, height = 64f, slack = 1.5f)
        } else {
            assertClose(439.dp, claude.top, "centred in the line the 26px button makes: 436 + 3")
            assertRow("new-session-agent", top = 402f, height = 73f, slack = 1.5f)
        }
        val worktree = box(text("Worktree"))
        assertClose(20.dp, worktree.height(), "the English name keeps one line")
        assertClose(32.dp, box(text("Create a new worktree next to repo (Cursor uses native ~/.cursor/worktrees)")).height(), "and its description takes two", slack = 1f)
    }

    /** Codex: the history strip stands where the web's does — `[0, 481, 412, 57.5]`, its button 30 tall at the end — and collaboration mode follows the permission. */
    @Test
    fun theCodexFormIsTheWebForm() {
        show(SpecimenTheme.Light, codexState())
        assertRow("new-session-agent", top = 408f, height = 73f)
        val title = box(text("导入 Codex 历史"))
        assertBox(title, left = 12f, top = 493f, width = 88f, height = 16f, "the strip's title", slack = 3f)
        assertClose(509.dp, box(text("可选：先单选一个本机 Codex 会话，再选择模型/推理强度，点创建时导入。")).top, "the description 16px under it")
        assertClose(16.5.dp, box(text("可选：先单选一个本机 Codex 会话，再选择模型/推理强度，点创建时导入。")).height(), "an 11px line in a 16.5px box", slack = 1f)
        assertBox(box(tag("new-session-choose-history")), left = 336f, top = 494.3f, width = 66f, height = 30f, "Choose history", slack = 3f)
        assertRow("new-session-model", top = 538.5f, height = 85f)
        assertClose(572.5.dp, select(1).fetchSemanticsNode().rect().top, "the model's select")
        assertRow("new-session-reasoning-effort", top = 623.5f, height = 85f)
        assertRow("new-session-permission", top = 708.5f, height = 85f)
        assertRow("new-session-collaboration", top = 793.5f, height = 85f)
        assertRow("new-session-actions", top = 878.5f, height = 64f)
    }

    /** Worktree chosen: the directory row grows by the 24px status box (4 above it), and the name's field is `[33, 391, 369, 30]`. */
    @Test
    fun worktreeChosenIsTheWebWorktree() {
        show(SpecimenTheme.Light, worktreeState())
        assertRow("new-session-directory", top = 142f, height = 173f)
        val status = box(text("worktree 需要已存在的仓库目录。"))
        assertClose(282.dp, status.top, "the status's words: 4 inside the box, which is 6 + 4 under the chips")
        assertBox(box(tag("new-session-worktree-name")), left = 33f, top = 391f, width = 369f, height = 30f, "the name's field")
        assertRow("new-session-type", top = 315f, height = 121f, slack = 1.5f)
        // The box: 4 + a 16px line + 4 tall, its ground the web's red-50 in a light theme.
        assertBox(box(tag("new-session-directory-status")), left = 12f, top = 278f, width = 390f, height = 24f, "the status box")
        val corner = compose.pixelsOf(assertNotNull(view), "new-session-directory-status").getPixel(18, 18)
        assertEquals("fef2f2", String.format("%06x", 0xFFFFFF and corner), "red-50")
    }

    /** In a dark theme the same box is the web's `red-900` at a fifth over the canvas, its words in `red-400`. */
    @Test
    fun theStatusBoxIsDarkerInADarkTheme() {
        show(SpecimenTheme.Dark, worktreeState())
        val corner = compose.pixelsOf(assertNotNull(view), "new-session-directory-status").getPixel(18, 18)
        // red-900 (130, 24, 26) at a fifth over the dark canvas (28, 28, 30): 48, 27, 29.
        assertTrue(abs(48 - android.graphics.Color.red(corner)) <= 1, "red: ${android.graphics.Color.red(corner)}")
        assertTrue(abs(27 - android.graphics.Color.green(corner)) <= 1, "green: ${android.graphics.Color.green(corner)}")
        assertTrue(abs(29 - android.graphics.Color.blue(corner)) <= 1, "blue: ${android.graphics.Color.blue(corner)}")
    }

    /** More Agents shows what the machine lacks — at 70%, each with why — and says Hide other Agents; a touch on one of them picks nothing. */
    @Test
    fun moreAgentsShowsTheRest() {
        val calls = Calls()
        show(SpecimenTheme.Light, mainState(), calls, animate = true)
        assertEquals(5, compose.onAllNodesWithTag("new-session-radio", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("new-session-more-agents").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("收起其他 Agent").assertIsDisplayed()
        assertEquals(15, compose.onAllNodesWithTag("new-session-radio", useUnmergedTree = true).fetchSemanticsNodes().size, "three installed and ten not")
        assertEquals(9, compose.onAllNodesWithText("(未安装或不在 PATH 中)", useUnmergedTree = true).fetchSemanticsNodes().size, "each with why")
        assertEquals(1, compose.onAllNodesWithText("(Runner 配置无效)", useUnmergedTree = true).fetchSemanticsNodes().size, "the one refused for its configuration")
        compose.onNodeWithText("Antigravity", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertNull(calls.agent, "an agent the machine lacks cannot be picked")
        compose.onNodeWithText("Codex").performClick()
        compose.waitForIdle()
        assertEquals("codex", calls.agent)
        compose.onNodeWithText("收起其他 Agent").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("更多 Agent").assertIsDisplayed()
        assertEquals(5, compose.onAllNodesWithTag("new-session-radio", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** A select opens its rows under itself, the chosen one marked; a row's touch picks it. Browse, Cancel and Create each do their one thing. */
    @Test
    fun theControlsAnswer() {
        val calls = Calls()
        show(
            SpecimenTheme.Light,
            mainState().copy(machines = listOf(MachineOptionUi("ref-machine", "Ref Mac (darwin) · CLI 0.36.5"), MachineOptionUi("studio", "Studio Mac (darwin) · CLI 0.36.7"))),
            calls,
            animate = true,
        )
        select(0).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("hapi-view-menu", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Studio Mac (darwin) · CLI 0.36.7").performClick()
        compose.waitForIdle()
        assertEquals("studio", calls.machine)
        select(3).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Plan Mode").performClick()
        compose.waitForIdle()
        assertEquals("plan", calls.permission)
        compose.onNodeWithTag("new-session-browse").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("创建").performClick()
        compose.waitForIdle()
        assertEquals(1, calls.browse)
        assertEquals(1, calls.cancel)
        assertEquals(1, calls.create)
    }

    /** Create cannot be pressed while the form cannot create; what is typed as the worktree's name is the form's. */
    @Test
    fun createWaitsAndTheNameIsTyped() {
        val calls = Calls()
        show(SpecimenTheme.Light, worktreeState().copy(canCreate = false), calls, animate = true)
        compose.onNodeWithText("创建").performClick()
        compose.waitForIdle()
        assertEquals(0, calls.create)
        compose.onNodeWithTag("new-session-worktree-name-input").performTextInput("feature-y")
        compose.waitForIdle()
        assertEquals("feature-y", calls.worktreeName)
    }

    /** The web's YOLO toggle: a 36×20 track that is the border colour until it is on; its thumb 16px, 2px in. */
    @Test
    fun theYoloToggleIsTheWebToggle() {
        val calls = Calls()
        val toggle = mainState().copy(
            form = NewSessionForm(machineId = "ref-machine", directory = "/data/github/hapi", agent = "cursor"),
            modelOptions = null,
            effortOptions = null,
            permission = PermissionUi.YoloToggle("Yolo"),
        )
        show(SpecimenTheme.Light, toggle, calls, animate = true)
        val track = box(tag("new-session-toggle"))
        // Under the agents: the row at 481, its label and 6, then centred in the 52px of the three lines.
        assertBox(track, left = 366f, top = 531f, width = 36f, height = 20f, "the toggle", slack = 1.5f)
        compose.onNodeWithTag("new-session-toggle").performClick()
        compose.waitForIdle()
        assertEquals(true, calls.yolo)
    }

    /** Still checking: one line in the hint colour, in a row of 8 + 16 + 8 and its hairline. */
    @Test
    fun theAgentsAreStillBeingChecked() {
        // ★ With no agent to list the lines' layout has nothing to lay out: the first fix of this batch crashed here.
        show(SpecimenTheme.Light, checkingState().copy(agentAvailabilityLoading = true), animate = true)
        compose.onNodeWithText("正在检查已安装的 Agent…").assertIsDisplayed()
        assertClose(33.dp, box(tag("new-session-agent-note")).height(), "8 + 16 + 8 and the hairline")
        assertEquals(0, compose.onAllNodesWithText("重试").fetchSemanticsNodes().size)
    }

    /**
     * The check failed: red, with an underlined Retry that asks again — and where the web has them.
     * ★ Measured since 2026-12-04 13:14, on the emulator: Retry stood 12px off the screen's edge (the 12px of its
     * start padding were left out of its reported width), and the sentence was the hub's envelope where the web says
     * its own. Web `newsession-failed` (zh-CN, 412 wide): the sentence at 12, Retry 24 wide with its right edge at
     * 402, the two on one line, the row 33 high.
     */
    @Test
    fun aFailedCheckOffersRetry() {
        val calls = Calls()
        show(SpecimenTheme.Light, checkingState().copy(agentAvailabilityLoading = false, agentAvailabilityError = "无法检查已安装的 Agent。"), calls, animate = true)
        val sentence = box(text("无法检查已安装的 Agent。"))
        val retry = box(text("重试"))
        compose.onNodeWithText("无法检查已安装的 Agent。").assertIsDisplayed()
        assertClose(12.dp, sentence.left, "the sentence starts at the row's 12")
        assertClose(16.dp, sentence.height(), "one line of 16")
        // Retry's box, as the tree gives it, is its word, the 12 before it and the 2 above and below (the padded
        // node); in the row it lays out 16 tall.
        assertClose(24.dp, retry.width() - 12.dp, "Retry is a 24px word", slack = 3f)
        assertClose(402.dp, retry.right, "Retry ends 10 from the screen's edge (the row's `pr-[10px]`)", slack = 1f)
        assertClose(20.dp, retry.height(), "the word and the 2 above and below that make it touchable")
        assertClose(sentence.top, retry.top + 2.dp, "on the sentence's line")
        assertClose(sentence.right, retry.left, "the sentence's box ends where Retry's 12 begin (`gap-3`)")
        assertClose(33.dp, box(tag("new-session-agent-note")).height(), "8 + 16 + 8 and the hairline")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/specimens/new-session-failed-light.png")
        compose.onNodeWithText("重试").performClick()
        compose.waitForIdle()
        assertEquals(1, calls.retry)
    }

    /**
     * ★ The same line with the sentence that wraps (the web's `runnerUpgradeRequired`, in English): the sentence two
     * lines (32), Retry a 16px word centred beside it, 12 after the sentence's box, ending at 402; the row 49 high.
     * Web `newsession-failedupgrade` (en, 412 wide): the sentence `[12, 457, 348, 32]`, Retry `[372, 465, 30, 16]`.
     */
    @Test
    @Config(qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
    fun aFailedCheckWithAWrappingSentenceLeavesRetryBesideIt() {
        val words = "Upgrade and restart this machine's HAPI runner before creating sessions."
        show(SpecimenTheme.Light, checkingState().copy(agentAvailabilityLoading = false, agentAvailabilityError = words), animate = true)
        val sentence = box(text(words))
        val retry = box(text("Retry"))
        compose.onNodeWithText(words).assertIsDisplayed()
        assertClose(12.dp, sentence.left, "the sentence starts at 12")
        assertClose(32.dp, sentence.height(), "two lines of 16")
        // The test's font is a little narrower than the web's: the word's width is given room.
        assertClose(348.dp, sentence.width(), "the sentence's box: what is left of 390 after Retry's 12 and its word (web: 348)", slack = 6f)
        assertClose(30.dp, retry.width() - 12.dp, "Retry is a 30px word in English (web: 30)", slack = 6f)
        assertClose(sentence.right, retry.left, "12 after the sentence's box: its end is where Retry's box begins")
        assertClose(402.dp, retry.right, "Retry ends at 402", slack = 1f)
        assertClose(sentence.top + 8.dp, retry.top + 2.dp, "centred beside the two lines: 8 down (the tree's box has the 2 above the word)")
        assertClose(49.dp, box(tag("new-session-agent-note")).height(), "8 + 32 + 8 and the hairline")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/specimens/new-session-failed-upgrade-en-light.png")
    }

    /** None installed: red, and nothing to press. */
    @Test
    fun aMachineWithNoAgentSaysSo() {
        show(SpecimenTheme.Light, checkingState().copy(agentAvailabilityLoading = false, noAgentsAvailable = true, unavailableAgents = NewSessionUnavailability.ALL), animate = true)
        compose.onNodeWithText("此机器上没有安装受支持的 Agent。").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("重试").fetchSemanticsNodes().size, "nothing to press when none is installed")
        compose.onNodeWithTag("new-session-more-agents").assertIsDisplayed()
    }

    /** No machine online: the select says so and cannot be opened. */
    @Test
    fun noMachineIsSaidInTheSelect() {
        show(SpecimenTheme.Light, mainState().copy(machines = emptyList(), form = NewSessionForm()), animate = true)
        compose.onNodeWithText("无可用机器").assertIsDisplayed()
        select(0).performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag("hapi-view-menu", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** While the machines load the select says that, as the web's one option does. */
    @Test
    fun loadingMachinesIsSaidInTheSelect() {
        show(SpecimenTheme.Light, mainState().copy(machines = emptyList(), form = NewSessionForm(), machinesLoading = true), animate = true)
        compose.onNodeWithText("加载机器…").assertIsDisplayed()
    }

    /**
     * ★ What the first signed build got wrong (seen on the emulator, 2026-12-04 10:08): Compose's `FlowRow` squeezes
     * an item into what is left of a line — a name broke over lines, a reason was cut to a narrow column — and a
     * line came out 150px tall. The lines are made as CSS `flex-wrap` makes them: every item at the width it asks
     * for, a new line when the next does not fit; a line is as tall as its tallest item and 8 is between lines.
     */
    @Test
    fun moreAgentsLaysItsLinesOutWithoutGaps() {
        show(SpecimenTheme.Light, mainState(), animate = true)
        compose.onNodeWithTag("new-session-more-agents").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("收起其他 Agent").assertIsDisplayed()
        val names = listOf("Antigravity", "Berry Agent", "DeepSeek Harness", "Copilot", "Grok Build", "Hermes", "Kimi", "OpenCode", "Pi", "ZCode")
        // Every name is whole on its line: as wide as it is with its radio, its icon and why, at the least.
        for (name in names) {
            assertTrue(box(text(name)).height() <= 20.8.dp, "$name keeps to one line: ${box(text(name)).height()}")
        }
        // One under another, each a line's height and 8 under the one before it: no blank band between them.
        val tops = names.map { box(text(it)).top.value }
        val steps = tops.zipWithNext { a, b -> b - a }
        assertTrue(steps.all { it in 20f..34f }, "the names follow 28 apart (20px lines, 8 between): $steps")
        val grok = box(text("(Runner 配置无效)"))
        assertTrue(grok.width() >= 80.dp && grok.height() <= 16.8.dp, "the reason is whole too: ${grok.width()} x ${grok.height()}")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/specimens/new-session-more-agents-light.png")
    }

    /**
     * ★ What the first signed build got wrong too: only the 13px radio picked Worktree — a touch on its name did
     * nothing. The name stands for the row: a touch anywhere on it picks Worktree, as one anywhere on Simple's row
     * picks Simple, and the name's field takes the description's place.
     */
    @Test
    fun worktreeIsPickedByATouchOnItsName() {
        var state by mutableStateOf(mainState())
        compose.mainClock.autoAdvance = true
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false, oled = false) {
                view = androidx.compose.ui.platform.LocalView.current
                Box(Modifier.size(412.dp, 915.dp)) {
                    NewSessionPage(title = stringResource(R.string.new_session_title), onBack = {}) {
                        NewSessionContent(
                            state = state,
                            onMachineSelected = {},
                            onDirectoryChange = {},
                            onSuggestionPicked = {},
                            onRecentPathPicked = {},
                            onSessionTypeChange = { state = state.copy(form = state.form.copy(sessionType = it)) },
                            onWorktreeNameChange = { state = state.copy(form = state.form.copy(worktreeName = it)) },
                            onAgentSelected = {},
                            onModelSelected = {},
                            onEffortSelected = {},
                            onReasoningEffortSelected = {},
                            onPermissionModeSelected = {},
                            onYoloToggle = {},
                            onCollaborationModeSelected = {},
                            onCopilotAgentModeSelected = {},
                            onServiceTierSelected = {},
                            onCreate = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("工作树", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(SESSION_TYPE_WORKTREE, state.form.sessionType)
        // In this state the directory row has no status box: the type row starts at 281.
        assertBox(box(tag("new-session-worktree-name")), left = 33f, top = 357f, width = 369f, height = 30f, "the name's field where the description was")
        compose.onNodeWithTag("new-session-worktree-name-input").performTextInput("feature-y")
        compose.waitForIdle()
        assertEquals("feature-y", state.form.worktreeName)
        assertEquals(0, compose.onAllNodesWithText("在仓库旁创建新工作树（Cursor 使用原生 ~/.cursor/worktrees）", useUnmergedTree = true).fetchSemanticsNodes().size, "the description gave way")
        compose.onNodeWithText("简单", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(SESSION_TYPE_SIMPLE, state.form.sessionType)
        assertEquals(0, compose.onAllNodesWithTag("new-session-worktree-name", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithText("工作树", useUnmergedTree = true).assertIsDisplayed()
    }

    /**
     * ★ The third thing the emulator showed (2026-12-04 11:30, the signed build v29.124): the form keeps its values in
     * the view model and they come back a hop after each keystroke; the field, bound to that lagging value, was reset
     * to the older one in between — "/data/github/missing-repo" came out as "/data/githu/missing-repob". The field
     * keeps what is typed, the form's echo of it changes nothing, and a change made elsewhere is taken.
     */
    @Test
    fun aFieldKeepsWhatIsTypedWhileTheFormCatchesUp() {
        var form by mutableStateOf(NewSessionForm(machineId = REF, agent = "claude", sessionType = SESSION_TYPE_WORKTREE))
        val directorySent = ArrayList<String>()
        val nameSent = ArrayList<String>()
        compose.mainClock.autoAdvance = true
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false, oled = false) {
                view = androidx.compose.ui.platform.LocalView.current
                Box(Modifier.size(412.dp, 915.dp)) {
                    NewSessionPage(title = stringResource(R.string.new_session_title), onBack = {}) {
                        NewSessionContent(
                            state = mainState().copy(form = form, recentPaths = emptyList()),
                            onMachineSelected = {},
                            onDirectoryChange = { directorySent += it },
                            onSuggestionPicked = {},
                            onRecentPathPicked = {},
                            onSessionTypeChange = {},
                            onWorktreeNameChange = { nameSent += it },
                            onAgentSelected = {},
                            onModelSelected = {},
                            onEffortSelected = {},
                            onReasoningEffortSelected = {},
                            onPermissionModeSelected = {},
                            onYoloToggle = {},
                            onCollaborationModeSelected = {},
                            onCopilotAgentModeSelected = {},
                            onServiceTierSelected = {},
                            onCreate = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val directory = compose.onNodeWithTag("new-session-directory-field-input", useUnmergedTree = true)
        val name = compose.onNodeWithTag("new-session-worktree-name-input", useUnmergedTree = true)
        fun shows(word: String) = SemanticsMatcher("EditableText = '$word'") { it.config[SemanticsProperties.EditableText].text == word }

        // Every key lands while the form has echoed none yet.
        val path = "/data/github/missing-repo"
        for (key in path) {
            directory.performTextInput(key.toString())
            name.performTextInput(key.toString())
        }
        directory.assert(shows(path))
        name.assert(shows(path))
        assertEquals(List(path.length) { path.take(it + 1) }, directorySent, "every key was passed on, in order")
        assertEquals(directorySent, nameSent)

        // The form's echoes arrive late, one by one: none of them is a change.
        for (echo in directorySent.take(12)) {
            form = form.copy(directory = echo, worktreeName = echo)
            compose.waitForIdle()
        }
        directory.assert(shows(path))
        name.assert(shows(path))
        form = form.copy(directory = directorySent.last(), worktreeName = nameSent.last())
        compose.waitForIdle()
        directory.assert(shows(path))
        name.assert(shows(path))

        // A path picked, a draft restored: taken — and taking it is not typing it.
        form = form.copy(directory = "/picked/from/the/browser", worktreeName = "feature-from-before")
        compose.waitForIdle()
        directory.assert(shows("/picked/from/the/browser"))
        name.assert(shows("feature-from-before"))
        assertFalse(directorySent.contains("/picked/from/the/browser"), "taking it is not typing it")
    }

    // ----------------------------------------------------------------- pages --

    private fun page(name: String, theme: SpecimenTheme, state: NewSessionUiState) {
        show(theme, state)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/specimens/$name-${theme.name.lowercase()}.png")
    }

    private fun show(theme: SpecimenTheme, state: NewSessionUiState, calls: Calls = Calls(), animate: Boolean = false) {
        compose.mainClock.autoAdvance = animate
        compose.setContent {
            HapiTheme(darkTheme = theme.dark, dynamicColor = false, oled = theme.oled) {
                view = androidx.compose.ui.platform.LocalView.current
                Box(Modifier.size(412.dp, 915.dp)) {
                    NewSessionPage(title = stringResource(R.string.new_session_title), onBack = { calls.back++ }) {
                        NewSessionContent(
                            state = state,
                            onMachineSelected = { calls.machine = it },
                            onDirectoryChange = {},
                            onSuggestionPicked = {},
                            onRecentPathPicked = {},
                            onBrowseDirectory = { calls.browse++ },
                            onSessionTypeChange = { calls.type = it },
                            onWorktreeNameChange = { calls.worktreeName = it },
                            onAgentSelected = { calls.agent = it },
                            onRetryAgentAvailability = { calls.retry++ },
                            onModelSelected = { calls.model = it },
                            onEffortSelected = { calls.effort = it },
                            onReasoningEffortSelected = {},
                            onPermissionModeSelected = { calls.permission = it },
                            onYoloToggle = { calls.yolo = it },
                            onCollaborationModeSelected = {},
                            onCopilotAgentModeSelected = {},
                            onServiceTierSelected = {},
                            onCreate = { calls.create++ },
                            onCancel = { calls.cancel++ },
                        )
                    }
                }
            }
        }
        if (!animate) {
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
        }
        compose.waitForIdle()
    }

    /** The web reference's form: the Ref Mac, Claude, two recent paths. */
    private fun mainState(): NewSessionUiState {
        val form = NewSessionForm(machineId = REF, directory = "/data/github/hapi", agent = "claude")
        return NewSessionUiState(
            form = form,
            machines = listOf(MachineOptionUi(REF, "Ref Mac (darwin) · CLI 0.36.5")),
            machinesLoading = false,
            runnerSpawnError = null,
            suggestions = emptyList(),
            recentPaths = listOf("/data/github/hapi", "/data/github/notes"),
            directoryStatus = null,
            agents = listOf(OptionItem("claude", "Claude"), OptionItem("codex", "Codex"), OptionItem("cursor", "Cursor")),
            agentAvailabilityLoading = false,
            agentAvailabilityError = null,
            unavailableAgents = NewSessionUnavailability.ALL,
            modelOptions = NewSessionCatalogs.CLAUDE_MODELS,
            modelsLoading = false,
            modelsError = null,
            effortOptions = NewSessionCatalogs.CLAUDE_EFFORTS,
            reasoningEffortOptions = null,
            permission = PermissionUi.NativeSelect(PermissionModes.forFlavor("claude").map { OptionItem(it.wireId, it.label) }),
            grokAutoUnavailable = false,
            showCollaborationMode = false,
            collaborationModeOptions = emptyList(),
            showFastMode = false,
            showCopilotAgentMode = false,
            copilotAgentModeOptions = emptyList(),
            worktreeNameError = null,
            isSpawning = false,
            spawnError = null,
            canCreate = true,
            confirmCreateDirectory = false,
        )
    }

    private fun codexState(): NewSessionUiState = mainState().copy(
        form = NewSessionForm(machineId = REF, directory = "/data/github/hapi", agent = "codex"),
        modelOptions = listOf(OptionItem("auto", "Default")),
        effortOptions = null,
        reasoningEffortOptions = NewSessionCatalogs.CODEX_REASONING_EFFORTS,
        permission = PermissionUi.NativeSelect(PermissionModes.forFlavor("codex").map { OptionItem(it.wireId, it.label) }),
        showCollaborationMode = true,
        collaborationModeOptions = listOf(OptionItem("default", "Default"), OptionItem("plan", "Plan")),
        codexImport = CodexImportSectionUi(),
    )

    private fun worktreeState(): NewSessionUiState = mainState().copy(
        form = NewSessionForm(machineId = REF, directory = "/data/github/missing-repo", agent = "claude", sessionType = SESSION_TYPE_WORKTREE),
        directoryStatus = DirectoryStatusUi("worktree 需要已存在的仓库目录。", isError = true),
    )

    private var view: android.view.View? = null

    /** No agent spoken of yet: what the page shows while the check runs. */
    private fun checkingState(): NewSessionUiState = mainState().copy(
        agents = emptyList(),
        unavailableAgents = emptyList(),
        form = NewSessionForm(machineId = REF),
        canCreate = false,
    )

    private class Calls {
        var back = 0
        var cancel = 0
        var create = 0
        var browse = 0
        var retry = 0
        var machine: String? = null
        var agent: String? = null
        var type: String? = null
        var model: String? = null
        var effort: String? = null
        var permission: String? = null
        var worktreeName: String? = null
        var yolo: Boolean? = null
    }

    // -------------------------------------------------------------- measuring --

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    // Unmerged: a radio's row merges its texts into itself, and the texts are what is measured here.
    private fun text(word: String) = compose.onNodeWithText(word, useUnmergedTree = true)

    private fun select(index: Int) = compose.onAllNodesWithTag("new-session-select", useUnmergedTree = true)[index]

    private fun box(node: androidx.compose.ui.test.SemanticsNodeInteraction): DpRect = node.fetchSemanticsNode().rect()

    private fun box(word: String): DpRect = text(word).fetchSemanticsNode().rect()

    private fun assertRow(name: String, top: Float, height: Float, slack: Float = 0.8f) {
        val row = box(tag(name))
        assertClose(top.dp, row.top, "$name top", slack)
        assertClose(height.dp, row.height(), "$name height", slack)
        assertClose(412.dp, row.width(), "$name is the page wide")
    }

    private fun assertBox(rect: DpRect, left: Float, top: Float, width: Float, height: Float, what: String, slack: Float = 0.8f) {
        assertClose(left.dp, rect.left, "$what left", slack)
        assertClose(top.dp, rect.top, "$what top", slack)
        assertClose(width.dp, rect.right - rect.left, "$what width", slack)
        assertClose(height.dp, rect.bottom - rect.top, "$what height", slack)
    }

    private fun DpRect.height() = bottom - top

    private fun DpRect.width() = right - left

    /** Web measurements are half-pixel values and layout rounds, so: within a pixel. */
    private fun assertClose(expected: Dp, actual: Dp, what: String, slack: Float = 0.8f) {
        assertTrue(abs(expected.value - actual.value) <= slack, "$what: expected $expected, was $actual")
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.rect(): DpRect {
        val px = compose.density.density
        fun dp(v: Float) = Dp(v / px)
        val origin = positionInRoot
        return DpRect(dp(origin.x), dp(origin.y), dp(origin.x + size.width), dp(origin.y + size.height))
    }

    private companion object {
        const val REF = "ref-machine"
    }
}

/** The ten creatable agents the reference machine does not have, in the catalog's order (Grok: invalid configuration). */
internal object NewSessionUnavailability {
    val ALL: List<UnavailableAgentUi> = listOf(
        "agy" to "Antigravity",
        "berry" to "Berry Agent",
        "dsh" to "DeepSeek Harness",
        "copilot" to "Copilot",
        "grok" to "Grok Build",
        "hermes" to "Hermes",
        "kimi" to "Kimi",
        "opencode" to "OpenCode",
        "pi" to "Pi",
        "zcode" to "ZCode",
    ).map { UnavailableAgentUi(it.first, it.second, invalidConfiguration = it.first == "grok") }
}
