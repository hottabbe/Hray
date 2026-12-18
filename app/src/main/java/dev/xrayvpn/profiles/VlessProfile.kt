package dev.xrayvpn.profiles

enum class VlessTransport { TCP, WEBSOCKET, XHTTP, GRPC, HTTP_UPGRADE, MKCP, CHIMERA }

internal const val MAX_WEB_SOCKET_HEARTBEAT_SECONDS = 86_400

data class GrpcSettings(
    val serviceName: String = "",
    val authority: String = "",
    val multiMode: Boolean = false,
    val idleTimeout: Int = 0,
    val healthCheckTimeout: Int = 0,
    val permitWithoutStream: Boolean = false,
    val initialWindowSize: Int = 0,
    val userAgent: String = "",
) {
    internal val linkCompatible: Boolean
        get() = idleTimeout == 0 && healthCheckTimeout == 0 && !permitWithoutStream &&
            initialWindowSize == 0 && userAgent.isEmpty()

    override fun toString(): String = "GrpcSettings([redacted])"
}

enum class VlessSourceFormat { LINK, XRAY_JSON }

/** Validated outbound settings. Empty strings represent omitted optional settings. */
data class VlessProfile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val uuid: String,
    val security: String,
    val serverName: String,
    val publicKey: String,
    val shortId: String,
    val fingerprint: String,
    val flow: String,
    val alpn: List<String> = emptyList(),
    val transport: VlessTransport = VlessTransport.TCP,
    val transportHost: String = "",
    val transportPath: String = "",
    val xhttpMode: String = "",
    val xudp: Boolean = false,
    val sourceFormat: VlessSourceFormat = VlessSourceFormat.LINK,
    val grpc: GrpcSettings? = null,
    val webSocketHeartbeatSeconds: Int = 0,
    val xhttpSettings: XhttpSettings? = null,
    val mkcp: MkcpSettings? = null,
    /** Optional display-only heading imported from a non-connectable JSON description. */
    val section: String? = null,
    val realitySpiderPath: String = "",
    val realityMldsa65Verify: String = "",
    val chimeraSettings: ChimeraSettings? = null,
) {
    internal var subscriptionPlan: SubscriptionPlan? = null
        private set

    internal val canShareLink: Boolean
        get() = subscriptionPlan == null && chimeraSettings == null && grpc?.linkCompatible != false &&
            webSocketHeartbeatSeconds == 0 && xhttpSettings?.isEmpty != false &&
            mkcp?.wireFields()?.isNotEmpty() != true

    internal val isHttp2Tls: Boolean
        get() = (transport == VlessTransport.XHTTP || transport == VlessTransport.CHIMERA) &&
            security == "tls" && (alpn.isEmpty() || alpn.first() == "h2")

    internal fun withSubscriptionPlan(id: String, plan: SubscriptionPlan): VlessProfile =
        copy(id = id).also { it.subscriptionPlan = plan }

    internal fun withSection(section: String): VlessProfile =
        copy(section = section).also { it.subscriptionPlan = subscriptionPlan }

    override fun toString(): String = "VlessProfile([redacted])"
}
