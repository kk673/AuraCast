package com.auradevices.sender

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Size
import com.auradevices.wire.VideoWire

internal class ScreenStreamQuality(context: Context, receiverId: String, initial: VideoWire.Quality?) {
    data class Mode(val size: Size, val fps: Int, val bitrate: Int, val codecName: String? = null)
    data class Change(val resize: Boolean = false, val bitrateChanged: Boolean = false)

    private val preferences = context.getSharedPreferences("mirror-video-quality", Context.MODE_PRIVATE)
    private val preference = "stable-$receiverId"
    private val levels = listOf(50, VideoWire.defaultQuality.percent, 100)
    private var autoPercent = preferences.getInt(preference, VideoWire.defaultQuality.percent)
        .takeIf { it in levels } ?: VideoWire.defaultQuality.percent
    private var selection = initial
    private var lastSampleMs = 0L
    private var overloadedSamples = 0
    private var stableSamples = 0
    private var receiverOverdue = false
    var reducedBitrate = false
        private set

    private val encoders by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.asSequence()
            .filter { it.isEncoder && it.isHardwareAccelerated && MIME in it.supportedTypes }
            .mapNotNull { info ->
                val capabilities = info.getCapabilitiesForType(MIME)
                val video = capabilities.videoCapabilities ?: return@mapNotNull null
                if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in capabilities.colorFormats) {
                    info.name to video
                } else null
            }.toList()
    }

    fun mode(source: Size): Mode {
        val quality = selection ?: return legacyMode(source)
        val requested = if (quality.percent == 0) autoPercent else quality.percent
        val percentages = listOf(requested) + levels.asReversed().filter { it < requested }
        for (fps in listOf(quality.fps, 30).distinct()) {
            for (percent in percentages) {
                for ((name, caps) in encoders) {
                    val size = scaled(source, percent / 100f, caps.widthAlignment, caps.heightAlignment)
                    if (!caps.areSizeAndRateSupported(size.width, size.height, fps.toDouble())) continue
                    val bitrate = (size.width.toLong() * size.height * fps / 12)
                        .coerceIn(1_500_000L, 15_000_000L).toInt()
                        .coerceIn(caps.bitrateRange.lower, caps.bitrateRange.upper)
                    return Mode(size, fps, bitrate, name)
                }
            }
        }
        return legacyMode(source)
    }

    fun update(
        nowMs: Long,
        request: VideoWire.Quality?,
        feedback: VideoWire.VideoFeedback?,
        senderOverdue: Boolean,
    ): Change {
        if (request != null && request != selection) {
            selection = request
            receiverOverdue = false
            overloadedSamples = 0
            stableSamples = 0
            lastSampleMs = nowMs
            val wasReduced = reducedBitrate
            reducedBitrate = false
            return Change(resize = true, bitrateChanged = wasReduced)
        }
        if (selection?.percent != 0) return Change()
        receiverOverdue = receiverOverdue || feedback?.overdue == true
        if (nowMs - lastSampleMs < 1_000L) return Change()
        lastSampleMs = nowMs
        val overloaded = senderOverdue || receiverOverdue
        receiverOverdue = false
        if (overloaded) {
            stableSamples = 0
            overloadedSamples++
            if (!reducedBitrate) {
                reducedBitrate = true
                return Change(bitrateChanged = true)
            }
            val next = levels.getOrNull(levels.indexOf(autoPercent) - 1)
            if (overloadedSamples >= 3 && next != null) {
                autoPercent = next
                overloadedSamples = 0
                reducedBitrate = false
                return Change(resize = true, bitrateChanged = true)
            }
        } else {
            overloadedSamples = 0
            stableSamples++
            if (stableSamples == 8) preferences.edit().putInt(preference, autoPercent).apply()
            if (stableSamples < 20) return Change()
            if (reducedBitrate) {
                reducedBitrate = false
                stableSamples = 0
                return Change(bitrateChanged = true)
            }
            val next = levels.getOrNull(levels.indexOf(autoPercent) + 1) ?: return Change()
            autoPercent = next
            stableSamples = 0
            return Change(resize = true)
        }
        return Change()
    }

    private fun legacyMode(source: Size): Mode {
        val scale = minOf(1f, 1280f / maxOf(source.width, source.height))
        return Mode(scaled(source, scale, 16, 16), 30, 3_000_000)
    }

    private fun scaled(source: Size, scale: Float, xAlignment: Int, yAlignment: Int): Size {
        val bounded = minOf(scale, 4096f / maxOf(source.width, source.height))
        fun align(value: Int, alignment: Int): Int {
            val step = maxOf(2, alignment)
            return (value * bounded / step).toInt().times(step).coerceAtLeast(step)
        }
        return Size(align(source.width, xAlignment), align(source.height, yAlignment))
    }

    private companion object { const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC }
}
