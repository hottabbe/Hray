package dev.xrayvpn.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.xrayvpn.ProfileGroup
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Match the switch sheet's order, including local groups. A swipe commits at most one switch. */
internal fun adjacentSubscription(groups: List<ProfileGroup>, activeId: String, step: Int): ProfileGroup? {
    val start = groups.indexOfFirst { it.source.id == activeId }
    if (start < 0 || (step != -1 && step != 1)) return null
    for (distance in 1 until groups.size) {
        val group = groups[(start + distance * step + groups.size) % groups.size]
        if (group.profiles.isNotEmpty()) return group
    }
    return null
}

internal fun ProfileGroup.displayTitle(index: Int): String =
    source.metadata.title ?: if (source.url.isEmpty()) "Локальная конфигурация $index" else "Подписка $index"

/** Reaching the last category should not fling the whole home screen into Settings. */
internal object CategoryScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(available.x, 0f)
}

/** A child drag consumes horizontal slop before the outer pager; taps and vertical scroll pass through. */
@Composable
internal fun Modifier.onPageSwipe(key: Any, enabled: Boolean, feedback: Boolean = false, onStep: (Int) -> Unit): Modifier {
    val currentStep by rememberUpdatedState(onStep)
    // Keep ownership even while a switch is pending or there is just one group.
    // A second swipe here must not navigate away from the connection screen.
    val shift = if (enabled && feedback) remember(key) { mutableFloatStateOf(0f) } else null
    val layer = if (shift == null) this else graphicsLayer { translationX = shift.floatValue }
    return layer.pointerInput(key, enabled) {
        val threshold = 44.dp.toPx()
        coroutineScope {
            var distance = 0f
            var settle: Job? = null
            fun release() {
                if (shift == null) return
                settle = launch {
                    animate(shift.floatValue, 0f, animationSpec = spring(stiffness = 600f)) { x, _ -> shift.floatValue = x }
                }
            }
            detectHorizontalDragGestures(
                onDragStart = { settle?.cancel(); distance = 0f },
                onHorizontalDrag = { change, delta ->
                    change.consume()
                    distance += delta
                    shift?.floatValue = distance.coerceIn(-threshold, threshold) * 0.3f
                },
                onDragCancel = ::release,
                onDragEnd = {
                    release()
                    if (enabled && distance <= -threshold) currentStep(1)
                    if (enabled && distance >= threshold) currentStep(-1)
                },
            )
        }
    }
}
