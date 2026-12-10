package app.hapi.companion.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isFinite
import app.hapi.companion.R
import app.hapi.companion.feature.chat.ChatMedia
import app.hapi.companion.ui.components.ZoomableImage
import app.hapi.companion.ui.components.ZoomableImageContent
import app.hapi.companion.ui.theme.hapi
import app.hapi.protocol.markdown.HrefPolicy
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.compose.SubcomposeAsyncImageContent
import coil.imageLoader
import org.commonmark.node.Code
import org.commonmark.node.Image
import org.commonmark.node.Node
import org.commonmark.node.Text as MdText

// ── src routing (web `denyOnlyTransform` parity) ─────────────────────────────

/**
 * A markdown image src the inline renderer can actually load. Classification
 * mirrors the web's `denyOnlyTransform` (`markdown-text.tsx`): scheme-less
 * srcs pass through as relative, deny-listed schemes are stripped, and only
 * `http`/`https` are renderable images.
 *
 * web 同构/分歧:
 * - Relative srcs pass through unchanged (web resolves them against the page
 *   origin unauthenticated, which 401s on private routes; native resolves them
 *   against the hub origin through the authed [ChatMedia] loader instead).
 * - Protocol-relative `//host/x` classifies as relative like the web, but is
 *   hub-joined (and fails safe) instead of being dispatched cross-origin.
 * - `data:` srcs are rejected exactly like the web strips them (a known
 *   upstream limitation); `mailto:`/`irc:`/custom schemes degrade to the
 *   classified-link fallback instead of a browser-broken `<img>`.
 */
internal sealed interface MarkdownImageSrc {
    /** Absolute `http(s)` URL; loaded without hub credentials (web sends none). */
    data class Absolute(val url: String) : MarkdownImageSrc

    /** Scheme-less src; resolved against the hub origin with auth injection. */
    data class Relative(val path: String) : MarkdownImageSrc
}

/** Resolve a markdown image destination; null degrades to the link fallback. */
internal fun resolveMarkdownImageSrc(destination: String): MarkdownImageSrc? {
    val trimmed = destination.trim()
    if (trimmed.isEmpty()) return null
    if (!HrefPolicy.hasScheme(trimmed)) return MarkdownImageSrc.Relative(trimmed)
    return when (HrefPolicy.normalizedScheme(trimmed)) {
        "http", "https" -> MarkdownImageSrc.Absolute(trimmed)
        // Deny-listed schemes (javascript/data/vbscript/file) plus everything
        // a browser could not render as an image either (mailto/irc/custom).
        else -> null
    }
}

// ── Inline spec (placeholder key + load target) ──────────────────────────────

/** Placeholder key prefix for markdown inline images inside one [androidx.compose.ui.text.Text]. */
internal const val INLINE_IMAGE_ID_PREFIX = "hapi-md-img"

/** Alternate text appended with the placeholder when the image has no alt. */
internal const val INLINE_IMAGE_ALT_FALLBACK = "[image]"

/** One renderable inline image: placeholder id, alt text, resolved URL, loader routing. */
internal data class MarkdownInlineImageSpec(
    val id: String,
    val alt: String,
    val url: String,
    /** True → hub-origin src, must go through the authed [ChatMedia] loader. */
    val authed: Boolean,
)

/**
 * Build the spec for one markdown image node, or null when it must degrade to
 * the classified-link fallback: denied/unrenderable src, or a relative src
 * without both the authed loader and a live hub resolver (previews, tests).
 *
 * web 同构/分歧: the web renders every surviving `<img>` src as-is with no
 * credentials; native additionally refuses relative srcs it cannot auth-load
 * rather than emitting a request that is guaranteed to 401.
 */
internal fun markdownInlineImageSpec(
    destination: String,
    alt: String,
    ordinal: Int,
    hubMediaUrl: (path: String) -> String? = { null },
    hasAuthedLoader: Boolean = false,
): MarkdownInlineImageSpec? {
    return when (val src = resolveMarkdownImageSrc(destination)) {
        is MarkdownImageSrc.Absolute -> MarkdownInlineImageSpec(
            id = "$INLINE_IMAGE_ID_PREFIX:$ordinal",
            alt = alt,
            url = src.url,
            authed = false,
        )
        is MarkdownImageSrc.Relative -> {
            if (!hasAuthedLoader) return null
            val url = hubMediaUrl(src.path) ?: return null
            MarkdownInlineImageSpec(
                id = "$INLINE_IMAGE_ID_PREFIX:$ordinal",
                alt = alt,
                url = url,
                authed = true,
            )
        }
        null -> null
    }
}

/** Alt text = the image node's inline children concatenated (web `alt` attribute). */
internal fun imageAltText(node: Image): String {
    val sb = StringBuilder()
    fun walk(from: Node?) {
        var child = from?.firstChild
        while (child != null) {
            when (child) {
                is MdText -> sb.append(child.literal.orEmpty())
                is Code -> sb.append(child.literal.orEmpty())
            }
            walk(child)
            child = child.next
        }
    }
    walk(node)
    return sb.toString().trim()
}

// ── Gallery (web `galleryId="chat-markdown-images"`) ─────────────────────────

/**
 * One markdown image a viewer can page through: the placeholder id the inline
 * run carries, what to load, and what to call it.
 *
 * web 同构/分歧: the web's gallery is the set of `[data-image-preview-trigger]`
 * buttons sharing `galleryId` in DOM order (`ImagePreview.tsx:93-112`), read at
 * click time. There is no DOM here, so the list is collected from the parsed
 * document instead — the same document order, and stable while the document
 * streams (an appended paragraph can only add to the tail).
 */
internal data class MarkdownImageEntry(
    /** Placeholder id inside its own text run ([MarkdownInlineImageSpec.id]) — the tap's key. */
    val id: String,
    /** Document-order position across the whole markdown segment, from 0. */
    val index: Int,
    val alt: String,
    val url: String,
    /** True → hub-origin src, must go through the authed [ChatMedia] loader. */
    val authed: Boolean,
    /** Web `markdownImageFileName`: the src's basename, else the alt, else "Image". */
    val fileName: String,
) {
    /** Web `label`: the alt text when it says something, else the file name. */
    val label: String get() = alt.ifBlank { fileName }
}

/**
 * Web `markdownImageFileName` (`markdown-image.tsx:49-65`): the candidate path
 * minus query/fragment, back-slashes folded, then its basename — percent-decoded
 * where that is possible — falling back to the alt text and finally to "Image".
 */
internal fun markdownImageFileName(url: String, alt: String): String {
    val withoutMeta = url.substringBefore('#').substringBefore('?')
    val normalized = withoutMeta.replace('\\', '/')
    val basename = normalized.substringAfterLast('/')
    val decoded = runCatching { java.net.URLDecoder.decode(basename, "UTF-8") }.getOrNull()
    return decoded?.takeIf { it.isNotBlank() }
        ?: basename.takeIf { it.isNotBlank() }
        ?: alt.trim().takeIf { it.isNotEmpty() }
        ?: "Image"
}

/**
 * Every renderable image of one markdown segment, in document order — the
 * Android stand-in for the web's shared-`galleryId` DOM scan. Ordinals count
 * every image node (the walker's own counter), so a degraded image leaves a
 * gap instead of shifting the ids of the ones after it.
 */
internal fun markdownImageEntries(
    document: Node,
    hubMediaUrl: (path: String) -> String? = { null },
    hasAuthedLoader: Boolean = false,
): List<MarkdownImageEntry> {
    val entries = mutableListOf<MarkdownImageEntry>()
    var ordinal = 0
    fun walk(from: Node?) {
        var child = from?.firstChild
        while (child != null) {
            if (child is Image) {
                val alt = imageAltText(child)
                val destination = child.destination.orEmpty()
                val spec = markdownInlineImageSpec(
                    destination = destination,
                    alt = alt,
                    ordinal = ordinal,
                    hubMediaUrl = hubMediaUrl,
                    hasAuthedLoader = hasAuthedLoader,
                )
                if (spec != null) {
                    entries += MarkdownImageEntry(
                        id = spec.id,
                        index = ordinal,
                        alt = alt,
                        url = spec.url,
                        authed = spec.authed,
                        fileName = markdownImageFileName(
                            url = (resolveMarkdownImageSrc(destination) as? MarkdownImageSrc.Relative)?.path
                                ?: spec.url,
                            alt = alt,
                        ),
                    )
                }
                ordinal += 1
            }
            walk(child)
            child = child.next
        }
    }
    walk(document)
    return entries
}

/** Where a tapped placeholder sits in its segment's gallery (-1 when it has none). */
internal fun markdownImageIndex(entries: List<MarkdownImageEntry>, id: String?): Int {
    if (id == null) return -1
    return entries.indexOfFirst { it.id == id }
}

/**
 * The open preview of one markdown segment: which entry the reader tapped, or
 * none. Hoisted above the blocks (into [Markdown]) so every image of the
 * segment shares one gallery and one viewer; the tapped entry is held by id
 * rather than position, so a document that grows under an open viewer keeps
 * showing the same picture ([markdownImageIndex] re-resolves it).
 */
@Stable
internal class MarkdownImageGalleryState {
    var openId by mutableStateOf<String?>(null)
        private set

    fun open(id: String) {
        openId = id
    }

    fun close() {
        openId = null
    }
}

/** The segment's gallery, for the inline images to open into; null outside a markdown segment. */
internal val LocalMarkdownImageGallery = staticCompositionLocalOf<MarkdownImageGalleryState?> { null }

// ── Inline content assembly ──────────────────────────────────────────────────

/**
 * Placeholder box height as a fraction of the column width. AnnotatedString
 * placeholders cannot resize after layout, so one fixed aspect reserves space
 * and [ContentScale.Inside] letterboxes the bitmap inside it.
 *
 * web 同构/分歧: the web `<img>` settles at its natural size capped by
 * `max-w-full` with no height constraint; native reserves a fixed 3:4 box
 * (the transparent letterbox doubles as the web `my-3` spacing).
 */
private const val INLINE_IMAGE_BOX_ASPECT = 3f / 4f

/** Width used when the incoming constraints are unbounded (intrinsic measurement). */
private val INLINE_IMAGE_UNBOUNDED_WIDTH = 320.dp

/** Map of placeholder id → inline content for one image-bearing [androidx.compose.ui.text.Text]. */
internal fun markdownImageInlineContent(
    specs: List<MarkdownInlineImageSpec>,
    maxWidth: Dp,
    density: Density,
    media: ChatMedia,
): Map<String, InlineTextContent> {
    val width = if (maxWidth.isFinite) maxWidth else INLINE_IMAGE_UNBOUNDED_WIDTH
    val widthSp = with(density) { width.toSp() }
    val heightSp = with(density) { (width * INLINE_IMAGE_BOX_ASPECT).toSp() }
    return specs.associate { spec ->
        spec.id to InlineTextContent(
            placeholder = Placeholder(
                width = widthSp,
                height = heightSp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.Bottom,
            ),
        ) {
            InlineMarkdownImage(spec = spec, media = media, modifier = Modifier.fillMaxSize())
        }
    }
}

// ── Rendering ────────────────────────────────────────────────────────────────

/**
 * One inline markdown image rendered with Coil through `LocalChatMedia`
 * (mirrors `GeneratedImageBlockView`'s loader usage). Loading shows a quiet
 * tonal placeholder; failure shows a tappable retry label (a fresh
 * `key(attempt)` composition re-runs the request). A loaded image is a
 * `cursor-zoom-in` trigger like the web's (web `markdown-image.tsx:153` →
 * `ImagePreview`'s button): tapping it opens the segment's gallery at this
 * picture, with ←/→ paging through the rest.
 *
 * web 同构/分歧: the web's markdown `<img>` is bare (no loading/failure UI —
 * broken images just vanish); native surfaces both states because Coil's
 * async pipeline would otherwise render an empty hole.
 */
@Composable
internal fun InlineMarkdownImage(
    spec: MarkdownInlineImageSpec,
    media: ChatMedia,
    modifier: Modifier = Modifier,
) {
    // Authed (hub-relative) srcs must go through the JWT loader; absolute URLs
    // use the process-default loader so the hub token is never attached to a
    // third-party host (the web sends no headers either).
    val loader = (if (spec.authed) media.imageLoader else null) ?: LocalContext.current.imageLoader
    val colors = MaterialTheme.hapi
    val gallery = LocalMarkdownImageGallery.current
    val openLabel = stringResource(R.string.chat_markdown_image_open)
    var attempt by remember(spec.id) { mutableStateOf(0) }
    key(attempt) {
        SubcomposeAsyncImage(
            model = spec.url,
            imageLoader = loader,
            contentDescription = spec.alt.ifBlank { null },
            contentScale = ContentScale.Inside,
            modifier = modifier,
        ) {
            when (painter.state) {
                is AsyncImagePainter.State.Error -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.codeBackground)
                        .clickable { attempt += 1 },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.chat_markdown_image_failed),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.hint,
                        textAlign = TextAlign.Center,
                    )
                }
                is AsyncImagePainter.State.Success -> SubcomposeAsyncImageContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        // Only a picture that loaded is a preview trigger (the
                        // web disables its button until `onLoad` too).
                        .then(
                            if (gallery == null) Modifier
                            else Modifier.clickable(onClickLabel = openLabel) { gallery.open(spec.id) },
                        ),
                )
                else -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.codeBackground),
                )
            }
        }
    }
}

/**
 * The segment's gallery as the viewer wants it: every entry with the loader its
 * src needs (authed → the hub's credential loader, absolute → the process default),
 * in document order. Not composable, so the caller can keep it behind a
 * `remember` keyed on the entries.
 */
internal fun markdownGalleryImages(
    entries: List<MarkdownImageEntry>,
    media: ChatMedia,
    fallbackLoader: coil.ImageLoader?,
): List<ZoomableImage> = entries.map { entry ->
    ZoomableImage(
        content = ZoomableImageContent.Loaded(
            model = entry.url,
            imageLoader = if (entry.authed) media.imageLoader ?: fallbackLoader else null,
        ),
        fileName = entry.fileName,
    )
}
