package com.auradevices.wire

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortPairingTest {
    @Test
    fun aSuccessfulCodeIsConsumed() {
        val pairing = ShortPairing { 100L }
        assertNull(pairing.begin())
        val code = pairing.open()
        assertTrue(code.matches(Regex("[A-F0-9]{8}")))
        val attempt = checkNotNull(pairing.begin())
        assertEquals(code, attempt.code)
        assertTrue(pairing.complete(attempt))
        assertNull(pairing.begin())
        assertFalse(pairing.complete(attempt))
    }

    @Test
    fun anAttemptCannotCompleteAfterExpiryOrRotation() {
        var time = 0L
        val pairing = ShortPairing { time }
        pairing.open()
        val first = checkNotNull(pairing.begin())
        time += ShortPairing.LIFETIME_MS
        assertFalse(pairing.complete(first))
        assertNull(pairing.currentCode())
        pairing.open()
        val second = checkNotNull(pairing.begin())
        pairing.open()
        assertFalse(pairing.complete(second))
        assertNotNull(pairing.currentCode())
    }

    @Test
    fun attemptsAreLimitedUntilTheReceiverOpensAnotherCode() {
        val pairing = ShortPairing { 100L }
        pairing.open()
        repeat(ShortPairing.MAX_ATTEMPTS) { assertNotNull(pairing.begin()) }
        assertNull(pairing.begin())
        assertNull(pairing.currentCode())
        pairing.open()
        assertNotNull(pairing.begin())
        pairing.close()
        assertNull(pairing.begin())
    }
}
