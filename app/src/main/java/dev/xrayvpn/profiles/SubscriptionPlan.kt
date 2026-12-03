package dev.xrayvpn.profiles

internal data class SubscriptionPlan(
    val defaultTag: String,
    val nodes: List<SubscriptionNode>,
    val blockTags: List<String>,
    val routes: List<SubscriptionRoute>,
    val dns: SubscriptionDns? = null,
    val routeOnlySniffing: List<String> = emptyList(),
    val domainStrategy: RoutingDomainStrategy = RoutingDomainStrategy.AsIs,
    val directTags: List<String> = emptyList(),
    val balancers: List<SubscriptionBalancer> = emptyList(),
    val observatory: SubscriptionObservatory? = null,
) {
    fun entryProfile(): VlessProfile {
        val byTag = nodes.associateBy { it.tag }
        var node = byTag.getValue(defaultTag)
        while (true) node = byTag[node.dialerTag] ?: return node.profile
    }

    override fun toString(): String = "SubscriptionPlan([redacted])"
}

internal data class SubscriptionNode(
    val tag: String,
    val profile: VlessProfile,
    val dialerTag: String?,
    val fragment: SubscriptionFragment?,
    val socketStrategy: SocketDomainStrategy = SocketDomainStrategy.AsIs,
)

internal enum class SocketDomainStrategy(val wireName: String) {
    AsIs("AsIs"), UseIp("UseIP"), UseIpv4("UseIPv4"), UseIpv6("UseIPv6"),
    UseIpv4v6("UseIPv4v6"), UseIpv6v4("UseIPv6v4"), ForceIp("ForceIP"),
    ForceIpv4("ForceIPv4"), ForceIpv6("ForceIPv6"), ForceIpv4v6("ForceIPv4v6"), ForceIpv6v4("ForceIPv6v4");

    companion object {
        fun parse(value: String) = if (value.isEmpty()) AsIs else entries.firstOrNull { it.wireName.equals(value, true) }
    }
}

internal data class SubscriptionFragment(
    val packets: String,
    val length: String,
    val delay: String,
    val maxSplit: String,
)
