package com.auradevices.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorInputTargetTest {
    private data class Peer(val address: String, val name: String?)

    private val fold = Peer("fold", "Galaxy Z Fold7")
    private val ipad = Peer("ipad", "My iPad")

    @Test fun unrelatedConnectedPhoneIsNotUsed() {
        assertNull(match(listOf(fold), "My iPad"))
        assertNull(match(listOf(fold), null))
        assertEquals(ipad, match(listOf(fold, ipad), "My iPad"))
    }

    @Test fun ambiguousNameWaitsForAUniqueMatch() {
        assertNull(match(listOf(ipad, Peer("second", "My iPad")), "My iPad"))
    }

    @Test fun keepsSavedDeviceWhenItIsRenamedOrTemporarilyDisconnected() {
        val renamed = ipad.copy(name = "Tablet")
        assertEquals(renamed, match(listOf(fold, renamed), "My iPad", saved = ipad.address, paired = true))
        assertNull(match(listOf(Peer("second", "My iPad")), "My iPad", saved = ipad.address, paired = true))
    }

    @Test fun replacesRemovedBondWithNewMatchingDevice() {
        val repaired = ipad.copy(address = "new-bond")
        assertEquals(repaired, match(listOf(fold, repaired), "My iPad", saved = ipad.address))
    }

    @Test fun uniquePrivateHidAddressCanMatchAnUnnamedEndpoint() {
        val alias = Peer("47:00:00:00:00:01", null)
        assertEquals(alias, uniqueUnnamedHidAlias(listOf(fold, ipad, alias), Peer::address, Peer::name))
        val other = Peer("53:00:00:00:00:02", null)
        assertNull(uniqueUnnamedHidAlias(listOf(alias, other), Peer::address, Peer::name))
        assertNull(uniqueUnnamedHidAlias(listOf(alias.copy(address = "C1:00:00:00:00:01")), Peer::address, Peer::name))
    }

    @Test fun ipadReconnectPrefersItsRememberedBondAfterRename() {
        val renamed = ipad.copy(name = "Renamed iPad")
        val sameName = ipad.copy(address = "other-bond")
        val devices = listOf(sameName, renamed, fold)
        assertEquals(renamed, matchingIpadBond(devices, ipad.address, "old-hid", ipad.name, Peer::address, Peer::name))
        assertEquals(renamed, matchingIpadBond(devices, null, ipad.address, null, Peer::address, Peer::name))
    }

    @Test fun ipadReconnectUsesUniqueNameAfterOldBondIsRemoved() {
        val repaired = ipad.copy(address = "new-bond")
        val ambiguous = repaired.copy(address = "another-bond")
        assertEquals(repaired, matchingIpadBond(listOf(fold, repaired), ipad.address, "old-hid", ipad.name, Peer::address, Peer::name))
        assertNull(matchingIpadBond(listOf(repaired, ambiguous), ipad.address, "old-hid", ipad.name, Peer::address, Peer::name))
    }

    @Test fun ipadCannotClaimAnEndpointOrBondAlreadyBoundToAnotherAppleSource() {
        val bindings = mapOf(
            "device:ios" to "old-version",
            "device:ios:ipad" to "ipad-hid",
            "ipad-bond:ios:ipad" to ipad.address,
        )
        for (address in listOf("ipad-hid", ipad.address)) {
            assertTrue(inputBoundToAnotherIpad(bindings, address, "ios:iphone"))
            assertFalse(inputBoundToAnotherIpad(bindings, address, "ios:ipad"))
        }
        assertFalse(inputBoundToAnotherIpad(bindings, "old-version", "ios:iphone"))
    }

    @Test fun neitherPlatformCanReclaimItsOldConnectionOnTheOtherPlatformScreen() {
        val bindings = mapOf(
            "device:fold-source" to fold.address,
            "device:ios:ipad-source" to "ipad-hid",
            "ipad-bond:ios:ipad-source" to ipad.address,
        )
        assertTrue(inputBoundToOtherPlatform(bindings, fold.address, airPlay = true))
        assertFalse(inputBoundToOtherPlatform(bindings, fold.address, airPlay = false))
        for (address in listOf("ipad-hid", ipad.address)) {
            assertTrue(inputBoundToOtherPlatform(bindings, address, airPlay = false))
            assertFalse(inputBoundToOtherPlatform(bindings, address, airPlay = true))
        }
        assertFalse(inputBoundToOtherPlatform(bindings, "new-device", airPlay = true))
        assertFalse(inputBoundToOtherPlatform(bindings, "new-device", airPlay = false))
    }

    private fun match(devices: List<Peer>, name: String?, saved: String? = null, paired: Boolean = false) =
        matchingMirrorInput(devices, saved, name, paired, Peer::address, Peer::name)
}
