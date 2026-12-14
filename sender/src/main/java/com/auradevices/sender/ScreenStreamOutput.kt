package com.auradevices.sender

import android.os.SystemClock
import android.util.Log
import com.auradevices.wire.MirrorLog
import com.auradevices.wire.VideoWire
import java.io.DataOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Keeps socket work off the encoder thread and bounds the age of unsent AVC. */
internal class ScreenStreamOutput(
    private val output: DataOutputStream,
    private val audio: PlaybackAudioCapture?,
    private val navigation: Boolean,
    private val directText: Boolean,
    private val stopped: () -> Boolean,
    private val onFailure: (Exception) -> Unit,
) {
    private data class Pending(val frame: VideoWire.Frame, val enqueuedMs: Long)

    private val signal = ArrayBlockingQueue<Unit>(1)
    private val control = AtomicReference<Boolean>()
    private val editor = AtomicReference<VideoWire.EditorFocus>()
    private val dimming = AtomicReference<VideoWire.DimmingState>()
    private val frames = ArrayDeque<Pending>()
    private var format: VideoWire.Format? = null
    private var pendingFormat: VideoWire.Format? = null
    private var needsKeyFrame = true
    private var recoveryUntilMs = 0L
    private var maxQueueWaitMs = 0L
    private var discardedFrames = 0
    @Volatile private var lastCongestionMs = -10_000L
    private val worker = Thread(::write, "aura-screen-writer")

    fun start() = worker.start()

    fun wake() { signal.offer(Unit) }

    fun updateControl(enabled: Boolean) {
        control.set(enabled)
        wake()
    }

    fun updateEditor(focus: VideoWire.EditorFocus) {
        editor.set(focus)
        wake()
    }

    fun updateDimming(state: VideoWire.DimmingState) {
        dimming.set(state)
        wake()
    }

    @Synchronized
    fun setFormat(next: VideoWire.Format) {
        format = next
        recoveryUntilMs = 0L
        resetVideo()
    }

    @Synchronized
    fun discardVideo() {
        format = null
        recoveryUntilMs = 0L
        resetVideo()
    }

    private fun resetVideo() {
        frames.clear()
        pendingFormat = format
        needsKeyFrame = true
    }

    private fun discardStaleVideo(now: Long) {
        lastCongestionMs = now
        discardedFrames += frames.size
        if (recoveryUntilMs == 0L) {
            Log.w("AuraScreenSender", "Dropped ${frames.size} stale video frames for viewport ${format?.viewport?.id}")
        }
        recoveryUntilMs = now + 1_000
        resetVideo()
    }

    /** A final frame can expire in the writer even if the encoder has no more output. */
    @Synchronized
    fun needsRecoveryKeyFrame(now: Long): Boolean = now < recoveryUntilMs

    @Synchronized
    fun offer(frame: VideoWire.Frame) {
        val now = SystemClock.elapsedRealtime()
        if (frames.size >= 8 || frames.firstOrNull()?.let { now - it.enqueuedMs > 100 } == true) {
            discardStaleVideo(now)
        }
        if (needsKeyFrame && !frame.keyFrame) {
            discardedFrames++
            recoveryUntilMs = now + 1_000
            return
        }
        needsKeyFrame = false
        recoveryUntilMs = 0L
        frames.addLast(Pending(frame, now))
        wake()
    }

    @Synchronized
    private fun nextVideo(): VideoWire.Packet? {
        val first = frames.firstOrNull() ?: return null
        val now = SystemClock.elapsedRealtime()
        val waitMs = now - first.enqueuedMs
        if (waitMs > 100) {
            discardStaleVideo(now)
            return null
        }
        pendingFormat?.let { next ->
            pendingFormat = null
            return next
        }
        maxQueueWaitMs = maxOf(maxQueueWaitMs, waitMs)
        return frames.removeFirst().frame
    }

    fun congestedRecently(nowMs: Long) = nowMs - lastCongestionMs < 1_100L

    private fun write() {
        var viewportId = 0
        var lastReportMs = SystemClock.elapsedRealtime()
        var maxWriteMs = 0L
        try {
            while (!stopped()) {
                control.getAndSet(null)?.let { VideoWire.writeControl(output, it) }
                dimming.getAndSet(null)?.let { VideoWire.writeDimmingState(output, it) }
                audio?.writeAvailable(output)
                editor.get()?.takeIf { it.viewportId == viewportId }?.let {
                    if (editor.compareAndSet(it, null)) VideoWire.writeEditorFocus(output, it, directText)
                }
                val packet = nextVideo()
                val beginMs = SystemClock.elapsedRealtime()
                when (packet) {
                    is VideoWire.Format -> {
                        VideoWire.writeFormat(output, packet, navigation)
                        viewportId = packet.viewport.id
                    }
                    is VideoWire.Frame -> VideoWire.writeFrame(output, packet)
                    else -> signal.poll(6, TimeUnit.MILLISECONDS)
                }
                val now = SystemClock.elapsedRealtime()
                if (packet != null) {
                    val writeMs = now - beginMs
                    maxWriteMs = maxOf(maxWriteMs, writeMs)
                    if (writeMs > 60) lastCongestionMs = now
                }
                if (MirrorLog.verbose && now - lastReportMs >= 5_000) {
                    val (waitMs, dropped) = synchronized(this) {
                        (maxQueueWaitMs to discardedFrames).also {
                            maxQueueWaitMs = 0L
                            discardedFrames = 0
                        }
                    }
                    MirrorLog.detail("AuraScreenSender") {
                        "Viewport=$viewportId maxQueueMs=$waitMs maxVideoWriteMs=$maxWriteMs droppedAvc=$dropped"
                    }
                    maxWriteMs = 0
                    lastReportMs = now
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!stopped()) onFailure(error)
        }
    }

    /** The owner closes the socket before waiting for this worker. */
    fun join() {
        worker.interrupt()
        worker.join(1_000)
    }
}
