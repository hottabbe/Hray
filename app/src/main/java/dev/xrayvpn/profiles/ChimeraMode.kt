package dev.xrayvpn.profiles

internal enum class ChimeraMode(val label: String) {
    A1("A1"),
    A2("A2");

    val displayName: String get() = "Chimera $label"
}

/**
 * A Chimera relay profile: the standalone `chimera` transport, or the legacy XHTTP relay
 * identified by its server-provided Bearer token.
 */
internal val VlessProfile.isChimeraRelayProfile: Boolean
    get() = transport == VlessTransport.CHIMERA ||
        (transport == VlessTransport.XHTTP && xhttpSettings?.relayBearerToken?.isNotEmpty() == true)

/** True when the server profile itself requests the 16KB breaker mode. */
internal val VlessProfile.chimeraBreakerConfigured: Boolean
    get() = when (transport) {
        VlessTransport.CHIMERA -> chimeraSettings?.mode == XhttpSettings.CHIMERA_BREAKER_MODE
        VlessTransport.XHTTP -> xhttpSettings?.relayBearerToken?.isNotEmpty() == true &&
            (xhttpSettings.mode == XhttpSettings.CHIMERA_BREAKER_MODE || xhttpMode == XhttpSettings.CHIMERA_BREAKER_MODE)
        else -> false
    }

/** Effective Chimera mode of the selected profile, or null for other transports. */
internal val VlessProfile.chimeraMode: ChimeraMode?
    get() {
        val plan = subscriptionPlan
        if (plan == null) return if (isChimeraRelayProfile) ChimeraMode.A1 else null
        val default = plan.nodes.firstOrNull { it.tag == plan.defaultTag } ?: return null
        val relay = default.dialerTag?.let { tag -> plan.nodes.firstOrNull { it.tag == tag } }
        if (relay?.profile?.isChimeraRelayProfile == true) return ChimeraMode.A2
        if (default.profile.isChimeraRelayProfile) return ChimeraMode.A1
        return null
    }

/** A standalone REALITY/TCP server without Vision that can serve as the A2 inner hop. */
internal val VlessProfile.isA2RealityCandidate: Boolean
    get() = subscriptionPlan == null && transport == VlessTransport.TCP &&
        security == "reality" && flow.isEmpty()

/**
 * Chains this Chimera profile with a standalone REALITY server as A2, or replaces the edge
 * server of an existing A2 plan. The primary profile id and display name stay unchanged.
 */
internal fun VlessProfile.withA2Reality(reality: VlessProfile): VlessProfile? {
    if (!reality.isA2RealityCandidate || reality.id == id) return null
    val mode = chimeraMode ?: return null
    val edge = reality.copy()
    return when (mode) {
        ChimeraMode.A1 -> {
            if (subscriptionPlan != null) return null
            val relay = copy()
            val edgeNode = SubscriptionNode("a2-edge", edge, dialerTag = "a2-relay", fragment = null)
            val relayNode = SubscriptionNode("a2-relay", relay, dialerTag = null, fragment = null)
            val plan = SubscriptionPlan(
                defaultTag = edgeNode.tag,
                nodes = listOf(edgeNode, relayNode),
                blockTags = emptyList(),
                routes = emptyList(),
            )
            relay.withSubscriptionPlan(id, plan)
        }
        ChimeraMode.A2 -> {
            val current = subscriptionPlan ?: return null
            val index = current.nodes.indexOfFirst { it.tag == current.defaultTag }
            if (index < 0) return null
            val old = current.nodes[index]
            if (old.dialerTag == null) return null
            val nodes = current.nodes.toMutableList()
            nodes[index] = old.copy(profile = edge, fragment = null)
            withSubscriptionPlan(id, current.copy(defaultTag = old.tag, nodes = nodes))
        }
    }
}

/** The effective outer endpoint is always the last dialer in the A2 chain (the Chimera relay). */
internal val VlessProfile.chimeraOuterProfile: VlessProfile
    get() = subscriptionPlan?.entryProfile() ?: this
