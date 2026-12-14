package com.auradevices.mirror

import androidx.activity.ComponentActivity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Button
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import com.auradevices.wire.MirrorTls
import com.auradevices.wire.MirrorLog
import com.auradevices.wire.MirrorPairStore
import com.auradevices.wire.MirrorService
import com.auradevices.wire.VideoWire
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ArrayBlockingQueue
import javax.net.ssl.SSLSocket

internal class AndroidMirrorActivity : ComponentActivity(), TextureView.SurfaceTextureListener {
    private lateinit var picture: MirrorPicture
    private lateinit var addressText: TextView
    private lateinit var pairingButton: Button
    private lateinit var pairingCard: LinearLayout
    private lateinit var receiverLabel: TextView
    private lateinit var statusText: TextView
    private lateinit var screen: MirrorScreen
    private lateinit var mirrorWindow: MirrorWindow
    private lateinit var input: MirrorTouch
    private lateinit var controls: MirrorControls
    private var receiver: AndroidReceiver? = null
    private var videoSurface: Surface? = null
    private var started = false
    private var pictureFormat: VideoWire.Format? = null
    private var senderControl = false
    private var videoVisible = false
    private val connections by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkChanges = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = syncReceiver()
        override fun onLost(network: Network) = syncReceiver()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Include the decoder image in the window projection used by the XR compositor.
        val video = TextureView(this).apply { surfaceTextureListener = this@AndroidMirrorActivity }
        screen = MirrorScreen(this, "Android", "", video)
        mirrorWindow = MirrorWindow(this, screen)
        addressText = mirrorText("", 20f, 28f, medium = true).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        addressText.id = R.id.android_mirror_pairing
        receiverLabel = mirrorText(AuraCastIdentity.displayName(this), 24f, 32f, medium = true)
        statusText = mirrorText("같은 Wi-Fi에서 폰의 AuraCast를 열어주세요.", 16f, 24f, R.color.mirror_secondary)
        screen.waiting.addAction(mirrorCard().apply {
            addView(receiverLabel)
            addView(statusText)
        })
        pairingCard = mirrorCard().apply {
            visibility = View.GONE
            addView(mirrorText("폰에서 이 AURA를 선택한 뒤 연결 코드를 입력하세요. 목록에 없으면 주소를 입력하세요.",
                14f, 20f, R.color.mirror_secondary))
            addView(addressText)
            addView(mirrorButton("주소와 코드 복사") {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("AURA 연결 정보", addressText.text))
            })
        }
        pairingButton = mirrorButton("연결 코드 보기") {
            pairingCard.visibility = if (pairingCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }.apply { isEnabled = false }
        screen.waiting.addAction(pairingButton)
        screen.waiting.addAction(pairingCard)
        picture = screen.picture
        controls = MirrorControls(this, picture, airPlay = false) { picture.bounds != null }
        controls.onNavigationLayoutChanged = mirrorWindow::refreshControls
        controls.addControls(screen.controls, ::endVideo)
        controls.addAndroidInputSetup(screen.waiting)
        screen.waiting.addAction(mirrorButton("뒤로") { finish() })
        input = MirrorTouch(this, { picture.bounds }, { videoVisible && senderControl && hasWindowFocus() }) { action, point ->
            pictureFormat?.let { format ->
                receiver?.sendTouch(format, VideoWire.Touch(action, format.viewport.id, point.x, point.y))
            }
        }
        picture.onGeometryChanged = {
            input.cancel()
            controls.invalidateFrame()
            picture.post { controls.positionControls() }
        }
        picture.setOnTouchListener(input)
        setContentView(screen)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (!controls.back()) finish()
        }
    }

    private fun endVideo() {
        receiver?.closeStream()
        endSession()
    }

    override fun onStart() {
        super.onStart()
        started = true
        controls.activate()
        connections.registerDefaultNetworkCallback(networkChanges)
        startReceiver()
    }

    override fun onStop() {
        started = false
        connections.unregisterNetworkCallback(networkChanges)
        stopReceiver()
        controls.stop()
        super.onStop()
    }

    override fun onDestroy() {
        videoSurface?.release()
        videoSurface = null
        controls.close()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::input.isInitialized) input.cancel()
        if (hasFocus && ::controls.isInitialized) controls.showRemoteKeyboard()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        controls.permissionsResult(requestCode, grantResults)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        videoSurface = Surface(texture)
        startReceiver()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (receiver != null) stopReceiver()
        videoSurface?.release()
        videoSurface = null
        return true
    }

    private fun syncReceiver() = runOnUiThread { startReceiver() }

    private fun startReceiver() {
        if (!started) return
        val surface = videoSurface?.takeIf { it.isValid } ?: return
        val network = connections.activeNetwork
        val isWifi = connections.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val address = connections.getLinkProperties(network)?.linkAddresses?.map { it.address }
            ?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        if (network == null || !isWifi || address == null) {
            if (receiver != null) stopReceiver()
            statusText.text = "AURA와 송신 기기를 같은 Wi-Fi에 연결하세요."
            return
        }
        if (receiver?.address == address && receiver?.network == network) return
        if (receiver != null) stopReceiver()
        val instance = AndroidReceiver(applicationContext, network, address, surface) { source, update ->
            runOnUiThread {
                if (receiver === source) {
                    when (update) {
                        is AndroidReceiver.Update.Pairing -> {
                            addressText.text = update.value
                            pairingButton.isEnabled = true
                        }
                        is AndroidReceiver.Update.Name -> receiverLabel.text = update.value
                        is AndroidReceiver.Update.Status -> statusText.text = update.value
                        is AndroidReceiver.Update.Audio -> controls.updateAudioStatus(update.value)
                        is AndroidReceiver.Update.Dimming -> controls.bindScreenDimming(update.state, source::setScreenDimming)
                        is AndroidReceiver.Update.Source -> {
                            controls.beginSource(update.senderId, update.senderName)
                            controls.androidText = { focus, operation ->
                                if (videoVisible && senderControl && pictureFormat?.viewport?.id == focus.viewportId) {
                                    source.sendText(VideoWire.TextInput(focus.viewportId, focus.revision, operation))
                                } else false
                            }
                            controls.androidNavigation = if (update.navigation) { action ->
                                if (videoVisible && senderControl) {
                                    input.cancel()
                                    source.sendNavigation(action)
                                } else false
                            } else null
                        }
                        is AndroidReceiver.Update.Quality -> controls.bindVideoQuality(update.value, update.supports70Percent) {
                            source.setQuality(update.senderId, it)
                        }
                        is AndroidReceiver.Update.Fps -> if (pictureFormat === update.format) {
                            controls.showVideoStats(update.format, update.received, update.output)
                        }
                        is AndroidReceiver.Update.Picture -> {
                            if (!source.isCurrentPicture(update.format)) return@runOnUiThread
                            input.cancel()
                            pictureFormat = update.format
                            controls.showVideoStats(update.format, null)
                            picture.show(update.format.width, update.format.height,
                                update.format.viewport.width, update.format.viewport.height)
                            presentVideo()
                            picture.post { controls.frameReady() }
                        }
                        is AndroidReceiver.Update.Control -> {
                            senderControl = update.enabled
                            if (!senderControl) {
                                input.cancel()
                                controls.invalidateFrame()
                            }
                        }
                        is AndroidReceiver.Update.Editor -> controls.updateRemoteEditor(update.focus)
                        AndroidReceiver.Update.ResetPicture -> clearPicture()
                        AndroidReceiver.Update.SessionEnded -> endSession()
                    }
                }
            }
        }
        receiver = instance
        controls.bindAudioControls(instance::mute, instance::setSyncOffset)
        instance.start()
    }

    private fun stopReceiver() {
        endSession()
        receiver?.close()
        receiver = null
        controls.bindAudioControls(null)
        addressText.text = ""
        pairingButton.isEnabled = false
        pairingCard.visibility = View.GONE
    }

    private fun endSession() {
        clearPicture()
        controls.bindVideoQuality(null)
        controls.bindScreenDimming(null)
        controls.androidNavigation = null
        controls.androidText = null
        senderControl = false
        videoVisible = false
        controls.endSession()
        screen.showVideo(false)
        mirrorWindow.showWaiting()
    }

    private fun presentVideo() {
        val format = pictureFormat ?: return
        videoVisible = true
        screen.showVideo(true)
        mirrorWindow.show(format.viewport.width, format.viewport.height)
        statusText.text = "안드로이드 화면 수신 중"
    }

    private fun clearPicture() {
        input.cancel()
        pictureFormat = null
        controls.showVideoStats(null, null)
        picture.clear()
    }
}

private class AndroidReceiver(
    private val context: Context,
    val network: Network,
    val address: Inet4Address,
    private val surface: Surface,
    private val report: (AndroidReceiver, Update) -> Unit,
) {
    sealed interface Update {
        data class Name(val value: String) : Update
        data class Pairing(val value: String) : Update
        data class Status(val value: String) : Update
        data class Audio(val value: String) : Update
        data class Dimming(val state: VideoWire.DimmingState) : Update
        data class Source(val senderId: String?, val senderName: String?, val navigation: Boolean) : Update
        data class Quality(val senderId: String, val value: VideoWire.Quality, val supports70Percent: Boolean) : Update
        data class Fps(val format: VideoWire.Format, val received: Int, val output: Int) : Update
        data class Picture(val format: VideoWire.Format) : Update
        data class Control(val enabled: Boolean) : Update
        data class Editor(val focus: VideoWire.EditorFocus) : Update
        data object ResetPicture : Update
        data object SessionEnded : Update
    }

    @Volatile private var closed = false
    @Volatile private var host: MirrorTls.Host? = null
    @Volatile private var stream: SSLSocket? = null
    @Volatile private var outgoingTouches: ViewportTouchQueue? = null
    @Volatile private var outgoingNavigation: ArrayBlockingQueue<VideoWire.Navigation>? = null
    @Volatile private var outgoingText: ArrayBlockingQueue<VideoWire.TextInput>? = null
    @Volatile private var outgoingDimming: AtomicReference<VideoWire.Dimming>? = null
    private val pairings = MirrorPairStore(context)
    private val qualityPreferences = context.getSharedPreferences("android-stream-quality", Context.MODE_PRIVATE)
    private data class QualitySession(
        val senderId: String,
        val supports70Percent: Boolean,
        val pending: AtomicReference<VideoWire.Quality> = AtomicReference(),
    )
    @Volatile private var qualitySession: QualitySession? = null
    private val audio = MirrorAudioPlayback(context, syncVideoWhileAudible = true) { report(this, Update.Audio(it)) }

    fun mute(value: Boolean) = audio.mute(value)
    fun setSyncOffset(valueMs: Int) = audio.setSyncOffset(valueMs)

    fun start() {
        Thread(::runServer, "android-mirror-receiver").start()
    }

    private fun runServer() {
        try {
            val listener = MirrorTls.host(address)
            host = listener
            listener.socket.use { server ->
                if (closed) return
                report(this, Update.Pairing("주소 ${address.hostAddress}\n코드 ${listener.code}"))
                status("같은 Wi-Fi에서 폰의 AuraCast를 열어주세요.")
                Log.i(TAG, "Android mirror receiver listening")
                val advertisement = runCatching {
                    MirrorService.advertise(context, network, listener, AuraCastIdentity.displayName(context)) {
                        report(this, Update.Name(it))
                    }
                }
                    .onFailure { Log.w(TAG, "Android receiver discovery unavailable", it) }.getOrNull()
                try {
                    while (!closed) {
                        val client = server.accept() as SSLSocket
                        stream = client
                        client.use {
                            if (!closed) receive(listener, client)
                        }
                        stream = null
                    }
                } finally {
                    advertisement?.close()
                }
            }
        } catch (error: Exception) {
            if (!closed) {
                Log.e(TAG, "Could not open receiver", error)
                status("수신기를 열 수 없습니다. Wi-Fi를 확인하고 다시 여세요.")
            }
        }
    }

    private fun receive(listener: MirrorTls.Host, client: SSLSocket) {
        var writer: Thread? = null
        var streaming = false
        try {
            client.soTimeout = MirrorTls.TIMEOUT_MS
            client.tcpNoDelay = true
            client.startHandshake()
            val input = DataInputStream(BufferedInputStream(client.inputStream, 65536))
            val output = DataOutputStream(client.outputStream)
            val session = listener.acceptHello(input, output, pairings)
            if (!session.streaming) {
                Log.i(TAG, "Saved device authenticated")
                status("폰에서 화면 공유를 허용하세요.")
                return
            }
            streaming = true
            report(this, Update.Source(session.senderId, session.senderName, session.navigation))
            val activeQuality = if (session.quality) {
                val sender = checkNotNull(session.senderId)
                val defaults = VideoWire.defaultQuality
                val percentKey = "$sender-percent"
                val saved = runCatching {
                    val storedPercent = qualityPreferences.getInt(percentKey, defaults.percent)
                    val fps = qualityPreferences.getInt("$sender-fps", defaults.fps)
                    val currentPercent = if (storedPercent == 75) defaults.percent else storedPercent
                    VideoWire.Quality(currentPercent, fps).also {
                        if (currentPercent != storedPercent) {
                            qualityPreferences.edit().putInt(percentKey, currentPercent).apply()
                        }
                    }
                }.getOrDefault(defaults)
                val applied = saved.forSender(session.supports70Percent)
                VideoWire.writeQuality(output, applied)
                QualitySession(sender, session.supports70Percent).also {
                    qualitySession = it
                    report(this, Update.Quality(sender, saved, it.supports70Percent))
                }
            } else null
            audio.status(if (session.audio) "소리 수신 대기 중" else "이 송신기는 소리를 지원하지 않습니다")
            client.soTimeout = 0
            val queue = ViewportTouchQueue()
            outgoingTouches = queue
            val navigation = if (session.navigation) ArrayBlockingQueue<VideoWire.Navigation>(8) else null
            outgoingNavigation = navigation
            val text = if (session.directText) ArrayBlockingQueue<VideoWire.TextInput>(64) else null
            outgoingText = text
            val dimming = if (session.screenDimming) AtomicReference<VideoWire.Dimming>() else null
            outgoingDimming = dimming
            status("폰 화면을 받는 중입니다.")
            var viewportId = 0
            var audioGeneration = 0
            val displayed = AtomicReference<VideoWire.Format>()
            AndroidVideoRenderer(surface, audio::videoTimeNs, { format ->
                if (queue.isCurrent(format) && outgoingTouches === queue) {
                    displayed.set(format)
                    report(this, Update.Picture(format))
                }
            }, { error ->
                Log.w(TAG, "Decoder closed the session", error)
                runCatching { client.close() }
            }).use { renderer ->
                writer = Thread({
                    try {
                        var sampledFormat: VideoWire.Format? = null
                        var lastSampleMs = SystemClock.elapsedRealtime()
                        var lastStatsLogMs = lastSampleMs
                        while (!closed && !client.isClosed) {
                            activeQuality?.pending?.getAndSet(null)?.let { VideoWire.writeQuality(output, it) }
                            dimming?.getAndSet(null)?.let { VideoWire.writeDimming(output, it) }
                            val touch = queue.poll(if (text != null && text.isNotEmpty()) 0 else 35)
                            if (touch != null) VideoWire.writeTouch(output, touch)
                            else navigation?.poll()?.let { VideoWire.writeNavigation(output, it) }
                            text?.poll()?.let { VideoWire.writeTextInput(output, it) }
                            if (activeQuality != null) renderer.takeRecoveryRequest()?.let {
                                VideoWire.writeVideoFeedback(output, VideoWire.VideoFeedback(it, overdue = true))
                            }
                            val now = SystemClock.elapsedRealtime()
                            val format = displayed.get()?.takeIf(queue::isCurrent)
                            if (format !== sampledFormat) {
                                sampledFormat = format
                                lastSampleMs = now
                                renderer.sample()
                            } else if (format != null && now - lastSampleMs >= 1_000) {
                                val (received, submitted, overdue, queueWaitMs) = renderer.sample()
                                val duration = now - lastSampleMs
                                fun fps(frames: Int) = ((frames * 1_000L + duration / 2) / duration).toInt()
                                val receivedFps = fps(received)
                                val outputFps = fps(submitted)
                                lastSampleMs = now
                                if (outgoingTouches === queue) report(this, Update.Fps(format, receivedFps, outputFps))
                                if (MirrorLog.verbose && now - lastStatsLogMs >= 5_000) {
                                    MirrorLog.detail(TAG) {
                                        "Viewport=${format.viewport.id} receivedFps=$receivedFps " +
                                            "outputFps=$outputFps maxFrameQueueMs=$queueWaitMs overdue=$overdue"
                                    }
                                    lastStatsLogMs = now
                                }
                                if (activeQuality != null) {
                                    VideoWire.writeVideoFeedback(output, VideoWire.VideoFeedback(format.viewport.id, overdue))
                                }
                            }
                        }
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } catch (error: Exception) {
                        if (!closed) Log.w(TAG, "Input link closed", error)
                        runCatching { client.close() }
                    }
                }, "android-mirror-input-writer").apply { start() }
                while (!closed) {
                    when (val packet = VideoWire.read(input, audio = session.audio, navigation = session.navigation,
                        pcmAudio = session.pcmAudio, directText = session.directText, screenDimming = session.screenDimming)) {
                        is VideoWire.DimmingState -> report(this, Update.Dimming(packet))
                        is VideoWire.Control -> report(this, Update.Control(packet.enabled))
                        is VideoWire.EditorFocus -> if (packet.viewportId == viewportId) report(this, Update.Editor(packet))
                        is VideoWire.Format -> {
                            viewportId = packet.viewport.id
                            queue.replaceFormat(packet)
                            report(this, Update.ResetPicture)
                            renderer.feed(packet)
                        }
                        is VideoWire.Frame -> {
                            activeAudioSyncProbe()?.androidVideoReceived(packet.timestampUs)
                            renderer.feed(packet)
                        }
                        is VideoWire.AudioFormat -> if (packet.generation > audioGeneration) {
                            audioGeneration = packet.generation
                            val config = packet.config.takeIf { packet.codec == VideoWire.AudioCodec.AAC_LC }
                            audio.start(MirrorAudioFormat(packet.sampleRate, packet.channels, config))
                        }
                        is VideoWire.AudioFrame -> if (packet.generation == audioGeneration) {
                            activeAudioSyncProbe()?.androidAudioReceived(packet.timestampUs)
                            audio.submit(packet.data, 0, packet.data.size, packet.timestampUs)
                        }
                        is VideoWire.AudioStatus -> {
                            if (packet != VideoWire.AudioStatus.WAITING) audio.reset()
                            audio.status(when (packet) {
                                VideoWire.AudioStatus.OFF -> "송신 기기에서 소리 공유를 껐습니다"
                                VideoWire.AudioStatus.WAITING -> "소리 수신 대기 중"
                                VideoWire.AudioStatus.DENIED -> "송신 기기에서 소리 권한을 허용하지 않았습니다"
                                VideoWire.AudioStatus.FAILED -> "송신 기기의 소리를 가져올 수 없습니다"
                            })
                        }
                    }
                }
            }
        } catch (_: EOFException) {
            // The sender stopped sharing.
        } catch (error: Exception) {
            if (!closed) Log.w(TAG, "Android mirror session ended", error)
        } finally {
            outgoingTouches = null
            outgoingNavigation = null
            outgoingText = null
            outgoingDimming = null
            qualitySession = null
            runCatching { client.close() }
            writer?.interrupt()
            if (streaming) {
                audio.reset()
                report(this, Update.SessionEnded)
                if (!closed) status("송신 앱을 다시 연결할 수 있습니다.")
            }
        }
    }

    fun sendTouch(format: VideoWire.Format, touch: VideoWire.Touch) {
        val queue = outgoingTouches ?: return
        if (!queue.offer(format, touch) && touch.action != VideoWire.TouchAction.DRAG_MOVE) {
            // End the session if a required press or release cannot be queued.
            runCatching { stream?.close() }
        }
    }

    fun setQuality(senderId: String, value: VideoWire.Quality) {
        val session = qualitySession?.takeIf { it.senderId == senderId } ?: return
        qualityPreferences.edit().putInt("$senderId-percent", value.percent)
            .putInt("$senderId-fps", value.fps).apply()
        session.pending.set(value.forSender(session.supports70Percent))
    }

    fun sendNavigation(action: VideoWire.Navigation): Boolean = outgoingNavigation?.offer(action) == true

    fun sendText(input: VideoWire.TextInput): Boolean = outgoingText?.offer(input) == true

    fun setScreenDimming(settings: VideoWire.Dimming): Boolean {
        val pending = outgoingDimming ?: return false
        pending.set(settings)
        return true
    }

    fun isCurrentPicture(format: VideoWire.Format) = outgoingTouches?.isCurrent(format) == true

    private fun status(message: String) = report(this, Update.Status(message))

    fun closeStream() {
        runCatching { stream?.close() }
    }

    fun close() {
        closed = true
        audio.close()
        runCatching { stream?.close() }
        runCatching { host?.socket?.close() }
    }

    private companion object { const val TAG = "AuraAndroidMirror" }
}
