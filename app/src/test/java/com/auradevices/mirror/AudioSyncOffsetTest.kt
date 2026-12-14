package com.auradevices.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSyncOffsetTest {
    private val nowNs = 1_000_000_000L

    @Test fun audioDelayDoesNotAlsoDelayAutomaticallySynchronizedVideo() {
        val videoWithoutAdjustment = nowNs + 40_000_000L
        val offsetMs = 125
        val targetFromDelayedAudio = videoWithoutAdjustment + 125_000_000L
        val nominal = AudioSyncOffset.unbiasedVideoTimeNs(targetFromDelayedAudio, offsetMs)
        assertEquals(125, AudioSyncOffset.audioDelayMs(offsetMs))
        assertEquals(videoWithoutAdjustment, nominal)
        assertEquals(videoWithoutAdjustment, checkNotNull(AudioSyncOffset.videoTimeNs(nowNs, nominal, offsetMs)))
    }

    @Test fun videoDelayWorksWithOrWithoutTheAutomaticClock() {
        val target = nowNs + 20_000_000L
        assertEquals(0, AudioSyncOffset.audioDelayMs(-75))
        assertEquals(target + 75_000_000L, checkNotNull(AudioSyncOffset.videoTimeNs(nowNs, target, -75)))
        assertEquals(nowNs + 75_000_000L, checkNotNull(AudioSyncOffset.videoTimeNs(nowNs, null, -75)))
        assertEquals(nowNs + 75_000_000L, checkNotNull(AudioSyncOffset.videoTimeNs(nowNs, nowNs - 10, -75)))
        assertNull(AudioSyncOffset.videoTimeNs(nowNs, null, 0))
    }

    @Test fun sliderSnapsWithinOneStepOfZero() {
        assertEquals(0, AudioSyncOffset.snapSliderToZero(-25))
        assertEquals(0, AudioSyncOffset.snapSliderToZero(0))
        assertEquals(0, AudioSyncOffset.snapSliderToZero(25))
        assertEquals(-50, AudioSyncOffset.snapSliderToZero(-50))
        assertEquals(50, AudioSyncOffset.snapSliderToZero(50))
    }

    @Test fun manualAdjustmentIsLimitedToHalfASecondInEitherDirection() {
        assertEquals(500, AudioSyncOffset.audioDelayMs(600))
        assertEquals(nowNs + 500_000_000L, AudioSyncOffset.videoTimeNs(nowNs, null, -600))
    }

    @Test fun silentVideoUsesNoAutomaticAudioClockAfterTheGracePeriod() {
        assertFalse(AudioSyncOffset.hasRecentSound(nowNs, null))
        assertTrue(AudioSyncOffset.hasRecentSound(nowNs, nowNs))
        assertTrue(AudioSyncOffset.hasRecentSound(nowNs + 1_200_000_000L, nowNs))
        assertFalse(AudioSyncOffset.hasRecentSound(nowNs + 1_200_000_001L, nowNs))
    }
}
