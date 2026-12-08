package app.hapi.companion.feature.chat.composer

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.feature.chat.ContextUsageIndicator
import app.hapi.companion.feature.chat.ContextUsageWarning
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.catalog.Flavors
import app.hapi.protocol.wire.AgentQuotaBucket
import app.hapi.protocol.catalog.PermissionMode
import app.hapi.protocol.catalog.PermissionModeTone
import app.hapi.protocol.catalog.PermissionModes
import java.util.Locale

/** The word beside the dot; the first that applies wins, in declaration order (web `getConnectionStatus`). */
internal enum class StatusWord { RESTORING, OFFLINE, PENDING, THINKING, BACKGROUND_TASKS, ONLINE }

/**
 * The composer's EN chip (web `StatusBarInputTranslation`): the toggle for
 * translating this session's messages to English, drawn at the head of the
 * settings on the right of the line. [fromDefault] says the state comes from
 * the hub-wide default rather than a per-session choice; [pending] says a
 * toggle is on its way to the hub (the chip stands disabled at 60% until it
 * answers).
 */
data class ComposerInputTranslation(
    /** Effective state: the session's explicit choice, else the hub default. */
    val enabled: Boolean,
    /** True when [enabled] comes from the hub default rather than a per-session choice. */
    val fromDefault: Boolean = false,
    val pending: Boolean = false,
    val onToggle: () -> Unit,
)

/**
 * What the line above the card says besides the connection: what the session
 * is doing, its context meter and — on the right — its settings, in the
 * web's order (`StatusBar.tsx`).
 */
data class ComposerStatus(
    /** A turn is running. */
    val thinking: Boolean = false,
    /** Permission / input requests waiting on the user. */
    val pendingRequests: Int = 0,
    /** Their kinds (`permission`, `input`); names the request when there is exactly one. */
    val pendingRequestKinds: List<String> = emptyList(),
    /** Background tasks still running between turns. */
    val backgroundTasks: Int = 0,
    /** A reopen is in flight: the line says so rather than "offline". */
    val restoring: Boolean = false,
    /** The context meter and its figure; null hides both. */
    val contextUsage: ContextUsageIndicator? = null,
    /**
     * The session's agent's account-wide 5h and weekly windows (web `AgentQuotaStatus`):
     * the chip beside the context meter. Null or empty hides it.
     */
    val quotaBuckets: List<AgentQuotaBucket>? = null,
    /** The reasoning effort, lowercase (`default` when unset). */
    val effortLabel: String? = null,
    /** Codex on a fast service tier. */
    val fastMode: Boolean = false,
    /** A collaboration or agent mode, in blue. */
    val modeLabel: String? = null,
    val permissionMode: PermissionMode? = null,
    /** The EN chip (web `StatusBar.inputTranslation`); null hides it. */
    val inputTranslation: ComposerInputTranslation? = null,
)

/** Web `getConnectionStatus` without its voice case: the first that applies wins. */
internal fun statusWord(connected: Boolean, status: ComposerStatus): StatusWord = when {
    status.restoring -> StatusWord.RESTORING
    !connected -> StatusWord.OFFLINE
    status.pendingRequests > 0 -> StatusWord.PENDING
    status.thinking -> StatusWord.THINKING
    status.backgroundTasks > 0 -> StatusWord.BACKGROUND_TASKS
    else -> StatusWord.ONLINE
}

/** Only the dot fades while the session is busy (web `animate-pulse`, on the dot span alone). */
internal val StatusWord.pulses: Boolean
    get() = when (this) {
        StatusWord.RESTORING, StatusWord.PENDING, StatusWord.THINKING, StatusWord.BACKGROUND_TASKS -> true
        StatusWord.OFFLINE, StatusWord.ONLINE -> false
    }

/**
 * The reasoning-effort label on the right of the line, or null where the web
 * shows none. [effort] is the session's effort value for its flavor — the
 * config sheet's `effort`.
 */
internal fun effortStatusLabel(flavor: String?, effort: String?): String? {
    val value = effort?.trim().orEmpty()
    // `getReasoningEffortForFlavor`: a flavor that takes no effort has no label.
    val readsEffort = flavor == "codex" || flavor == "opencode" || flavor == "dsh" || Flavors.supportsEffort(flavor)
    // `shouldShowReasoningStatusLabel`: these always have a level, `default`
    // when unset; the others only show a level that was actually set.
    val alwaysShown = flavor == "codex" || flavor == "opencode" || flavor == "claude" || flavor == "grok"
    val shown = alwaysShown || (readsEffort && value.isNotEmpty())
    if (!shown) return null
    return value.ifEmpty { "default" }.lowercase(Locale.ROOT)
}

/**
 * The permission mode on the right of the line, or null where the web hides
 * it: only a mode the flavor offers, and `default` only for Copilot.
 */
internal fun displayedPermissionMode(rawMode: String?, flavor: String?): PermissionMode? {
    val mode = PermissionMode.fromWireId(rawMode) ?: return null
    if (!PermissionModes.isAllowedForFlavor(mode, flavor)) return null
    if (mode == PermissionMode.Default && flavor != "copilot") return null
    return mode
}

/** Colors the web writes as literals in `StatusBar.tsx`; the same on every theme. */
internal object StatusColors {
    val Green = Color(0xFF34C759)
    val Gray = Color(0xFF999999)
    val Blue = Color(0xFF007AFF)

    /** Tailwind's `blue-500`, `amber-500` and `red-500`, as the web names them (`PERMISSION_TONE_CLASSES`). */
    val Blue500 = HapiPalette.blue500
    val Amber500 = HapiPalette.amber500
    val Red500 = HapiPalette.red500

    fun of(word: StatusWord, warningText: Color): Color = when (word) {
        StatusWord.ONLINE, StatusWord.RESTORING -> Green
        StatusWord.OFFLINE -> Gray
        StatusWord.THINKING, StatusWord.BACKGROUND_TASKS -> Blue
        StatusWord.PENDING -> warningText
    }
}

/** The context figure and its meter: amber from 70% used, red from 90%. */
internal fun contextMeterColor(warning: ContextUsageWarning, hint: Color): Color = when (warning) {
    ContextUsageWarning.NORMAL -> hint
    ContextUsageWarning.ELEVATED -> StatusColors.Amber500
    ContextUsageWarning.CRITICAL -> StatusColors.Red500
}

/** Web `PERMISSION_TONE_CLASSES`. */
internal fun permissionModeColor(tone: PermissionModeTone, hint: Color): Color = when (tone) {
    PermissionModeTone.Neutral -> hint
    PermissionModeTone.Info -> StatusColors.Blue500
    PermissionModeTone.Warning -> StatusColors.Amber500
    PermissionModeTone.Danger -> StatusColors.Red500
}

/** Web `VIBING_MESSAGES`: one is picked at random for as long as the session thinks. */
private val VIBING_MESSAGES = listOf(
    "Accomplishing", "Actioning", "Actualizing", "Baking", "Booping", "Brewing",
    "Calculating", "Cerebrating", "Channelling", "Churning", "Clauding", "Coalescing",
    "Cogitating", "Computing", "Combobulating", "Concocting", "Conjuring", "Considering",
    "Contemplating", "Cooking", "Crafting", "Creating", "Crunching", "Deciphering",
    "Deliberating", "Determining", "Discombobulating", "Divining", "Doing", "Effecting",
    "Elucidating", "Enchanting", "Envisioning", "Finagling", "Flibbertigibbeting",
    "Forging", "Forming", "Frolicking", "Generating", "Germinating", "Hatching",
    "Herding", "Honking", "Ideating", "Imagining", "Incubating", "Inferring",
    "Manifesting", "Marinating", "Meandering", "Moseying", "Mulling", "Mustering",
    "Musing", "Noodling", "Percolating", "Perusing", "Philosophising", "Pontificating",
    "Pondering", "Processing", "Puttering", "Puzzling", "Reticulating", "Ruminating",
    "Scheming", "Schlepping", "Shimmying", "Simmering", "Smooshing", "Spelunking",
    "Spinning", "Stewing", "Sussing", "Synthesizing", "Thinking", "Tinkering",
    "Transmuting", "Unfurling", "Unravelling", "Vibing", "Wandering", "Whirring",
    "Wibbling", "Wizarding", "Working", "Wrangling",
)

// The measured web line (412px viewport): `px-2 pb-1`, 8px between the groups
// and between the settings, 6px from the dot to its word and from the meter
// to its figure, an 8px dot, a 40x4 meter, and `relative top-px` on the
// connection.
private val StatusPadding = 8.dp
private val StatusBottom = 4.dp
private val GroupGap = 8.dp
private val TightGap = 6.dp
private val DotSize = 8.dp
private val MeterWidth = 40.dp
private val MeterHeight = 4.dp
private val LineHeight = 16.dp
private val ConnectionShift = 1.dp

private val PulseEasing = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)

/**
 * The line above the card: the web's `StatusBar` on a phone. A dot and a word
 * on the left, the context meter beside them, the session's settings on the
 * right, all hung from one text baseline.
 */
@Composable
internal fun ComposerStatusBar(
    connected: Boolean,
    status: ComposerStatus,
    modifier: Modifier = Modifier,
    /** Shows the context details; null leaves the meter inert. */
    onContextClick: (() -> Unit)? = null,
    /** Switches the permission mode; null leaves the label inert, as the web's span is. */
    onPermissionClick: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.hapiTokens
    val hint = MaterialTheme.hapi.hint
    val word = statusWord(connected, status)
    val wordColor = StatusColors.of(word, tokens.badgeWarningText)
    val contextDetails = stringResource(R.string.chat_context_details)
    val wordText = when (word) {
        StatusWord.RESTORING -> stringResource(R.string.chat_status_restoring)
        StatusWord.OFFLINE -> stringResource(R.string.chat_status_offline)
        StatusWord.ONLINE -> stringResource(R.string.chat_status_online)
        StatusWord.PENDING -> when {
            status.pendingRequests > 1 ->
                stringResource(R.string.chat_status_pending_requests, status.pendingRequests)
            status.pendingRequestKinds.firstOrNull() == "input" ->
                stringResource(R.string.chat_status_awaiting_answer)
            else -> stringResource(R.string.chat_status_approval_required)
        }
        StatusWord.THINKING ->
            remember(status.thinking) { VIBING_MESSAGES.random().lowercase(Locale.ROOT) + "…" }
        StatusWord.BACKGROUND_TASKS ->
            pluralStringResource(R.plurals.chat_status_background_tasks, status.backgroundTasks, status.backgroundTasks)
    }
    val dotAlpha = if (word.pulses) {
        // Tailwind's `animate-pulse`: 1 to 0.5 and back over two seconds.
        val transition = rememberInfiniteTransition(label = "status-pulse")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.5f,
            animationSpec = infiniteRepeatable(tween(1000, easing = PulseEasing), RepeatMode.Reverse),
            label = "status-pulse-alpha",
        ).value
    } else {
        1f
    }
    val textStyle = MaterialTheme.typography.bodySmall
    val context = status.contextUsage
    val hasContext = context != null
    // The quota chip beside the context figure; its clock ticks only while there is one.
    val quota = status.quotaBuckets?.takeIf { it.isNotEmpty() }
    val hasQuota = quota != null
    val quotaNow = if (hasQuota) rememberQuotaNow() else null

    Layout(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat-composer-status")
            .padding(start = StatusPadding, end = StatusPadding, bottom = StatusBottom),
        content = {
            Box(Modifier.size(DotSize).alpha(dotAlpha).background(wordColor, CircleShape))
            Text(wordText, style = textStyle, color = wordColor, maxLines = 1, softWrap = false)
            if (context != null) {
                val contextColor = contextMeterColor(context.warning, hint)
                val contextText = if (context.budget != null) {
                    stringResource(R.string.chat_status_context_usage, context.used, context.budget)
                } else {
                    stringResource(R.string.chat_context_usage_no_window, context.used)
                }
                Row(
                    modifier = Modifier
                        .heightIn(min = LineHeight)
                        .clickable(enabled = onContextClick != null, onClick = { onContextClick?.invoke() })
                        .semantics { contentDescription = contextDetails }
                        .testTag("chat-composer-context"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TightGap),
                ) {
                    if (context.usedPercent != null) {
                        Box(
                            Modifier
                                .width(MeterWidth)
                                .height(MeterHeight)
                                .clip(CircleShape)
                                .background(tokens.linkMuted)
                                .testTag("chat-composer-context-meter"),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(context.usedPercent / 100f)
                                    .fillMaxHeight()
                                    .background(contextColor, CircleShape),
                            )
                        }
                    }
                    Text(
                        text = contextText,
                        style = textStyle.copy(fontSize = 10.sp, lineHeight = LineHeight.value.sp),
                        color = contextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            if (quota != null && quotaNow != null) {
                // Read here, inside the chip's own scope: the tick draws the chip again, not the line's layout.
                val now = quotaNow.longValue
                AgentQuotaChip(
                    parts = quotaChipParts(quota, now),
                    buckets = quota,
                    minRemainingPercent = quota.minOf { it.remainingPercent },
                    now = now,
                )
            }
            Row(
                modifier = Modifier.testTag("chat-composer-status-right"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(GroupGap),
            ) {
                // Web `InputTranslationChip` leads the settings: the glyph and "EN",
                // in the link colour while on, the hint at 70% while off.
                status.inputTranslation?.let { InputTranslationChip(it) }
                status.effortLabel?.let { SettingsText(it, hint) }
                if (status.fastMode) SettingsText("fast", StatusColors.Green)
                status.modeLabel?.let { SettingsText(it, StatusColors.Blue500) }
                status.permissionMode?.let { mode ->
                    val described = stringResource(
                        R.string.chat_config_permission_mode_label,
                        stringResource(R.string.chat_config_permission_mode),
                        mode.label,
                    )
                    SettingsText(
                        text = mode.label,
                        color = permissionModeColor(mode.tone, hint),
                        modifier = Modifier
                            .clickable(enabled = onPermissionClick != null, onClick = { onPermissionClick?.invoke() })
                            .semantics { contentDescription = described },
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = GroupGap.roundToPx()
        val tight = TightGap.roundToPx()
        val dotM = measurables[0]
        val wordM = measurables[1]
        val rest = measurables.drop(2)
        val contextM = if (hasContext) rest[0] else null
        val quotaM = if (hasQuota) rest[if (hasContext) 1 else 0] else null
        val rightM = rest.last()
        // `shrink-0`: the settings and the connection keep their width; the
        // context figure (`min-w-0 truncate`) gives up whatever is left.
        val right = rightM.measure(Constraints(maxWidth = width))
        val dot = dotM.measure(Constraints())
        val word = wordM.measure(Constraints(maxWidth = (width - right.width - gap).coerceAtLeast(0)))
        val lead = dot.width + tight + word.width
        val context = contextM?.measure(
            Constraints(maxWidth = (width - right.width - gap - lead - gap).coerceAtLeast(0)),
        )
        // One baseline runs under the word and the settings. The meter's
        // bottom edge sits on it too: the web's button has no line of its own
        // to align by, so the browser takes its first box, the meter.
        val baseline = word.firstBaseline()
        val rightTop = baseline - right.firstBaseline()
        val meter = MeterHeight.roundToPx()
        var contextTop = 0
        val contextBottom = context?.let {
            contextTop = baseline - (it.height + meter) / 2
            contextTop + it.height
        } ?: 0
        val shift = ConnectionShift.roundToPx()
        // The quota chip comes 6 after the context figure, or after the word when there is none (`gap-1.5` in the
        // web's left group), and gives up its width first when the row is narrow (`shrink-[1000]`): what is
        // left before the settings is what it gets. It hangs from the middle of the line the context figure does.
        val quotaX = (if (context != null) lead + gap + context.width else lead) + tight
        val quota = quotaM?.measure(Constraints(maxWidth = (width - right.width - gap - quotaX).coerceAtLeast(0)))
        val center = if (context != null) contextTop + context.height / 2 else shift + word.height / 2
        val quotaTop = center - (quota?.height ?: 0) / 2
        val height = maxOf(word.height, contextBottom, quotaTop + (quota?.height ?: 0), rightTop + right.height)
        // `justify-between`, or — when even a width-less figure leaves no
        // room — the two groups 8px apart, running off the end as on the web.
        val settingsX = maxOf(
            width - right.width,
            if (quota != null) quotaX + quota.width + gap else lead + gap + (context?.width ?: 0) + if (context != null) gap else 0,
        )
        layout(width, height, mapOf(FirstBaseline to baseline + shift)) {
            dot.placeRelative(0, shift + (word.height - dot.height) / 2)
            word.placeRelative(dot.width + tight, shift)
            context?.placeRelative(lead + gap, contextTop)
            quota?.placeRelative(quotaX, quotaTop)
            right.placeRelative(settingsX, rightTop)
        }
    }
}

/** One setting on the right of the line: `text-xs`, never wrapped. */
@Composable
private fun SettingsText(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = 1,
        softWrap = false,
        modifier = modifier,
    )
}

/**
 * The composer's EN chip (web `InputTranslationChip`): the translate glyph
 * beside "EN" (`gap-0.5`, `text-xs leading-none`), in the link colour while
 * the session translates, the hint colour at 70% while it does not. It says
 * what a tap does in its label — the web's three titles, one for each state
 * (`composer.translate.onDefaultTitle` / `onTitle` / `offTitle`) — and stands
 * disabled at 60% while a toggle is on its way (web
 * `disabled:cursor-default disabled:opacity-60`), as a control that is
 * pressed does (web `aria-pressed`).
 */
@Composable
private fun InputTranslationChip(state: ComposerInputTranslation, modifier: Modifier = Modifier) {
    val link = MaterialTheme.hapiTokens.link
    val hint = MaterialTheme.hapi.hint
    val title = stringResource(
        when {
            state.enabled && state.fromDefault -> R.string.composer_translate_on_default_title
            state.enabled -> R.string.composer_translate_on_title
            else -> R.string.composer_translate_off_title
        },
    )
    val chipStyle = MaterialTheme.typography.bodySmall.copy(lineHeight = 12.sp)
    // Web: the off state sits at 70%, and a pending toggle at 60% (disabled).
    val chipAlpha = when {
        state.pending -> 0.6f
        !state.enabled -> 0.7f
        else -> 1f
    }
    Row(
        modifier = modifier
            .testTag("composer-translate-toggle")
            .alpha(chipAlpha)
            .clickable(enabled = !state.pending, onClick = state.onToggle)
            .semantics(mergeDescendants = true) {
                contentDescription = title
                role = Role.Checkbox
                selected = state.enabled
                if (state.pending) disabled()
            },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            HapiIcons.Translate,
            contentDescription = null,
            tint = if (state.enabled) link else hint,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = "EN",
            style = chipStyle,
            color = if (state.enabled) link else hint,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun Placeable.firstBaseline(): Int =
    this[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: height
