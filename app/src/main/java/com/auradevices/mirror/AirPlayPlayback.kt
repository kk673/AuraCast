package com.auradevices.mirror

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.github.serezhka.airplay.protocol.media.AudioStreamInfo
import com.github.serezhka.airplay.protocol.media.VideoStreamInfo
import com.github.serezhka.airplay.protocol.mirror.H264SpsDimensions
import com.github.serezhka.airplay.protocol.mirror.MirrorVideoFraming
import com.github.serezhka.airplay.server.Playback
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

internal class AirPlayPlayback(
    private val surface: Surface,
    private val onStatus: (String) -> Unit,
    private val onFirstFrame: (Int, Int) -> Unit,
    private val onPictureLost: (ended: Boolean) -> Unit,
    private val audio: MirrorAudioPlayback,
    private val onSender: (String?, String?) -> Unit,
) : Playback {
    @Volatile private var decoder: MediaCodec? = null
    private var sequence: ByteArray? = null
    private var picture: ByteArray? = null
    private var needKeyFrame = true
    @Volatile private var closed = false
    private var videoChannel: Any? = null
    @Volatile private var videoGeneration = 0
    private var decoderGeneration = -1
    private data class VideoFrame(val bytes: ByteArray?, val pts: Long, val generation: Int, val arrivedMs: Long)
    private val pendingVideo = LinkedBlockingDeque<VideoFrame>(12)
    private var newestConfiguration: VideoFrame? = null
    private val audioLock = Any()
    private var audioStream: Any? = null
    private var audioFormat: MirrorAudioFormat? = null
    private var firstAudioRtp: Long? = null
    private var senderAudioSync: Pair<Long, Long>? = null
    @Volatile private var videoToAudioOffsetUs: Long? = null
    private var syncApplied = false
    private val output = MediaCodec.BufferInfo()
    private val videoWorker = Thread(::runVideo, "aura-airplay-decoder").apply { start() }

    override fun onVideoFormat(videoStreamInfo: VideoStreamInfo) {
        Log.i(TAG, "Mirroring stream connected")
        onStatus("M1 아이패드 연결됨 · 첫 영상 프레임 대기 중")
    }

    @Synchronized
    override fun onVideoChannelOpened(channel: Any, senderId: String?, senderName: String?) {
        if (closed) return
        if (videoChannel != null && videoChannel != channel) {
            newestConfiguration = null
            resetVideo(notifyEnded = false)
        }
        videoChannel = channel
        onSender(senderId, senderName)
    }

    @Synchronized
    override fun onVideoChannelFrame(channel: Any, bytes: ByteArray) {
        if (videoChannel == channel) onVideo(bytes)
    }

    @Synchronized
    override fun onVideoChannelFrame(channel: Any, bytes: ByteArray, sourceTimeUs: Long) {
        if (videoChannel == channel) enqueueVideo(bytes, sourceTimeUs)
    }

    @Synchronized
    override fun onVideoChannelClosed(channel: Any) {
        if (videoChannel == channel) onVideoSrcDisconnect()
    }

    @Synchronized
    override fun onVideo(bytes: ByteArray) {
        enqueueVideo(bytes, 0)
    }

    private fun enqueueVideo(bytes: ByteArray, timestampUs: Long) {
        if (closed || bytes.size < 5) return
        val now = SystemClock.elapsedRealtime()
        if (pendingVideo.remainingCapacity() == 0 || pendingVideo.peekFirst()?.let {
            it.bytes != null && now - it.arrivedMs > 100
        } == true) {
            resetVideo(notifyEnded = false)
            newestConfiguration?.let { pendingVideo.offerLast(it.copy(generation = videoGeneration, arrivedMs = now)) }
        }
        val frame = VideoFrame(bytes, timestampUs, videoGeneration, now)
        if (bytes[4].toInt() and 0x1F == 7) newestConfiguration = frame
        pendingVideo.offerLast(frame)
    }

    private fun runVideo() {
        try {
            while (!closed) {
                decoder?.takeIf { decoderGeneration == videoGeneration }?.let(::renderAvailable)
                val frame = pendingVideo.pollFirst(6, TimeUnit.MILLISECONDS) ?: continue
                if (frame.generation != videoGeneration) continue
                if (decoderGeneration != frame.generation) {
                    releaseDecoder()
                    decoderGeneration = frame.generation
                }
                if (frame.bytes == null) {
                    onPictureLost(true)
                    continue
                }
                decodeVideo(frame.bytes, frame.pts)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!closed) {
                Log.e(TAG, "AirPlay video worker stopped", error)
                onPictureLost(true)
                onStatus("영상 처리에 실패했습니다. 화면 미러링을 다시 연결하세요.")
            }
        } finally {
            releaseDecoder()
        }
    }

    private fun decodeVideo(bytes: ByteArray, sourceTimeUs: Long) {
        if (closed || !surface.isValid || bytes.size < 5) return
        try {
            if (bytes[4].toInt() and 0x1F == 7) {
                val units = MirrorVideoFraming.splitAnnexB(bytes)
                val sps = units.firstOrNull { it.type() == 7 }?.data() ?: return
                val pps = units.firstOrNull { it.type() == 8 }?.data() ?: return
                if (decoder == null || !sps.contentEquals(sequence) || !pps.contentEquals(picture)) {
                    configure(sps, pps)
                }
                if (units.none { it.type() == 1 || it.type() == 5 }) return
            }
            val codec = decoder ?: return
            if (needKeyFrame && MirrorVideoFraming.splitAnnexB(bytes).none { it.type() == 5 }) return
            renderAvailable(codec)
            val deadline = SystemClock.elapsedRealtime() + 45
            var index = codec.dequeueInputBuffer(0)
            while (index < 0 && !closed && decoderGeneration == videoGeneration &&
                SystemClock.elapsedRealtime() < deadline) {
                renderAvailable(codec)
                index = codec.dequeueInputBuffer(3_000)
            }
            if (closed || decoderGeneration != videoGeneration) return
            if (index < 0) {
                codec.flush()
                needKeyFrame = true
                return
            }
            val input = checkNotNull(codec.getInputBuffer(index))
            input.clear()
            input.put(bytes)
            codec.queueInputBuffer(index, 0, bytes.size, sourceTimeUs, 0)
            needKeyFrame = false
            renderAvailable(codec)
        } catch (error: Exception) {
            Log.e(TAG, "Could not decode mirroring frame", error)
            releaseDecoder()
            onPictureLost(true)
            onStatus("영상 디코딩을 시작하지 못했습니다. 화면 미러링을 다시 연결하세요.")
        }
    }

    private fun configure(sps: ByteArray, pps: ByteArray) {
        val size = H264SpsDimensions.parse(sps).orElseThrow { IllegalArgumentException("Missing video size") }
        require(size.width() in 16..4096 && size.height() in 16..4096)
        releaseDecoder()
        onPictureLost(false)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width(), size.height()).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(START_CODE + sps))
            setByteBuffer("csd-1", ByteBuffer.wrap(START_CODE + pps))
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val generation = decoderGeneration
        var firstFrame = true
        try {
            codec.configure(format, surface, null, 0)
            codec.setOnFrameRenderedListener({ _, _, _ ->
                if (firstFrame && !closed && decoder === codec && generation == videoGeneration) {
                    firstFrame = false
                    Log.i(TAG, "Rendered first iPad frame ${size.width()}x${size.height()}")
                    onFirstFrame(size.width(), size.height())
                    onStatus("M1 아이패드 화면 수신 중")
                }
            }, Handler(Looper.getMainLooper()))
            codec.start()
        } catch (error: Exception) {
            codec.release()
            throw error
        }
        decoder = codec
        sequence = sps
        picture = pps
    }

    private fun renderAvailable(codec: MediaCodec) {
        while (!closed && decoderGeneration == videoGeneration) {
            when (val index = codec.dequeueOutputBuffer(output, 0)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                else -> {
                    if (index < 0) return
                    val audioPts = videoToAudioOffsetUs?.let { output.presentationTimeUs + it }
                    val automaticNs = audioPts?.takeIf { output.presentationTimeUs > 0 }?.let(audio::automaticVideoTimeNs)
                    val target = audio.applyVideoOffset(automaticNs)
                    if (target != null && automaticNs != null && !syncApplied) {
                        Log.i(TAG, "AirPlay audio and video clock mapping applied")
                        syncApplied = true
                    }
                    val now = System.nanoTime()
                    codec.releaseOutputBuffer(index, maxOf(target ?: now, now))
                }
            }
        }
    }

    @Synchronized
    override fun onVideoSrcDisconnect() {
        videoChannel = null
        newestConfiguration = null
        resetVideo(notifyEnded = true)
        if (!closed) {
            onStatus("미러링이 종료됐습니다. 아이패드에서 다시 연결할 수 있습니다.")
        }
    }

    private fun resetVideo(notifyEnded: Boolean) {
        videoGeneration++
        pendingVideo.clear()
        if (notifyEnded && !closed) {
            pendingVideo.offerLast(VideoFrame(null, 0, videoGeneration, SystemClock.elapsedRealtime()))
        }
    }

    override fun onAudioFormat(audioStreamInfo: AudioStreamInfo) = Unit
    override fun onAudio(bytes: ByteArray) = Unit

    override fun onAudioFormat(stream: Any, format: AudioStreamInfo) = synchronized(audioLock) {
        if (closed) return@synchronized
        audioStream = stream
        audioFormat = audioConfig(format)
        resetAudioTime()
        Log.i(TAG, "Audio SETUP $format")
        val config = audioFormat
        if (config == null) {
            audio.reset()
            audio.status("현재 AirPlay 소리 형식을 지원하지 않습니다")
        } else audio.start(config)
    }

    override fun onAudioFrame(stream: Any, bytes: ByteArray, size: Int, rtp: Long, samples: Long) = synchronized(audioLock) {
        if (stream !== audioStream || closed) return@synchronized
        val config = audioFormat ?: return@synchronized
        if (firstAudioRtp == null) {
            firstAudioRtp = (rtp - samples) and 0xFFFFFFFFL
            updateVideoOffset(config)
        }
        audio.submit(bytes, 0, size, samples * 1_000_000L / config.rate)
    }

    override fun onAudioSync(stream: Any, rtp: Long, sourceTimeUs: Long) = synchronized(audioLock) {
        if (stream !== audioStream || closed) return@synchronized
        if (senderAudioSync == null) Log.i(TAG, "First AirPlay audio clock sync packet")
        senderAudioSync = rtp to sourceTimeUs
        audioFormat?.let(::updateVideoOffset)
        Unit
    }

    private fun updateVideoOffset(config: MirrorAudioFormat) {
        val first = firstAudioRtp ?: return
        val (rtp, sourceUs) = senderAudioSync ?: return
        val relativeUs = (rtp - first).toInt().toLong() * 1_000_000L / config.rate
        videoToAudioOffsetUs = relativeUs - sourceUs
    }

    private fun resetAudioTime() {
        firstAudioRtp = null
        senderAudioSync = null
        videoToAudioOffsetUs = null
    }

    override fun onAudioFlush(stream: Any) = synchronized(audioLock) {
        if (stream === audioStream && !closed) {
            resetAudioTime()
            audioFormat?.let(audio::start)
        }
        Unit
    }

    override fun onAudioClosed(stream: Any) = synchronized(audioLock) {
        if (stream === audioStream) onAudioSrcDisconnect()
    }

    override fun onAudioSrcDisconnect() = synchronized(audioLock) {
        audioStream = null
        audioFormat = null
        resetAudioTime()
        audio.reset()
        audio.status("소리 수신 대기 중")
    }

    override fun onVolume(volumeLinear: Double) = audio.setVolume(volumeLinear)

    override fun onPresentationEnded() = onAudioSrcDisconnect()

    @Synchronized
    fun close() {
        closed = true
        pendingVideo.clear()
        videoWorker.interrupt()
        audio.close()
    }

    private fun releaseDecoder() {
        val codec = decoder
        decoder = null
        needKeyFrame = true
        syncApplied = false
        if (codec != null) runCatching { codec.release() }.onFailure { Log.w(TAG, "Decoder release failed", it) }
    }

    private companion object {
        const val TAG = "AuraAirPlay"
        val START_CODE = byteArrayOf(0, 0, 0, 1)

        fun audioConfig(info: AudioStreamInfo): MirrorAudioFormat? {
            val layout = when (info.audioFormat) {
                AudioStreamInfo.AudioFormat.AAC_LC_44100_2, AudioStreamInfo.AudioFormat.AAC_ELD_44100_2 -> 44100 to 2
                AudioStreamInfo.AudioFormat.AAC_LC_48000_2, AudioStreamInfo.AudioFormat.AAC_ELD_48000_2 -> 48000 to 2
                AudioStreamInfo.AudioFormat.AAC_ELD_44100_1 -> 44100 to 1
                AudioStreamInfo.AudioFormat.AAC_ELD_48000_1 -> 48000 to 1
                AudioStreamInfo.AudioFormat.AAC_ELD_16000_1 -> 16000 to 1
                AudioStreamInfo.AudioFormat.AAC_ELD_24000_1 -> 24000 to 1
                else -> return null
            }
            val (rate, channels) = layout
            val frequency = when (rate) { 48000 -> 3; 44100 -> 4; 24000 -> 6; else -> 8 }
            val config = when (info.compressionType) {
                AudioStreamInfo.CompressionType.AAC -> byteArrayOf(
                    (0x10 or (frequency shr 1)).toByte(), ((frequency shl 7) or (channels shl 3)).toByte(),
                )
                AudioStreamInfo.CompressionType.AAC_ELD -> {
                    if (info.samplesPerFrame !in setOf(0, 480, 512)) return null
                    val shortFrame = if (info.samplesPerFrame == 512) 0 else 0x10
                    // MPEG-4 AOT escape, ELD object type 39, rate, channel config and frame length flag.
                    byteArrayOf(0xF8.toByte(), (0xE0 or (frequency shl 1)).toByte(),
                        ((channels shl 5) or shortFrame).toByte(), 0)
                }
                else -> return null
            }
            return MirrorAudioFormat(rate, channels, config)
        }
    }
}
