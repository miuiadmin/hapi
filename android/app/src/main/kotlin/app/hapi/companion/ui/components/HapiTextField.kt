package app.hapi.companion.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens

/** The web's two input heights: a form field (`py-2.5`, 46px, 16px text) and the small one of the machines page (`py-1`, 30px, 14px text). */
enum class HapiTextFieldSize { Field, Compact }

/**
 * The web's text input — `pl-3 pr-12 py-2.5 text-base` in a dialog's form,
 * `px-2 py-1 text-sm` on the machines page: 8px corners and a hairline — the
 * border color until it has the focus, the link color after — at 60% while
 * disabled. Done on the keyboard calls [onDone]; Escape, [onEscape]. [tag]
 * names the box to tests (the field in it is `"$tag-input"`), [label] to
 * accessibility services.
 *
 * How it shows the focus is the two pages' two ways: the machines page
 * turns its hairline into the link color; a dialog's form field
 * ([focusRing]) keeps a transparent hairline inside a 2px ring in the button
 * color (`focus:ring-2 focus:ring-[var(--app-button)] focus:border-transparent`).
 */
@Composable
fun HapiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    placeholder: String,
    label: String,
    tag: String,
    onDone: () -> Unit,
    onEscape: () -> Unit,
    modifier: Modifier = Modifier,
    maxLength: Int = Int.MAX_VALUE,
    autoFocus: Boolean = false,
    size: HapiTextFieldSize = HapiTextFieldSize.Field,
    focusRing: Boolean = false,
) {
    val tokens = MaterialTheme.hapiTokens
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (autoFocus) focusRequester.requestFocus() }
    val shape = RoundedCornerShape(8.dp)
    val textStyle = if (size == HapiTextFieldSize.Field) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
    // The box is one node — hairline included — to tests and to accessibility services; the field inside is another.
    Box(
        modifier = modifier
            .semantics { contentDescription = label }
            .testTag(tag)
            .let { if (enabled) it else it.alpha(0.6f) }
            .drawBehind {
                if (focused && focusRing) {
                    val ring = 2.dp.toPx()
                    // `this.size`: the box being drawn (the parameter of the same name is the field's height).
                    val box = this.size
                    drawRoundRect(
                        color = tokens.button,
                        topLeft = Offset(-ring, -ring),
                        size = Size(box.width + 2 * ring, box.height + 2 * ring),
                        cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                        style = Stroke(width = ring),
                    )
                }
            }
            .border(
                1.dp,
                when {
                    focused && focusRing -> Color.Transparent
                    focused -> tokens.link
                    else -> tokens.border
                },
                shape,
            )
            .background(tokens.bg, shape)
            .onFocusChanged { focused = it.isFocused }
            // The hairline is part of the box's height.
            .padding(1.dp)
            .padding(
                start = if (size == HapiTextFieldSize.Field) 11.dp else 8.dp,
                top = if (size == HapiTextFieldSize.Field) 10.dp else 4.dp,
                end = if (size == HapiTextFieldSize.Field) 47.dp else 8.dp,
                bottom = if (size == HapiTextFieldSize.Field) 10.dp else 4.dp,
            ),
    ) {
        BasicTextField(
            value = value,
            onValueChange = { onValueChange(it.take(maxLength)) },
            enabled = enabled,
            singleLine = true,
            textStyle = textStyle.copy(color = tokens.fg),
            cursorBrush = SolidColor(tokens.link),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("$tag-input")
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                        onEscape()
                        true
                    } else {
                        false
                    }
                },
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(text = placeholder, style = textStyle, color = MaterialTheme.hapi.hint)
                    }
                    inner()
                }
            },
        )
    }
}
