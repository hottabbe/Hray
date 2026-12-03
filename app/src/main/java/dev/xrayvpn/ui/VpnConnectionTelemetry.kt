package dev.xrayvpn.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.xrayvpn.vpn.TunnelSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale

internal data class HomeTunnelTelemetry(
    val speedLabel: String? = null,
    val pingMillis: Int? = null,
)

/**
 * Reads the same samples as the foreground notification.
 */
@Composable
internal fun rememberTunnelTelemetry(): HomeTunnelTelemetry {
    val telemetry by TunnelSession.telemetry.collectAsState()
    return HomeTunnelTelemetry(speedLabel = telemetry.speed, pingMillis = telemetry.pingMillis)
}

@Composable
internal fun rememberTunnelSessionSeconds(active: Boolean): Long {
    var seconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(active) {
        if (!active) {
            seconds = 0L
            return@LaunchedEffect
        }
        while (isActive) {
            val started = TunnelSession.activeSinceMillis
            if (started == null) {
                seconds = 0L
                break
            }
            val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
            seconds = elapsed / 1_000L
            delay(1_000L - elapsed % 1_000L)
        }
    }
    return seconds
}

internal fun formatSessionDuration(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    return String.format(Locale.ROOT, "%02d:%02d:%02d", safe / 3_600, safe / 60 % 60, safe % 60)
}
