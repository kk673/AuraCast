package com.auradevices.mirror

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import com.auradevices.wire.MirrorLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** An absent AAC config identifies a stream of signed 16-bit PCM frames. */
internal data class MirrorAudioFormat(val rate: Int, val channels: Int, val aacConfig: ByteArray?)

internal class MirrorAudioPlayback(
    context: Context,
    private val syncVideoWhileAudible: Boolean = false,
    private val report: (String) -> Unit,
) : AutoCloseable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    @Volatile private var stream: Stream? = null
    private var closed = false
    @Volatile private var muted = false
    @Volatile private var volume = 1f
    @Volatile private var syncOffsetMs = 0
    @Volatile private var clock: Clock? = null
    private var lastClockReportNs = 0L
    private var lastVideoSoundActive: Boolean? = null

    @Synchronized
    fun start(format: MirrorAudioFormat) {
        if (closed) return
        reset()
        val next = Stream(format)
        stream = next
        active.getAndSet(next)?.thread?.interrupt()
        report("소리 수신 대기 중")
        next.thread.start()
    }

    @Synchronized
    fun submit(data: ByteArray, offset: Int, length: Int, timestampUs: Long) {
        if (length !in 1..8192 || offset < 0 || offset > data.size - length) return
        stream?.offer(Frame(data.copyOfRange(offset, offset + length), timestampUs, SystemClock.elapsedRealtime()))
    }

    fun mute(muted: Boolean) { this.muted = muted }
    fun setVolume(linear: Double) { volume = linear.coerceIn(0.0, 1.0).toFloat() }
    fun setSyncOffset(valueMs: Int) { syncOffsetMs = valueMs.coerceIn(-AudioSyncOffset.MAX_MS, AudioSyncOffset.MAX_MS) }

    fun automaticVideoTimeNs(mediaUs: Long): Long? {
        val lastAudibleNs = stream?.lastAudibleNs
        val now = System.nanoTime()
        if (syncVideoWhileAudible) {
            val audible = !muted && volume > 0f && AudioSyncOffset.hasRecentSound(now, lastAudibleNs)
            if (MirrorLog.verbose && lastVideoSoundActive != audible) {
                lastVideoSoundActive = audible
                Log.d(TAG, "Android video audio clock ${if (audible) "enabled" else "bypassed"}")
            }
            if (!audible) return null
        }
        val current = clock ?: return null
        if (now - current.updatedNs > 500_000_000L) return null
        val audioTime = current.systemNs + (mediaUs - current.mediaUs) * 1_000L
        val target = AudioSyncOffset.unbiasedVideoTimeNs(audioTime, current.appliedDelayMs)
        if (MirrorLog.verbose && activeAudioSyncProbe() != null && now - lastClockReportNs > 1_000_000_000L) {
            lastClockReportNs = now
            Log.d(TAG, "Audio clock target for video: ${(target - now) / 1_000_000} ms from now")
        }
        return target.takeIf { it in (now - 150_000_000L)..(now + 150_000_000L) }
    }

    fun applyVideoOffset(automaticNs: Long?): Long? {
        if (stream == null) return automaticNs
        return AudioSyncOffset.videoTimeNs(System.nanoTime(), automaticNs, syncOffsetMs)
    }

    fun videoTimeNs(mediaUs: Long): Long? = applyVideoOffset(automaticVideoTimeNs(mediaUs))

    @Synchronized
    fun reset() {
        stream?.let {
            active.compareAndSet(it, null)
            it.thread.interrupt()
        }
        stream = null
        clock = null
    }

    @Synchronized
    fun status(text: String) {
        if (!closed) report(text)
    }

    @Synchronized
    override fun close() {
        closed = true
        reset()
    }

    private data class Frame(val data: ByteArray, val pts: Long, val arrived: Long)
    private data class Clock(val mediaUs: Long, val systemNs: Long, val updatedNs: Long, val appliedDelayMs: Int)
    private data class PcmAnchor(val frame: Long, val ptsUs: Long)

    private inner class Stream(private val format: MirrorAudioFormat) : Runnable {
        val thread = Thread(this, "aura-audio-output")
        // The larger queue is available only while user-selected audio delay is active.
        private val queue = ArrayBlockingQueue<Frame>(128)
        private val maxQueueMs = if (format.aacConfig == null) 65L else 120L
        private var playbackDelayMs = AudioSyncOffset.audioDelayMs(syncOffsetMs)
        private val dropped = AtomicInteger()
        private var received = 0L
        private var played = 0L
        private var track: AudioTrack? = null
        private var outputFormat: Triple<Int, Int, Int>? = null
        private var gain = -1f
        private val pcmClock = ArrayDeque<PcmAnchor>()
        private var expectedPtsUs: Long? = null
        private var writtenFrames = 0L
        private var lastClockCheck = 0L
        private var lastClockFrame = 0L
        private var outputBufferFrames = 0
        private var underruns = 0
        private var nextBufferCheckNs = 0L
        private var outputReported = false
        private var routedReported = false
        private var signalReported = false
        @Volatile var lastAudibleNs: Long? = null
            private set
        private var lastTimelineReportNs = Long.MIN_VALUE / 2
        private val timestamp = AudioTimestamp()
        @Volatile private var focused = false
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener {
                focused = it == AudioManager.AUDIOFOCUS_GAIN
                if (!focused) notifyStatus("다른 앱의 소리 재생으로 대기 중")
            }.build()

        fun offer(frame: Frame) {
            if (format.aacConfig == null && frame.data.size % (format.channels * 2) != 0) return
            val delay = AudioSyncOffset.audioDelayMs(syncOffsetMs)
            val frameLimit = if (delay > 0) 128 else 12
            while (queue.peek()?.let { frame.arrived - it.arrived > maxQueueMs + delay || queue.size >= frameLimit } == true) {
                if (queue.poll() != null) dropped.incrementAndGet()
            }
            if (!queue.offer(frame)) {
                if (queue.poll() != null) dropped.incrementAndGet()
                queue.offer(frame)
            }
        }

        private fun notifyStatus(text: String) = synchronized(this@MirrorAudioPlayback) {
            if (stream === this && active.get() === this && !closed) report(text)
        }

        override fun run() {
            var decoder: MediaCodec? = null
            var firstFrame = true
            try {
                val codec = format.aacConfig?.let { aacConfig ->
                    val config = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, format.rate, format.channels)
                    config.setByteBuffer("csd-0", ByteBuffer.wrap(aacConfig))
                    MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                        decoder = it
                        it.configure(config, null, null, 0)
                        it.start()
                    }
                }
                if (codec == null) {
                    configureTrack(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_RAW, format.rate, format.channels))
                }
                var frame: Frame? = null
                val info = MediaCodec.BufferInfo()
                while (active.get() === this && !Thread.currentThread().isInterrupted) {
                    val requestedDelay = AudioSyncOffset.audioDelayMs(syncOffsetMs)
                    if (requestedDelay != playbackDelayMs) {
                        if (track != null) codec?.flush()
                        resetTrackClock()
                        val newest = queue.lastOrNull()?.arrived
                        if (newest != null) {
                            // Reducing delay should catch up at frame boundaries without replaying the backlog.
                            if (requestedDelay < playbackDelayMs) {
                                if (frame?.let { newest - it.arrived > requestedDelay + 60 } == true) {
                                    dropped.incrementAndGet()
                                    frame = null
                                }
                                while (queue.peek()?.let { newest - it.arrived > requestedDelay + 60 } == true) {
                                    if (queue.poll() != null) dropped.incrementAndGet()
                                }
                            }
                        }
                        playbackDelayMs = requestedDelay
                    }
                    if (frame == null) frame = queue.poll(8, TimeUnit.MILLISECONDS)
                    frame?.let {
                        val elapsed = SystemClock.elapsedRealtime() - it.arrived
                        if (elapsed > maxQueueMs + playbackDelayMs) {
                            dropped.incrementAndGet()
                            frame = null
                        } else if (elapsed < playbackDelayMs) {
                            Thread.sleep(minOf(playbackDelayMs - elapsed, 8))
                        } else {
                            if (firstFrame) {
                                firstFrame = false
                                Log.i(TAG, "First ${if (codec == null) "PCM" else "AAC"} frame, ${format.rate}Hz/${format.channels}ch")
                                focused = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                                if (!focused) notifyStatus("AURA에서 소리 재생 권한을 얻지 못했습니다")
                            }
                            if (codec == null) {
                                writePcm(ByteBuffer.wrap(it.data), it.pts)
                                frame = null
                                received++
                            } else {
                                val index = codec.dequeueInputBuffer(0)
                                if (index >= 0) {
                                    checkNotNull(codec.getInputBuffer(index)).apply { clear(); put(it.data) }
                                    codec.queueInputBuffer(index, 0, it.data.size, it.pts, 0)
                                    frame = null
                                    received++
                                }
                            }
                        }
                    }
                    while (codec != null && active.get() === this) {
                        val index = codec.dequeueOutputBuffer(info, 0)
                        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            configureTrack(codec.outputFormat)
                            continue
                        }
                        if (index < 0) break
                        try {
                            if (info.size > 0) {
                                val pcm = checkNotNull(codec.getOutputBuffer(index)).apply {
                                    position(info.offset)
                                    limit(info.offset + info.size)
                                }
                                writePcm(pcm, info.presentationTimeUs)
                            }
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
                    updatePlaybackClock()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                if (active.get() === this) {
                    Log.w(TAG, "Audio output failed: ${error.javaClass.simpleName}")
                    notifyStatus("AURA에서 이 소리를 재생할 수 없습니다")
                }
            } finally {
                MirrorLog.detail(TAG) {
                    "Packets=$received PCM=$played dropped=${dropped.get()} underruns=${track?.underrunCount}"
                }
                releaseTrack()
                runCatching { decoder?.release() }
                manager.abandonAudioFocusRequest(focus)
                active.compareAndSet(this, null)
                synchronized(this@MirrorAudioPlayback) {
                    if (stream === this) {
                        stream = null
                        clock = null
                    }
                }
            }
        }

        private fun configureTrack(decoded: MediaFormat) {
            val rate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val encoding = decoded.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            require(channels in 1..2 && encoding in setOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT))
            val layout = Triple(rate, channels, encoding)
            if (layout == outputFormat) return
            releaseTrack()
            val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val minimum = AudioTrack.getMinBufferSize(rate, channelMask, encoding)
            check(minimum > 0)
            val pcm = AudioFormat.Builder().setSampleRate(rate).setChannelMask(channelMask).setEncoding(encoding).build()
            val builder = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(pcm)
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(minimum)
            if (rate == manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            val output = builder.build()
            track = output
            outputFormat = layout
            check(output.state == AudioTrack.STATE_INITIALIZED)
            val directPcm = format.aacConfig == null && output.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
            outputBufferFrames = if (directPcm) minOf(output.bufferSizeInFrames, rate * 40 / 1000) else output.bufferSizeInFrames
            underruns = output.underrunCount
            nextBufferCheckNs = System.nanoTime() + 2_000_000_000L
            val bufferMs = if (directPcm) 30 else 45
            val startMs = if (directPcm) 20 else 24
            output.setBufferSizeInFrames(minOf(outputBufferFrames, rate * bufferMs / 1000))
            val threshold = output.setStartThresholdInFrames(minOf(output.bufferSizeInFrames, rate * startMs / 1000))
            MirrorLog.detail(TAG) {
                "Output PCM $rate Hz/$channels ch encoding=$encoding buffer=${output.bufferSizeInFrames} " +
                    "start=$threshold performanceMode=${output.performanceMode}"
            }
        }

        private fun writePcm(pcm: ByteBuffer, pts: Long) {
            val output = track ?: return
            val (rate, channels, encoding) = checkNotNull(outputFormat)
            val bytesPerFrame = channels * if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val hasSignal = if (syncVideoWhileAudible || (MirrorLog.verbose && !signalReported)) {
                val floats = encoding == AudioFormat.ENCODING_PCM_FLOAT
                val sampleBytes = if (floats) 4 else 2
                pcm.order(ByteOrder.nativeOrder())
                (pcm.position()..pcm.limit() - sampleBytes step sampleBytes).any {
                    if (floats) kotlin.math.abs(pcm.getFloat(it)) >= (1f / 512) else kotlin.math.abs(pcm.getShort(it).toInt()) >= 64
                }
            } else false
            if (MirrorLog.verbose && !signalReported && hasSignal) {
                signalReported = true
                Log.d(TAG, "Decoded a non-silent playback signal")
            }
            if (!focused) {
                if (output.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    resetTrackClock()
                    outputReported = false
                }
                return
            }
            val timelineErrorUs = expectedPtsUs?.let { pts - it } ?: 0L
            // AirPlay may omit packets during silence. An empty track can resume at the
            // new PTS without flushing the playback head and its timestamp.
            val queuedFrames = writtenFrames - playbackHead(output)
            if (timelineErrorUs < -35_000 || (timelineErrorUs > 250_000 && queuedFrames > rate / 50)) {
                val now = System.nanoTime()
                if (MirrorLog.verbose && now - lastTimelineReportNs >= 5_000_000_000L) {
                    lastTimelineReportNs = now
                    Log.d(TAG, "PCM timeline reset errorUs=$timelineErrorUs " +
                        "decodedFrames=${pcm.remaining() / bytesPerFrame} writtenFrames=$writtenFrames dropped=${dropped.get()}")
                }
                resetTrackClock()
            }
            expectedPtsUs = pts + (pcm.remaining() / bytesPerFrame) * 1_000_000L / rate
            val wanted = if (muted) 0f else volume
            if (gain != wanted) {
                output.setVolume(wanted)
                gain = wanted
            }
            if (output.playState != AudioTrack.PLAYSTATE_PLAYING) output.play()
            val deadline = SystemClock.elapsedRealtime() + 45L
            val beforeWrite = writtenFrames
            val verification = activeAudioSyncProbe()
            val onset = verification?.findBeep(this, pcm, rate, bytesPerFrame, encoding, beforeWrite)
            val decodedNs = if (onset != null) System.nanoTime() else 0L
            while (pcm.hasRemaining() && active.get() === this && focused) {
                val count = output.write(pcm, pcm.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                check(count >= 0)
                if (count > 0) writtenFrames += count / bytesPerFrame else {
                    if (SystemClock.elapsedRealtime() >= deadline) break
                    Thread.sleep(3)
                }
            }
            if (pcm.hasRemaining()) dropped.incrementAndGet()
            if (onset != null && onset < writtenFrames) {
                val withinBufferUs = (onset - beforeWrite) * 1_000_000L / rate
                verification.queueBeep(onset, pts, withinBufferUs, decodedNs)
            }
            if (writtenFrames > beforeWrite) {
                if (syncVideoWhileAudible && hasSignal && wanted > 0f) lastAudibleNs = System.nanoTime()
                pcmClock.addLast(PcmAnchor(beforeWrite, pts))
                if (pcmClock.size > 48) pcmClock.removeFirst()
                played++
                if (!outputReported) {
                    outputReported = true
                    notifyStatus("소리 재생 중")
                }
            }
        }

        private fun playbackHead(output: AudioTrack): Long = output.playbackHeadPosition.toLong() and 0xFFFFFFFFL

        private fun updatePlaybackClock() {
            val output = track ?: return
            if (output.playState != AudioTrack.PLAYSTATE_PLAYING || !focused) return
            val (rate) = checkNotNull(outputFormat)
            val now = System.nanoTime()
            if (now >= nextBufferCheckNs) {
                nextBufferCheckNs = now + 2_000_000_000L
                val count = output.underrunCount
                if (count - underruns >= 2 && output.bufferSizeInFrames < outputBufferFrames) {
                    val frames = output.setBufferSizeInFrames(minOf(outputBufferFrames, output.bufferSizeInFrames + rate / 100))
                    MirrorLog.detail(TAG) { "Expanded PCM playback buffer to $frames frames" }
                }
                underruns = count
            }
            if (now - lastClockCheck < 75_000_000L) return
            lastClockCheck = now
            val hasTimestamp = output.getTimestamp(timestamp) && timestamp.framePosition in 1..writtenFrames
            val head = playbackHead(output)
            val position = if (hasTimestamp) timestamp.framePosition else head
            if (position > lastClockFrame && position <= writtenFrames) {
                lastClockFrame = position
                val ns = if (hasTimestamp) timestamp.nanoTime else now
                if (hasTimestamp) activeAudioSyncProbe()?.observeAudioPosition(this, rate, position, ns)
                while (pcmClock.size > 1 && pcmClock[1].frame <= position) pcmClock.removeFirst()
                val anchor = pcmClock.firstOrNull()?.takeIf { it.frame <= position } ?: return
                synchronized(this@MirrorAudioPlayback) {
                    if (stream === this && active.get() === this) {
                        clock = Clock(anchor.ptsUs + (position - anchor.frame) * 1_000_000L / rate, ns, now, playbackDelayMs)
                    }
                }
                if (!routedReported) {
                    routedReported = true
                    Log.i(TAG, "PCM advancing route=${output.routedDevice?.type} head=$head")
                }
            }
        }

        private fun clearClock() = synchronized(this@MirrorAudioPlayback) {
            lastAudibleNs = null
            if (stream === this) clock = null
        }

        private fun resetTrackClock() {
            track?.let {
                if (it.playState == AudioTrack.PLAYSTATE_PLAYING) it.pause()
                it.flush()
            }
            writtenFrames = 0
            pcmClock.clear()
            expectedPtsUs = null
            lastClockCheck = 0
            lastClockFrame = 0
            activeAudioSyncProbe()?.resetAudio(this)
            clearClock()
        }

        private fun releaseTrack() {
            track?.let { output ->
                runCatching { output.pause(); output.flush() }
                output.release()
            }
            track = null
            gain = -1f
            writtenFrames = 0
            pcmClock.clear()
            expectedPtsUs = null
            lastClockCheck = 0
            lastClockFrame = 0
            activeAudioSyncProbe()?.resetAudio(this)
            clearClock()
        }
    }

    private companion object {
        const val TAG = "AuraAudio"
        val active = AtomicReference<MirrorAudioPlayback.Stream>()
    }
}
