package com.auradevices.mirror

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal object AuraCastIdentity {
    const val BRAND = "AuraCast"
    private const val CODE_SPACE = 36L * 36 * 36 * 36

    @SuppressLint("HardwareIds")
    fun displayName(context: Context): String {
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        return "${BRAND}_${codeFor(id?.takeIf(String::isNotBlank) ?: airPlayDeviceId(context))}"
    }

    fun codeFor(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$BRAND discovery:$seed".toByteArray(Charsets.UTF_8))
        var prefix = 0L
        for (index in 0 until 4) prefix = (prefix shl 8) or (digest[index].toLong() and 0xffL)
        return (prefix % CODE_SPACE).toString(36).uppercase(Locale.ROOT).padStart(4, '0')
    }

    @Synchronized
    fun airPlayDeviceId(context: Context): String {
        val preferences = context.getSharedPreferences("airplay", Context.MODE_PRIVATE)
        return preferences.getString("deviceId", null) ?: run {
            val bytes = UUID.randomUUID().toString().replace("-", "").take(10).chunked(2)
            (listOf("02") + bytes).joinToString(":").uppercase(Locale.ROOT).also {
                preferences.edit().putString("deviceId", it).apply()
            }
        }
    }
}
