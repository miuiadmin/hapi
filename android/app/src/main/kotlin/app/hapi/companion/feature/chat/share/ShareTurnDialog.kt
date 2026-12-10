package app.hapi.companion.feature.chat.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.hapi.companion.R
import app.hapi.companion.feature.files.CreateDocumentNamed
import app.hapi.companion.feature.files.FileDownloads
import app.hapi.protocol.chat.VisibleChatBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import app.hapi.companion.feature.chat.MessageActionButton
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonSize
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.theme.hapi


/**
 * Compact share affordance shown under message cards that can anchor a
 * question-and-answer turn.
 */
@Composable
internal fun ShareTurnEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MessageActionButton(onClick = onClick, tag = "chat-share-turn", description = stringResource(R.string.chat_share_turn), modifier = modifier) {
        // web `ShareIcon` of ShareTurnButton, 14px.
        Icon(
            HapiIcons.ShareTurn,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.hapi.hint,
        )
    }
}

/** Prepared card image plus the text fallback for the same turn. */
private data class PreparedCard(
    val imageFile: File,
    val image: Bitmap,
    val plainText: String,
)

/**
 * What the card can do besides the system share panel — the web
 * `ShareTurnDialog.tsx`'s two other buttons: `copyImageBlob` puts the picture
 * on the clipboard, `downloadBlob` saves it as a file.
 *
 * On Android the clipboard carries a uri rather than bytes (the web's
 * `ClipboardItem` has no equivalent), so "copy image" hands the attachment
 * [`FileProvider`] uri over as an image clip, and "save" goes through the
 * Storage Access Framework, writing with the shared [`FileDownloads.writeTo`]
 * the files feature already uses. Both report failure instead of throwing:
 * the dialog keeps its one failure line for either.
 */
internal object ShareTurnCardActions {

    /** The attachment provider the share card's PNG is served from. */
    fun providerAuthority(context: Context): String = context.packageName + ".attachments"

    /**
     * Web `copyImageBlob`: the card as an image clip ([ClipData.newUri], the
     * platform's way of copying a picture). False when the clipboard is not
     * there or refuses the clip.
     */
    fun copyImage(context: Context, uri: Uri, label: String): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return try {
            clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, label, uri))
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Web `downloadBlob`: the prepared PNG's bytes written to the uri the
     * create-document picker returned.
     */
    suspend fun savePng(context: Context, uri: Uri, bytes: ByteArray): Boolean =
        FileDownloads.writeTo(context, uri, bytes)

    /** The bytes the dialog hands the picker: the PNG it rendered. */
    suspend fun cardBytes(card: File): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { card.readBytes() }.getOrNull()
    }
}

/**
 * Share-one-turn dialog: renders the anchored question-and-answer turn to a
 * card image, previews it, and hands it to the system share panel. When the
 * image cannot be produced or no target accepts images, the turn's plain
 * text goes out instead.
 */
@Composable
internal fun ShareTurnDialog(
    target: VisibleChatBlock,
    blocks: List<VisibleChatBlock>,
    info: ShareTurnSessionInfo?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val selection = remember(target, blocks) { ShareTurnSelection.selectTurnBlocks(blocks, target) }
    val segments = remember(selection) { ShareTurnSelection.shareableSegments(selection) }
    val plainText = remember(segments) { ShareTurnSelection.plainText(segments) }
    val title = info?.title.orEmpty().ifEmpty { ShareTurnFileNames.FALLBACK_TITLE }
    val caption = remember(info) {
        info?.let { buildCaption(context, it) }.orEmpty()
    }

    var prepared by remember(target, blocks, info) { mutableStateOf<PreparedCard?>(null) }
    var preparing by remember(target, blocks, info) { mutableStateOf(segments.isNotEmpty()) }
    var failure by remember(target, blocks, info) { mutableStateOf(false) }
    // Web `copied` / `busy === 'download'`: what the two extra buttons say
    // while they work.
    var copied by remember(target, blocks, info) { mutableStateOf(false) }
    var saving by remember(target, blocks, info) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(target, blocks, info) {
        if (segments.isEmpty()) return@LaunchedEffect
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val measurer = ShareCardBitmap.createMeasurer()
                val layout = ShareCardLayout.layoutShareCard(
                    title = title,
                    metadataLabels = caption,
                    segments = segments,
                    measurer = measurer,
                    metrics = ShareCardMetrics(width = ShareCardBitmap.CARD_WIDTH_PX.toFloat()),
                    footerText = context.getString(R.string.chat_share_turn_footer),
                )
                val bitmap = ShareCardBitmap.renderBitmap(layout)
                val fileName = ShareTurnFileNames.shareImageFileName(title, System.currentTimeMillis())
                val file = ShareCardBitmap.writePng(context, bitmap, fileName)
                PreparedCard(file, bitmap, plainText)
            }
        }
        prepared = outcome.getOrNull()
        preparing = false
        failure = outcome.isFailure
    }

    fun shareText() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, plainText)
            putExtra(Intent.EXTRA_TITLE, title)
        }
        try {
            context.startActivity(Intent.createChooser(send, context.getString(R.string.chat_share_turn)))
        } catch (_: ActivityNotFoundException) {
            failure = true
        }
    }

    fun shareImage(card: PreparedCard) {
        try {
            val uri = FileProvider.getUriForFile(context, ShareTurnCardActions.providerAuthority(context), card.imageFile)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, title)
                clipData = ClipData.newRawUri("HAPI", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, context.getString(R.string.chat_share_turn)))
        } catch (_: ActivityNotFoundException) {
            shareText()
        } catch (_: Exception) {
            shareText()
        }
    }

    /** Web `withPng(copyImageBlob, 'copy')`: the card on the clipboard. */
    fun copyImage(card: PreparedCard) {
        val uri = runCatching {
            FileProvider.getUriForFile(context, ShareTurnCardActions.providerAuthority(context), card.imageFile)
        }.getOrNull()
        copied = uri != null && ShareTurnCardActions.copyImage(context, uri, title)
        if (!copied) failure = true
    }

    // Web `withPng(downloadBlob, 'download')`: the Storage Access Framework
    // picks the file, `FileDownloads.writeTo` writes it. A dismissed picker
    // is not a failure — nothing was asked to be saved.
    val savePngLauncher = rememberLauncherForActivityResult(CreateDocumentNamed()) { uri ->
        val card = prepared
        if (uri == null || card == null) {
            saving = false
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val bytes = ShareTurnCardActions.cardBytes(card.imageFile)
            val written = bytes != null && ShareTurnCardActions.savePng(context, uri, bytes)
            saving = false
            if (!written) failure = true
        }
    }

    fun savePng(card: PreparedCard) {
        saving = true
        savePngLauncher.launch(
            "image/png" to ShareTurnFileNames.shareImageFileName(title, System.currentTimeMillis()),
        )
    }

    // "Copied" is a moment, not a state: the button goes back to its label, as
    // the web's `copied` flag does.
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_share_turn)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    segments.isEmpty() -> Text(
                        stringResource(R.string.chat_share_turn_empty),
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    preparing -> Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.height(16.dp), strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.chat_share_turn_preparing),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    else -> {
                        prepared?.let { card ->
                            Image(
                                bitmap = card.image.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 384.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                        if (failure) {
                            Text(
                                stringResource(R.string.chat_share_turn_error),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        // Web `ShareTurnDialog.tsx`'s other two buttons: the card
                        // copied to the clipboard, and the card saved as a PNG.
                        // They follow the preview, quiet beside the share action.
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HapiButton(
                                label = stringResource(
                                    if (copied) R.string.chat_share_turn_copied else R.string.chat_share_turn_copy,
                                ),
                                onClick = { prepared?.let { card -> copyImage(card) } },
                                enabled = prepared != null && !saving,
                                variant = HapiButtonVariant.Secondary,
                                size = HapiButtonSize.Small,
                                modifier = Modifier.testTag("share-turn-copy"),
                            )
                            HapiButton(
                                label = stringResource(
                                    if (saving) R.string.chat_share_turn_saving else R.string.chat_share_turn_save,
                                ),
                                onClick = { prepared?.let { card -> savePng(card) } },
                                enabled = prepared != null && !saving,
                                variant = HapiButtonVariant.Secondary,
                                size = HapiButtonSize.Small,
                                modifier = Modifier.testTag("share-turn-save"),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            HapiDialogConfirmButton(
                stringResource(
                    if (preparing) R.string.chat_share_turn_preparing
                    else R.string.chat_share_turn_share,
                ),
                onClick = {
                    val card = prepared
                    when {
                        card != null -> shareImage(card)
                        segments.isNotEmpty() -> shareText()
                        else -> onDismiss()
                    }
                },
                enabled = segments.isNotEmpty() && !preparing,
            )
        },
        dismissButton = {
            HapiDialogDismissButton(stringResource(R.string.chat_message_details_close), onClick = onDismiss)
        },
    )
}

/** Caption entries under the card title, with localized time wording. */
private fun buildCaption(context: Context, info: ShareTurnSessionInfo): List<String> {
    val now = System.currentTimeMillis()
    return ShareTurnMetadata.buildLabels(
        info = info,
        formatRelativeTime = { thenMs ->
            when (val bucket = ShareTurnMetadata.classifyRelativeTime(now, thenMs)) {
                ShareRelativeTime.JustNow -> context.getString(R.string.chat_share_turn_just_now)
                is ShareRelativeTime.MinutesAgo ->
                    context.getString(R.string.chat_share_turn_minutes_ago, bucket.minutes)

                is ShareRelativeTime.HoursAgo ->
                    context.getString(R.string.chat_share_turn_hours_ago, bucket.hours)

                is ShareRelativeTime.DaysAgo ->
                    context.getString(R.string.chat_share_turn_days_ago, bucket.days)
                is ShareRelativeTime.AbsoluteDate -> ShareTurnMetadata.formatAbsoluteDate(bucket)
                null -> ""
            }
        },
        formatTimestamp = { thenMs ->
            ShareTurnMetadata.formatTimestamp(thenMs, java.time.ZoneId.systemDefault(), java.util.Locale.getDefault())
        },
    )
}
