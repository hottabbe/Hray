package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AppRoutingTest {
    private val own = "dev.xrayvpn"
    private val selected = "dev.example.chat"
    private val unavailable = "dev.example.missing"

    @Test
    fun allModeIgnoresSavedSelection() {
        val settings = AppRoutingSettings(AppRoutingMode.ALL, setOf(selected))
        applyAppRouting(settings, own, { error("Unexpected allow") }, { error("Unexpected disallow") })
    }

    @Test
    fun includeAddsOwnPackageFirstAndSkipsMissingApplications() {
        val allowed = mutableListOf<String>()
        val settings = AppRoutingSettings(AppRoutingMode.INCLUDE, setOf(unavailable, selected, own))

        applyAppRouting(settings, own, {
            it != unavailable && allowed.add(it)
        }, { error("Unexpected disallow") })

        assertEquals(listOf(own, selected), allowed)
    }

    @Test
    fun includeWithoutAnyAvailableSelectionNeverBecomesAllApps() {
        for (selection in listOf(emptySet(), setOf(unavailable))) {
            val allowed = mutableListOf<String>()
            val settings = AppRoutingSettings(AppRoutingMode.INCLUDE, selection)
            applyAppRouting(settings, own, {
                it != unavailable && allowed.add(it)
            }, { error("Unexpected disallow") })

            assertEquals(listOf(own), allowed)
        }
    }

    @Test
    fun includeFailsIfOwnPackageCannotBeAdded() {
        val settings = AppRoutingSettings(AppRoutingMode.INCLUDE, setOf(selected))
        assertThrows(IllegalStateException::class.java) {
            applyAppRouting(settings, own, {
                assertEquals(own, it)
                false
            }, { error("Unexpected disallow") })
        }
    }

    @Test
    fun proxyModeKeepsHrayInsideTheTunnelAndDisallowsOnlyTheProxy() {
        val disallowed = mutableListOf<String>()
        val settings = AppRoutingSettings(AppRoutingMode.ALL, setOf(selected))
        applyAppRouting(settings, own, { error("Unexpected allow") }, { disallowed.add(it) }, "byedpi")

        assertEquals(listOf("byedpi"), disallowed)
    }

    @Test
    fun proxyModeNeverPutsTheProxyIntoAnAllowlist() {
        val allowed = mutableListOf<String>()
        val settings = AppRoutingSettings(AppRoutingMode.INCLUDE, setOf(own, "byedpi", selected))
        applyAppRouting(settings, own, { it != unavailable && allowed.add(it) }, { error("Unexpected disallow") }, "byedpi")

        assertEquals(listOf(own, selected), allowed)
    }

    @Test
    fun proxyModeExcludesTheProxyEvenIfItWasSelected() {
        val disallowed = mutableListOf<String>()
        val settings = AppRoutingSettings(AppRoutingMode.EXCLUDE, setOf(own, "byedpi", selected))
        applyAppRouting(settings, own, { error("Unexpected allow") }, { disallowed.add(it) }, "byedpi")

        assertEquals(listOf(selected, "byedpi"), disallowed)
    }

    @Test
    fun excludeDoesNotDisallowOwnPackageAndSkipsMissingApplications() {
        val disallowed = mutableListOf<String>()
        val settings = AppRoutingSettings(AppRoutingMode.EXCLUDE, setOf(own, unavailable, selected))

        applyAppRouting(settings, own, { error("Unexpected allow") }, {
            it != unavailable && disallowed.add(it)
        })

        assertEquals(listOf(selected), disallowed)
    }
}
