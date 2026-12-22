package dev.xrayvpn.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import dev.xrayvpn.vpn.TunnelStatus
import kotlinx.coroutines.delay

internal enum class ConnectionAtmosphere(val accent: Color, val alpha: Float) {
    Offline(Color.Transparent, 0f),
    Connecting(Color(0xFF67AEFF), 0.13f),
    Connected(Color(0xFF69F5F0), 0.20f),
    Blocked(Color(0xFFFF9F63), 0.17f),
}

internal fun connectionAtmosphere(status: TunnelStatus): ConnectionAtmosphere = when (status) {
    TunnelStatus.Starting, TunnelStatus.Switching -> ConnectionAtmosphere.Connecting
    TunnelStatus.Active -> ConnectionAtmosphere.Connected
    TunnelStatus.Blocked -> ConnectionAtmosphere.Blocked
    TunnelStatus.Idle, TunnelStatus.Stopping, TunnelStatus.Failed -> ConnectionAtmosphere.Offline
}

private const val PulseDuration = 2_500L
private const val ConnectedRest = 12_500L
private const val ConnectingRest = 700L
private const val SampleInterval = 83L

/** A short, draw-only wash with long resting periods; no frame clock runs between pulses. */
@Composable
internal fun ConnectionAmbient(status: TunnelStatus, visible: Boolean, modifier: Modifier = Modifier) {
    val atmosphere = connectionAtmosphere(status)
    if (atmosphere == ConnectionAtmosphere.Offline) return
    val moving = visible && LocalMotionPolicy.current.decorativeMotion &&
        (atmosphere == ConnectionAtmosphere.Connecting || atmosphere == ConnectionAtmosphere.Connected)
    var phase by remember(atmosphere, moving) { mutableFloatStateOf(0f) }
    if (moving) {
        LaunchedEffect(atmosphere) {
            val rest = if (atmosphere == ConnectionAtmosphere.Connected) ConnectedRest else ConnectingRest
            while (true) {
                val start = SystemClock.uptimeMillis()
                var elapsed = 0L
                while (elapsed < PulseDuration) {
                    phase = elapsed.toFloat() / PulseDuration
                    delay(SampleInterval)
                    elapsed = SystemClock.uptimeMillis() - start
                }
                phase = 0f
                delay(rest)
            }
        }
    }

    Canvas(
        modifier.graphicsLayer().drawWithCache {
            val center = Offset(size.width * 0.63f, size.height * 0.30f)
            val radius = size.width * 0.57f
            val wash = Brush.radialGradient(
                listOf(atmosphere.accent.copy(alpha = atmosphere.alpha), Color.Transparent),
                center = center,
                radius = radius,
            )
            onDrawBehind {
                // Smooth out and back, so the first/last frame and the resting glow coincide.
                val progress = phase
                val envelope = 16f * progress * progress * (1f - progress) * (1f - progress)
                translate(left = -size.width * 0.31f * envelope, top = size.height * 0.22f * envelope) {
                    drawCircle(wash, radius, center)
                }
            }
        },
    ) {}
}
