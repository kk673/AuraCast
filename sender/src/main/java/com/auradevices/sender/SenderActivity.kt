package com.auradevices.sender

import android.Manifest
import android.content.pm.PackageManager

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.auradevices.wire.MirrorPairStore
import com.auradevices.wire.MirrorTls
import com.auradevices.wire.VideoWire
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import kotlin.math.roundToInt

internal class SenderActivity : Activity() {
    private data class PendingCapture(val receiver: MirrorPairStore.Receiver, val endpoint: ReceiverSearch.Receiver)

    private val pairings by lazy { MirrorPairStore(this) }
    private val discovery by lazy { ReceiverSearch(this, ::updateReceivers) }
    private val wifi by lazy { applicationContext.getSystemService(WifiManager::class.java) }
    private lateinit var devices: LinearLayout
    private lateinit var deviceList: LinearLayout
    private lateinit var stateTitle: TextView
    private lateinit var address: EditText
    private lateinit var addressError: TextView
    private lateinit var code: EditText
    private lateinit var codeError: TextView
    private lateinit var connectionForm: LinearLayout
    private lateinit var status: TextView
    private lateinit var wifiNotice: TextView
    private lateinit var send: Button
    private lateinit var shareAudio: Switch
    private lateinit var stop: Button
    private lateinit var search: Button
    private lateinit var manualButton: Button
    private lateinit var touchSettings: Button
    private lateinit var touchGuide: TextView
    private lateinit var sharedControls: LinearLayout
    private var selected: ReceiverSearch.Receiver? = null
    private var pendingCapture: PendingCapture? = null
    private var audioChoice = VideoWire.AudioStatus.OFF
    private var automaticAttempted = false
    private var authenticating = false
    private var manual = false
    private var foreground = false
    private var lastCaptureMessage = ""
    private var discoveryFailed = false
    private var wifiState = WifiManager.WIFI_STATE_UNKNOWN
    private val wifiUnavailable: Boolean
        get() = wifiState == WifiManager.WIFI_STATE_DISABLED ||
            wifiState == WifiManager.WIFI_STATE_DISABLING || wifiState == WifiManager.WIFI_STATE_ENABLING
    private val rows = linkedMapOf<String, Button>()

    private val stateChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateCaptureStatus()
    }
    private val wifiChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WifiManager.WIFI_STATE_CHANGED_ACTION) updateWifiSearch()
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!CaptureService.active) ShareBrightness.restore(this)
        automaticAttempted = savedInstanceState?.getBoolean("automaticAttempted") == true
        val inset = dp(if (resources.configuration.screenWidthDp < 360) 16 else 24)
        val root = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(MeasureSpec.getSize(widthMeasureSpec), dp(480))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(getColor(R.color.mirror_background))
            setPadding(inset, inset, inset, inset)
            addView(root, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(inset + bars.left, inset + bars.top, inset + bars.right, inset + bars.bottom)
                } else {
                    view.setPadding(inset + insets.systemWindowInsetLeft, inset + insets.systemWindowInsetTop,
                        inset + insets.systemWindowInsetRight, inset + insets.systemWindowInsetBottom)
                }
                insets
            }
        })
        val heading = TextView(this).apply {
            text = "AuraCast"
            textSize = 32f
            applyLineHeight(40f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.mirror_text))
        }
        fun stateDescription() = TextView(this).apply {
            textSize = 14f
            applyLineHeight(20f)
            setTextColor(getColor(R.color.mirror_secondary))
        }
        status = stateDescription().apply { text = "같은 Wi-Fi에서 AURA를 찾는 중입니다." }
        wifiNotice = stateDescription()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(72)
            addView(heading, LinearLayout.LayoutParams(-1, -2))
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        fun append(view: View, gap: Int = 8) {
            actions.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(gap) })
        }
        val state = card()
        stateTitle = TextView(this).apply {
            textSize = 20f
            applyLineHeight(28f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(R.color.mirror_text))
        }
        state.addView(stateTitle)
        state.addView(status)
        state.addView(wifiNotice)
        sharedControls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        state.addView(sharedControls)
        append(state, 0)
        deviceList = card().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        devices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deviceList.addView(devices, LinearLayout.LayoutParams(-1, -2))
        append(deviceList)
        address = field(R.id.receiver_address, "AURA IPv4 주소", InputType.TYPE_CLASS_PHONE)
        code = field(R.id.receiver_code, "연결 코드", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        addressError = fieldError(address)
        codeError = fieldError(code)
        send = button("화면 공유 시작", accent = true, action = ::startSelected)
        shareAudio = Switch(this).apply {
            text = "소리도 공유"
            minHeight = dp(48)
            contentDescription = "앱에서 재생되는 소리를 AURA로 공유합니다"
            val preferences = getSharedPreferences("capture", MODE_PRIVATE)
            isChecked = preferences.getBoolean("share-playback", true)
            setOnCheckedChangeListener { _, enabled -> preferences.edit().putBoolean("share-playback", enabled).apply() }
        }
        connectionForm = card().apply {
            addView(address, LinearLayout.LayoutParams(-1, -2))
            addView(addressError, LinearLayout.LayoutParams(-1, -2))
            addView(code, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            addView(codeError, LinearLayout.LayoutParams(-1, -2))
            addView(shareAudio, LinearLayout.LayoutParams(-1, -2))
            addView(send, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        append(connectionForm)
        stop = button("공유 종료") { stopService(Intent(this, CaptureService::class.java)) }
        sharedControls.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        search = button("다시 찾기") {
            if (wifiUnavailable) {
                try {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, "휴대전화 설정에서 Wi-Fi를 켜세요.", Toast.LENGTH_SHORT).show()
                }
            } else {
                automaticAttempted = false
                discoveryFailed = false
                manual = false
                status.text = "같은 Wi-Fi에서 AURA를 찾는 중입니다."
                discovery.stop()
                updateWifiSearch(startSearch = true)
            }
        }
        manualButton = button("주소 직접 입력") {
            automaticAttempted = true
            manual = !manual
            status.text = if (manual) "AURA에서 연결 코드 보기를 열어 주소와 코드를 확인하세요."
                else "같은 Wi-Fi에서 AURA를 선택하세요."
            showState()
            if (manual) address.requestFocus()
        }
        touchSettings = button("원격 조작 허용", action = ::openTouchSettings)
        touchGuide = TextView(this).apply {
            setText(R.string.mirror_touch_permission_guide)
            textSize = 13f
            applyLineHeight(18f)
            setTextColor(getColor(R.color.mirror_secondary))
            setPadding(dp(4), 0, dp(4), 0)
        }
        sharedControls.addView(touchSettings, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        sharedControls.addView(touchGuide, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        append(search)
        append(manualButton)
        wifiState = wifi?.wifiState ?: WifiManager.WIFI_STATE_UNKNOWN
        showState()
    }

    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        foreground = true
        val filter = IntentFilter(CaptureService.STATE_CHANGED)
        val wifiFilter = IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateChanged, filter, RECEIVER_NOT_EXPORTED)
            registerReceiver(wifiChanged, wifiFilter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(stateChanged, filter)
            registerReceiver(wifiChanged, wifiFilter)
        }
        updateWifiSearch(startSearch = true)
        updateCaptureStatus()
    }

    override fun onStop() {
        foreground = false
        discovery.stop()
        unregisterReceiver(stateChanged)
        unregisterReceiver(wifiChanged)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updateWifiSearch()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("automaticAttempted", automaticAttempted)
        super.onSaveInstanceState(outState)
    }

    private fun updateWifiSearch(startSearch: Boolean = false) {
        val wasUnavailable = wifiUnavailable
        wifiState = wifi?.wifiState ?: WifiManager.WIFI_STATE_UNKNOWN
        if (wifiUnavailable) {
            discovery.stop()
            discoveryFailed = false
            rows.clear()
            devices.removeAllViews()
        } else if ((startSearch || wasUnavailable) && foreground && !CaptureService.active && pendingCapture == null) {
            if (wasUnavailable && !manual) status.text = "같은 Wi-Fi에서 AURA를 찾는 중입니다."
            discovery.start()
        }
        showState()
    }

    private fun updateReceivers(found: List<ReceiverSearch.Receiver>, failed: Boolean) {
        if (wifiUnavailable) return
        discoveryFailed = failed
        val candidates = found.associateBy { it.rowKey() }
        selected?.let { selected = candidates[it.rowKey()] ?: it }
        (rows.keys - candidates.keys).forEach { devices.removeView(rows.remove(it)) }
        candidates.forEach { (key, candidate) ->
            val row = rows.getOrPut(key) {
                button(candidate.name) {
                    val current = rows[key]?.tag as? ReceiverSearch.Receiver ?: return@button
                    automaticAttempted = true
                    if (selected?.rowKey() != current.rowKey()) {
                        allowEnrollment = false
                        code.text.clear()
                    }
                    selected = current
                    manual = false
                    val saved = current.identity?.let(pairings::receiver) != null
                    status.text = if (saved) "저장된 연결을 확인합니다." else "AURA에 표시된 연결 코드를 입력하세요."
                    showState()
                    if (saved) startSelected()
                }.apply {
                    textSize = 18f
                    applyLineHeight(26f)
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    devices.addView(this, LinearLayout.LayoutParams(-1, -2))
                }
            }
            row.text = candidate.name
            row.tag = candidate
        }
        if (failed) status.text = "검색할 수 없습니다. 다시 검색하거나 주소를 입력하세요."
        else if (found.isNotEmpty() && selected == null && !manual) status.text = "공유할 화면을 받을 기기를 선택하세요."
        showState()
        if (automaticAttempted || !foreground || CaptureService.active || pendingCapture != null) return
        val saved = pairings.receivers().singleOrNull() ?: return
        val match = found.firstOrNull { it.identity == saved.identity } ?: return
        automaticAttempted = true
        selected = match
        authenticate(match, saved, null)
    }

    private fun ReceiverSearch.Receiver.rowKey(): String = identity ?: "$address:$port"

    private fun startSelected() {
        val candidate = if (manual) {
            val ip = runCatching { MirrorTls.address(address.text.toString()).hostAddress }.getOrElse {
                showFieldError(address, addressError, "AURA에 표시된 IPv4 주소를 입력하세요.")
                return
            }
            val remembered = pairings.receivers().singleOrNull()
            ReceiverSearch.Receiver(remembered?.name ?: "AuraCast", remembered?.identity, checkNotNull(ip), VideoWire.PORT)
        } else selected ?: return
        val saved = candidate.identity?.let(pairings::receiver)
        val enteredCode = if (saved == null || code.text.isNotBlank()) {
            runCatching { MirrorTls.normalizeCode(code.text.toString()) }.getOrElse {
                showFieldError(code, codeError, "AURA에 표시된 연결 코드를 모두 입력하세요.")
                return
            }
        } else null
        authenticate(candidate, saved, enteredCode)
    }

    private fun authenticate(candidate: ReceiverSearch.Receiver, saved: MirrorPairStore.Receiver?, enteredCode: String?) {
        if (authenticating || pendingCapture != null || CaptureService.active) return
        authenticating = true
        status.text = "${candidate.name}에 연결 중입니다."
        showState()
        Thread({
            val attempt = runCatching {
                val connection = if (enteredCode != null) MirrorTls.client(enteredCode)
                    else MirrorTls.registeredClient(checkNotNull(saved))
                connection.use { client ->
                    client.soTimeout = MirrorTls.TIMEOUT_MS
                    client.connect(InetSocketAddress(MirrorTls.address(candidate.address), candidate.port), MirrorTls.TIMEOUT_MS)
                    client.startHandshake()
                    if (enteredCode != null) {
                        MirrorTls.enroll(client, enteredCode, candidate.name).also(pairings::saveReceiver)
                    } else {
                        val receiver = checkNotNull(saved)
                        MirrorTls.sendRegisteredHello(receiver, DataInputStream(client.inputStream),
                            DataOutputStream(client.outputStream), streaming = false)
                        if (receiver.name != candidate.name) receiver.copy(name = candidate.name).also(pairings::saveReceiver)
                        else receiver
                    }
                }
            }
            runOnUiThread {
                authenticating = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                attempt.onSuccess { receiver ->
                    code.text.clear()
                    if (foreground) requestCapture(PendingCapture(receiver, candidate))
                }.onFailure {
                    allowEnrollment = true
                    status.text = "AURA 연결을 확인할 수 없습니다. 다시 검색하거나 새 연결 코드를 입력하세요."
                }
                showState()
            }
        }, "aura-sender-auth").start()
    }

    private var allowEnrollment = false

    @Suppress("DEPRECATION")
    private fun requestCapture(pending: PendingCapture) {
        pendingCapture = pending
        audioChoice = if (shareAudio.isChecked) VideoWire.AudioStatus.WAITING else VideoWire.AudioStatus.OFF
        if (ShareBrightness.shouldOfferPermission(this)) {
            ShareBrightness.rememberPermissionOffer(this)
            AlertDialog.Builder(this)
                .setTitle("화면 밝기 자동 낮추기")
                .setMessage("화면 공유 중 휴대전화 밝기를 낮추려면 시스템 설정 변경을 한 번 허용해 주세요.")
                .setPositiveButton("권한 설정") { _, _ -> if (!openBrightnessPermission()) requestCapturePermissions() }
                .setNegativeButton("화면 공유 계속") { _, _ -> requestCapturePermissions() }
                .setOnCancelListener {
                    pendingCapture = null
                    showState()
                }
                .show()
        } else requestCapturePermissions()
    }

    private fun requestCapturePermissions() {
        if (audioChoice == VideoWire.AudioStatus.WAITING && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.text = "재생음을 공유하려면 오디오 권한을 허용하세요. 화면만 공유할 수도 있습니다."
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), AUDIO_PERMISSION_REQUEST)
        } else requestProjection()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != AUDIO_PERMISSION_REQUEST || pendingCapture == null) return
        audioChoice = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) VideoWire.AudioStatus.WAITING
            else VideoWire.AudioStatus.DENIED
        requestProjection()
    }

    @Suppress("DEPRECATION")
    private fun requestProjection() {
        val projection = getSystemService(MediaProjectionManager::class.java)
        val consent = if (Build.VERSION.SDK_INT >= 34) {
            projection.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else projection.createScreenCaptureIntent()
        status.text = if (audioChoice == VideoWire.AudioStatus.DENIED) "소리 권한이 없어 화면만 공유합니다."
            else "Android의 화면 공유 창에서 허용을 선택하세요."
        allowEnrollment = false
        startActivityForResult(consent, CAPTURE_REQUEST)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == BRIGHTNESS_PERMISSION_REQUEST) {
            if (pendingCapture != null) requestCapturePermissions()
            return
        }
        if (requestCode != CAPTURE_REQUEST) return
        val pending = pendingCapture
        pendingCapture = null
        if (resultCode == RESULT_OK && data != null && pending != null) {
            startForegroundService(Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_CONSENT, data)
                putExtra(CaptureService.EXTRA_ADDRESS, pending.endpoint.address)
                putExtra(CaptureService.EXTRA_PORT, pending.endpoint.port)
                putExtra(CaptureService.EXTRA_RECEIVER, pending.receiver.identity)
                putExtra(CaptureService.EXTRA_RECEIVER_NAME, pending.endpoint.name)
                putExtra(CaptureService.EXTRA_AUDIO_CHOICE, audioChoice.ordinal)
            })
        } else {
            status.text = "화면 공유를 취소했습니다."
            showState()
        }
    }

    private fun updateCaptureStatus() {
        val message = CaptureService.message
        if (message.isNotEmpty() && (message != lastCaptureMessage || CaptureService.active)) {
            lastCaptureMessage = message
            status.text = message
        }
        showState()
    }

    private fun showState() {
        val active = CaptureService.active
        val target = selected
        val known = if (manual) pairings.receivers().singleOrNull() else target?.identity?.let(pairings::receiver)
        stateTitle.text = when {
            active -> CaptureService.receiverName ?: "화면 공유 중"
            pendingCapture != null -> "화면 공유 허용"
            authenticating -> "연결 확인 중"
            wifiState == WifiManager.WIFI_STATE_ENABLING -> "Wi-Fi를 켜는 중입니다"
            wifiUnavailable -> "Wi-Fi가 꺼져 있습니다"
            manual -> "주소로 연결"
            discoveryFailed -> "AURA 검색 실패"
            target != null -> target.name
            devices.childCount > 0 -> "연결할 AURA 선택"
            else -> "AURA 찾는 중"
        }
        val showWifiNotice = !active && wifiUnavailable
        status.visibility = if (showWifiNotice) View.GONE else View.VISIBLE
        wifiNotice.visibility = if (showWifiNotice) View.VISIBLE else View.GONE
        wifiNotice.text = if (wifiState == WifiManager.WIFI_STATE_ENABLING) "Wi-Fi가 켜지면 AURA를 다시 찾습니다."
            else "Wi-Fi를 켜고 AURA와 같은 네트워크에 연결하세요."
        val showForm = !active && (manual || !wifiUnavailable && target != null)
        connectionForm.visibility = if (showForm) View.VISIBLE else View.GONE
        val idle = !authenticating && pendingCapture == null
        address.visibility = if (manual && !active) View.VISIBLE else View.GONE
        code.visibility = if (showForm && (known == null || allowEnrollment)) View.VISIBLE else View.GONE
        if (address.visibility != View.VISIBLE) addressError.visibility = View.GONE
        if (code.visibility != View.VISIBLE) codeError.visibility = View.GONE
        address.isEnabled = idle
        code.isEnabled = idle
        send.visibility = if (showForm) View.VISIBLE else View.GONE
        send.isEnabled = idle
        shareAudio.isEnabled = idle
        sharedControls.visibility = if (active) View.VISIBLE else View.GONE
        deviceList.visibility = if (active || manual || wifiUnavailable || devices.childCount == 0) View.GONE else View.VISIBLE
        for (index in 0 until devices.childCount) {
            val row = devices.getChildAt(index) as Button
            row.isEnabled = idle
            row.isSelected = (row.tag as ReceiverSearch.Receiver).rowKey() == target?.rowKey()
            val check = if (row.isSelected) android.R.drawable.checkbox_on_background else 0
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, check, 0)
        }
        search.visibility = if (active) View.GONE else View.VISIBLE
        search.isEnabled = idle
        search.text = if (wifiUnavailable) "Wi-Fi 설정 열기" else "다시 찾기"
        manualButton.visibility = if (active) View.GONE else View.VISIBLE
        manualButton.isEnabled = idle
        manualButton.text = if (manual) "검색 목록으로" else "주소 직접 입력"
        touchSettings.text = if (MirrorTouchService.connected != null) "원격 조작 허용됨" else "원격 조작 허용"
        touchGuide.visibility = if (MirrorTouchService.connected != null) View.GONE else View.VISIBLE
        touchSettings.contentDescription = if (MirrorTouchService.connected != null)
            "원격 조작 허용됨. AuraCast 접근성 설정 열기" else "원격 조작 허용. AuraCast 접근성 설정 열기"
    }

    @Suppress("DEPRECATION")
    private fun openBrightnessPermission(): Boolean = runCatching {
        val app = Uri.fromParts("package", packageName, null)
        startActivityForResult(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, app), BRIGHTNESS_PERMISSION_REQUEST)
        true
    }.getOrElse { error ->
        if (error !is ActivityNotFoundException && error !is SecurityException) throw error
        Toast.makeText(this, "휴대전화 설정에서 AuraCast의 시스템 설정 변경을 허용해 주세요.", Toast.LENGTH_LONG).show()
        false
    }

    private fun openTouchSettings() {
        val service = ComponentName(this, MirrorTouchService::class.java)
        val details = Intent(ACCESSIBILITY_DETAILS_ACTION)
            .setPackage("com.android.settings")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, service.flattenToString())
        try {
            startActivity(details)
            return
        } catch (_: ActivityNotFoundException) {
            // Some Settings apps omit the service details action.
        } catch (_: SecurityException) {
            // Some Settings apps restrict direct access to the details page.
        }
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        Toast.makeText(this, R.string.mirror_touch_settings_path, Toast.LENGTH_SHORT).show()
    }

    private fun button(label: String, accent: Boolean = false, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 16f
        applyLineHeight(22f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setAllCaps(false)
        minimumHeight = dp(56)
        setTextColor(getColor(if (accent) R.color.mirror_on_accent else R.color.mirror_text))
        val fill = getColor(if (accent) R.color.mirror_accent else R.color.mirror_neutral)
        val focus = getColor(if (accent) R.color.mirror_on_accent else R.color.mirror_accent)
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), surface(fill, 18, focus, 2))
            addState(intArrayOf(android.R.attr.state_selected), surface(fill, 18, focus, 2))
            addState(intArrayOf(), surface(fill, 18))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), states, null)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { action() }
    }

    private fun field(fieldId: Int, hintText: String, type: Int) = EditText(this).apply {
        id = fieldId
        hint = hintText
        inputType = type
        textSize = 16f
        applyLineHeight(24f)
        minimumHeight = dp(56)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        setSingleLine()
        typeface = Typeface.MONOSPACE
        setTextColor(getColor(R.color.mirror_text))
        setHintTextColor(getColor(R.color.mirror_secondary))
        background = surface(getColor(R.color.mirror_surface), 12, getColor(R.color.mirror_divider))
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    private fun fieldError(field: EditText) = TextView(this).apply {
        textSize = 14f
        applyLineHeight(20f)
        setTextColor(getColor(R.color.mirror_error))
        setPadding(dp(4), dp(4), dp(4), 0)
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                visibility = View.GONE
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun showFieldError(field: EditText, error: TextView, message: String) {
        error.text = message
        error.visibility = View.VISIBLE
        field.requestFocus()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = surface(getColor(R.color.mirror_surface), 26)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun surface(color: Int, radius: Int, border: Int? = null, borderWidth: Int = 1) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(borderWidth), border)
    }

    private fun TextView.applyLineHeight(height: Float) {
        if (Build.VERSION.SDK_INT >= 34) {
            setLineHeight(TypedValue.COMPLEX_UNIT_SP, height)
        } else {
            setLineHeight(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, height, resources.displayMetrics).roundToInt())
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val CAPTURE_REQUEST = 220
        const val AUDIO_PERMISSION_REQUEST = 221
        const val BRIGHTNESS_PERMISSION_REQUEST = 222
        const val ACCESSIBILITY_DETAILS_ACTION = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    }
}
