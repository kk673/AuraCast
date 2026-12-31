package com.auradevices.wire

import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal class ShortPairing(private val nowMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }) {
    class Window(val code: String, val expiresAt: Long, var triesLeft: Int)

    private val random = SecureRandom()
    private var window: Window? = null

    @Synchronized
    fun open(): String {
        val code = buildString(CODE_LENGTH) {
            repeat(CODE_LENGTH) { append("0123456789ABCDEF"[random.nextInt(16)]) }
        }
        window = Window(code, nowMs() + LIFETIME_MS, MAX_ATTEMPTS)
        return code
    }

    @Synchronized
    fun currentCode(): String? = active()?.takeIf { it.triesLeft > 0 }?.code

    @Synchronized
    fun begin(): Window? = active()?.takeIf { it.triesLeft > 0 }?.also { it.triesLeft-- }

    @Synchronized
    fun complete(attempt: Window): Boolean {
        if (active() !== attempt) return false
        window = null
        return true
    }

    @Synchronized
    fun close() {
        window = null
    }

    private fun active(): Window? = window?.takeIf { nowMs() < it.expiresAt }

    companion object {
        const val CODE_LENGTH = 8
        const val LIFETIME_MS = 120_000L
        const val MAX_ATTEMPTS = 5
    }
}
