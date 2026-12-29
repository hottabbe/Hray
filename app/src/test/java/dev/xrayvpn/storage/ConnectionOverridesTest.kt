package dev.xrayvpn.storage

import dev.xrayvpn.profiles.ChimeraTrafficProfile
import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.vpn.CoreTrafficOptions
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.XrayConnectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionOverridesTest {
    private val global = TrafficSettings(core = CoreTrafficOptions(sniffing = true, tcpKeepAliveIdle = 60))

    @Test fun serverCanUseImportedChimeraPresetOrForceStandardOverSubscription() {
        fun traffic(preset: ChimeraTrafficProfile?) = global.copy(advanced = XrayAdvancedOptions(chimeraTrafficProfile = preset))
        val subscription = traffic(ChimeraTrafficProfile.MAX_CHAT)
        val refreshed = traffic(ChimeraTrafficProfile.MAX_FEED)
        for (preset in listOf(null, ChimeraTrafficProfile.STANDARD)) {
            val diff = ConnectionOverrides.between(subscription, traffic(preset))
            val restored = ConnectionOverrides(diff.applyTo(TrafficSettings()), diff.fields)
            assertEquals(traffic(preset), restored.applyTo(refreshed))
        }
        assertEquals(refreshed, ConnectionOverrides.between(subscription, subscription).applyTo(refreshed))
    }

    @Test fun changingOneServerFieldDoesNotPinTheOtherSubscriptionDefaults() {
        val group = global.copy(
            advanced = XrayAdvancedOptions(tlsFingerprint = "firefox", policy = XrayConnectionPolicy(handshake = 7)),
        )
        val node = group.copy(advanced = group.advanced.copy(policy = group.advanced.policy.copy(connectionIdle = 300)))
        val overrides = ConnectionOverrides.between(group, node)
        val next = group.copy(
            core = group.core.copy(tcpUserTimeoutMs = 9000),
            advanced = group.advanced.copy(tlsFingerprint = "chrome", policy = XrayConnectionPolicy(handshake = 15)),
        )
        val result = overrides.applyTo(next)
        assertEquals(300, result.advanced.policy.connectionIdle)
        assertEquals(15, result.advanced.policy.handshake)
        assertEquals("chrome", result.advanced.tlsFingerprint)
        assertEquals(9000, result.core.tcpUserTimeoutMs)
        assertEquals(next, ConnectionOverrides.between(next, next).applyTo(next))
    }

    @Test fun explicitZeroFalseAndEmptyValuesCanOverrideTheirParentsAfterStorage() {
        val base = global.copy(advanced = XrayAdvancedOptions(tlsFingerprint = "chrome"))
        val local = base.copy(
            core = base.core.copy(sniffing = false, tcpKeepAliveIdle = 0),
            advanced = XrayAdvancedOptions(xhttp = XhttpSettings(mode = "stream-up")),
        )
        val changes = ConnectionOverrides.between(base, local)
        val stored = changes.applyTo(TrafficSettings())
        val restored = ConnectionOverrides(stored, changes.fields)
        assertEquals(local, restored.applyTo(base))
        assertTrue(ConnectionOverrides.between(base, base).fields.isEmpty())
    }

    @Test fun editingGrpcKeepaliveDoesNotPersistOrFreezeTheProvidersAuthorityOrService() {
        val imported = GrpcSettings("provider", "node.example:443", multiMode = true, idleTimeout = 30)
        val parent = global.withGrpcDefaults(imported)
        val edited = parent.copy(advanced = parent.advanced.copy(grpcOverride = true, grpc = imported.copy(idleTimeout = 0)))
        val overrides = ConnectionOverrides.between(parent, edited)
        val stored = overrides.applyTo(TrafficSettings())
        assertEquals(GrpcSettings(), stored.advanced.grpc)
        val refreshed = imported.copy(serviceName = "updated", authority = "new.example", idleTimeout = 50)
        val restored = ConnectionOverrides(stored, overrides.fields).applyTo(global.withGrpcDefaults(refreshed))
        assertEquals(refreshed.copy(idleTimeout = 0), restored.advanced.grpcFor(refreshed, primary = true))
        assertEquals(refreshed, restored.advanced.grpcFor(refreshed, primary = false))
    }

    @Test fun legacyGrpcIsAFullReplacementButResetRestoresProviderAndGroupDefaults() {
        val imported = GrpcSettings("provider", "node.example", multiMode = true)
        val shared = global.copy(advanced = global.advanced.copy(tlsFingerprint = "firefox"))
        val parent = shared.withGrpcDefaults(imported)
        val old = ConnectionOverrides.legacy(XrayAdvancedOptions(grpcOverride = true, grpc = GrpcSettings("custom")))
        val result = old.applyTo(parent)
        assertEquals(GrpcSettings("custom"), result.advanced.grpcFor(imported, primary = true))
        assertEquals("firefox", result.advanced.tlsFingerprint)
        val reset = ConnectionOverrides.between(parent, parent).applyTo(parent)
        assertEquals(imported, reset.advanced.grpcFor(imported, primary = true))
        assertEquals(shared.advanced.policy, reset.advanced.policy)
    }

    @Test fun switchUsesGlobalTunAndPairedKeepaliveButNeverOtherSubscriptionsOverrides() {
        val groupA = global.copy(core = global.core.copy(tcpKeepAliveIdle = -1, tcpKeepAliveInterval = -1))
        val overrides = ConnectionOverrides.between(global, groupA)
        val nextGlobal = global.copy(
            core = global.core.copy(tcpKeepAliveInterval = 30, fastDialBudget = true),
            vpn = global.vpn.copy(mtu = 1600),
        )
        val a = overrides.applyTo(nextGlobal)
        a.core.validate()
        assertEquals(-1, a.core.tcpKeepAliveInterval)
        assertEquals(1600, a.vpn.mtu)
        assertTrue(a.core.fastDialBudget)
        val b = ConnectionOverrides.between(global, global).applyTo(nextGlobal)
        assertEquals(30, b.core.tcpKeepAliveInterval)
        assertEquals(60, b.core.tcpKeepAliveIdle)
    }
}
