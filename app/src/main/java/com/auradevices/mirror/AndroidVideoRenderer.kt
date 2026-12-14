package com.auradevices.mirror

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.auradevices.wire.VideoWire
import com.auradevices.wire.MirrorLog
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

internal class AndroidVideoRenderer(
    private val surface: Surface,
    private val videoTimeNs: (Long) -> Long?,
    private val onFirstFrame: (VideoWire.Format) -> Unit,
    private val onError: (Exception) -> Unit,
) : Closeable {
    private data class QueuedFrame(val frame: VideoWire.Frame, val queuedMs: Long)
    private val lock = Object()
    private val frames = ArrayDeque<QueuedFrame>()
    private var format: VideoWire.Format? = null
    private var pendingFormat: VideoWire.Format? = null
    private var waitingForKeyFrame = true
    private var recoveryViewport: Int? = null
    private var maxQueueWaitMs = 0L
    @Volatile private var lastOverdueMs = -10_000L
    private val outputInfo = MediaCodec.BufferInfo()
    @Volatile private var closed = false
    @Volatile private var decoder: MediaCodec? = null
    private var needKeyFrame = true
    private val received = AtomicInteger()
    private val submitted = AtomicInteger()
    private val worker = Thread(::decode, "android-mirror-decoder").apply { start() }

    fun feed(packet: VideoWire.Packet) {
        synchronized(lock) {
            if (closed) return
            when (packet) {
                is VideoWire.Format -> {
                    format = packet
                    recoveryViewport = null
                    resetQueue()
                    received.set(0)
                    submitted.set(0)
                }
                is VideoWire.Frame -> {
                    received.incrementAndGet()
                    val now = SystemClock.elapsedRealtime()
                    if (frames.size >= 12 || frames.firstOrNull()?.let { now - it.queuedMs > 100 } == true) {
                        recoverQueue(now)
                    }
                    if (waitingForKeyFrame && !packet.keyFrame) return
                    if (packet.keyFrame) recoveryViewport = null
                    waitingForKeyFrame = false
                    frames.addLast(QueuedFrame(packet, now))
                }
                else -> return
            }
            lock.notifyAll()
        }
    }

    private fun resetQueue() {
        frames.clear()
        pendingFormat = format
        waitingForKeyFrame = true
    }

    private fun recoverQueue(now: Long) {
        lastOverdueMs = now
        recoveryViewport = format?.viewport?.id
        resetQueue()
    }

    fun takeRecoveryRequest(): Int? = synchronized(lock) {
        recoveryViewport.also { recoveryViewport = null }
    }

    data class Sample(val received: Int, val submitted: Int, val overdue: Boolean, val maxQueueWaitMs: Long)

    fun sample(): Sample {
        val waitMs = synchronized(lock) { maxQueueWaitMs.also { maxQueueWaitMs = 0 } }
        return Sample(received.getAndSet(0), submitted.getAndSet(0),
            SystemClock.elapsedRealtime() - lastOverdueMs < 1_100L, waitMs)
    }

    private fun poll(): VideoWire.Packet? = synchronized(lock) {
        if (frames.isEmpty() && !closed) lock.wait(6)
        val first = frames.firstOrNull() ?: return@synchronized null
        val now = SystemClock.elapsedRealtime()
        val waitMs = now - first.queuedMs
        if (waitMs > 100) {
            recoverQueue(now)
            return@synchronized null
        }
        maxQueueWaitMs = maxOf(maxQueueWaitMs, waitMs)
        pendingFormat?.also { pendingFormat = null } ?: frames.removeFirst().frame
    }

    private fun decode() {
        try {
            while (!closed) {
                decoder?.let(::renderAvailable)
                when (val packet = poll()) {
                    is VideoWire.Format -> configure(packet)
                    is VideoWire.Frame -> queueFrame(packet)
                    else -> Unit
                }
            }
        } catch (error: Exception) {
            if (!closed) onError(error)
        } finally {
            closed = true
            releaseDecoder()
        }
    }

    private fun configure(video: VideoWire.Format) {
        releaseDecoder()
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, video.width, video.height).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(video.sps))
            if (video.pps.isNotEmpty()) setByteBuffer("csd-1", ByteBuffer.wrap(video.pps))
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        var first = true
        try {
            codec.configure(format, surface, null, 0)
            codec.setOnFrameRenderedListener({ _, mediaUs, renderedNs ->
                if (!closed && decoder === codec) {
                    activeAudioSyncProbe()?.androidVideoRendered(mediaUs, renderedNs)
                    if (first) {
                        first = false
                        Log.i("AuraAndroidMirror", "Rendered first Android frame ${video.width}x${video.height}")
                        onFirstFrame(video)
                    }
                }
            }, Handler(Looper.getMainLooper()))
            codec.start()
        } catch (error: Exception) {
            codec.release()
            throw error
        }
        decoder = codec
        needKeyFrame = true
    }

    private fun queueFrame(frame: VideoWire.Frame) {
        val codec = checkNotNull(decoder) { "Missing video format" }
        if (needKeyFrame && !frame.keyFrame) return
        val deadline = SystemClock.elapsedRealtime() + 55
        while (!closed) {
            val index = codec.dequeueInputBuffer(10000)
            if (index < 0) {
                renderAvailable(codec)
                if (SystemClock.elapsedRealtime() >= deadline) {
                    synchronized(lock) {
                        recoverQueue(SystemClock.elapsedRealtime())
                    }
                    return
                }
                continue
            }
            val input = checkNotNull(codec.getInputBuffer(index))
            input.clear()
            input.put(frame.data)
            codec.queueInputBuffer(index, 0, frame.data.size, frame.timestampUs, 0)
            needKeyFrame = false
            return
        }
    }

    private fun renderAvailable(codec: MediaCodec) {
        while (true) {
            when (val index = codec.dequeueOutputBuffer(outputInfo, 0)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    MirrorLog.detail("AuraAndroidMirror") {
                        val format = codec.outputFormat
                        val dimensions = listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT)
                        val crop = listOf(MediaFormat.KEY_CROP_LEFT, MediaFormat.KEY_CROP_TOP,
                            MediaFormat.KEY_CROP_RIGHT, MediaFormat.KEY_CROP_BOTTOM)
                        val size = dimensions.joinToString("x") { format.getInteger(it, -1).toString() }
                        val visible = crop.joinToString(",") { format.getInteger(it, -1).toString() }
                        "Decoder output ${codec.name}: coded=$size crop=$visible"
                    }
                }
                else -> {
                    if (index < 0) return
                    val pts = outputInfo.presentationTimeUs
                    val target = videoTimeNs(pts)
                    val now = System.nanoTime()
                    if (target != null && target < now - 75_000_000L &&
                        synchronized(lock) { frames.isNotEmpty() }) {
                        codec.releaseOutputBuffer(index, false)
                        continue
                    }
                    // The display uses AURA's clock; the buffer's original timestamp comes from the phone.
                    val presentationNs = maxOf(target ?: now, now)
                    codec.releaseOutputBuffer(index, presentationNs)
                    activeAudioSyncProbe()?.androidVideoSubmitted(pts, presentationNs)
                    submitted.incrementAndGet()
                }
            }
        }
    }

    private fun releaseDecoder() {
        val codec = decoder
        decoder = null
        if (codec != null) runCatching { codec.release() }
    }

    override fun close() {
        closed = true
        worker.interrupt()
        worker.join(1000)
    }
}
