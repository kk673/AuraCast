package com.auradevices.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraCastIdentityTest {
    @Test
    fun discoveryCodeIsStableAndUsesFourAsciiCharacters() {
        val code = AuraCastIdentity.codeFor("receiver-a")
        assertTrue(code.matches(Regex("[A-Z0-9]{4}")))
        assertEquals(code, AuraCastIdentity.codeFor("receiver-a"))
        assertNotEquals(code, AuraCastIdentity.codeFor("receiver-b"))
    }
}
