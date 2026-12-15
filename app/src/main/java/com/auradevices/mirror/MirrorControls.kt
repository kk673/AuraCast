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
import android.util.Log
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
    private var ipadKeyboardPendingUntil = 0L
    private var ipadOpenedKeyboard = false
    val ipadAutoKeyboardEnabled: Boolean
        get() = preferences.getBoolean("ipad-auto-keyboard", true)
    private var sourceKey: String? = null
    private var sourceActive = false
    private var inputPaused = false
    private var reconnectAttempts = 0
    private var nextReconnectMs = 0L
    private val ipadRecovery = IpadInputRecovery()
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
    private var ipadSetupError: String? = null
    private var refreshingIpadAdvertising = false
    private var ipadBondSnapshot: Set<String>? = null
    private class IpadPairingViews(
        val inputStatus: TextView,
        val guide: TextView,
        val action: Button,
        val confirm: Button,
        val help: Button,
    )
    private class IpadHidAlias(val endpoint: BluetoothDevice, val bond: BluetoothDevice, val confirmed: Boolean)
    private var pendingRegistration: (() -> Unit)? = null
    private var usePageKeys = false
    private var setupStatus: TextView? = null
    private var setupPanel: LinearLayout? = null
    private var setupButton: View? = null
    private var cursor = ProbePoint(0.5f, 0.5f)
    private var relativeHover: ProbePoint? = null
    private var relativeHoverTarget = -1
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
        picture.navigationRowVisible = preferences.getBoolean("navigation-buttons", airPlay)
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
                        updateIpadKeyboardFocus(false)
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
        val inputStatus = add(activity.mirrorText("", 14f, 20f, R.color.mirror_secondary).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        val guide = add(activity.mirrorText("", 14f, 20f, R.color.mirror_secondary))
        add(activity.mirrorText(
            "iPhone에서 핀치나 퍽을 쓰려면 iPhone의 설정 → 손쉬운 사용 → 터치 → AssistiveTouch를 켜세요.",
            14f, 20f, R.color.mirror_secondary,
        ))
        return IpadPairingViews(
            inputStatus,
            guide,
            add(activity.mirrorButton("Bluetooth 입력 연결", accent = true, action = ::advanceIpadPairing)),
            add(activity.mirrorButton("같은 기기 연결 확인", action = ::confirmIpadAlias)),
            add(activity.mirrorButton("연결이 안 되나요?") {
                AlertDialog.Builder(activity)
                    .setTitle("iPhone·iPad Bluetooth 입력")
                    .setMessage(
                        "화면을 보내는 iPhone·iPad의 설정 → Bluetooth에서 AURA 이름을 선택하고 페어링 요청을 확인하세요. 이미 등록했다면 ‘나의 기기’에서 AURA를 누르세요.\n\n" +
                            "AURA의 시스템 Bluetooth 설정을 열었다면 닫고 AuraCast로 돌아와 ‘Bluetooth 다시 검색’을 누르세요. 등록된 기기는 AuraCast에서 자동으로 다시 연결합니다.\n\n" +
                            "iPhone에서 핀치나 퍽이 동작하지 않으면 AssistiveTouch → 기기에서 AURA가 포인터 기기로 표시되는지 확인하세요. 계속 연결에 실패하면 선택한 iPhone·iPad만 처음부터 다시 연결할 수 있습니다.",
                    )
                    .setNeutralButton("처음부터 다시 연결") { _, _ -> showIpadReset() }
                    .setPositiveButton("닫기", null)
                    .show()
            }),
        )
    }

    private fun ipadInputStatus(keyboardReady: Boolean, pinchReady: Boolean): String {
        val keyboard = if (keyboardReady) "연결됨" else "연결 대기 중"
        val pinch = if (pinchReady) "연결됨" else "연결 대기 중"
        return "키보드 입력 · $keyboard\n핀치 입력 · $pinch"
    }

    @SuppressLint("MissingPermission")
    private fun updateIpadPairingPanels() {
        updateIpadNavigationButtons()
        if (ipadWaiting == null && ipadSheet == null) return
        val registered = pointer.mode == ipadProfile
        val starting = !registered && (pointer.requestedProfile == ipadProfile || pendingRegistration != null)
        val linked = if (registered) pointer.linkedBleDevices() else emptyList()
        val readyDevices = if (registered) pointer.connectedDevices() else emptyList()
        val alias = if (ipadSourceActive) findIpadHidAlias(readyDevices) else null
        val waiting = if (!ipadSourceActive) linked.filter(::isWaitingIpadDevice) else emptyList()
        val waitingTarget = waiting.firstOrNull(pointer::hasBleKeyboardAndPointer) ?: waiting.singleOrNull()
        val activeLink = if (ipadSourceActive) matchingInputDevice(linked) else null
        val keyboardReady = if (ipadSourceActive) registered && pointer.canType else waitingTarget?.let(pointer::hasBleKeyboard) == true
        val pinchReady = if (ipadSourceActive) registered && pointer.canPoint else waitingTarget?.let(pointer::hasBlePointer) == true
        val ready = keyboardReady && pinchReady
        if (ready) onIpadInputReady()
        val inputStatus = ipadInputStatus(keyboardReady, pinchReady)
        val confirmAlias = !inputPaused && videoReady() && alias?.confirmed == false && matchingInputDevice(readyDevices) == null
        val name = pointer.localDeviceName()?.let { "‘$it’" } ?: "AURA 이름"
        val bluetoothOff = pointer.bluetoothEnabled() == false
        val guide = when {
            ready && !ipadSourceActive -> "iPhone·iPad의 제어 센터에서 화면 미러링을 시작하세요."
            ready -> if (pointer.usesRelativeCompatibility) "상대 포인터로 연결됐습니다. 커서 위치에서 클릭합니다." else ""
            confirmAlias -> "화면을 보내는 기기에서 $name 항목을 연결했다면 아래에서 확인하세요."
            bluetoothOff -> "iPhone·iPad를 조작하려면 AURA에서 Bluetooth를 켜세요."
            ipadSetupError != null -> ipadSetupError.orEmpty()
            inputPaused -> "키보드와 포인터를 다시 쓰려면 Bluetooth 입력 연결을 누르세요."
            starting || refreshingIpadAdvertising -> "iPhone·iPad에서 AURA를 찾을 수 있도록 준비하는 중입니다."
            keyboardReady -> "키보드는 사용할 수 있습니다. 핀치 입력이 돌아오지 않으면 Bluetooth 다시 연결을 누르세요."
            pinchReady -> "키보드가 연결될 때까지 iPhone·iPad의 Bluetooth 설정에서 $name 항목을 확인하세요."
            activeLink != null || waiting.isNotEmpty() ->
                "Bluetooth 연결을 확인했습니다. iPhone·iPad에 페어링 요청이 뜨면 수락하고 키보드와 포인터가 연결될 때까지 기다리세요."
            registered -> "화면을 보낼 iPhone·iPad에서 설정 → Bluetooth를 열고 $name 항목을 선택하세요."
            else -> "iPhone·iPad를 AURA에서 조작하려면 Bluetooth 입력 연결을 누르세요."
        }
        for (views in listOfNotNull(ipadWaiting, ipadSheet)) {
            if (views.inputStatus.text != inputStatus) views.inputStatus.text = inputStatus
            views.guide.text = guide
            views.guide.visibility = if (guide.isEmpty()) View.GONE else View.VISIBLE
            views.guide.setTextColor(activity.getColor(if (!ready && ipadSetupError != null) R.color.mirror_error else R.color.mirror_secondary))
            views.action.visibility = if (ready) View.GONE else View.VISIBLE
            views.action.isEnabled = !starting && !refreshingIpadAdvertising
            views.action.text = when {
                starting || refreshingIpadAdvertising -> "Bluetooth 준비 중"
                bluetoothOff -> "AURA Bluetooth 설정 열기"
                activeLink != null && !inputPaused && !pointer.hasBleKeyboardAndPointer(activeLink) -> "Bluetooth 다시 연결"
                registered && !inputPaused -> "Bluetooth 다시 검색"
                else -> "Bluetooth 입력 연결"
            }
            views.confirm.visibility = if (confirmAlias && !ready) View.VISIBLE else View.GONE
            views.help.visibility = if (ready && !ipadSourceActive) View.GONE else View.VISIBLE
        }
    }

    private fun confirmIpadAlias() {
        if (inputPaused || !ipadSourceActive || !videoReady()) return
        val devices = pointer.connectedDevices()
        if (matchingInputDevice(devices) != null) return
        findIpadHidAlias(devices)?.let { selectTarget(it.endpoint, it.bond) }
    }

    @SuppressLint("MissingPermission")
    private fun showIpadReset() {
        val names = pointer.pairedDevices().associate { it.address to it.name }
        val saved = preferences.all.keys.filter(::isIpadBinding).map { it.removePrefix("device:") }.sorted()
        if (saved.isEmpty()) {
            AlertDialog.Builder(activity).setTitle("처음부터 다시 연결")
                .setMessage("AURA Bluetooth 설정에서 해당 iPhone·iPad를 지우세요. iPhone·iPad에서도 Bluetooth 목록의 AURA를 지운 뒤 AuraCast로 돌아오세요.")
                .setPositiveButton("AURA Bluetooth 설정") { _, _ -> openAuraBluetoothSettings() }
                .setNegativeButton("취소", null).show()
            return
        }
        val labels = saved.map { source ->
            val address = preferences.getString("ipad-bond:$source", null)
                ?: preferences.getString("device:$source", null)
            val name = preferences.getString("ipad-name:$source", null) ?: names[address] ?: "iPhone·iPad"
            listOfNotNull(name, address?.takeLast(8)).joinToString(" · ")
        }
        AlertDialog.Builder(activity).setTitle("다시 연결할 기기 선택")
            .setItems(labels.toTypedArray()) { _, index -> confirmIpadReset(saved[index], labels[index]) }
            .setNegativeButton("취소", null).show()
    }

    private fun confirmIpadReset(source: String, label: String) {
        AlertDialog.Builder(activity).setTitle("$label 연결 초기화")
            .setMessage("AuraCast 기록을 지운 뒤 AURA Bluetooth 설정을 엽니다. AURA에서 이 기기를 지우고 iPhone·iPad에서도 AURA를 지우세요. AuraCast로 돌아와 Bluetooth 입력 연결을 누르면 새로 연결할 수 있습니다.")
            .setPositiveButton("기록 지우고 설정 열기") { _, _ ->
                val keys = listOf("device:$source", "ipad-bond:$source")
                val addresses = keys.mapNotNull { preferences.getString(it, null) }.toSet()
                if (sourceKey == source) disconnectInput()
                pointer.forgetBleInput(addresses)
                preferences.edit().apply {
                    (keys + listOf("profile:$source", "ipad-name:$source")).forEach { remove(it) }
                }.apply()
                updateIpadPairingPanels()
                openAuraBluetoothSettings()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun openAuraBluetoothSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            showStatus("AURA의 시스템 설정에서 Bluetooth를 열어주세요.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun advanceIpadPairing() {
        if (pointer.bluetoothEnabled() == false) {
            openAuraBluetoothSettings()
            return
        }
        inputPaused = false
        ipadSetupError = null
        onIpadInputSearch()
        if (pointer.mode != ipadProfile) {
            register(ipadProfile, exposeBattery = true)
            updateIpadPairingPanels()
            return
        }
        ipadRecovery.reset()
        refreshingIpadAdvertising = pointer.refreshBleAdvertising(restart = pointer.linkedBleDevices().isEmpty())
        if (!refreshingIpadAdvertising) {
            ipadSetupError = "Bluetooth 검색을 시작할 수 없습니다. AURA에서 Bluetooth를 켜고 다시 시도하세요."
        }
        updateIpadPairingPanels()
        scheduleRecovery()
    }

    fun canPoint() = MirrorBluetooth.owner === this && airPlay && videoReady() && activity.hasWindowFocus() && pointer.canPoint

    fun moveRelativePointer(position: ProbePoint?): Boolean {
        if (!canPoint() || !pointer.usesRelativeCompatibility || position == null) {
            relativeHover = null
            return false
        }
        val previous = relativeHover.takeIf { relativeHoverTarget == pointer.targetGeneration }
        relativeHoverTarget = pointer.targetGeneration
        relativeHover = position
        return previous == null || previous == position || pointer.send(PointerReports.relativeMove(false, previous, position))
    }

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
        relativeHover = null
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
        ipadKeyboardPendingUntil = 0L
        ipadOpenedKeyboard = false
        setSettingsVisible(false)
        targetLabel = null
        if (sourceActive) disconnectInput() else pointer.clearTarget()
        sourceActive = false
        sourceKey = null
        senderName = null
        ipadSourceActive = false
        handler.removeCallbacks(recover)
        setupPanel?.visibility = View.GONE
        setupButton?.visibility = View.VISIBLE
        updateIpadPairingPanels()
        updateAndroidDevicePickers()
    }

    fun stop() {
        endSession()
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
        if (airPlay) registerIpadInput()
        updateIpadPairingPanels()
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
                ipadRecovery.reset()
                ipadKeyboardPendingUntil = 0L
                refreshingIpadAdvertising = false
                val unavailable = "iPhone·iPad를 조작하려면 AURA에서 Bluetooth를 켜세요."
                ipadSetupError = unavailable
                showStatus(unavailable)
            }
            BluetoothAdapter.STATE_ON -> {
                ipadSetupError = null
                registerIpadInput()
                updateIpadPairingPanels()
            }
        }
    }

    fun beginIpadSource(id: String?, name: String?) {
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
        ipadRecovery.reset()
        ipadKeyboardPendingUntil = 0L
        updateAndroidDevicePickers()
        updateIpadPairingPanels()
        scheduleRecovery()
    }

    fun frameReady() {
        scheduleRecovery()
        if (airPlay) showIpadAutoKeyboard() else showRemoteKeyboard()
    }

    private fun scheduleRecovery() {
        handler.removeCallbacks(recover)
        if (!inputPaused && (sourceKey != null || ipadSourceActive)) handler.post(recover)
    }

    internal fun acceptsInputConnection(device: BluetoothDevice): Boolean =
        !inputPaused && acceptsInputTarget(device.address)

    private fun disconnectInput() {
        inputPaused = true
        handler.removeCallbacks(recover)
        ipadRecovery.reset()
        ipadKeyboardPendingUntil = 0L
        pointer.clearTarget()
        pointer.disconnectPeers { true }
    }

    private fun isWaitingIpadDevice(device: BluetoothDevice): Boolean {
        val address = device.address
        return !boundToOtherPlatform(address) && (ipadBondSnapshot?.let { address !in it } == true ||
            preferences.all.any { (key, value) ->
                value == address && (isIpadBinding(key) || key.startsWith("ipad-bond:ios:"))
            })
    }

    private fun boundToOtherPlatform(address: String): Boolean =
        inputBoundToOtherPlatform(preferences.all, address, airPlay)

    private fun acceptsInputTarget(address: String): Boolean = !boundToOtherPlatform(address) &&
        (!airPlay || sourceKey?.let { !inputBoundToAnotherIpad(preferences.all, address, it) } != false)

    @SuppressLint("MissingPermission")
    private fun matchingInputDevice(devices: List<BluetoothDevice>): BluetoothDevice? {
        val saved = sourceKey?.let { preferences.getString("device:$it", null) }
        val paired = pointer.pairedDevices()
        val savedBond = if (airPlay) sourceKey?.let { preferences.getString("ipad-bond:$it", null) } else null
        val candidates = devices.filter { acceptsInputTarget(it.address) }
        val trustedBond = savedBond?.takeIf(::acceptsInputTarget)
        if (trustedBond != null) {
            candidates.firstOrNull { it.address == saved }?.let { return it }
            candidates.firstOrNull { it.address == trustedBond }?.let { return it }
            if (paired.any { it.address == trustedBond }) return null
        }
        return matchingMirrorInput(
            candidates,
            saved?.takeIf(::acceptsInputTarget),
            senderName,
            paired.any { it.address == saved },
            BluetoothDevice::getAddress,
            BluetoothDevice::getName,
        )
    }

    @SuppressLint("MissingPermission")
    private fun matchingIpadBond(devices: List<BluetoothDevice>): BluetoothDevice? = matchingIpadBond(
        devices.filter { acceptsInputTarget(it.address) },
        sourceKey?.let { preferences.getString("ipad-bond:$it", null) },
        sourceKey?.let { preferences.getString("device:$it", null) },
        senderName,
        BluetoothDevice::getAddress,
        BluetoothDevice::getName,
    )

    @SuppressLint("MissingPermission")
    private fun findIpadHidAlias(connected: List<BluetoothDevice>): IpadHidAlias? {
        val source = sourceKey ?: return null
        val bond = matchingIpadBond(pointer.pairedDevices()) ?: return null
        val endpoint = uniqueUnnamedHidAlias(
            connected.filter { acceptsInputTarget(it.address) },
            BluetoothDevice::getAddress,
            BluetoothDevice::getName,
        ) ?: return null
        val snapshot = ipadBondSnapshot
        val confirmed = preferences.getString("ipad-bond:$source", null) == bond.address ||
            (snapshot != null && bond.address !in snapshot && endpoint.address !in snapshot)
        return IpadHidAlias(endpoint, bond, confirmed)
    }

    @SuppressLint("MissingPermission")
    private fun recoverIpadInput() {
        if (!ipadSourceActive || pointer.mode != ipadProfile) return
        val linked = pointer.linkedBleDevices()
        val source = sourceKey
        val paired = pointer.pairedDevices()
        val endpoint = source?.let { preferences.getString("device:$it", null) }
        val rememberedEndpoint = paired.firstOrNull { it.address == endpoint && acceptsInputTarget(it.address) }
        val alias = findIpadHidAlias(linked)?.takeIf { it.confirmed }
        val device = matchingInputDevice(linked) ?: alias?.endpoint
            ?: rememberedEndpoint?.takeIf(pointer::hasEstablishedLeLink)
        val ready = device != null && pointer.hasBleKeyboardAndPointer(device)
        val now = SystemClock.uptimeMillis()
        if (device != null) {
            if (device.bondState != BluetoothDevice.BOND_BONDED) return
            if (videoReady() && device.address != pointer.keyboardTargetAddress &&
                (pointer.hasBleKeyboard(device) || pointer.hasBlePointer(device))) {
                selectTarget(device, alias?.bond?.takeIf { device == alias.endpoint })
            }
            when (ipadRecovery.linked(device.address, ready, now, hostConnected = device in linked)) {
                IpadInputRecovery.Action.REOPEN_LINK -> {
                    Log.i("AuraMirrorProbe", "Apple HID recovery releasing incomplete link and waiting for host")
                    pointer.disconnectPeers { it == device }
                    pointer.refreshBleAdvertising(restart = true)
                }
                IpadInputRecovery.Action.REFRESH_SERVICES -> pointer.requestBleServiceChange(device)
                null -> Unit
            }
            ipadRecovery.nextCheck?.let { handler.postAtTime(recover, it) }
            return
        }
        if (source == null) return
        val bond = preferences.getString("ipad-bond:$source", null)
        val rememberedBond = paired.any { it.address == bond && acceptsInputTarget(it.address) }
        if (rememberedEndpoint == null && !rememberedBond) return
        val search = ipadRecovery.unlinked(now)
        if (search != null) {
            // A named system bond may use an address other than the verified HID endpoint.
            rememberedEndpoint?.let { pointer.reconnect(it, leOnly = true) }
            pointer.refreshBleAdvertising(restart = search == IpadInputRecovery.Search.RESTART_ADVERTISING)
        }
        ipadRecovery.nextCheck?.let { handler.postAtTime(recover, it) }
    }

    @SuppressLint("MissingPermission")
    private fun recoverInput() {
        handler.removeCallbacks(recover)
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
                    if (airPlay) putString("ipad-name:$source", senderName ?: device.name)
                    if (bond != null) putString("ipad-bond:$source", bond.address)
                    else if (airPlay && preferences.getString("device:$source", null) != device.address) {
                        remove("ipad-bond:$source")
                    }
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

    fun updateIpadKeyboardFocus(focused: Boolean) {
        if (!airPlay) return
        ipadKeyboardPendingUntil = if (focused && !keyboard.isOpen) SystemClock.uptimeMillis() + 5_000 else 0
        if (!focused) {
            if (ipadOpenedKeyboard) keyboard.close()
            ipadOpenedKeyboard = false
        } else showIpadAutoKeyboard()
    }

    private fun showIpadAutoKeyboard() {
        if (ipadKeyboardPendingUntil <= SystemClock.uptimeMillis() || !ipadAutoKeyboardEnabled ||
            inputPaused || !videoReady() || !pointer.canType || !activity.hasWindowFocus() || settingsOpen) return
        ipadKeyboardPendingUntil = 0
        if (!keyboard.isOpen) {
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
            if (airPlay) {
                append('\n')
                append(ipadInputStatus(pointer.canType, pointer.canPoint))
            } else {
                append(if (pointer.canType) " · 키보드 연결됨" else " · 키보드 대기 중")
            }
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
                if (airPlay) showIpadAutoKeyboard() else showRemoteKeyboard()
            }
        }
        if (airPlay && ipadSourceActive && (message.startsWith("저전력") ||
            message == "Bluetooth 기기 정보가 갱신됐습니다." || message.startsWith("입력 대상이 연결"))) {
            scheduleRecovery()
        } else if (!airPlay && !pointer.canType && sourceKey != null) {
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
        if (airPlay && pointer.canType && pointer.canPoint) {
            setting("입력이 안 될 때 · 입력 정보 다시 보내기") {
                val message = if (pointer.refreshSelectedBleInput()) {
                    "입력 정보 갱신을 요청했습니다. 클릭과 키 입력을 다시 확인하세요."
                } else {
                    "입력 정보 갱신을 요청하지 못했습니다."
                }
                Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
            }
        }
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
        const val INPUT_PERMISSION = 120
    }
}
