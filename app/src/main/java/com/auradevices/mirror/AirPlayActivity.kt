package com.auradevices.mirror

import androidx.activity.ComponentActivity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkProperties
import android.net.NetworkRequest
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import com.auradevices.wire.VideoWire.TouchAction
import com.github.serezhka.airplay.server.AirPlayServer
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.math.sign

internal class AirPlayActivity : ComponentActivity(), TextureView.SurfaceTextureListener {
    private lateinit var picture: MirrorPicture
    private lateinit var screen: MirrorScreen
    private lateinit var mirrorWindow: MirrorWindow
    private lateinit var status: TextView
    private lateinit var receiverLabel: TextView
    private lateinit var receiverGuide: TextView
    private lateinit var help: LinearLayout
    private lateinit var helpButton: Button
    private lateinit var controls: MirrorControls
    private lateinit var keyboardFocus: IpadKeyboardFocusProbe
    private lateinit var input: MirrorTouch
    private lateinit var refreshButton: Button
    private val serverWorker = Executors.newSingleThreadExecutor()
    private var started = false
    private var videoSurface: Surface? = null
    private var server: AirPlayServer? = null
    private var playback: AirPlayPlayback? = null
    private var receiverNetwork: Network? = null
    private val discoveryRetry = Runnable { refreshDiscovery() }
    private var prioritizingBluetoothInput = false
    private val finishBluetoothInputSearch = Runnable { resumeAirPlayBluetoothDiscovery() }
    private val connections by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wifiChanges = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = updateNetwork()
        override fun onLost(network: Network) = updateNetwork()
    }
    private val bluetoothChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            controls.updateIpadBluetooth(intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR))
            refreshBluetoothDiscovery()
        }
    }

    private fun refreshBluetoothDiscovery() {
        if (started) server?.let { serverWorker.execute(it::refreshBluetoothAdvertisement) }
    }

    private fun updateNetwork() = runOnUiThread {
        startReceiver()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val video = TextureView(this).apply { surfaceTextureListener = this@AirPlayActivity }
        screen = MirrorScreen(this, "iPhone · iPad", "", video)
        mirrorWindow = MirrorWindow(this, screen)
        receiverLabel = mirrorText("", 24f, 32f, medium = true).apply { visibility = View.GONE }
        receiverGuide = mirrorText("제어 센터 → 화면 미러링에서 이 이름을 선택하세요.", 16f, 24f,
            R.color.mirror_secondary).apply { visibility = View.GONE }
        status = mirrorText("AirPlay 수신 준비 중", 14f, 20f, R.color.mirror_secondary)
        picture = screen.picture
        controls = MirrorControls(this, picture, airPlay = true) { picture.bounds != null }
        controls.onNavigationLayoutChanged = mirrorWindow::refreshControls
        controls.onIpadInputSearch = ::prioritizeBluetoothInputDiscovery
        controls.onIpadInputReady = ::resumeAirPlayBluetoothDiscovery
        screen.waiting.addAction(mirrorCard().apply {
            addView(mirrorText("화면 미러링", 18f, 24f, medium = true))
            addView(receiverLabel)
            addView(receiverGuide)
            addView(status)
        })
        controls.addIpadInputSetup(screen.waiting)
        keyboardFocus = IpadKeyboardFocusProbe(video, { videoSurface }, controls::updateIpadKeyboardFocus)
        controls.addControls(screen.controls) {
            stopReceiver()
            startReceiver()
        }
        refreshButton = mirrorButton("검색 갱신") {
            resumeAirPlayBluetoothDiscovery()
            if (server != null) {
                showStatus("AirPlay 검색을 갱신하는 중입니다.")
                refreshDiscovery()
            } else {
                startReceiver()
            }
        }
        help = mirrorCard().apply {
            visibility = View.GONE
            addView(mirrorText(
                "두 기기를 같은 Wi-Fi에 연결한 뒤 검색을 갱신하고 화면 미러링 목록을 다시 여세요.\n" +
                    "그래도 보이지 않으면 iPhone·iPad의 설정 → Wi-Fi에서 Wi-Fi를 껐다 켠 뒤 화면 미러링 목록을 다시 열어주세요.",
                14f, 20f, R.color.mirror_secondary))
            addView(refreshButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        helpButton = mirrorButton("목록에 없나요?") {
            val expanded = help.visibility != View.VISIBLE
            help.visibility = if (expanded) View.VISIBLE else View.GONE
            helpButton.isSelected = expanded
        }
        screen.waiting.addAction(helpButton)
        screen.waiting.addAction(help)
        screen.waiting.addAction(mirrorButton("뒤로") { finish() })
        input = MirrorTouch(
            this, { picture.bounds }, controls::canPoint,
            swipeScroll = controls::scrollSwipe,
            prepare = controls::preparePointer,
            send = { action, point ->
                controls.point(action, point)
                if (action == TouchAction.TAP && controls.ipadAutoKeyboardEnabled && controls.canPoint()) {
                    keyboardFocus.afterRemoteTap()
                }
            },
        )
        picture.onGeometryChanged = {
            input.cancel()
            controls.invalidateFrame()
            keyboardFocus.cancel()
            picture.post {
                controls.positionControls()
                if (picture.bounds != null) controls.frameReady()
            }
        }
        picture.setOnTouchListener(input)
        picture.setOnGenericMotionListener { _, event ->
            val position = picture.bounds?.map(event.x, event.y, false)
            if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
                return@setOnGenericMotionListener controls.moveRelativePointer(
                    position.takeIf { event.actionMasked == MotionEvent.ACTION_HOVER_MOVE },
                )
            }
            if (event.actionMasked != MotionEvent.ACTION_SCROLL || position == null) return@setOnGenericMotionListener false
            val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            delta.isFinite() && delta != 0f && controls.scroll(delta.roundToInt().takeIf { it != 0 } ?: delta.sign.toInt(), position)
        }
        setContentView(screen)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (!controls.back()) finish()
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        controls.activate()
        connections.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiChanges,
        )
        registerReceiver(bluetoothChanges, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), RECEIVER_EXPORTED)
        startReceiver()
    }

    override fun onStop() {
        started = false
        resumeAirPlayBluetoothDiscovery()
        connections.unregisterNetworkCallback(wifiChanges)
        unregisterReceiver(bluetoothChanges)
        stopReceiver()
        controls.stop()
        super.onStop()
    }

    override fun onDestroy() {
        releaseVideoSurface()
        controls.close()
        serverWorker.shutdown()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::input.isInitialized) {
            input.cancel()
            controls.cancelPointer()
            keyboardFocus.cancel()
        } else if (hasFocus && started) {
            controls.frameReady()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        controls.permissionsResult(requestCode, grantResults)
        refreshBluetoothDiscovery()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        videoSurface = Surface(texture)
        startReceiver()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (server != null) stopReceiver()
        releaseVideoSurface()
        return true
    }

    private fun releaseVideoSurface() {
        videoSurface?.release()
        videoSurface = null
    }

    private fun startReceiver() {
        if (!started) return
        val surface = videoSurface?.takeIf { it.isValid } ?: return
        val network = sequenceOf(connections.activeNetwork, receiverNetwork)
            .plus(connections.allNetworks.asSequence()).filterNotNull()
            .firstOrNull { connections.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        if (server != null && receiverNetwork == network) {
            refreshBluetoothDiscovery()
            return
        }
        if (server != null) stopReceiver()
        if (network == null) {
            receiverLabel.visibility = View.GONE
            receiverGuide.visibility = View.GONE
            showStatus("AURA와 iPhone 또는 iPad를 같은 Wi-Fi에 연결하세요.")
            return
        }
        val id = AuraCastIdentity.airPlayDeviceId(this)
        val receiverName = AuraCastIdentity.displayName(this)
        receiverLabel.visibility = View.GONE
        receiverGuide.visibility = View.GONE
        showStatus("AirPlay 수신 준비 중")
        lateinit var renderer: AirPlayPlayback
        val audio = MirrorAudioPlayback(applicationContext) { text ->
            runOnUiThread { if (started && playback === renderer) controls.updateAudioStatus(text) }
        }
        controls.bindAudioControls(audio::mute, audio::setSyncOffset)
        renderer = AirPlayPlayback(surface, { text ->
            runOnUiThread { if (started && playback === renderer) showStatus(text) }
        }, { width, height ->
            runOnUiThread {
                if (started && playback === renderer) {
                    picture.removeCallbacks(discoveryRetry)
                    server?.setWaitingForSender(false)
                    help.visibility = View.GONE
                    helpButton.isSelected = false
                    picture.show(width, height)
                    keyboardFocus.setVideoSize(width, height)
                    screen.showVideo(true)
                    mirrorWindow.show(width, height)
                }
            }
        }, { ended ->
            runOnUiThread {
                if (started && playback === renderer) clearPicture(ended)
            }
        }, audio, onSender = { senderId, senderName ->
            runOnUiThread {
                if (started && playback === renderer) {
                    picture.removeCallbacks(discoveryRetry)
                    server?.setWaitingForSender(false)
                    clearPicture(ended = false)
                    controls.beginIpadSource(senderId, senderName)
                }
            }
        })
        val receiver = AirPlayServer(applicationContext, network, receiverName, id, renderer, { advertisedName ->
            if (started && playback === renderer && picture.bounds == null) {
                receiverLabel.text = advertisedName
                receiverLabel.visibility = View.VISIBLE
                receiverGuide.visibility = View.VISIBLE
                status.visibility = View.GONE
            }
        }, { error ->
            if (started && playback === renderer && picture.bounds == null) showStatus(error)
        })
        playback = renderer
        server = receiver
        if (prioritizingBluetoothInput) receiver.pauseBluetoothDiscoveryForInput(true)
        receiverNetwork = network
        scheduleDiscoveryRetry()
        serverWorker.execute {
            try {
                receiver.start()
            } catch (error: Exception) {
                Log.e("AuraAirPlay", "Receiver startup failed", error)
                receiver.stop()
                runOnUiThread {
                    if (server === receiver) {
                        stopReceiver()
                        showStatus("AirPlay 수신기를 열 수 없습니다. 검색을 다시 시작하세요.")
                    }
                }
            }
        }
    }

    private fun stopReceiver() {
        clearPicture(ended = true)
        picture.removeCallbacks(discoveryRetry)
        playback?.close()
        playback = null
        controls.bindAudioControls(null)
        val receiver = server ?: return
        server = null
        receiverNetwork = null
        serverWorker.execute(receiver::stop)
    }

    private fun clearPicture(ended: Boolean) {
        val hadPicture = picture.bounds != null
        input.cancel()
        picture.clear()
        if (ended) {
            controls.endSession()
            screen.showVideo(false)
            mirrorWindow.showWaiting()
            server?.setWaitingForSender(true)
            scheduleDiscoveryRetry()
            if (hadPicture) showStatus("미러링을 종료했습니다.")
        }
    }

    private fun refreshDiscovery() {
        picture.removeCallbacks(discoveryRetry)
        if (started && picture.bounds == null) server?.let { serverWorker.execute(it::refreshAdvertisement) }
    }

    private fun scheduleDiscoveryRetry() {
        picture.removeCallbacks(discoveryRetry)
        if (started && server != null) picture.postDelayed(discoveryRetry, 8_000)
    }

    private fun prioritizeBluetoothInputDiscovery() {
        prioritizingBluetoothInput = true
        server?.pauseBluetoothDiscoveryForInput(true)
        picture.removeCallbacks(finishBluetoothInputSearch)
        picture.postDelayed(finishBluetoothInputSearch, 120_000)
    }

    private fun resumeAirPlayBluetoothDiscovery() {
        picture.removeCallbacks(finishBluetoothInputSearch)
        if (!prioritizingBluetoothInput) return
        prioritizingBluetoothInput = false
        server?.pauseBluetoothDiscoveryForInput(false)
    }

    private fun showStatus(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
    }
}
