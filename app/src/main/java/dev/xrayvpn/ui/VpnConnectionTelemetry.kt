package dev.xrayvpn.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.xrayvpn.vpn.TunnelSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive

internal data class HomeTunnelTelemetry(
    val speedLabel: String? = null,
    val pingMillis: Int? = null,
)

/**
 * Reads the same samples as the foreground notification.
 */
@Composable
internal fun rememberTunnelTelemetry(collect: Boolean): HomeTunnelTelemetry {
    val telemetry = if (collect) {
        TunnelSession.telemetry.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED).value
    } else {
        TunnelSession.telemetry.value
    }
    return HomeTunnelTelemetry(speedLabel = telemetry.speed, pingMillis = telemetry.pingMillis)
}

@Composable
internal fun rememberTunnelPing(collect: Boolean): Int? {
    if (!collect) return TunnelSession.telemetry.value.pingMillis
    val ping = remember { TunnelSession.telemetry.map { it.pingMillis }.distinctUntilChanged() }
    return ping.collectAsStateWithLifecycle(
        initialValue = TunnelSession.telemetry.value.pingMillis,
        minActiveState = Lifecycle.State.RESUMED,
    ).value
}

@Composable
internal fun rememberTunnelSessionSeconds(active: Boolean, visible: Boolean): Long {
    val resumed = LocalMotionPolicy.current.resumed
    var seconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(active, visible, resumed) {
        if (!active) {
            seconds = 0L
            return@LaunchedEffect
        }
        if (!visible || !resumed) return@LaunchedEffect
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
    return buildString {
        appendPaddedTime(safe / 3_600)
        append(':')
        appendPaddedTime(safe / 60 % 60)
        append(':')
        appendPaddedTime(safe % 60)
    }
}

private fun StringBuilder.appendPaddedTime(value: Long) {
    if (value < 10) append('0')
    append(value)
}
