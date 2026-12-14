package com.auradevices.sender

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.SystemClock
import android.util.Log
import com.auradevices.wire.MirrorLog
import com.auradevices.wire.VideoWire
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque

internal class PlaybackAudioCapture(
    context: Context,
    projection: MediaProjection,
    private val pcmAudio: Boolean,
) : AutoCloseable {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val setup = AudioPlaybackCaptureConfiguration.Builder(projection)
        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
        .addMatchingUsage(AudioAttributes.USAGE_GAME)
        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
    private val frames = ArrayDeque<Queued>()
    private var format: VideoWire.AudioFormat? = null
    private var failed = false
    private var announced = false
    private var dropped = 0
    @Volatile private var closed = false
    private val worker = Thread(::run, "aura-playback-capture").apply { start() }

    private data class Queued(val packet: VideoWire.AudioFrame, val arrived: Long)

    fun writeAvailable(output: DataOutputStream) {
        // Only the screen sender writes to TLS. The capture thread is free to record during slow writes.
        val batch = synchronized(this) {
            val ready = ArrayList<VideoWire.Packet>(4)
            val now = SystemClock.elapsedRealtime()
            while (frames.peekFirst()?.let { now - it.arrived > 200 } == true) {
                frames.removeFirst()
                dropped++
            }
            if (failed && !announced) {
                announced = true
                ready.add(VideoWire.AudioStatus.FAILED)
            } else if (!failed) {
                if (!announced) format?.let { ready.add(it); announced = true }
                if (announced) repeat(minOf(frames.size, 3)) { ready.add(frames.removeFirst().packet) }
            }
            ready
        }
        batch.forEach { VideoWire.writeAudio(output, it) }
    }

    @Synchronized
    private fun enqueue(frame: VideoWire.AudioFrame) {
        if (closed) return
        if (frames.size >= 8) {
            frames.removeFirst()
            dropped++
        }
        frames.addLast(Queued(frame, SystemClock.elapsedRealtime()))
    }

    private fun run() {
        var aac: MediaCodec? = null
        var record: AudioRecord? = null
        var encoded = 0L
        try {
            val candidates = listOf(48_000 to 2, 44_100 to 2, 48_000 to 1, 44_100 to 1)
            val (rate, channels, recorder) = candidates.firstNotNullOfOrNull { (rate, channels) ->
                if (closed) null else open(rate, channels)?.let { Triple(rate, channels, it) }
            } ?: error("Cannot start playback capture")
            record = recorder
            val bytesPerFrame = channels * 2
            val chunkBytes = rate / 100 * bytesPerFrame
            val directPcm = if (pcmAudio) {
                synchronized(this) { format = VideoWire.AudioFormat(1, rate, channels, byteArrayOf(), VideoWire.AudioCodec.PCM_16_LE) }
                ByteBuffer.allocateDirect(chunkBytes)
            } else {
                aac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                aac.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 2) 128_000 else 64_000)
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aac.start()
                null
            }
            val encoder = aac
            synchronized(this) {
                if (!closed) silencePhone(this)
            }
            Log.i(TAG, "Playback capture started $rate Hz/$channels ch ${if (directPcm != null) "PCM" else "AAC"}")
            val info = MediaCodec.BufferInfo()
            val clock = AudioTimestamp()
            var pcmChunk = directPcm?.let { ByteArray(chunkBytes) }
            var pcmChunkSize = 0
            var pcmChunkStartUs = 0L
            var firstUs: Long? = null
            var samples = 0L
            var inputIndex = -1
            var signalReported = false
            while (!closed) {
                if (inputIndex < 0 && encoder != null) inputIndex = encoder.dequeueInputBuffer(5_000)
                if (inputIndex >= 0 || directPcm != null) {
                    val buffer = checkNotNull(directPcm ?: encoder?.getInputBuffer(inputIndex)).apply { clear() }
                    val limit = minOf(buffer.capacity() / bytesPerFrame * bytesPerFrame, chunkBytes - pcmChunkSize)
                    check(limit > 0)
                    val read = recorder.read(buffer, limit, AudioRecord.READ_NON_BLOCKING)
                    check(read >= 0)
                    if (read > 0) {
                        if (MirrorLog.verbose && !signalReported) {
                            buffer.order(ByteOrder.nativeOrder())
                            signalReported = (0 until read - 1 step 2).any { kotlin.math.abs(buffer.getShort(it).toInt()) >= 64 }
                            if (signalReported) Log.d(TAG, "AudioRecord received a non-silent playback signal")
                        }
                        if (firstUs == null) {
                            firstUs = if (recorder.getTimestamp(clock, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                                clock.nanoTime / 1_000 - clock.framePosition * 1_000_000L / rate
                            } else System.nanoTime() / 1_000 - read / bytesPerFrame * 1_000_000L / rate
                        }
                        val pts = firstUs + samples * 1_000_000L / rate
                        if (encoder == null) {
                            val data = checkNotNull(pcmChunk)
                            if (pcmChunkSize == 0) pcmChunkStartUs = pts
                            buffer.get(data, pcmChunkSize, read)
                            pcmChunkSize += read
                            if (pcmChunkSize == data.size) {
                                enqueue(VideoWire.AudioFrame(1, pcmChunkStartUs, data))
                                pcmChunk = ByteArray(chunkBytes)
                                pcmChunkSize = 0
                                if (encoded++ == 0L) Log.i(TAG, "First PCM playback frame")
                            }
                        } else encoder.queueInputBuffer(inputIndex, 0, read, pts, 0)
                        samples += read / bytesPerFrame
                        inputIndex = -1
                    } else Thread.sleep(if (directPcm != null) 2L else 4L)
                }
                while (encoder != null && !closed) {
                    val index = encoder.dequeueOutputBuffer(info, 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val data = checkNotNull(encoder.outputFormat.getByteBuffer("csd-0"))
                        val config = ByteArray(data.remaining()).also(data::get)
                        synchronized(this) { format = VideoWire.AudioFormat(1, rate, channels, config) }
                        continue
                    }
                    if (index < 0) break
                    try {
                        if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val data = checkNotNull(encoder.getOutputBuffer(index)).apply { position(info.offset) }
                            val frame = ByteArray(info.size).also(data::get)
                            enqueue(VideoWire.AudioFrame(1, info.presentationTimeUs, frame))
                            if (encoded++ == 0L) Log.i(TAG, "First AAC playback frame")
                        }
                    } finally {
                        encoder.releaseOutputBuffer(index, false)
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!closed) {
                Log.w(TAG, "Playback capture stopped: ${error.javaClass.simpleName}")
                synchronized(this) { failed = true; announced = false; frames.clear() }
            }
        } finally {
            restorePhone(this)
            runCatching { record?.stop() }
            record?.release()
            runCatching { aac?.release() }
            MirrorLog.detail(TAG) { "Playback capture frames=$encoded dropped=${synchronized(this) { dropped }}" }
        }
    }

    @SuppressLint("MissingPermission") // SenderActivity checks RECORD_AUDIO before starting this session.
    private fun open(rate: Int, channels: Int): AudioRecord? {
        val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minimum = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return null
        var record: AudioRecord? = null
        return try {
            val input = AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            record = AudioRecord.Builder().setAudioFormat(input).setBufferSizeInBytes(minimum * 2)
                .setAudioPlaybackCaptureConfig(setup).build()
            check(record.state == AudioRecord.STATE_INITIALIZED)
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            record
        } catch (_: Exception) {
            record?.release()
            null
        }
    }

    override fun close() {
        synchronized(this) {
            closed = true
            frames.clear()
            restorePhone(this)
        }
        worker.interrupt()
        worker.join(300)
    }

    private companion object {
        const val TAG = "AuraAudioCapture"
        private const val MEDIA = AudioManager.STREAM_MUSIC
        private var volumeOwner: PlaybackAudioCapture? = null
        private var previousVolume: Int? = null

        @Synchronized
        fun silencePhone(capture: PlaybackAudioCapture) {
            val manager = capture.audioManager ?: return
            runCatching {
                if (manager.isVolumeFixed) return
                val current = manager.getStreamVolume(MEDIA)
                if (current != 0) {
                    manager.setStreamVolume(MEDIA, 0, 0)
                    if (manager.getStreamVolume(MEDIA) != 0) return
                    previousVolume = current
                } else if (volumeOwner == null) return
                // A reconnect can start while the previous capture worker is closing.
                volumeOwner = capture
            }.onFailure { Log.w(TAG, "Could not lower phone media volume", it) }
        }

        @Synchronized
        fun restorePhone(capture: PlaybackAudioCapture) {
            if (volumeOwner !== capture) return
            val volume = previousVolume
            volumeOwner = null
            previousVolume = null
            if (volume == null) return
            runCatching {
                val manager = capture.audioManager ?: return
                if (manager.getStreamVolume(MEDIA) == 0) manager.setStreamVolume(MEDIA, volume, 0)
            }.onFailure { Log.w(TAG, "Could not restore phone media volume", it) }
        }
    }
}
