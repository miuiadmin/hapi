package app.hapi.companion.ui.components

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Navigation and popup motion for the native Android client (fork-only):
 *
 * - Page transitions slide horizontally like iOS `UINavigationController`
 *   (push slides the incoming page in from the right while the outgoing page
 *   glides a third to the left; pop reverses it with the dismissed page
 *   sliding off on top) with zero opacity fade.
 * - Dialogs and popups strip Android's default fading window animation and
 *   open with a brisk scale spring instead of fading in.
 */
internal object HapiMotion {
    /** iOS-style ease-out curve (`cubic-bezier(0.32, 0.72, 0, 1)`). */
    val PageEasing: Easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    const val PAGE_DURATION_MS = 320

    fun pageOffsetSpec(): FiniteAnimationSpec<IntOffset> = tween(PAGE_DURATION_MS, easing = PageEasing)

    /** Push: incoming page slides in from the right; no opacity fade. */
    fun pushEnter(): EnterTransition = slideInHorizontally(pageOffsetSpec()) { width -> width }

    /** Push: outgoing page glides left one-third of its width; no opacity fade. */
    fun pushExit(): ExitTransition = slideOutHorizontally(pageOffsetSpec()) { width -> -(width / 3) }

    /** Pop: returning page glides back from one-third left; no opacity fade. */
    fun popEnter(): EnterTransition = slideInHorizontally(pageOffsetSpec()) { width -> -(width / 3) }

    /** Pop: dismissed page slides off to the right; no opacity fade. */
    fun popExit(): ExitTransition = slideOutHorizontally(pageOffsetSpec()) { width -> width }

    /** Brisk iOS-style scale spring for dialogs and anchored menus (no fade). */
    fun popupScaleSpec(): FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.82f,
        stiffness = 520f,
    )
}

/**
 * Strips the Android framework's default dialog window animation (which fades
 * the whole window in and out) so Compose's own non-fade scale/slide motion
 * drives the dialog instead. No-op under Robolectric where no dialog window exists.
 */
@Composable
internal fun DisableDialogWindowAnimation() {
    val view = LocalView.current
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.setWindowAnimations(0)
    }
}

/**
 * The web's dialog overlay is `bg-black/50`; the platform's dialog window dims
 * what is behind it at 60%. Brings the dim to the web's half (2026-12-05, measured
 * against the web's shots: 127 over white there, 102 here). No-op under Robolectric
 * where no dialog window exists.
 */
@Composable
internal fun WebDialogScrim() {
    val view = LocalView.current
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0.5f)
    }
}

/**
 * Springs a dialog or popup from [initialScale] to `1f` on first composition,
 * with full opacity throughout (no fade).
 */
@Composable
internal fun rememberIosPopupScale(initialScale: Float = 0.92f): Float {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val scale by animateFloatAsState(
        targetValue = if (shown) 1f else initialScale,
        animationSpec = HapiMotion.popupScaleSpec(),
        label = "ios-popup-scale",
    )
    return scale
}
