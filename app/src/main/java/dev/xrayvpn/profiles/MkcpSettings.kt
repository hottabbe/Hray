package dev.xrayvpn.profiles

/** Only the fields applied by the pinned core. Legacy seed/header require UDP FinalMask. */
data class MkcpSettings(
    val mtu: Int? = null,
    val tti: Int? = null,
    val uplinkCapacity: Int? = null,
    val downlinkCapacity: Int? = null,
    val cwndMultiplier: Int? = null,
    val maxSendingWindow: Int? = null,
) {
    init {
        require(inRange(mtu, MTU) && inRange(tti, TTI))
        require(inRange(uplinkCapacity, CAPACITY) && inRange(downlinkCapacity, CAPACITY))
        require(inRange(cwndMultiplier, CWND) && inRange(maxSendingWindow, WINDOW))
        require(maxSendingWindow == null || maxSendingWindow >= (mtu ?: 1350))
    }

    internal fun overlay(overrides: MkcpSettings) = MkcpSettings(
        overrides.mtu ?: mtu, overrides.tti ?: tti, overrides.uplinkCapacity ?: uplinkCapacity,
        overrides.downlinkCapacity ?: downlinkCapacity, overrides.cwndMultiplier ?: cwndMultiplier,
        overrides.maxSendingWindow ?: maxSendingWindow,
    )

    internal fun wireFields(): Map<String, Int> = buildMap {
        mtu?.let { put("mtu", it) }
        tti?.let { put("tti", it) }
        uplinkCapacity?.let { put("uplinkCapacity", it) }
        downlinkCapacity?.let { put("downlinkCapacity", it) }
        cwndMultiplier?.let { put("cwndMultiplier", it) }
        maxSendingWindow?.let { put("maxSendingWindow", it) }
    }

    companion object {
        internal val MTU = 21..1500
        internal val TTI = 10..1000
        // The core multiplies capacity in uint32 before dividing.
        internal val CAPACITY = 0..4095
        internal val CWND = 1..64
        internal val WINDOW = 21..(8 * 1024 * 1024)

        private fun inRange(value: Int?, range: IntRange) = value == null || value in range
    }
}
