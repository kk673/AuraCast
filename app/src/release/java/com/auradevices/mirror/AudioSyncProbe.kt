@file:Suppress("UNUSED_PARAMETER")

package com.auradevices.mirror

import android.view.View
import java.nio.ByteBuffer

internal fun stopAudioSyncProbe(video: View) = Unit
internal fun activeAudioSyncProbe(): AudioSyncProbe? = null

internal class AudioSyncProbe {
    fun androidAudioReceived(mediaUs: Long) = Unit
    fun androidVideoReceived(mediaUs: Long) = Unit
    fun androidVideoRendered(mediaUs: Long, renderedNs: Long) = Unit
    fun androidVideoSubmitted(mediaUs: Long, targetNs: Long?) = Unit
    fun findBeep(stream: Any, pcm: ByteBuffer, rate: Int, frameBytes: Int, encoding: Int, firstFrame: Long): Long? = null
    fun queueBeep(frame: Long, bufferUs: Long, withinBufferUs: Long, decodedNs: Long) = Unit
    fun observeAudioPosition(stream: Any, rate: Int, frame: Long, timestampNs: Long) = Unit
    fun resetAudio(stream: Any) = Unit
}
