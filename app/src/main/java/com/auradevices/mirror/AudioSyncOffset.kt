package com.auradevices.mirror

internal object AudioSyncOffset {
    const val MAX_MS = 500
    const val STEP_MS = 25

    fun audioDelayMs(offsetMs: Int): Int = offsetMs.coerceIn(0, MAX_MS)

    fun snapSliderToZero(offsetMs: Int): Int = if (offsetMs in -STEP_MS..STEP_MS) 0 else offsetMs

    fun hasRecentSound(nowNs: Long, lastAudibleNs: Long?): Boolean =
        lastAudibleNs != null && nowNs - lastAudibleNs in 0L..1_200_000_000L

    fun unbiasedVideoTimeNs(audioTimeNs: Long, appliedAudioDelayMs: Int): Long =
        audioTimeNs - audioDelayMs(appliedAudioDelayMs) * 1_000_000L

    fun videoTimeNs(nowNs: Long, automaticNs: Long?, offsetMs: Int): Long? {
        val videoDelayMs = -offsetMs.coerceIn(-MAX_MS, 0)
        return if (videoDelayMs == 0) automaticNs
        else maxOf(nowNs, automaticNs ?: nowNs) + videoDelayMs * 1_000_000L
    }
}
