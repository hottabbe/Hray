package dev.xrayvpn.ui

import dev.xrayvpn.ProfileGroup
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.storage.SavedSubscription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionNavigationTest {
    private val profile = VlessProfile("id", "Node", "node.example", 443, "", "tls", "cover.example", "", "", "", "")
    private fun group(id: String, local: Boolean = false, empty: Boolean = false) = ProfileGroup(
        SavedSubscription(id, if (local) "" else "https://sub.example", ""),
        if (empty) emptyList() else listOf(profile),
    )

    @Test fun swipesFollowSheetOrderInBothDirectionsAndSkipUnavailableGroups() {
        val groups = listOf(group("a"), group("empty", empty = true), group("b", local = true), group("c"))
        assertEquals(groups[2], adjacentSubscription(groups, "a", 1))
        assertEquals(groups[0], adjacentSubscription(groups, "b", -1))
        assertEquals(groups[3], adjacentSubscription(groups, "a", -1))
        assertEquals(groups[0], adjacentSubscription(groups, "c", 1))
    }

    @Test fun noSwitchAfterRemovalOrWithoutAnotherSelectableGroup() {
        val groups = listOf(group("a"), group("empty", empty = true))
        assertNull(adjacentSubscription(groups, "a", -1))
        assertNull(adjacentSubscription(groups, "removed", 1))
        assertNull(adjacentSubscription(emptyList(), "a", 1))
    }
}
