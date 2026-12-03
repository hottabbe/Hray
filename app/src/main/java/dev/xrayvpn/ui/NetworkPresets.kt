package dev.xrayvpn.ui

import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.vpn.CoreTrafficOptions

/**
 * One-tap network profiles for the traffic screen.
 *
 * A preset only owns the acceleration/fragmentation switches below. Everything else
 * (DNS, MTU, VPN address, sniffing, TCP keepalive, ...) is preserved exactly as the user
 * set it, so applying a preset can never silently change an unrelated option.
 */
internal enum class NetworkPreset(
    val label: String,
    val icon: String,
    val description: String,
) {
    BALANCED(
        label = "Сбалансированный",
        icon = "⚖️",
        description = "Стандартные настройки Xray",
    ),
    ANTI_TSPU(
        label = "Анти-ТСПУ",
        icon = "🛡",
        description = "Фрагментация TCP и быстрый dial. Прогрев Telegram — на совместимых узлах без фрагментации.",
    ),
    MAX_SPEED(
        label = "Макс. скорость",
        icon = "🚀",
        description = "Mux/XUDP и Fast Open на совместимых узлах",
    ),
    CUSTOM(
        label = "Свой",
        icon = "🎛",
        description = "Параметры изменены вручную",
    );

    /** [CUSTOM] is a derived state, not something the user can pick from the preset row. */
    val selectable: Boolean get() = this != CUSTOM
}

/** Fallback for settings saved before the UI tracked manual edits. */
internal fun activeNetworkPreset(settings: TrafficSettings): NetworkPreset =
    NetworkPreset.entries.firstOrNull { it.selectable && it.managedCore(settings.core) == settings.core }
        ?: NetworkPreset.CUSTOM

/** Returns [settings] with only this preset's switches applied; [NetworkPreset.CUSTOM] is a no-op. */
internal fun NetworkPreset.applyTo(settings: TrafficSettings): TrafficSettings =
    if (selectable) settings.copy(core = managedCore(settings.core)) else settings

private fun NetworkPreset.managedCore(core: CoreTrafficOptions): CoreTrafficOptions = when (this) {
    NetworkPreset.BALANCED -> core.copy(
        muxEnabled = false,
        muxTcp = 8,
        muxXudp = 8,
        udp443 = "reject",
        fragmentEnabled = false,
        fragmentPackets = "tlshello",
        fragmentLength = "10-30",
        fragmentInterval = "0-0",
        fragmentMaxSplit = "128",
        fastTcpHandshake = false,
        warmTelegramOnConnect = false,
        warmRefill = false,
        warmMedia = false,
        icmpUdp443 = false,
        udpMux = false,
        fastDialBudget = false,
    )

    NetworkPreset.ANTI_TSPU -> core.copy(
        muxEnabled = false,
        muxTcp = 8,
        muxXudp = 8,
        udp443 = "reject",
        fragmentEnabled = true,
        fragmentPackets = "tlshello",
        fragmentLength = "10-30",
        fragmentInterval = "0-0",
        fragmentMaxSplit = "128",
        // Fragmentation already adds latency; Fast Open must stay off while it is enabled.
        fastTcpHandshake = false,
        warmTelegramOnConnect = true,
        warmRefill = false,
        warmMedia = false,
        icmpUdp443 = false,
        udpMux = false,
        fastDialBudget = true,
    )

    NetworkPreset.MAX_SPEED -> core.copy(
        muxEnabled = true,
        muxTcp = 128,
        muxXudp = 8,
        udp443 = "allow",
        fragmentEnabled = false,
        fragmentPackets = "tlshello",
        fragmentLength = "10-30",
        fragmentInterval = "0-0",
        fragmentMaxSplit = "128",
        fastTcpHandshake = true,
        warmTelegramOnConnect = false,
        warmRefill = false,
        warmMedia = false,
        icmpUdp443 = false,
        // Mux already carries XUDP; the separate UDP-mux toggle is disabled while Mux is on.
        udpMux = false,
        fastDialBudget = false,
    )

    NetworkPreset.CUSTOM -> core
}
