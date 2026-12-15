package com.auradevices.mirror

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.auradevices.wire.MirrorLog
import com.auradevices.wire.VideoWire.EditorKey
import com.auradevices.wire.VideoWire.TextOperation
import kotlin.math.roundToInt

internal class KeyboardProbe(
    private val activity: Activity,
    private val pointer: BluetoothPointer,
    private val mirror: Boolean = false,
    private val sessionReady: () -> Boolean = { true },
    private val iPadKeyboard: Boolean = false,
    private val supportsDirectText: () -> Boolean = { false },
    private val sendText: (TextOperation) -> Boolean = { false },
    private val status: (String) -> Unit,
) {
    private class Command(
        val target: Int,
        val result: TextView,
        val steps: () -> List<KeyboardReports.Step>?,
        val stepCompleted: (Int) -> Unit,
        val finished: (Boolean) -> Unit,
        val windowOnly: Boolean,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Command>()
    private var dialog: AlertDialog? = null
    private var editor: LiveKeyboardEditor? = null
    private var onLiveVisibilityChanged: (Boolean) -> Unit = {}
    private var liveOpen = false
    private var pending: Runnable? = null
    private var active: Command? = null
    private val keyboardLayouts by lazy {
        val preference = if (iPadKeyboard) "ipad-input-layouts" else "android-input-layouts"
        activity.getSharedPreferences(preference, Context.MODE_PRIVATE)
    }
    private val ipadControlSpacePreference = "switch-language-with-control-space"
    var useIpadControlSpace: Boolean
        get() = keyboardLayouts.getBoolean(ipadControlSpacePreference, false)
        set(value) {
            keyboardLayouts.edit().putBoolean(ipadControlSpacePreference, value).apply()
        }

    val isOpen: Boolean get() = liveOpen || dialog?.isShowing == true

    fun addLiveInput(container: ViewGroup, result: TextView, onVisibilityChanged: (Boolean) -> Unit) {
        activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        onLiveVisibilityChanged = onVisibilityChanged
        updateKeyboardButton()
        val field = LiveKeyboardEditor(activity, { edit ->
            val address = pointer.keyboardTargetAddress ?: return@LiveKeyboardEditor false
            var switchingTo: Boolean? = null
            var lastSwitchStep = -1
            submitSteps(
                result,
                steps = {
                    val currentLayout = keyboardLayouts.getBoolean(address, false)
                    switchingTo = edit.korean?.takeIf { it != currentLayout }
                    val prefix = if (switchingTo != null) languageSteps() else emptyList()
                    lastSwitchStep = prefix.lastIndex
                    prefix + edit.strokes.map { KeyboardReports.Step(it, holdMillis = 25) }
                },
                stepCompleted = { index ->
                    if (index == lastSwitchStep) switchingTo?.let { korean ->
                        keyboardLayouts.edit().putBoolean(address, korean).apply()
                        MirrorLog.detail("AuraKeyboardLayout") { "Sent host layout switch: korean=$korean" }
                    }
                },
            )
        }, { status("입력 변경을 전송할 수 없습니다. 원본 입력란을 확인하세요.") }, ::hideLiveInput, {
            if (editor?.useDirectText == true) {
                sendText(TextOperation.Key(EditorKey.DONE)).also { if (it) hideLiveInput() }
            } else {
                submit(result, { listOf(KeyboardReports.enter) }) { sent ->
                    if (sent) hideLiveInput()
                }
            }
        }, sendText)
        field.apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isCursorVisible = false
            isFocusable = false
            var wasImeVisible = false
            setOnApplyWindowInsetsListener { _, insets ->
                val visible = insets.isVisible(WindowInsets.Type.ime())
                if (wasImeVisible && !visible) post { hideLiveInput() }
                wasImeVisible = visible
                insets
            }
            onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
                if (!focused) hideLiveInput()
            }
            viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (!focused) hideLiveInput() }
        }
        container.addView(field, ViewGroup.LayoutParams(1, 1))
        editor = field
    }

    fun setEditorMultiline(multiline: Boolean) {
        val field = editor ?: return
        if (field.multiline == multiline) return
        field.multiline = multiline
        if (liveOpen) inputMethod.restartInput(field)
    }

    fun open() {
        if (liveOpen) {
            hideLiveInput()
            return
        }
        if (!sessionReady() || (!mirror && !pointer.canType)) {
            status("Bluetooth 메뉴에서 키보드를 포함한 모드를 등록하고 전송 대상을 선택하세요.")
            return
        }
        if (dialog?.isShowing == true) return
        editor?.let { field ->
            field.useDirectText = supportsDirectText()
            field.isFocusableInTouchMode = true
            liveOpen = field.requestFocus()
            if (liveOpen) {
                updateKeyboardButton()
                field.post {
                    if (liveOpen) inputMethod.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
                }
            } else {
                field.isFocusable = false
            }
            return
        }
        val field = EditText(activity).apply {
            hint = "AURA 기본 키보드로 입력"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 2
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(160))
        }
        val layoutSwitch = Switch(activity).apply {
            text = "원본 두벌식 키보드"
        }
        val result = TextView(activity).apply { text = "원본 기기의 입력창을 먼저 선택하세요." }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).roundToInt()
            setPadding(padding, 0, padding, padding / 2)
            addView(field)
            addView(layoutSwitch)
            addView(result)
            addView(LinearLayout(activity).apply {
                addView(commandButton("⌫ 실행") { submit(result, { listOf(KeyboardReports.backspace) }) })
                addView(commandButton("Enter 실행") { submit(result, { listOf(KeyboardReports.enter) }) })
            })
            addView(commandButton("원본 언어 전환 · Ctrl+Space") { submitSteps(result, ::languageSteps) })
            addView(commandButton("한글 견본 입력") {
                field.setText("한글")
                layoutSwitch.isChecked = true
            })
        }
        val prompt = AlertDialog.Builder(activity)
            .setTitle("AURA 키보드 입력 전송")
            .setView(content)
            .setPositiveButton("전송", null)
            .setNegativeButton("닫기", null)
            .create()
        dialog = prompt
        prompt.setOnDismissListener {
            cancel()
            dialog = null
            field.text.clear()
        }
        prompt.setOnShowListener {
            field.requestFocus()
            prompt.window?.apply {
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                decorView.viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (!focused) cancel() }
            }
            prompt.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { sendButton ->
                field.clearComposingText()
                val text = field.text.toString()
                if (text.isEmpty()) {
                    result.text = "전송할 글자를 입력하세요."
                    return@setOnClickListener
                }
                sendButton.isEnabled = false
                submit(result, { KeyboardReports.encode(text, layoutSwitch.isChecked) }) { sent ->
                    sendButton.isEnabled = true
                    if (sent && field.text.toString() == text) field.text.clear()
                }
            }
        }
        prompt.show()
    }

    fun close() {
        hideLiveInput()
        dialog?.dismiss()
    }

    fun layoutCorrection(): Pair<Boolean, (Boolean) -> Unit>? {
        if (!pointer.canType) return null
        val address = pointer.keyboardTargetAddress ?: return null
        val target = pointer.targetGeneration
        return keyboardLayouts.getBoolean(address, false) to { korean ->
            if (target == pointer.targetGeneration && pointer.canType) {
                keyboardLayouts.edit().putBoolean(address, korean).apply()
            }
        }
    }

    private val inputMethod: InputMethodManager
        get() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun hideLiveInput() {
        if (!liveOpen) return
        liveOpen = false
        cancel()
        editor?.let { field ->
            inputMethod.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
            field.isFocusable = false
            field.text?.clear()
        }
        updateKeyboardButton()
    }

    private fun updateKeyboardButton() {
        onLiveVisibilityChanged(liveOpen)
    }

    private fun commandButton(title: String, action: () -> Unit) = Button(activity).apply {
        text = title
        setOnClickListener { action() }
    }

    private fun languageSteps() = when {
        !iPadKeyboard -> listOf(KeyboardReports.Step(KeyboardReports.switchKeyboard))
        useIpadControlSpace -> KeyboardReports.switchWithHeldControl
        else -> KeyboardReports.switchWithCapsLock
    }

    fun cancel() {
        pending?.let(handler::removeCallbacks)
        pending = null
        val cancelled = active
        active = null
        if (cancelled != null && !pointer.releaseKey(discardPendingPress = true)) pointer.recoverFailedRelease()
        editor?.finishLocalComposition()
        cancelled?.result?.text = "전송이 중지됐습니다. 원본 입력 결과를 확인하세요."
        cancelled?.finished?.invoke(false)
        while (queue.isNotEmpty()) queue.removeFirst().finished(false)
    }

    private fun submit(
        result: TextView,
        strokes: () -> List<KeyboardReports.Stroke>?,
        finished: (Boolean) -> Unit = {},
    ) = submitSteps(result, { strokes()?.map { KeyboardReports.Step(it) } }, finished = finished)

    private fun submitSteps(
        result: TextView,
        steps: () -> List<KeyboardReports.Step>?,
        stepCompleted: (Int) -> Unit = {},
        finished: (Boolean) -> Unit = {},
        windowOnly: Boolean = false,
    ): Boolean {
        if (queue.size >= 64 || !sessionReady() || !pointer.canType || !hasInputFocus(windowOnly)) {
            result.text = "원본 키보드 연결 상태를 확인하세요."
            finished(false)
            return false
        }
        queue.addLast(Command(pointer.targetGeneration, result, steps, stepCompleted, finished, windowOnly))
        if (active == null) startNext()
        return true
    }

    fun sendShortcut(result: TextView, steps: List<KeyboardReports.Step>): Boolean =
        submitSteps(result, { steps }, windowOnly = true)

    private fun isCurrent(command: Command) = sessionReady() && pointer.canType &&
        command.target == pointer.targetGeneration && hasInputFocus(command.windowOnly)

    private fun hasInputFocus(windowOnly: Boolean = false) = if (mirror) activity.hasWindowFocus() &&
        (windowOnly || (liveOpen && editor?.hasFocus() == true))
        else dialog?.window?.decorView?.hasWindowFocus() == true

    private fun startNext() {
        val command = queue.removeFirstOrNull() ?: return
        active = command
        if (!isCurrent(command)) {
            cancel()
            return
        }
        val steps = command.steps()
        if (steps.isNullOrEmpty()) {
            active = null
            command.result.text = "전송 배열을 맞추고 영문 또는 두벌식 한글을 따로 전송하세요."
            command.finished(false)
            startNext()
            return
        }
        var index = 0
        var pressed = false
        val sender = object : Runnable {
            private fun confirmed(sent: Boolean, delay: Long, next: () -> Unit) {
                if (active !== command) return
                if (!sent || !isCurrent(command)) {
                    cancel()
                    return
                }
                if (delay > 0) handler.postDelayed(this, delay) else next()
            }

            private fun advance() {
                val settleMillis = steps[index].settleMillis
                command.stepCompleted(index)
                pressed = false
                index++
                if (index < steps.size) {
                    handler.postDelayed(this, maxOf(settleMillis, if (mirror) 8L else 25L))
                } else {
                    pending = null
                    active = null
                    if (!mirror) command.result.text = "원본 기기로 입력을 보냈습니다."
                    command.finished(true)
                    startNext()
                }
            }

            override fun run() {
                if (active !== command) return
                if (!isCurrent(command)) {
                    cancel()
                    return
                }
                val step = steps[index]
                if (!pressed) {
                    val continuePress = index > 0 && !steps[index - 1].releaseAfter
                    pressed = true
                    if (!pointer.pressKey(step.stroke, continuePress) { sent ->
                            confirmed(sent, step.holdMillis) { run() }
                        }) cancel()
                    return
                }
                val release = step.releaseAfter || index == steps.lastIndex
                if (!release) {
                    advance()
                } else if (!pointer.releaseKey { sent ->
                        if (!sent && active === command) pointer.recoverFailedRelease()
                        confirmed(sent, 0, ::advance)
                    }) {
                    pointer.recoverFailedRelease()
                    cancel()
                }
            }

        }
        if (!mirror) command.result.text = "키 보고서 전송 중"
        pending = sender
        handler.post(sender)
    }
}
