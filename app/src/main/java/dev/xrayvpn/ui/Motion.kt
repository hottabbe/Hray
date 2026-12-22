package dev.xrayvpn.ui

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

internal object HrayMotion {
    const val Feedback = 150
    const val Exit = 200
    const val Enter = 260
    const val Reveal = 460
    const val Conceal = 300
    val press: SpringSpec<Float> = spring(dampingRatio = 0.85f, stiffness = 700f)
    fun <T> enter() = tween<T>(Enter, easing = FastOutSlowInEasing)
    fun <T> exit() = tween<T>(Exit, easing = FastOutSlowInEasing)
}

internal data class MotionPolicy(
    val resumed: Boolean = true,
    val windowFocused: Boolean = true,
    val animatorsEnabled: Boolean = true,
    val powerSave: Boolean = false,
) {
    val decorativeMotion: Boolean get() = resumed && windowFocused && animatorsEnabled && !powerSave
}

internal val LocalMotionPolicy = compositionLocalOf { MotionPolicy() }

@Composable
internal fun rememberMotionPolicy(): MotionPolicy {
    val view = LocalView.current
    val context = LocalContext.current.applicationContext
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    var windowFocused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    var animatorsEnabled by remember { mutableStateOf(systemAnimatorsEnabled()) }
    var powerSave by remember(power) { mutableStateOf(power.isPowerSaveMode) }

    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { windowFocused = it }
        observer.addOnWindowFocusChangeListener(listener)
        windowFocused = view.hasWindowFocus()
        onDispose { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener) }
    }

    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    if (resumed) {
        DisposableEffect(context, power) {
            val stopObserving = observeAnimatorScale(context) { animatorsEnabled = systemAnimatorsEnabled() }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) powerSave = power.isPowerSaveMode
                }
            }
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            powerSave = power.isPowerSaveMode
            animatorsEnabled = systemAnimatorsEnabled()
            onDispose {
                context.unregisterReceiver(receiver)
                stopObserving()
            }
        }
    }
    return MotionPolicy(resumed, windowFocused, animatorsEnabled, powerSave)
}

private fun systemAnimatorsEnabled(): Boolean =
    ValueAnimator.areAnimatorsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ValueAnimator.getDurationScale() > 0f)

private fun observeAnimatorScale(context: Context, onChange: () -> Unit): () -> Unit {
    if (Build.VERSION.SDK_INT >= 33) {
        val listener = ValueAnimator.DurationScaleChangeListener { onChange() }
        if (ValueAnimator.registerDurationScaleChangeListener(listener)) {
            return { ValueAnimator.unregisterDurationScaleChangeListener(listener) }
        }
    }
    val resolver = context.contentResolver
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onChange()
    }
    resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
    return { resolver.unregisterContentObserver(observer) }
}

@Composable
internal fun Modifier.pressScale(
    interaction: MutableInteractionSource,
    pressedScale: Float = 0.97f,
): Modifier {
    if (!LocalMotionPolicy.current.animatorsEnabled) return this
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f, HrayMotion.press, label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** View feedback respects the system and view haptic settings; a light keyboard tick is the fallback. */
internal fun View.selectionTick(frequent: Boolean = false) {
    performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 34) {
            if (frequent) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.SEGMENT_TICK
        } else HapticFeedbackConstants.CLOCK_TICK,
    )
}

internal fun View.toggleTick(checked: Boolean) {
    if (Build.VERSION.SDK_INT >= 34) {
        performHapticFeedback(if (checked) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF)
    } else {
        selectionTick()
    }
}

private val DefaultRouteOrigin = Offset(0.5f, 0.32f)

/** Only reads layout coordinates at activation, so scrolling a list does not update Compose state. */
internal class RouteOrigins {
    var viewport: LayoutCoordinates? = null
    private var currentSource: Offset? = null
    private val destinations = mutableMapOf<String, Offset>()

    fun from(source: LayoutCoordinates?, action: () -> Unit) {
        val target = viewport
        if (source != null && target != null && source.isAttached && target.isAttached &&
            source.size.width > 0 && target.size.width > 0 && target.size.height > 0
        ) {
            val point = target.localPositionOf(source, Offset(source.size.width / 2f, source.size.height / 2f))
            currentSource = Offset(
                (point.x / target.size.width).coerceIn(0f, 1f),
                (point.y / target.size.height).coerceIn(0f, 1f),
            )
        }
        try {
            action()
        } finally {
            currentSource = null
        }
    }

    fun open(destination: String, fallback: Offset = DefaultRouteOrigin) {
        destinations[destination] = currentSource ?: fallback
    }

    operator fun get(destination: String): Offset = destinations[destination] ?: DefaultRouteOrigin
}

internal val LocalRouteOrigins = staticCompositionLocalOf<RouteOrigins?> { null }

@Composable
internal fun Modifier.routeLink(onClick: () -> Unit): Modifier {
    val origins = LocalRouteOrigins.current
    val coordinates = remember { SourceCoordinates() }
    val interaction = remember { MutableInteractionSource() }
    val view = LocalView.current
    return onGloballyPositioned { coordinates.value = it }
        .pressScale(interaction, 0.985f)
        .clickable(interaction, ripple(), role = Role.Button) {
            view.selectionTick()
            if (origins != null) origins.from(coordinates.value, onClick) else onClick()
        }
}

internal fun routeMotion(tab: Boolean, forward: Boolean, origin: Offset, rtl: Boolean): ContentTransform {
    val enterFade = fadeIn(tween(HrayMotion.Enter))
    val exitFade = fadeOut(tween(HrayMotion.Exit))
    if (tab) {
        val direction = if (forward != rtl) 1 else -1
        return (slideInHorizontally(HrayMotion.enter()) { direction * it / 16 } + enterFade) togetherWith
            (slideOutHorizontally(HrayMotion.exit()) { -direction * it / 16 } + exitFade)
    }

    val pivot = TransformOrigin(origin.x, origin.y)
    // The full page grows towards the viewport from the selected row (or bottom sheet).
    // Its source page stays nearly still so the relationship reads in both directions.
    val verticalBias = (origin.y - 0.5f) * 0.08f
    val open = enterFade + scaleIn(HrayMotion.enter(), initialScale = 0.94f, transformOrigin = pivot) +
        slideInVertically(HrayMotion.enter()) { (it * verticalBias).toInt() }
    val close = exitFade + scaleOut(HrayMotion.exit(), targetScale = 0.94f, transformOrigin = pivot) +
        slideOutVertically(HrayMotion.exit()) { (it * verticalBias).toInt() }
    return (if (forward) open togetherWith exitFade else enterFade togetherWith close)
        .apply { targetContentZIndex = if (forward) 1f else -1f }
}

internal fun Modifier.inactiveRoute(inactive: Boolean): Modifier = if (!inactive) this else {
    semantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }
}

private class SourceCoordinates {
    var value: LayoutCoordinates? = null
}
