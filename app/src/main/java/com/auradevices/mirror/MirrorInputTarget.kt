package com.auradevices.mirror

internal fun isIpadBinding(key: String) = key == "device:ios" || key.startsWith("device:ios:")

internal fun inputBoundToOtherPlatform(bindings: Map<String, *>, address: String, airPlay: Boolean): Boolean =
    bindings.any { (key, value) ->
        if (value != address) return@any false
        when {
            key.startsWith("ipad-bond:ios:") -> !airPlay
            key.startsWith("device:") && key != "device:ios" -> isIpadBinding(key) != airPlay
            else -> false
        }
    }

internal fun <Device> matchingMirrorInput(
    devices: List<Device>,
    savedAddress: String?,
    senderName: String?,
    savedDeviceStillPaired: Boolean,
    addressOf: (Device) -> String,
    nameOf: (Device) -> String?,
): Device? {
    if (savedAddress != null) {
        val saved = devices.firstOrNull { addressOf(it) == savedAddress }
        if (saved != null || savedDeviceStillPaired) return saved
    }
    val name = senderName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return devices.singleOrNull { name.equals(nameOf(it)?.trim(), ignoreCase = true) }
}

internal fun <Device> uniqueUnnamedHidAlias(
    devices: List<Device>,
    addressOf: (Device) -> String,
    nameOf: (Device) -> String?,
): Device? = devices.singleOrNull {
    val addressPrefix = addressOf(it).substringBefore(':').toIntOrNull(16)
    nameOf(it).isNullOrBlank() && addressPrefix != null && addressPrefix in 0x40..0x7F
}
