package com.auradevices.mirror

import java.net.Inet4Address

internal data class WifiMirrorEndpoint<T>(
    val network: T,
    val address: Inet4Address,
    val onGatewaySubnet: Boolean,
)

internal fun <T> selectWifiMirrorEndpoint(
    candidates: List<WifiMirrorEndpoint<T>>,
    primaryWifiIp: Int?,
    currentNetwork: T?,
    currentAddress: Inet4Address?,
): WifiMirrorEndpoint<T>? {
    // WifiInfo encodes the IPv4 address as a little-endian integer.
    val primaryAddress = primaryWifiIp?.takeIf { it != 0 }?.let { ip ->
        ByteArray(4) { index -> (ip ushr (index * Byte.SIZE_BITS)).toByte() }
    }
    val preferred = candidates.filter { primaryAddress?.contentEquals(it.address.address) == true }
        .ifEmpty { candidates.filter { it.onGatewaySubnet } }
        .ifEmpty { candidates }
    return preferred.firstOrNull { it.network == currentNetwork && it.address == currentAddress }
        ?: preferred.firstOrNull()
}
