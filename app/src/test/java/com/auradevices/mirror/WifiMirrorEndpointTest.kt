package com.auradevices.mirror

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiMirrorEndpointTest {
    @Test
    fun prefersThePrimaryWifiAddressOverAnEarlierAddressOnTheSameLink() {
        val other = endpoint("wifi", "10.0.0.50", true)
        val primary = endpoint("wifi", "192.168.0.240", true)
        val wifiInfoIp = 0xF000A8C0.toInt()
        assertEquals(primary, selectWifiMirrorEndpoint(listOf(other, primary), wifiInfoIp,
            other.network, other.address))
    }

    @Test
    fun prefersAnAddressOnTheRoutersSubnetWhenPrimaryWifiIsUnavailable() {
        val local = endpoint("local", "192.168.0.50", false)
        val routed = endpoint("wifi", "10.0.0.50", true)
        assertEquals(routed, selectWifiMirrorEndpoint(listOf(local, routed), 0, local.network, local.address))
    }

    @Test
    fun keepsTheCurrentAddressUntilTheLinkLosesIt() {
        val first = endpoint("one", "192.168.0.50", false)
        val current = endpoint("two", "10.0.0.50", false)
        assertEquals(current, selectWifiMirrorEndpoint(listOf(first, current), null, current.network, current.address))
        assertEquals(first, selectWifiMirrorEndpoint(listOf(first), null, current.network, current.address))
        assertNull(selectWifiMirrorEndpoint(emptyList(), null, current.network, current.address))
    }

    private fun endpoint(network: String, address: String, routed: Boolean): WifiMirrorEndpoint<String> =
        WifiMirrorEndpoint(network, InetAddress.getByName(address) as Inet4Address, routed)
}
