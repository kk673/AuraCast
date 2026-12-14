package com.auradevices.mirror

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.auradevices.wire.VideoWire
import com.auradevices.wire.VideoWire.TouchAction
import com.auradevices.wire.VideoWire.Dimming
import com.auradevices.wire.VideoWire.DimmingState
import com.auradevices.wire.VideoWire.EditorFocus
import com.auradevices.wire.VideoWire.Quality
import com.auradevices.wire.MirrorLog

private object MirrorBluetooth {
    var owner: MirrorControls? = null
    private var pointer: BluetoothPointer? = null

    fun pointer(context: Context): BluetoothPointer = pointer ?: BluetoothPointer(
        context.applicationContext,
        { owner?.canPoint() == true },
        { owner?.acceptsInputConnection(it) == true },
        { owner?.showStatus(it) },
    ).also { pointer = it }
}

internal class MirrorControls(
    internal val activity: Activity,
    internal val picture: MirrorPicture,
    internal val airPlay: Boolean,
    private val videoReady: () -> Boolean,
) {
    val status = activity.mirrorText("AURA 입력 연결 대기 중", 14f, 20f, R.color.mirror_secondary)
    private val inputSetupTitle get() = if (airPlay) "AURA 입력 연결" else "AURA 키보드 입력 설정"
    private val buttonSize = activity.resources.getDimensionPixelSize(R.dimen.mirror_action_height)
    private val gap = activity.resources.getDimensionPixelSize(R.dimen.mirror_control_gap)
    private val inset = activity.resources.getDimensionPixelSize(R.dimen.mirror_overlay_inset)
    private val preferences = activity.getSharedPreferences("mirror-ui", Activity.MODE_PRIVATE)
    private var sheetHeight = 0
    private lateinit var sheetContent: LinearLayout
    private lateinit var sheet: LinearLayout
    private lateinit var sheetTitle: TextView
    private lateinit var sheetScroll: ScrollView
    private lateinit var scrim: FrameLayout
    private lateinit var buttons: LinearLayout
    private lateinit var navigationButtons: LinearLayout
    var androidNavigation: ((VideoWire.Navigation) -> Boolean)? = null
    var onNavigationLayoutChanged: () -> Unit = {}
    var onIpadInputSearch: () -> Unit = {}
    var onIpadInputReady: () -> Unit = {}
    private lateinit var keyboardButton: MirrorBarAction
    private lateinit var settingsButton: MirrorBarAction
    private var settingsOpen = false
    private var showingInputs = false
    private var inputSetupOpen = false
    private var remoteFocus: EditorFocus? = null
    var androidText: ((EditorFocus, VideoWire.TextOperation) -> Boolean)? = null
    private val directTextReady: Boolean get() = androidText != null && remoteFocus?.directText == true
    private var shownEditor: EditorFocus? = null
    private var ipadKeyboardHint = false
    private var ipadOpenedKeyboard = false
    val ipadAutoKeyboardEnabled: Boolean
        get() = preferences.getBoolean("ipad-auto-keyboard", true)
    private var sourceKey: String? = null
    private var sourceActive = false
    private var inputPaused = false
    private var reconnectAttempts = 0
    private var nextReconnectMs = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val recover = Runnable { recoverInput() }
    private var targetLabel: String? = null
    private var senderName: String? = null
    private var ipadSourceActive = false
    internal var ipadProfile = PointerMode.mirrorBleInput
    private var androidSetupMode: PointerMode? = null
    private var discoverAfterRegistration = false
    private val androidDevicePickers = mutableListOf<Button>()
    private var ipadWaiting: IpadPairingViews? = null
    private var ipadSheet: IpadPairingViews? = null
    private var ipadWaitingCheckExpired = false
    private val finishIpadWaitingCheck = Runnable {
        ipadWaitingCheckExpired = true
        updateIpadPairingPanels()
    }
    private var ipadSetupError: String? = null
    private var refreshingIpadAdvertising = false
    private var ipadBondSnapshot: Set<String>? = null
    private class IpadPairingViews(val guide: TextView, val action: Button, val feedback: TextView)
    private class IpadHidAlias(val endpoint: BluetoothDevice, val bond: BluetoothDevice, val confirmed: Boolean)
    private var pendingRegistration: (() -> Unit)? = null
    private var usePageKeys = false
    private var setupStatus: TextView? = null
    private var setupPanel: LinearLayout? = null
    private var setupButton: View? = null
    private var cursor = ProbePoint(0.5f, 0.5f)
    private val pointer = MirrorBluetooth.pointer(activity)
    private val gesture = AbsolutePointerGesture(pointer)
    private val scroll = BluetoothScroll(picture, pointer)
    private val keyboard = KeyboardProbe(
        activity, pointer, mirror = true, sessionReady = videoReady,
        iPadKeyboard = airPlay,
        supportsDirectText = { directTextReady },
        sendText = { operation ->
            remoteFocus?.takeIf { it.directText }?.let { androidText?.invoke(it, operation) } == true
        },
        status = ::showStatus,
    )

    fun addControls(overlay: FrameLayout, endVideo: () -> Unit) {
        scrim = FrameLayout(activity).apply {
            setBackgroundColor(0x33000000)
            setOnClickListener { setSettingsVisible(false) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        sheetContent = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(12))
        }
        sheetTitle = activity.mirrorText("", 20f, 28f, medium = true).apply {
            isAccessibilityHeading = true
        }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(16), 0, activity.dp(8), 0)
            addView(sheetTitle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(activity.mirrorIcon("닫기 또는 이전 설정", R.drawable.ic_mirror_close) { back() },
                LinearLayout.LayoutParams(buttonSize, buttonSize))
        }
        sheetScroll = ScrollView(activity).apply { addView(sheetContent, FrameLayout.LayoutParams(-1, -2)) }
        sheet = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(sheetHeight, MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = activity.surface(activity.getColor(R.color.mirror_surface), 20)
            isClickable = true
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(sheetScroll, LinearLayout.LayoutParams(-1, -2, 1f))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionControls() }
        }
        scrim.addView(sheet, FrameLayout.LayoutParams(0, -2, Gravity.TOP or Gravity.LEFT))
        overlay.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val endButton = MirrorBarAction(activity, "종료", R.drawable.ic_mirror_close, danger = true) {
            setSettingsVisible(false)
            endVideo()
        }
        keyboardButton = MirrorBarAction(activity, "키보드", R.drawable.ic_mirror_keyboard) {
            if (keyboard.isOpen || inputSetupOpen || pointer.canType || directTextReady) {
                val wasSetup = inputSetupOpen
                setSettingsVisible(false)
                if (!wasSetup) keyboard.open()
            } else {
                openInputSetup()
            }
        }
        settingsButton = MirrorBarAction(activity, "설정", R.drawable.ic_mirror_settings) {
            if (settingsOpen && !inputSetupOpen) setSettingsVisible(false) else {
                keyboard.close()
                renderSettings()
                setSettingsVisible(true)
            }
        }
        buttons = addControlRow(endButton, keyboardButton, settingsButton)
        val navigationActions = mutableListOf(
            MirrorBarAction(activity, "뒤로가기", R.drawable.ic_mirror_back, iconOnly = true) { navigate(VideoWire.Navigation.BACK) },
            MirrorBarAction(activity, "홈", R.drawable.ic_mirror_home, iconOnly = true) { navigate(VideoWire.Navigation.HOME) },
            MirrorBarAction(activity, "멀티태스킹", R.drawable.ic_mirror_recents, iconOnly = true) { navigate(VideoWire.Navigation.RECENTS) },
        )
        if (airPlay) {
            navigationActions.add(MirrorBarAction(activity, "제어 센터", R.drawable.ic_mirror_control_center, iconOnly = true) {
                sendNavigation { keyboard.sendShortcut(status, KeyboardReports.iPadControlCenter()) }
            })
        }
        navigationButtons = addControlRow(*navigationActions.toTypedArray())
        picture.navigationRowVisible = preferences.getBoolean("navigation-buttons", false)
        navigationButtons.visibility = if (picture.navigationRowVisible) View.VISIBLE else View.GONE
        updateIpadNavigationButtons()
        overlay.addView(navigationButtons, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        overlay.addView(buttons, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        keyboard.addLiveInput(overlay, status, ::updateKeyboardButton)
        overlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionControls() }
    }

    private fun addControlRow(vararg actions: MirrorBarAction) = LinearLayout(activity).apply {
        background = activity.surface(activity.getColor(R.color.mirror_surface), 12)
        clipToOutline = true
        setPadding(activity.dp(4), activity.dp(2), activity.dp(4), activity.dp(2))
        actions.forEachIndexed { index, action ->
            addView(action, LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = gap })
        }
    }

    private fun navigate(action: VideoWire.Navigation) = sendNavigation {
        if (airPlay) keyboard.sendShortcut(status, KeyboardReports.iPadNavigation(action))
        else androidNavigation?.invoke(action) == true
    }

    private fun sendNavigation(send: () -> Boolean) {
        setSettingsVisible(false)
        keyboard.close()
        cancelPointer()
        if (!send()) Toast.makeText(activity,
            if (airPlay) "iPhone·iPad의 Bluetooth 입력 연결을 확인하세요."
            else "폰의 AuraCast 버전과 접근성 조작 권한을 확인하세요.", Toast.LENGTH_SHORT).show()
    }

    private fun updateIpadNavigationButtons() {
        if (!airPlay || !::navigationButtons.isInitialized) return
        for (index in 0 until navigationButtons.childCount) {
            val ready = pointer.canType && (index == 0 || pointer.mode == PointerMode.LE_IPAD_GLOBE)
            navigationButtons.getChildAt(index).apply {
                isEnabled = ready
                alpha = if (ready) 1f else 0.4f
            }
        }
    }

    internal fun setSettingsVisible(open: Boolean) {
        if (!::scrim.isInitialized) return
        settingsOpen = open
        showingInputs = false
        inputSetupOpen = false
        updateKeyboardButton(keyboard.isOpen)
        scrim.visibility = if (open) View.VISIBLE else View.GONE
        settingsButton.isSelected = open
        settingsButton.contentDescription = if (open) "설정 닫기" else "설정 열기"
        settingsButton.tooltipText = settingsButton.contentDescription
        if (!open) {
            ipadSheet = null
            if (sheet.hasFocus()) settingsButton.requestFocus()
        }
        positionControls()
    }

    fun back(): Boolean {
        if (showingInputs) {
            renderSettings()
            return true
        }
        if (settingsOpen) {
            setSettingsVisible(false)
            return true
        }
        if (keyboard.isOpen) {
            keyboard.close()
            return true
        }
        return false
    }

    fun positionControls() {
        val bounds = picture.bounds ?: return
        val band = picture.controlsBounds ?: return
        if (!::buttons.isInitialized) return
        val rowOffset = if (picture.navigationRowVisible) picture.controlSpace - band.height -
            activity.resources.getDimensionPixelSize(R.dimen.mirror_video_control_gap) else 0
        positionRow(navigationButtons, band, 0)
        positionRow(buttons, band, rowOffset)
        if (!settingsOpen) return
        val end = bounds.left + bounds.width - inset
        val width = minOf(activity.resources.getDimensionPixelSize(R.dimen.mirror_sheet_max_width),
            (bounds.width - inset * 2).coerceAtLeast(1))
        val height = (bounds.height - inset * 2).coerceAtLeast(buttonSize)
        val params = sheet.layoutParams as FrameLayout.LayoutParams
        if (params.width != width || sheetHeight != height) {
            params.width = width
            sheetHeight = height
            sheet.layoutParams = params
        }
        sheet.translationX = (end - width).toFloat()
        val bottom = bounds.top + bounds.height - inset
        sheet.translationY = (bottom - sheet.height).coerceAtLeast(bounds.top + inset).toFloat()
    }

    private fun positionRow(row: LinearLayout, band: VideoBounds, offset: Int) {
        val params = row.layoutParams as FrameLayout.LayoutParams
        if (params.width != band.width || params.height != band.height) {
            params.width = band.width
            params.height = band.height
            row.layoutParams = params
        }
        row.translationX = band.left.toFloat()
        row.translationY = (band.top + offset).toFloat()
    }

    internal fun beginSheet(title: String, nested: Boolean = false) {
        showingInputs = nested
        videoStatsView = null
        updateDimmingControls = null
        ipadSheet = null
        androidDevicePickers.removeAll { it.parent === sheetContent }
        sheetContent.removeAllViews()
        sheetTitle.text = title
        (status.parent as? LinearLayout)?.removeView(status)
        status.visibility = View.VISIBLE
        status.setPadding(activity.dp(12), 0, activity.dp(12), activity.dp(8))
        sheetContent.addView(status)
        sheetScroll.scrollTo(0, 0)
    }

    internal fun settingsGroup(title: String): LinearLayout {
        sheetContent.addView(activity.mirrorText(title, 14f, 20f, R.color.mirror_secondary, medium = true).apply {
            setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(4))
            isAccessibilityHeading = true
        })
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.surface(activity.getColor(R.color.mirror_neutral), 16)
            sheetContent.addView(this)
        }
    }

    internal fun setting(title: String, group: LinearLayout = sheetContent, action: () -> Unit): TextView =
        activity.mirrorText(title, 16f, 22f,
            R.color.mirror_text).apply {
            minimumHeight = buttonSize
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(16), activity.dp(6), activity.dp(16), activity.dp(6))
            isFocusable = true
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), activity.surface(
                    activity.getColor(R.color.mirror_neutral), 12, activity.getColor(R.color.mirror_accent), 2))
                addState(intArrayOf(), android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            }
            setOnClickListener { action() }
        }.also { group.addView(it, LinearLayout.LayoutParams(-1, -2)) }

    private fun renderSettings() {
        inputSetupOpen = false
        beginSheet("설정")
        if (!airPlay) {
            addVideoQuality()
            addScreenDimming()
        }
        val sound = settingsGroup("소리")
        sound.addView(TextView(activity).apply {
            text = audioStatus
            setPadding(activity.dp(16), activity.dp(8), activity.dp(12), activity.dp(4))
            audioStatusView = this
        })
        sound.addView(Switch(activity).apply {
            text = "음소거"
            textSize = 16f
            minimumHeight = buttonSize
            setPadding(activity.dp(16), activity.dp(6), activity.dp(12), activity.dp(6))
            isChecked = audioMuted
            setOnCheckedChangeListener { _, enabled ->
                audioMuted = enabled
                preferences.edit().putBoolean("audio-muted", enabled).apply()
                audioMute?.invoke(enabled)
            }
        })
        addSyncOffset(sound)
        val layoutCorrection = if (directTextReady) null else keyboard.layoutCorrection()
        val inputGroup = settingsGroup("입력")
        val navigationGuide = if (airPlay) activity.mirrorText(
            "iPad에서 홈은 지구본 키 + H, 멀티태스킹은 지구본 키 + ↑, 제어 센터는 지구본 키 + C를 보냅니다. " +
                "뒤로가기는 ⌘ + [ 단축키를 지원하는 앱에서 작동합니다.",
            14f, 20f, R.color.mirror_secondary,
        ).apply {
            setPadding(activity.dp(16), 0, activity.dp(12), activity.dp(8))
            visibility = if (picture.navigationRowVisible) View.VISIBLE else View.GONE
        } else null
        inputGroup.addView(Switch(activity).apply {
            text = "하단 탐색 버튼"
            textSize = 16f
            minimumHeight = buttonSize
            setPadding(activity.dp(16), activity.dp(6), activity.dp(12), activity.dp(6))
            isChecked = picture.navigationRowVisible
            setOnCheckedChangeListener { _, enabled ->
                preferences.edit().putBoolean("navigation-buttons", enabled).apply()
                picture.navigationRowVisible = enabled
                navigationButtons.visibility = if (enabled) View.VISIBLE else View.GONE
                navigationGuide?.visibility = if (enabled) View.VISIBLE else View.GONE
                onNavigationLayoutChanged()
            }
        })
        navigationGuide?.let { inputGroup.addView(it) }
        if (airPlay || layoutCorrection != null) {
            if (airPlay) {
                addExpandableChoices(
                    inputGroup, "한·영 전환 키",
                    listOf(false to "Caps Lock (기본)", true to "Ctrl+Space (입력 소스 순환)"),
                    keyboard.useIpadControlSpace,
                ) { keyboard.useIpadControlSpace = it }
                inputGroup.addView(Switch(activity).apply {
                    text = "키보드 자동 열기"
                    textSize = 16f
                    minimumHeight = buttonSize
                    setPadding(activity.dp(16), activity.dp(6), activity.dp(12), activity.dp(6))
                    isChecked = ipadAutoKeyboardEnabled
                    setOnCheckedChangeListener { _, enabled ->
                        preferences.edit().putBoolean("ipad-auto-keyboard", enabled).apply()
                        updateIpadKeyboardFocus(false, appearedAfterTap = false)
                    }
                })
                setting(inputSetupTitle, inputGroup) { showMenu() }
            }
            layoutCorrection?.let { (selected, correct) ->
                addExpandableChoices(inputGroup, "원본 입력 배열 맞추기",
                    listOf(false to "영문", true to "한글"), selected, correct)
                inputGroup.addView(activity.mirrorText(
                    "글자가 반대로 입력되면 원본에서 현재 선택된 언어를 고르세요.",
                    14f, 20f, R.color.mirror_secondary,
                ).apply { setPadding(activity.dp(16), 0, activity.dp(12), activity.dp(8)) })
            }
        }
        if (airPlay) {
            val assist = settingsGroup("보조 조작")
            setting("위로 스크롤", assist) {
                setSettingsVisible(false)
                scroll(1)
            }
            setting("아래로 스크롤", assist) {
                setSettingsVisible(false)
                scroll(-1)
            }
            val option = if (usePageKeys) "스크롤 방식 · 페이지 키" else "스크롤 방식 · 휠"
            setting(option, assist) {
                scroll.cancel()
                usePageKeys = !usePageKeys
                renderSettings()
            }
        }
        addMirrorDebugSettings()
    }

    private var quality: Quality? = null
    private var dimmingState: DimmingState? = null
    private var sendDimming: ((Dimming) -> Boolean)? = null
    private var updateDimmingControls: (() -> Unit)? = null
    private var supports70Percent = false
    private var sendQuality: ((Quality) -> Unit)? = null
    private var videoStats = "영상 정보 대기 중"
    private var videoStatsView: TextView? = null

    fun bindVideoQuality(value: Quality?, supports70Percent: Boolean = false, send: ((Quality) -> Unit)? = null) {
        quality = value
        this.supports70Percent = supports70Percent
        sendQuality = send
    }

    fun bindScreenDimming(state: DimmingState?, send: ((Dimming) -> Boolean)? = null) {
        dimmingState = state
        sendDimming = send
        updateDimmingControls?.invoke()
    }

    private fun addScreenDimming() {
        val group = settingsGroup("휴대전화 화면")
        val toggle = Switch(activity).apply {
            text = "공유 중 밝기 낮추기"
            textSize = 16f
            minimumHeight = buttonSize
            setPadding(activity.dp(16), activity.dp(6), activity.dp(12), activity.dp(6))
        }
        val level = activity.mirrorText("", 14f, 20f, R.color.mirror_secondary).apply {
            setPadding(activity.dp(16), 0, activity.dp(12), 0)
        }
        val permission = activity.mirrorText(
            "휴대전화 설정에서 AuraCast의 시스템 설정 변경 권한을 허용해 주세요.",
            14f, 20f, R.color.mirror_secondary,
        ).apply { setPadding(activity.dp(16), 0, activity.dp(12), activity.dp(8)) }
        val slider = object : SeekBar(activity) {
            private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = activity.getColor(R.color.mirror_secondary)
                strokeWidth = activity.dp(2).toFloat()
            }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val fraction = Dimming.DEFAULT_PERCENT.toFloat() / max
                val position = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) 1f - fraction else fraction
                val x = paddingLeft + (width - paddingLeft - paddingRight) * position
                val y = height / 2f + activity.dp(7)
                canvas.drawLine(x, y, x, y + activity.dp(6), tick)
            }
        }.apply {
            max = Dimming.MAX_PERCENT
            contentDescription = "휴대전화 공유 중 화면 밝기"
        }
        var syncing = false
        var dragging = false
        fun showLevel(percent: Int) {
            level.text = "밝기 $percent%"
            slider.stateDescription = "$percent%"
        }
        updateDimmingControls = update@{
            val state = dimmingState
            group.visibility = if (state == null) View.GONE else View.VISIBLE
            if (state == null) return@update
            syncing = true
            toggle.isChecked = state.settings.enabled
            slider.isEnabled = state.settings.enabled
            if (!dragging) slider.progress = state.settings.percent
            showLevel(slider.progress)
            permission.visibility = if (state.settings.enabled && !state.permitted) View.VISIBLE else View.GONE
            syncing = false
        }
        fun apply(settings: Dimming) {
            val state = dimmingState ?: return
            if (settings != state.settings && sendDimming?.invoke(settings) == true) {
                dimmingState = state.copy(settings = settings)
            }
            updateDimmingControls?.invoke()
        }
        toggle.setOnCheckedChangeListener { _, enabled ->
            if (!syncing) dimmingState?.settings?.let { apply(it.copy(enabled = enabled)) }
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var atDetent = false
            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                atDetent = bar.progress == Dimming.DEFAULT_PERCENT
            }

            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser && dragging) {
                    val near = kotlin.math.abs(value - Dimming.DEFAULT_PERCENT) <= 2
                    if (near && !atDetent) bar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    atDetent = near
                    if (near && value != Dimming.DEFAULT_PERCENT) {
                        bar.progress = Dimming.DEFAULT_PERCENT
                        return
                    }
                }
                showLevel(value)
                if (fromUser && !dragging) dimmingState?.settings?.let { apply(it.copy(percent = value)) }
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                dimmingState?.settings?.let { apply(it.copy(percent = bar.progress)) }
            }
        })
        group.addView(toggle)
        group.addView(level)
        group.addView(slider, LinearLayout.LayoutParams(-1, buttonSize))
        group.addView(permission)
        updateDimmingControls?.invoke()
    }

    fun showVideoStats(format: VideoWire.Format?, receivedFps: Int?, outputFps: Int? = null) {
        videoStats = if (format == null) "영상 정보 대기 중" else buildString {
            append("${format.width}×${format.height}")
            format.encoderFps?.let { append(" · 송신 설정 ${it}fps") }
            append('\n')
            append(when {
                receivedFps == null || outputFps == null -> "FPS 측정 중"
                receivedFps == 0 && outputFps == 0 -> "화면 유지 · 최근 1초 동안 새 프레임 없음"
                else -> "수신 ${receivedFps}fps · 출력 ${outputFps}fps (최근 1초)"
            })
        }
        videoStatsView?.text = videoStats
    }

    private fun addVideoQuality() {
        val group = settingsGroup("전송 품질")
        group.addView(activity.mirrorText(videoStats, 14f, 20f, R.color.mirror_secondary).apply {
            setPadding(activity.dp(16), activity.dp(8), activity.dp(12), activity.dp(8))
            videoStatsView = this
        })
        val initial = quality ?: return
        val label70 = if (supports70Percent) "70%" else "70% (호환 모드)"
        val resolutions = listOf(0 to "자동", 100 to "원본 100%", 70 to label70, 50 to "50%")
        addExpandableChoices(group, "해상도", resolutions, initial.percent) {
            quality?.copy(percent = it)?.let(::updateQuality)
        }
        addExpandableChoices(group, "프레임률", listOf(30 to "30fps", 60 to "60fps"), initial.fps) {
            quality?.copy(fps = it)?.let(::updateQuality)
        }
    }

    private fun <T : Any> addExpandableChoices(
        parent: LinearLayout, title: String, options: List<Pair<T, String>>, selected: T, choose: (T) -> Unit,
    ) {
        val choices = RadioGroup(activity)
        choices.visibility = View.GONE
        var selectedValue = selected
        fun summary() = "$title · ${options.first { it.first == selectedValue }.second} " +
            if (choices.visibility == View.VISIBLE) "▴" else "▾"
        lateinit var header: TextView
        header = setting(summary(), parent) {
            choices.visibility = if (choices.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            header.text = summary()
            header.isSelected = choices.visibility == View.VISIBLE
        }
        val values = mutableMapOf<Int, T>()
        parent.addView(choices.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), 0, activity.dp(8), activity.dp(4))
            for ((value, label) in options) {
                val button = RadioButton(activity).apply {
                    id = View.generateViewId()
                    text = label
                    textSize = 16f
                    minimumHeight = buttonSize
                }
                values[button.id] = value
                addView(button, RadioGroup.LayoutParams(-1, -2))
            }
            check(values.entries.first { it.value == selected }.key)
            setOnCheckedChangeListener { _, id ->
                val value = values[id] ?: return@setOnCheckedChangeListener
                selectedValue = value
                choices.visibility = View.GONE
                header.text = summary()
                header.isSelected = false
                header.requestFocus()
                choose(value)
            }
        })
    }

    private fun updateQuality(value: Quality) {
        quality = value
        sendQuality?.invoke(value)
    }

    private var audioStatus = "소리 수신 대기 중"
    private var audioStatusView: TextView? = null
    private var audioMute: ((Boolean) -> Unit)? = null
    private var audioMuted = preferences.getBoolean("audio-muted", false)
    private var setAudioOffset: ((Int) -> Unit)? = null
    private val audioOffsetPreference = if (airPlay) "airplay-av-offset-ms" else "android-av-offset-ms"
    private var audioOffsetMs = preferences.getInt(audioOffsetPreference, 0)
        .coerceIn(-AudioSyncOffset.MAX_MS, AudioSyncOffset.MAX_MS)

    private fun addSyncOffset(group: LinearLayout) {
        val middle = AudioSyncOffset.MAX_MS / AudioSyncOffset.STEP_MS
        val label = activity.mirrorText("시간 보정", 14f, 20f, R.color.mirror_secondary).apply {
            setPadding(activity.dp(16), activity.dp(8), activity.dp(12), 0)
        }
        val number = activity.mirrorText("0 ms", 16f, 22f, medium = true).apply { gravity = Gravity.CENTER }
        val slider = SeekBar(activity).apply {
            max = middle * 2
            progress = middle + audioOffsetMs / AudioSyncOffset.STEP_MS
            contentDescription = "소리와 영상 시간 보정"
        }
        fun apply(valueMs: Int) {
            if (valueMs == audioOffsetMs) return
            audioOffsetMs = valueMs
            preferences.edit().putInt(audioOffsetPreference, valueMs).apply()
            setAudioOffset?.invoke(valueMs)
        }
        fun step(direction: Int) {
            slider.progress = (slider.progress + direction).coerceIn(0, slider.max)
            apply((slider.progress - middle) * AudioSyncOffset.STEP_MS)
        }
        val left = activity.mirrorButton("‹") { step(-1) }.apply {
            contentDescription = "영상 늦춤 방향으로 25ms 이동"
            setPadding(0, 0, 0, 0)
        }
        val right = activity.mirrorButton("›") { step(1) }.apply {
            contentDescription = "소리 늦춤 방향으로 25ms 이동"
            setPadding(0, 0, 0, 0)
        }
        fun showValue(valueMs: Int) {
            val sign = when {
                valueMs < 0 -> "−"
                valueMs > 0 -> "+"
                else -> ""
            }
            val direction = when {
                valueMs < 0 -> "영상 늦춤"
                valueMs > 0 -> "소리 늦춤"
                else -> null
            }
            number.text = "$sign${kotlin.math.abs(valueMs)} ms"
            label.text = if (direction == null) "시간 보정" else "시간 보정 · $direction"
            slider.stateDescription = direction?.let { "$it ${kotlin.math.abs(valueMs)}ms" } ?: "보정 없음 · 0ms"
            left.isEnabled = valueMs > -AudioSyncOffset.MAX_MS
            right.isEnabled = valueMs < AudioSyncOffset.MAX_MS
        }
        showValue(audioOffsetMs)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var tracking = false
            private var atCenter = false
            override fun onStartTrackingTouch(bar: SeekBar) {
                tracking = true
                atCenter = bar.progress == middle
            }
            override fun onProgressChanged(bar: SeekBar, position: Int, fromUser: Boolean) {
                val ms = (position - middle) * AudioSyncOffset.STEP_MS
                if (fromUser && tracking) {
                    val snapped = AudioSyncOffset.snapSliderToZero(ms)
                    if (snapped == 0 && !atCenter) bar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    atCenter = snapped == 0
                    if (snapped != ms) {
                        bar.progress = middle
                        return
                    }
                }
                showValue(ms)
                if (fromUser && !tracking) apply(ms)
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                tracking = false
                apply((bar.progress - middle) * AudioSyncOffset.STEP_MS)
            }
        })
        group.addView(label)
        group.addView(FrameLayout(activity).apply {
            addView(View(activity).apply {
                setBackgroundColor(activity.getColor(R.color.mirror_secondary))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(activity.dp(2), activity.dp(8), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = activity.dp(5)
            })
            addView(slider, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, buttonSize))
        group.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(12), 0, activity.dp(12), activity.dp(4))
            addView(left, LinearLayout.LayoutParams(buttonSize, buttonSize))
            addView(number, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(right, LinearLayout.LayoutParams(buttonSize, buttonSize))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun updateAudioStatus(status: String) {
        audioStatus = status
        audioStatusView?.text = status
    }

    fun bindAudioControls(output: ((Boolean) -> Unit)?, adjustment: ((Int) -> Unit)? = null) {
        audioMute = output
        setAudioOffset = adjustment
        output?.invoke(audioMuted)
        adjustment?.invoke(audioOffsetMs)
        updateAudioStatus("소리 수신 대기 중")
    }

    fun addAndroidInputSetup(waiting: ConnectionPane) {
        val panel = activity.mirrorCard().apply {
            visibility = View.GONE
            populateInputSetup(this)
            setupStatus = activity.mirrorText(status.text.toString(), 14f, 20f, R.color.mirror_secondary).also { addView(it) }
        }
        val button = activity.mirrorButton(inputSetupTitle) {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        waiting.addAction(activity.mirrorText(
            "AURA에서 입력한 글자를 폰으로 보내려면 처음 한 번 Bluetooth로 AURA와 폰을 연결하세요.",
            14f, 20f, R.color.mirror_secondary,
        ))
        waiting.addAction(button)
        setupButton = button
        waiting.addAction(panel)
        setupPanel = panel
    }

    fun addIpadInputSetup(waiting: ConnectionPane) {
        val card = activity.mirrorCard()
        card.addView(activity.mirrorText(inputSetupTitle, 18f, 24f, medium = true))
        ipadWaiting = createIpadPairingViews(card)
        updateIpadPairingPanels()
        waiting.addAction(card)
    }

    private fun openInputSetup() {
        setSettingsVisible(true)
        inputSetupOpen = true
        settingsButton.isSelected = false
        settingsButton.contentDescription = "설정 열기"
        settingsButton.tooltipText = settingsButton.contentDescription
        updateKeyboardButton(open = false)
        beginSheet(inputSetupTitle)
        populateInputSetup(sheetContent)
        positionControls()
    }

    private fun updateKeyboardButton(open: Boolean) {
        val selected = open || inputSetupOpen
        keyboardButton.isSelected = selected
        keyboardButton.contentDescription = if (selected) "키보드 닫기" else "키보드 열기"
        keyboardButton.tooltipText = keyboardButton.contentDescription
        keyboardButton.setActionIcon(if (selected) R.drawable.ic_mirror_keyboard_close else R.drawable.ic_mirror_keyboard)
    }

    private fun populateInputSetup(panel: LinearLayout) {
        fun add(view: View) {
            panel.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(6) })
        }
        if (airPlay) {
            status.visibility = View.GONE
            ipadSheet = createIpadPairingViews(panel)
            updateIpadPairingPanels()
            return
        }
        add(activity.mirrorText(
            "Android 13 이상은 화면 공유 중 대부분의 입력란에 글자를 바로 보냅니다. " +
                "입력란에서 Bluetooth가 필요하면 아래에서 일반 연결을 누른 뒤 폰의 설정 → Bluetooth에서 AURA를 선택하세요.",
            14f, 20f, R.color.mirror_secondary,
        ))
        add(activity.mirrorButton("일반 · 저전력 Bluetooth", accent = true) {
            inputPaused = false
            androidSetupMode = PointerMode.mirrorBleInput
            discoverAfterRegistration = false
            if (pointer.mode == androidSetupMode) {
                if (pointer.refreshBleAdvertising()) showStatus("AURA Bluetooth 이름을 다시 표시하는 중입니다.")
                else showStatus("AURA에서 Bluetooth를 켜고 다시 시도하세요.")
            } else register(PointerMode.mirrorBleInput, exposeBattery = true)
        })
        add(activity.mirrorButton("AURA 입력 대상 선택") {
            chooseAndroidInputDevice()
        }.also { androidDevicePickers.add(it) })
        updateAndroidDevicePickers()
        val legacy = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(activity.mirrorText("일반 연결에서 키가 전달되지 않으면 원본의 기존 AURA 등록을 지우고 레거시로 다시 페어링하세요.",
                14f, 20f, R.color.mirror_secondary))
            addView(activity.mirrorButton("레거시 · 클래식 Bluetooth") {
                inputPaused = false
                androidSetupMode = PointerMode.RELATIVE_KEYBOARD
                if (pointer.mode == PointerMode.RELATIVE_KEYBOARD) discoverable()
                else {
                    discoverAfterRegistration = true
                    register(PointerMode.RELATIVE_KEYBOARD)
                }
            })
        }
        add(activity.mirrorButton("다른 연결 방식") {
            legacy.visibility = if (legacy.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        add(legacy)
    }

    private fun updateAndroidDevicePickers() {
        val show = sourceKey != null && !pointer.canType && androidInputChoices().isNotEmpty()
        androidDevicePickers.forEach { it.visibility = if (show) View.VISIBLE else View.GONE }
    }

    @SuppressLint("MissingPermission")
    private fun androidInputChoices(): List<BluetoothDevice> {
        val expected = senderName?.trim()?.takeIf { it.isNotEmpty() }
        return pointer.connectedDevices().filter {
            !boundToOtherPlatform(it.address) &&
                (expected == null || expected.equals(it.name?.trim(), ignoreCase = true))
        }
    }

    private fun createIpadPairingViews(panel: LinearLayout): IpadPairingViews {
        fun <T : View> add(view: T): T = view.also {
            panel.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(6) })
        }
        val views = IpadPairingViews(
            add(activity.mirrorText("", 14f, 20f, R.color.mirror_secondary)),
            add(activity.mirrorButton(START_IPAD_PAIRING, accent = true, action = ::advanceIpadPairing)),
            add(activity.mirrorText("", 14f, 20f, R.color.mirror_secondary)),
        )
        add(activity.mirrorText("재연결 주의사항", 14f, 20f, medium = true))
        add(activity.mirrorText(
            "Bluetooth를 껐다 켜거나 기기를 재부팅하면 ‘연결됨’으로 보여도 키보드와 포인터가 작동하지 않을 수 있습니다.\n" +
                "입력이 안 되면 iPhone·iPad의 설정 → Bluetooth에서 Bluetooth를 껐다 켠 뒤 기존 AURA 항목을 선택하세요. " +
                "그래도 안 되면 AURA 항목에서 ‘이 기기 지우기’를 누르고 다시 페어링하세요.",
            14f, 20f, R.color.mirror_secondary,
        ))
        return views
    }

    @SuppressLint("MissingPermission")
    private fun updateIpadPairingPanels() {
        updateIpadNavigationButtons()
        if (ipadWaiting == null && ipadSheet == null) return
        val connected = if (pointer.mode == ipadProfile) pointer.connectedDevices() else emptyList()
        val known = savedIpadAddresses()
        val snapshot = ipadBondSnapshot
        val alias = if (ipadSourceActive) findIpadHidAlias(connected) else null
        val waitingDevices = if (ipadSourceActive) emptyList() else connected.filter {
            !boundToOtherPlatform(it.address) &&
                (it.address in known || (snapshot != null && it.address !in snapshot)) &&
                pointer.hasBleKeyboardAndPointer(it)
        }
        val device = if (ipadSourceActive) matchingInputDevice(connected) ?:
            alias?.takeIf { it.confirmed }?.endpoint else waitingDevices.singleOrNull()
        val name = pointer.localDeviceName()?.let { "‘$it’" } ?: "AURA 기기 이름"
        val registered = pointer.mode == ipadProfile
        val starting = !registered && pointer.requestedProfile == ipadProfile
        val ready = if (ipadSourceActive) registered && device != null else waitingDevices.isNotEmpty()
        if (ready && device?.let(pointer::hasBleKeyboardAndPointer) == true) onIpadInputReady()
        val waitingFailure = !ipadSourceActive && !ready && (ipadWaitingCheckExpired || ipadSetupError != null)
        val pairedName = device?.name
        val guide = when {
            ready && !ipadSourceActive -> "AURA 입력 연결됨. 연결된 iPhone·iPad에서 화면 미러링을 시작하세요."
            ready && pointer.canType && pointer.canPoint -> "AURA 입력 연결됨"
            ready -> "화면을 보내는 기기에 AURA 입력을 연결하는 중입니다."
            alias != null -> "화면을 보내는 기기에서 Bluetooth를 연결했다면 입력 연결을 확인하세요."
            waitingFailure && ipadSetupError != null -> "Bluetooth 입력이 연결되지 않았습니다."
            waitingFailure && registered ->
                "Bluetooth 입력이 연결되지 않았습니다. iPhone·iPad의 설정 → Bluetooth에서 ${name}을 선택하세요."
            waitingFailure && !starting ->
                "AURA 입력이 연결되지 않았습니다. ‘${START_IPAD_PAIRING}’을 눌러주세요."
            waitingFailure -> "Bluetooth 입력이 아직 연결되지 않았습니다. AURA가 검색을 준비하고 있습니다."
            !ipadSourceActive && handler.hasCallbacks(finishIpadWaitingCheck) ->
                "AURA 키보드와 포인터의 입력 연결을 확인하고 있습니다."
            starting -> "iPhone·iPad의 Bluetooth 목록에 AURA를 표시하는 중입니다."
            registered -> "화면을 보낼 iPhone·iPad의 설정 → Bluetooth에서 ${name}을 선택하세요."
            else -> "AURA에서 핀치·퍽·키보드로 조작하려면 iPhone·iPad를 AURA와 Bluetooth로 연결하세요."
        }
        val feedback = ipadSetupError ?: when {
            refreshingIpadAdvertising -> "AURA를 다시 검색할 수 있도록 준비하고 있습니다."
            ready -> pairedName.orEmpty()
            registered && ipadSourceActive -> senderName?.let { "화면을 보내는 기기 · $it" }.orEmpty()
            else -> ""
        }
        for (views in listOfNotNull(ipadWaiting, ipadSheet)) {
            views.guide.text = guide
            views.guide.setTextColor(activity.getColor(if (waitingFailure) R.color.mirror_error else R.color.mirror_secondary))
            views.action.visibility = if (ready) View.GONE else View.VISIBLE
            views.action.isEnabled = !starting && !refreshingIpadAdvertising
            views.action.text = when {
                alias != null -> "같은 기기 연결 확인"
                starting -> "Bluetooth 준비 중"
                registered -> "AURA 이름 다시 검색"
                else -> START_IPAD_PAIRING
            }
            views.feedback.text = feedback
            views.feedback.visibility = if (feedback.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun advanceIpadPairing() {
        inputPaused = false
        ipadSetupError = null
        if (!ipadSourceActive) startIpadWaitingCheck()
        if (ipadSourceActive && videoReady() && matchingInputDevice(pointer.connectedDevices()) == null) {
            val alias = findIpadHidAlias(pointer.connectedDevices())
            if (alias != null) {
                selectTarget(alias.endpoint, alias.bond)
                return
            }
        }
        onIpadInputSearch()
        if (pointer.mode != ipadProfile) {
            register(ipadProfile, exposeBattery = true)
            return
        }
        reconnectAttempts = 1
        refreshingIpadAdvertising = pointer.refreshBleAdvertising()
        if (!refreshingIpadAdvertising) {
            ipadSetupError = "Bluetooth 검색을 시작할 수 없습니다. AURA에서 Bluetooth를 켜고 다시 시도하세요."
        }
        updateIpadPairingPanels()
    }

    fun canPoint() = MirrorBluetooth.owner === this && airPlay && videoReady() && activity.hasWindowFocus() && pointer.canPoint

    fun preparePointer(position: ProbePoint) {
        if (!canPoint()) return
        val mode = pointer.inputPointerMode ?: return
        scroll.cancel()
        gesture.prepare(mode, position)
    }

    fun point(action: TouchAction, position: ProbePoint) {
        if (action == TouchAction.CANCEL) {
            cancelPointer()
            return
        }
        if (!canPoint()) return
        val mode = pointer.inputPointerMode ?: return
        cursor = position
        when (action) {
            TouchAction.TAP -> {
                scroll.cancel()
                if (gesture.usePreparedOrBegin(mode, position)) gesture.tap()
            }
            TouchAction.DRAG_START -> {
                scroll.cancel()
                gesture.usePreparedOrBegin(mode, position)
            }
            TouchAction.DRAG_MOVE -> gesture.drag(position)
            TouchAction.DRAG_END -> gesture.drag(position, finished = true)
            TouchAction.CANCEL -> Unit
        }
    }

    fun scroll(steps: Int, position: ProbePoint? = null): Boolean {
        if (steps == 0 || !canPoint()) return false
        if (position != null) cursor = position
        gesture.cancel()
        val mode = pointer.inputPointerMode ?: return false
        return if (usePageKeys) scroll.page(steps) else scroll.wheel(mode, cursor, steps)
    }

    fun scrollSwipe(steps: Int, origin: ProbePoint) {
        scroll(steps, origin)
    }

    fun cancelPointer() {
        gesture.cancel()
        scroll.cancel()
    }

    fun invalidateFrame() {
        cancelPointer()
        keyboard.cancel()
    }

    fun endSession() {
        stopAudioSyncProbe(picture.video)
        if (MirrorBluetooth.owner !== this) return
        invalidateFrame()
        keyboard.close()
        remoteFocus = null
        shownEditor = null
        ipadKeyboardHint = false
        ipadOpenedKeyboard = false
        setSettingsVisible(false)
        targetLabel = null
        if (sourceActive) disconnectInput() else pointer.clearTarget()
        sourceActive = false
        sourceKey = null
        senderName = null
        val wasIpadSource = ipadSourceActive
        ipadSourceActive = false
        handler.removeCallbacks(recover)
        if (wasIpadSource) startIpadWaitingCheck()
        setupPanel?.visibility = View.GONE
        setupButton?.visibility = View.VISIBLE
        updateIpadPairingPanels()
        updateAndroidDevicePickers()
    }

    fun stop() {
        endSession()
        handler.removeCallbacks(finishIpadWaitingCheck)
        if (MirrorBluetooth.owner === this) {
            MirrorBluetooth.owner = null
            pointer.disconnectPeers { true }
        }
    }

    fun close() = stop()

    fun activate() {
        MirrorBluetooth.owner = this
        inputPaused = false
        pointer.clearTarget()
        pointer.disconnectPeers { !acceptsInputConnection(it) }
        if (airPlay) {
            startIpadWaitingCheck()
            registerIpadInput()
        }
        updateIpadPairingPanels()
    }

    private fun startIpadWaitingCheck() {
        handler.removeCallbacks(finishIpadWaitingCheck)
        ipadWaitingCheckExpired = false
        handler.postDelayed(finishIpadWaitingCheck, IPAD_WAITING_CHECK_MS)
    }

    private fun registerIpadInput() {
        if (listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
                .all { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            register(ipadProfile, exposeBattery = true)
        }
    }

    fun updateIpadBluetooth(state: Int) {
        if (MirrorBluetooth.owner !== this) return
        when (state) {
            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                handler.removeCallbacks(recover)
                invalidateFrame()
                keyboard.close()
                pointer.stop()
                reconnectAttempts = 0
                nextReconnectMs = 0
                refreshingIpadAdvertising = false
                val unavailable = "iPad 입력을 사용하려면 AURA에서 Bluetooth를 켜세요."
                ipadSetupError = unavailable
                showStatus(unavailable)
            }
            BluetoothAdapter.STATE_ON -> {
                ipadSetupError = null
                if (!ipadSourceActive) startIpadWaitingCheck()
                registerIpadInput()
                updateIpadPairingPanels()
            }
        }
    }

    fun beginIpadSource(id: String?, name: String?) {
        handler.removeCallbacks(finishIpadWaitingCheck)
        ipadSourceActive = true
        beginSource(id?.let { "ios:$it" }, name)
    }

    fun beginSource(id: String?, name: String? = null) {
        if (MirrorBluetooth.owner !== this) return
        pointer.clearTarget()
        inputPaused = false
        sourceActive = true
        sourceKey = id
        senderName = name
        reconnectAttempts = 0
        nextReconnectMs = 0
        updateAndroidDevicePickers()
        updateIpadPairingPanels()
        scheduleRecovery()
    }

    fun frameReady() {
        scheduleRecovery()
        showRemoteKeyboard()
    }

    private fun scheduleRecovery() {
        handler.removeCallbacks(recover)
        if (!inputPaused && (sourceKey != null || ipadSourceActive)) handler.post(recover)
    }

    internal fun acceptsInputConnection(device: BluetoothDevice): Boolean =
        !inputPaused && !boundToOtherPlatform(device.address)

    private fun disconnectInput() {
        inputPaused = true
        handler.removeCallbacks(recover)
        pointer.clearTarget()
        pointer.disconnectPeers { true }
    }

    private fun savedIpadAddresses(): Set<String> = preferences.all.mapNotNull { (key, value) ->
        (value as? String)?.takeIf { isIpadBinding(key) && !boundToOtherPlatform(it) }
    }.toSet()

    private fun boundToOtherPlatform(address: String): Boolean =
        inputBoundToOtherPlatform(preferences.all, address, airPlay)

    @SuppressLint("MissingPermission")
    private fun matchingInputDevice(devices: List<BluetoothDevice>): BluetoothDevice? {
        val saved = sourceKey?.let { preferences.getString("device:$it", null) }
        return matchingMirrorInput(
            devices.filterNot { boundToOtherPlatform(it.address) },
            saved?.takeUnless(::boundToOtherPlatform),
            senderName,
            pointer.pairedDevices().any { it.address == saved },
            BluetoothDevice::getAddress,
            BluetoothDevice::getName,
        )
    }

    @SuppressLint("MissingPermission")
    private fun findIpadHidAlias(connected: List<BluetoothDevice>): IpadHidAlias? {
        val source = sourceKey ?: return null
        val name = senderName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val bond = pointer.pairedDevices().singleOrNull {
            !boundToOtherPlatform(it.address) && it.name?.trim()?.equals(name, ignoreCase = true) == true
        } ?: return null
        val endpoint = uniqueUnnamedHidAlias(
            connected.filterNot { device -> boundToOtherPlatform(device.address) ||
                preferences.all.any { (key, value) ->
                    key != "device:ios" && key != "device:$source" && isIpadBinding(key) && value == device.address
                }
            },
            BluetoothDevice::getAddress,
            BluetoothDevice::getName,
        ) ?: return null
        val snapshot = ipadBondSnapshot
        val confirmed = preferences.getString("ipad-bond:$source", null) == bond.address ||
            (snapshot != null && bond.address !in snapshot && endpoint.address !in snapshot)
        return IpadHidAlias(endpoint, bond, confirmed)
    }

    private fun recoverIpadInput() {
        if (!ipadSourceActive || !videoReady() || pointer.mode != ipadProfile) return
        val devices = pointer.connectedDevices()
        val connected = matchingInputDevice(devices)
        if (connected != null) {
            if (connected.address != pointer.keyboardTargetAddress) selectTarget(connected)
            return
        }
        val alias = findIpadHidAlias(devices)
        if (alias?.confirmed == true) {
            if (alias.endpoint.address != pointer.keyboardTargetAddress) selectTarget(alias.endpoint, alias.bond)
            return
        }
        if (alias == null && reconnectAttempts == 0) {
            reconnectAttempts++
            pointer.refreshBleAdvertising()
        }
    }

    @SuppressLint("MissingPermission")
    private fun recoverInput() {
        if (MirrorBluetooth.owner !== this || inputPaused) return
        if (airPlay) {
            recoverIpadInput()
            return
        }
        val source = sourceKey ?: return
        val savedProfile = PointerMode.entries.firstOrNull {
            it.name == preferences.getString("profile:$source", null)
        }
        val remembered = when (savedProfile) {
            PointerMode.LE_MOUSE_KEYBOARD, PointerMode.LE_IPAD_COMPOSITE -> PointerMode.mirrorBleInput
            else -> savedProfile
        }
        val profile = androidSetupMode ?: remembered ?: pointer.requestedProfile
            ?.takeIf { it == PointerMode.mirrorBleInput || it == PointerMode.RELATIVE_KEYBOARD }
            ?: return
        if (pointer.requestedProfile != profile) {
            register(profile, exposeBattery = profile == PointerMode.mirrorBleInput)
            return
        }
        if (pointer.mode != profile || pointer.hasTarget) return
        val connected = matchingInputDevice(pointer.connectedDevices())
        if (connected != null) {
            selectTarget(connected)
            return
        }
        val bonded = matchingInputDevice(pointer.pairedDevices()) ?: return
        retryInput(bonded)
    }

    private fun retryInput(bonded: BluetoothDevice) {
        if (reconnectAttempts >= 3) return
        val now = SystemClock.uptimeMillis()
        if (now >= nextReconnectMs) {
            reconnectAttempts++
            nextReconnectMs = now + 2_500
            pointer.reconnect(bonded)
        }
        if (reconnectAttempts < 3) handler.postAtTime(recover, nextReconnectMs)
    }

    @SuppressLint("MissingPermission")
    private fun selectTarget(device: BluetoothDevice, bond: BluetoothDevice? = null) {
        invalidateFrame()
        keyboard.close()
        pointer.clearTarget()
        val label = device.name ?: senderName ?: "Bluetooth 입력"
        pointer.select(device, label)
        if (!pointer.hasTarget) return
        reconnectAttempts = 0
        nextReconnectMs = 0
        sourceKey?.let { source ->
            preferences.edit().putString("device:$source", device.address)
                .putString("profile:$source", pointer.mode?.name).apply {
                    if (bond != null) putString("ipad-bond:$source", bond.address)
                }.apply()
        }
        targetLabel = label
        showStatus("입력 대상이 연결됐습니다.")
    }

    fun updateRemoteEditor(editor: EditorFocus) {
        if (airPlay || editor == remoteFocus) return
        val previous = remoteFocus
        if (previous?.revision != editor.revision) keyboard.cancel()
        if ((previous?.directText == true) != editor.directText) keyboard.close()
        remoteFocus = editor
        MirrorLog.detail("AuraMirrorFocus") { "Editor focus editable=${editor.editable} multiline=${editor.multiline}" }
        keyboard.setEditorMultiline(!editor.editable || editor.multiline)
        if (editor.editable) showRemoteKeyboard()
        else if (shownEditor != null) {
            shownEditor = null
            keyboard.close()
        }
    }

    fun updateIpadKeyboardFocus(focused: Boolean, appearedAfterTap: Boolean) {
        if (!airPlay) return
        val hadFocus = ipadKeyboardHint
        ipadKeyboardHint = focused
        if (!focused) {
            if (ipadOpenedKeyboard) keyboard.close()
            ipadOpenedKeyboard = false
        } else if (!hadFocus && appearedAfterTap && ipadAutoKeyboardEnabled && !keyboard.isOpen &&
            videoReady() && pointer.canType && activity.hasWindowFocus() && !settingsOpen
        ) {
            keyboard.open()
            ipadOpenedKeyboard = keyboard.isOpen
        }
    }

    fun showRemoteKeyboard() {
        val editor = remoteFocus ?: return
        if (!editor.editable || editor == shownEditor || !videoReady() || (!pointer.canType && !directTextReady) ||
            !activity.hasWindowFocus() || settingsOpen) return
        if (!keyboard.isOpen) keyboard.open()
        if (keyboard.isOpen) shownEditor = editor
    }

    internal fun showStatus(message: String) {
        if (airPlay) {
            if (message.startsWith("저전력 키보드 검색이 시작")) {
                refreshingIpadAdvertising = false
                ipadSetupError = null
            } else if (message.contains("실패") || message.contains("거절") ||
                message.contains("권한") || message.contains("수 없습니다") || message.contains("켜고 다시")) {
                refreshingIpadAdvertising = false
                ipadSetupError = message
            }
            updateIpadPairingPanels()
        } else {
            updateAndroidDevicePickers()
            if (discoverAfterRegistration && message.startsWith("포인터 등록 완료")) {
                discoverAfterRegistration = false
                discoverable()
            }
        }
        if (!pointer.hasTarget) targetLabel = null
        val selected = targetLabel
        status.text = if (selected == null) message else buildString {
            append(selected)
            append(if (pointer.canType) " · 키보드 연결됨" else " · 키보드 대기 중")
            if (airPlay) append(if (pointer.canPoint) " · 포인터 연결됨" else " · 포인터 대기 중")
            if (message.contains("실패") || message.contains("검증 페이지")) append("\n$message")
            if (message.startsWith("입력 배열을")) append("\n$message")
        }
        val localName = if (!airPlay && (message.startsWith("저전력 키보드 검색이 시작") ||
            message.startsWith("포인터 등록 완료"))) pointer.localDeviceName() else null
        setupStatus?.text = if (localName == null) status.text else
            "폰의 설정 → Bluetooth에서 ‘$localName’을 선택하세요."
        if (pointer.canType) activity.window.decorView.post {
            if (MirrorBluetooth.owner === this && pointer.canType) {
                setupPanel?.visibility = View.GONE
                setupButton?.visibility = View.GONE
                if (inputSetupOpen) {
                    setSettingsVisible(false)
                    if (!keyboard.isOpen) keyboard.open()
                }
                showRemoteKeyboard()
            }
        }
        else if (sourceKey != null || ipadSourceActive) {
            val disconnected = message.contains("전송 대상이 끊겼습니다") || message.contains("전송 대상이 연결 해제됐습니다")
            if (disconnected) {
                reconnectAttempts = 0
                nextReconnectMs = 0
            }
            if (disconnected || message.contains("연결됐습니다") || message.contains("등록 완료") ||
                message == "Bluetooth 기기 정보가 갱신됐습니다." ||
                message.contains("검색이 시작")) scheduleRecovery()
        }
    }

    private fun showMenu() {
        beginSheet(if (airPlay) inputSetupTitle else "입력 기기", nested = true)
        populateInputSetup(sheetContent)
        if (airPlay && !pointer.hasTarget) return
        setting("입력 연결 종료") {
            invalidateFrame()
            keyboard.close()
            disconnectInput()
            updateIpadPairingPanels()
            updateAndroidDevicePickers()
        }
    }

    internal fun register(mode: PointerMode, declareKeyboardLayout: Boolean = false, exposeBattery: Boolean = false) {
        val permissions = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        val missing = permissions.filter { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            pendingRegistration = { register(mode, declareKeyboardLayout, exposeBattery) }
            activity.requestPermissions(missing.toTypedArray(), INPUT_PERMISSION)
            return
        }
        if (airPlay && ipadBondSnapshot == null && (ipadWaiting != null || ipadSheet != null)) {
            ipadBondSnapshot = pointer.bondedAddresses()
        }
        if (pointer.requestedProfile == mode) return
        if (pointer.requestedProfile != null) {
            invalidateFrame()
            keyboard.close()
            pointer.stopForProfileChange(mode)
            handler.postDelayed({ if (MirrorBluetooth.owner === this) register(mode, declareKeyboardLayout, exposeBattery) }, 400)
            return
        }
        pointer.start(mode, absoluteMouse = airPlay, declareKeyboardLayout = declareKeyboardLayout, exposeBattery = exposeBattery)
    }

    fun permissionsResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != INPUT_PERMISSION) return
        val register = pendingRegistration
        pendingRegistration = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            register?.invoke()
        } else {
            discoverAfterRegistration = false
            showStatus("근처 기기 권한이 필요합니다.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun chooseAndroidInputDevice() {
        val source = sourceKey ?: return
        val devices = androidInputChoices()
        if (devices.isEmpty()) {
            showStatus("폰의 Bluetooth 설정에서 AURA를 연결한 뒤 다시 선택하세요.")
            return
        }
        val names = devices.map { it.name ?: "Bluetooth 기기" }
        val nameCounts = names.groupingBy { it }.eachCount()
        val labels = devices.zip(names) { device, name ->
            if (nameCounts[name] == 1) name else "$name · ${device.address.takeLast(5)}"
        }
        AlertDialog.Builder(activity)
            .setTitle("화면을 보내는 폰을 선택하세요")
            .setItems(labels.toTypedArray()) { _, index ->
                val device = devices[index]
                if (sourceKey == source && device in androidInputChoices()) selectTarget(device)
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun discoverable() {
        val mode = pointer.mode
        if (mode == null || mode.lowEnergy) {
            showStatus(if (mode == null) "입력 방식을 먼저 등록하세요." else "원본 Bluetooth 설정에서 AURA를 선택하세요.")
            return
        }
        try {
            activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
    }

    private companion object {
        const val START_IPAD_PAIRING = "AURA 연결 시작"
        const val INPUT_PERMISSION = 120
        const val IPAD_WAITING_CHECK_MS = 5_000L
    }
}
