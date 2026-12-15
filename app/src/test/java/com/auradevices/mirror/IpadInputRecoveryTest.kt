package com.auradevices.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IpadInputRecoveryTest {
    @Test fun partialInputsRefreshBeforeReopeningTheLinkOnlyOnce() {
        val recovery = IpadInputRecovery()
        assertNull(recovery.linked("ipad", ready = false, now = 1_000, hostConnected = true))
        assertEquals(4_000L, recovery.nextCheck)
        assertEquals(IpadInputRecovery.Action.REFRESH_SERVICES, recovery.linked("ipad", ready = false, now = 5_000, hostConnected = true))
        assertEquals(13_000L, recovery.nextCheck)
        assertNull(recovery.linked("ipad", ready = false, now = 12_999, hostConnected = true))
        assertEquals(IpadInputRecovery.Action.REOPEN_LINK, recovery.linked("ipad", ready = false, now = 13_000, hostConnected = true))
        assertNull(recovery.unlinked(13_100))
        assertEquals(21_000L, recovery.nextCheck)
        assertNull(recovery.linked("ipad", ready = false, now = 14_000, hostConnected = true))
        assertNull(recovery.linked("ipad", ready = false, now = 17_000, hostConnected = true))
        assertNull(recovery.nextCheck)
        assertNull(recovery.linked("ipad", ready = true, now = 18_000, hostConnected = true))
        assertNull(recovery.nextCheck)
        assertNull(recovery.linked("ipad", ready = false, now = 19_000, hostConnected = true))
        assertEquals(IpadInputRecovery.Action.REFRESH_SERVICES, recovery.linked("ipad", ready = false, now = 22_000, hostConnected = true))
    }

    @Test fun aLinkWithoutAHidHostRetriesSooner() {
        val recovery = IpadInputRecovery()
        assertNull(recovery.linked("ipad", ready = false, now = 1_000, hostConnected = false))
        assertEquals(2_000L, recovery.nextCheck)
        assertEquals(
            IpadInputRecovery.Action.REFRESH_SERVICES,
            recovery.linked("ipad", ready = false, now = 2_000, hostConnected = false),
        )
        assertEquals(5_000L, recovery.nextCheck)
        assertEquals(
            IpadInputRecovery.Action.REOPEN_LINK,
            recovery.linked("ipad", ready = false, now = 5_000, hostConnected = false),
        )
    }

    @Test fun aNewHidHostGetsTimeToSubscribe() {
        val recovery = IpadInputRecovery()
        assertNull(recovery.linked("ipad", ready = false, now = 1_000, hostConnected = false))
        assertEquals(
            IpadInputRecovery.Action.REFRESH_SERVICES,
            recovery.linked("ipad", ready = false, now = 2_000, hostConnected = false),
        )
        assertNull(recovery.linked("ipad", ready = false, now = 5_000, hostConnected = true))
        assertEquals(10_000L, recovery.nextCheck)
        assertNull(recovery.linked("ipad", ready = true, now = 7_000, hostConnected = true))
        assertNull(recovery.nextCheck)
    }

    @Test fun releasingAnIncompleteLinkLetsTheHostReconnectBeforeAnotherActiveAttempt() {
        val recovery = IpadInputRecovery()
        assertNull(recovery.linked("ipad", ready = false, now = 1_000, hostConnected = false))
        assertEquals(
            IpadInputRecovery.Action.REFRESH_SERVICES,
            recovery.linked("ipad", ready = false, now = 2_000, hostConnected = false),
        )
        assertEquals(
            IpadInputRecovery.Action.REOPEN_LINK,
            recovery.linked("ipad", ready = false, now = 5_000, hostConnected = false),
        )
        assertNull(recovery.unlinked(12_999))
        assertEquals(13_000L, recovery.nextCheck)
        assertEquals(IpadInputRecovery.Search.RESTART_ADVERTISING, recovery.unlinked(13_000))
    }

    @Test fun absenceBacksOffAndStillChecksAfterFiveMinutes() {
        val recovery = IpadInputRecovery()
        assertEquals(IpadInputRecovery.Search.RESTART_ADVERTISING, recovery.unlinked(0))
        assertNull(recovery.unlinked(1_500))
        assertEquals(2_000L, recovery.nextCheck)
        assertEquals(IpadInputRecovery.Search.REFRESH_ADVERTISING, recovery.unlinked(2_000))
        assertEquals(6_000L, recovery.nextCheck)
        assertEquals(IpadInputRecovery.Search.REFRESH_ADVERTISING, recovery.unlinked(300_000))
        assertEquals(308_000L, recovery.nextCheck)
        assertNull(recovery.linked("iphone", ready = false, now = 301_000, hostConnected = true))
        assertEquals(304_000L, recovery.nextCheck)
    }
}
