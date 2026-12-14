package com.auradevices.sender

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.auradevices.wire.VideoWire

internal class CaptureService : Service() {
    private var capture: ScreenCapture? = null
    private val brightness by lazy { ShareBrightness(this) { capture?.updateDimming(it) } }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP_ACTION) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (capture != null) return START_NOT_STICKY
        val consent = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_CONSENT, Intent::class.java)
        else intent?.getParcelableExtra<Intent>(EXTRA_CONSENT)
        val address = intent?.getStringExtra(EXTRA_ADDRESS)
        val receiver = intent?.getStringExtra(EXTRA_RECEIVER)
        val port = intent?.getIntExtra(EXTRA_PORT, 0) ?: 0
        if (consent == null || address == null || receiver == null || port !in 1..65535) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        ShareBrightness.restore(this)
        receiverName = intent.getStringExtra(EXTRA_RECEIVER_NAME)
        publish(true, "AURA에 연결하는 중입니다.")
        val audioChoice = VideoWire.AudioStatus.entries.getOrNull(intent.getIntExtra(EXTRA_AUDIO_CHOICE, 0))
            ?: VideoWire.AudioStatus.OFF
        val session = ScreenCapture(applicationContext, Activity.RESULT_OK, consent, address, port, receiver, audioChoice,
            onStreamingStarted = { activeCapture ->
                mainExecutor.execute {
                    if (capture === activeCapture && !activeCapture.stopped) brightness.start()
                }
            },
        ) { update ->
            mainExecutor.execute { if (capture != null) publish(true, update) }
        }
        capture = session
        Thread({
            var result = "화면 공유가 종료되었습니다."
            try {
                session.run()
            } catch (error: Exception) {
                if (!session.stopped) {
                    Log.w("AuraScreenSender", "Screen sharing ended", error)
                    result = "화면 전송이 중단됐습니다. AURA 수신 창을 확인하고 다시 연결하세요."
                }
            } finally {
                mainExecutor.execute {
                    if (capture === session) {
                        capture = null
                        brightness.stop()
                        publish(false, result)
                        stopSelf()
                    }
                }
            }
        }, "aura-screen-capture").start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        brightness.stop()
        capture?.let {
            capture = null
            it.close()
            publish(false, "화면 공유가 종료되었습니다.")
        }
        super.onDestroy()
    }

    private fun publish(running: Boolean, text: String) {
        if (!running) receiverName = null
        active = running
        message = text
        sendBroadcast(Intent(STATE_CHANGED).setPackage(packageName))
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "AURA 화면 공유", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, SenderActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(STOP_ACTION), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("AURA에 화면 공유 중")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "공유 종료", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        const val EXTRA_CONSENT = "captureConsent"
        const val EXTRA_ADDRESS = "address"
        const val EXTRA_PORT = "receiverPort"
        const val EXTRA_RECEIVER = "receiverIdentity"
        const val EXTRA_RECEIVER_NAME = "receiverName"
        const val EXTRA_AUDIO_CHOICE = "audioChoice"
        const val STATE_CHANGED = "com.auradevices.sender.CAPTURE_STATE"
        private const val STOP_ACTION = "com.auradevices.sender.STOP_CAPTURE"
        private const val CHANNEL_ID = "screen-share"
        private const val NOTIFICATION_ID = 1

        @Volatile var active: Boolean = false
            private set
        @Volatile var message: String = "연결 대기 중"
            private set
        @Volatile var receiverName: String? = null
            private set
    }
}
