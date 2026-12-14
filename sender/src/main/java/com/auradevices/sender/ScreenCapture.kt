package com.auradevices.sender

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.WindowManager
import com.auradevices.wire.MirrorTls
import com.auradevices.wire.MirrorPairStore
import com.auradevices.wire.VideoWire
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

internal class ScreenCapture(
    private val context: Context,
    private val resultCode: Int,
    private val consent: Intent,
    private val address: String,
    private val port: Int,
    private val receiverIdentity: String,
    private val audioChoice: VideoWire.AudioStatus,
    private val onStreamingStarted: (ScreenCapture) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    @Volatile var stopped = false
        private set
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var connection: SSLSocket? = null
    private val resizedTo = AtomicReference<Size>()
    private val inputViewport = AtomicReference<VideoWire.Viewport>()
    private val incomingQuality = AtomicReference<VideoWire.Quality>()
    private val incomingFeedback = AtomicReference<VideoWire.VideoFeedback>()
    private val dimmingState = AtomicReference<VideoWire.DimmingState>()
    private val touches = MirrorTouchSession {
        inputViewport.get().takeIf { !stopped && resizedTo.get() == null }
    }
    private var display: VirtualDisplay? = null
    private var encoder: Encoder? = null

    fun updateDimming(state: VideoWire.DimmingState) {
        dimmingState.set(state)
    }

    fun run() {
        val receiver = checkNotNull(MirrorPairStore(context).receiver(receiverIdentity))
        val senderName = runCatching {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 && it.none(Char::isISOControl) }
        val hasDirectText = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        try {
            connect(receiver, audio = true, quality = true, senderName = senderName, navigation = true,
                pcmAudio = true, supports70Percent = true, directText = hasDirectText, screenDimming = true)
            return
        } catch (_: MirrorTls.LegacyReceiver) {
            if (stopped) return
        }
        val streamingFeatures = listOfNotNull(
            (true to true).takeIf { hasDirectText },
            false to true,
            false to false,
        )
        for ((directText, supports70Percent) in streamingFeatures) {
            try {
                connect(receiver, audio = true, quality = true, senderName = senderName, navigation = true,
                    pcmAudio = true, supports70Percent = supports70Percent, directText = directText)
                return
            } catch (_: MirrorTls.LegacyReceiver) {
                if (stopped) return
            }
        }
        try {
            connect(receiver, audio = true, quality = true, senderName = senderName, navigation = true)
            return
        } catch (_: MirrorTls.LegacyReceiver) {
            if (stopped) return
        }
        if (senderName != null) {
            try {
                connect(receiver, audio = true, quality = true, senderName = senderName)
                return
            } catch (_: MirrorTls.LegacyReceiver) {
                if (stopped) return
            }
        }
        try {
            connect(receiver, audio = true, quality = true)
        } catch (_: MirrorTls.LegacyReceiver) {
            if (stopped) return
            try {
                connect(receiver, audio = true, quality = false)
            } catch (_: MirrorTls.LegacyReceiver) {
                if (!stopped) connect(receiver, audio = false, quality = false)
            }
        }
    }

    private fun connect(
        receiver: MirrorPairStore.Receiver, audio: Boolean, quality: Boolean,
        senderName: String? = null, navigation: Boolean = false, pcmAudio: Boolean = false,
        supports70Percent: Boolean = false,
        directText: Boolean = false,
        screenDimming: Boolean = false,
    ) {
        val client = MirrorTls.registeredClient(receiver)
        connection = client
        client.use {
            if (stopped) return
            client.connect(InetSocketAddress(MirrorTls.address(address), port), MirrorTls.TIMEOUT_MS)
            client.soTimeout = MirrorTls.TIMEOUT_MS
            client.tcpNoDelay = true
            client.startHandshake()
            val input = DataInputStream(BufferedInputStream(client.inputStream))
            val output = DataOutputStream(BufferedOutputStream(client.outputStream, 65536))
            MirrorTls.sendRegisteredHello(receiver, input, output, streaming = true, audio = audio, quality = quality,
                senderName = senderName, navigation = navigation, pcmAudio = pcmAudio,
                supports70Percent = supports70Percent, directText = directText, screenDimming = screenDimming)
            val initialQuality = if (quality) {
                VideoWire.readClientMessage(input, quality = true) as VideoWire.Quality
            } else null
            if (stopped) return
            client.soTimeout = 0
            val inputThread = Thread({ readInput(input, quality, navigation, directText, screenDimming) },
                "aura-screen-input").apply { start() }
            try {
                transmit(output, audio, initialQuality, navigation, pcmAudio, directText, screenDimming)
            } finally {
                close()
                inputThread.join(1000)
            }
        }
    }

    private fun readInput(input: DataInputStream, quality: Boolean, navigation: Boolean, directText: Boolean,
        screenDimming: Boolean) {
        try {
            while (!stopped) {
                when (val message = VideoWire.readClientMessage(input, quality, navigation, directText, screenDimming)) {
                    is VideoWire.Touch -> touches.submit(message)
                    is VideoWire.Quality -> incomingQuality.set(message)
                    is VideoWire.VideoFeedback -> incomingFeedback.set(message)
                    is VideoWire.Dimming -> ShareBrightness.setSettings(context, message)
                    is VideoWire.TextInput -> handler.post {
                        if (!stopped && inputViewport.get()?.id == message.viewportId && resizedTo.get() == null) {
                            MirrorTouchService.applyText(this, message)
                        }
                    }
                    is VideoWire.Navigation -> handler.post {
                        if (!stopped && inputViewport.get() != null) {
                            touches.release()
                            MirrorTouchService.connected?.navigate(message)
                        }
                    }
                }
            }
        } catch (_: EOFException) {
            // The AURA viewer closed the authenticated session.
        } catch (error: Exception) {
            if (!stopped) Log.w("AuraScreenSender", "Touch link closed", error)
        } finally {
            close()
        }
    }

    private fun transmit(
        output: DataOutputStream, supportsAudio: Boolean, initialQuality: VideoWire.Quality?, navigation: Boolean,
        pcmAudio: Boolean, directText: Boolean, screenDimming: Boolean,
    ) {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        val projection = checkNotNull(manager.getMediaProjection(resultCode, consent))
        val callback = object : MediaProjection.Callback() {
            override fun onStop() = close()
            override fun onCapturedContentResize(width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    resizedTo.set(Size(width, height))
                }
            }
        }
        projection.registerCallback(callback, handler)
        var audio: PlaybackAudioCapture? = null
        var stream: ScreenStreamOutput? = null
        val quality = ScreenStreamQuality(context, receiverIdentity, initialQuality)
        try {
            var source = realDisplaySize()
            var mode = quality.mode(source)
            val size = mode.size
            val density = context.resources.displayMetrics.densityDpi
            var viewport = VideoWire.Viewport(1, source.width, source.height)
            val first = Encoder(mode, viewport)
            encoder = first
            display = checkNotNull(projection.createVirtualDisplay(
                "AURA Screen Mirror", size.width, size.height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, first.surface, null, handler,
            ))
            inputViewport.set(viewport)
            val screenOnlyReason = when {
                !supportsAudio && audioChoice == VideoWire.AudioStatus.WAITING -> " · 이 수신기는 소리를 지원하지 않습니다."
                audioChoice == VideoWire.AudioStatus.DENIED -> " · 소리 권한이 없어 화면만 공유합니다."
                else -> ""
            }
            onStatus("AURA에 화면을 보내는 중입니다.$screenOnlyReason")
            if (supportsAudio) {
                VideoWire.writeAudio(output, audioChoice)
                if (audioChoice == VideoWire.AudioStatus.WAITING) {
                    audio = runCatching { PlaybackAudioCapture(context, projection, pcmAudio) }.getOrElse {
                        VideoWire.writeAudio(output, VideoWire.AudioStatus.FAILED)
                        null
                    }
                }
            }
            val writer = ScreenStreamOutput(output, audio, navigation, directText, { stopped }) { failure ->
                Log.w("AuraScreenSender", "Could not write mirror stream", failure)
                close()
            }.also {
                stream = it
                it.start()
            }
            onStreamingStarted(this)
            handler.post { if (!stopped) MirrorTouchService.setEditorTracking(this, true) }
            var lastControlState: Boolean? = null
            var lastEditor: VideoWire.EditorFocus? = null
            while (!stopped) {
                if (screenDimming) dimmingState.getAndSet(null)?.let(writer::updateDimming)
                val requested = resizedTo.getAndSet(null)?.takeIf { it != source }
                val request = incomingQuality.getAndSet(null)
                val feedback = incomingFeedback.getAndSet(null)?.takeIf { it.viewportId == viewport.id }
                val now = SystemClock.elapsedRealtime()
                val changes = quality.update(now, request, feedback, writer.congestedRecently(now))
                val nextMode = if (changes.resize || requested != null) quality.mode(requested ?: source) else mode
                if (requested != null || nextMode != mode) {
                    inputViewport.set(null)
                    touches.release()
                    source = requested ?: source
                    viewport = VideoWire.Viewport(viewport.id + 1, source.width, source.height)
                    writer.discardVideo()
                    mode = nextMode
                    resize(mode, viewport, density)
                    inputViewport.set(viewport.takeIf { source == realDisplaySize() })
                }
                if (changes.bitrateChanged) {
                    encoder?.setBitrate(if (quality.reducedBitrate) mode.bitrate * 3 / 4 else mode.bitrate)
                }
                val controlReady = inputViewport.get() != null && MirrorTouchService.connected != null
                if (controlReady != lastControlState) {
                    if (!controlReady) touches.release()
                    writer.updateControl(controlReady)
                    lastControlState = controlReady
                }
                val currentEncoder = checkNotNull(encoder)
                if (writer.needsRecoveryKeyFrame(now) || (feedback?.overdue == true && feedback.viewportId == viewport.id)) {
                    currentEncoder.requestSyncFrame()
                }
                currentEncoder.drain(writer)
                if (currentEncoder.formatSent) {
                    val focus = if (controlReady) MirrorTouchService.connected?.editorFocus else null
                    val editor = (focus ?: VideoWire.EditorFocus(0, 0, false, false)).copy(viewportId = viewport.id)
                    if (editor != lastEditor) {
                        writer.updateEditor(editor)
                        lastEditor = editor
                    }
                }
            }
        } finally {
            close()
            stream?.join()
            audio?.close()
            handler.post { MirrorTouchService.setEditorTracking(this, false) }
            inputViewport.set(null)
            touches.release()
            display?.release()
            encoder?.close()
            projection.unregisterCallback(callback)
            projection.stop()
        }
    }

    private fun resize(mode: ScreenStreamQuality.Mode, viewport: VideoWire.Viewport, density: Int) {
        val currentDisplay = checkNotNull(display)
        currentDisplay.surface = null
        encoder?.close()
        encoder = null
        val replacement = Encoder(mode, viewport)
        encoder = replacement
        currentDisplay.resize(mode.size.width, mode.size.height, density)
        currentDisplay.surface = replacement.surface
    }

    @Suppress("DEPRECATION")
    private fun realDisplaySize(): Size {
        if (Build.VERSION.SDK_INT >= 30) {
            val defaultDisplay = context.getSystemService(DisplayManager::class.java).getDisplay(0)
            val displayContext = context.createDisplayContext(defaultDisplay)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION, null)
            val bounds = displayContext.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return Size(bounds.width(), bounds.height())
        }
        val windows = context.getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics().also(windows.defaultDisplay::getRealMetrics)
        return Size(metrics.widthPixels, metrics.heightPixels)
    }

    fun close() {
        stopped = true
        inputViewport.set(null)
        touches.release()
        runCatching { connection?.close() }
    }

    private class Encoder(private val mode: ScreenStreamQuality.Mode, private val viewport: VideoWire.Viewport) {
        private val size = mode.size
        private val codec = if (mode.codecName == null) MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        else MediaCodec.createByCodecName(mode.codecName)
        val surface: Surface
        private val info = MediaCodec.BufferInfo()
        private var lastSyncRequestMs = -1_000L
        var formatSent = false
            private set

        init {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, mode.bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, mode.fps)
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, mode.fps.toFloat())
                setInteger(MediaFormat.KEY_OPERATING_RATE, mode.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            }
            var input: Surface? = null
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                input = codec.createInputSurface()
                codec.start()
                surface = input
            } catch (error: Exception) {
                input?.release()
                codec.release()
                throw error
            }
        }

        fun drain(output: ScreenStreamOutput) {
            val index = codec.dequeueOutputBuffer(info, 8_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                val sps = format.getByteBuffer("csd-0")?.toBytes()
                if (sps != null && sps.isNotEmpty()) {
                    sendFormat(output, sps, format.getByteBuffer("csd-1")?.toBytes() ?: ByteArray(0))
                }
                return
            }
            if (index < 0) return
            try {
                if (info.size <= 0) return
                val data = checkNotNull(codec.getOutputBuffer(index)).duplicate().apply {
                    position(info.offset)
                    limit(info.offset + info.size)
                }.toBytes()
                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    if (!formatSent) sendFormat(output, data, ByteArray(0))
                } else if (formatSent) {
                    val keyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    output.offer(VideoWire.Frame(info.presentationTimeUs, keyFrame, data))
                }
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
        }

        private fun sendFormat(output: ScreenStreamOutput, sps: ByteArray, pps: ByteArray) {
            output.setFormat(VideoWire.Format(size.width, size.height, viewport, sps, pps, encoderFps = mode.fps))
            formatSent = true
            Log.i("AuraScreenSender", "Streaming AVC ${size.width}x${size.height} at ${mode.fps} fps, ${mode.bitrate} bps using ${codec.name}")
        }

        fun setBitrate(bps: Int) {
            runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) }) }
        }

        fun requestSyncFrame() {
            val now = SystemClock.elapsedRealtime()
            if (now - lastSyncRequestMs < 250L) return
            lastSyncRequestMs = now
            runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        }

        fun close() {
            runCatching { codec.stop() }
            codec.release()
            surface.release()
        }

        private fun java.nio.ByteBuffer.toBytes() = duplicate().let { buffer -> ByteArray(buffer.remaining()).also(buffer::get) }
    }
}
