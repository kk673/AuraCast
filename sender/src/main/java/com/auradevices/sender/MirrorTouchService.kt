package com.auradevices.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.annotation.TargetApi
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import com.auradevices.wire.MirrorLog
import com.auradevices.wire.VideoWire
import com.auradevices.wire.VideoWire.TouchAction

internal class MirrorTouchService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var focusedNode: Pair<Int, Int>? = null
    private var hasImeEditor = false
    private var directText = false
    private var directTextRejected = false
    private var editorAction = EditorInfo.IME_ACTION_NONE
    private val finishImeEditor = Runnable {
        hasImeEditor = false
        directText = false
        focusedNode = null
        publishEditor(false, false, fromIme = true)
    }
    @Volatile var editorFocus = VideoWire.EditorFocus(0, 0, false, false)
        private set

    override fun onServiceConnected() {
        connected = this
        if (editorOwner != null) observeEditor(true)
        Log.i(TAG, "Accessibility touch service connected")
    }

    fun navigate(action: VideoWire.Navigation) {
        performGlobalAction(when (action) {
            VideoWire.Navigation.BACK -> GLOBAL_ACTION_BACK
            VideoWire.Navigation.HOME -> GLOBAL_ACTION_HOME
            VideoWire.Navigation.RECENTS -> GLOBAL_ACTION_RECENTS
        })
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            if (editorOwner == null) return
            if (attribute.packageName == packageName || attribute.inputType == InputType.TYPE_NULL) {
                onFinishInput()
                return
            }
            main.removeCallbacks(finishImeEditor)
            val key = findFocusedEditor()?.let(::editorKey)
            val newEditor = if (key == null) !restarting || !hasImeEditor else key != focusedNode
            if (key != null || newEditor) focusedNode = key
            if (newEditor || !hasImeEditor) directTextRejected = false
            directText = !directTextRejected && supportsDirectText(attribute.inputType)
            editorAction = attribute.imeOptions and EditorInfo.IME_MASK_ACTION
            hasImeEditor = true
            val multiline = attribute.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
            publishEditor(true, multiline, newEditor, fromIme = true)
        }

        override fun onFinishInput() {
            directText = false
            // Switching directly between fields can finish and restart input back to back.
            if (editorOwner != null && hasImeEditor) {
                main.removeCallbacks(finishImeEditor)
                main.postDelayed(finishImeEditor, 80)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (editorOwner == null || event == null) return
        val type = event.eventType
        val eventEditor = if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED || type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            event.source?.takeIf { isEditor(it) && (type == AccessibilityEvent.TYPE_VIEW_FOCUSED || it.isFocused) }
        } else null
        if (hasImeEditor) {
            // Some apps leave the IME attached while switching between two editable views.
            if (eventEditor != null) trackFocusedImeEditor(eventEditor)
            return
        }
        refreshEditor(eventEditor, type == AccessibilityEvent.TYPE_VIEW_CLICKED,
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED)
    }

    fun refreshEditorAfterTap() {
        if (editorOwner == null) return
        val node = findFocusedEditor() ?: return
        if (hasImeEditor) trackFocusedImeEditor(node) else refreshEditor(node)
    }

    private fun trackFocusedImeEditor(node: AccessibilityNodeInfo) {
        val previous = focusedNode
        val key = editorKey(node)
        focusedNode = key
        if (previous != null && key != previous) {
            directText = false
            directTextRejected = false
            publishEditor(true, node.isMultiLine, newEditor = true)
        }
    }

    private fun isEditor(node: AccessibilityNodeInfo): Boolean {
        val type = node.window?.type
        return node.packageName != packageName && (type == null || type == AccessibilityWindowInfo.TYPE_APPLICATION) &&
            (node.isEditable || node.className == "android.widget.EditText")
    }

    private fun findFocusedEditor(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf(::isEditor)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf(::isEditor)

    private fun editorKey(node: AccessibilityNodeInfo): Pair<Int, Int> = node.windowId to node.hashCode()

    private fun refreshEditor(eventEditor: AccessibilityNodeInfo? = null, clicked: Boolean = false, windowChanged: Boolean = true) {
        val node = eventEditor ?: findFocusedEditor()
        if (node == null && !windowChanged && !clicked) return
        val key = node?.let(::editorKey)
        val multiline = node?.isMultiLine == true
        val newEditor = key != focusedNode
        focusedNode = key
        publishEditor(key != null, multiline, newEditor)
    }

    private fun publishEditor(editable: Boolean, multiline: Boolean, newEditor: Boolean = false, fromIme: Boolean = false) {
        val canCommit = editable && hasImeEditor && directText
        if (editable == editorFocus.editable && multiline == editorFocus.multiline &&
            canCommit == editorFocus.directText && !newEditor) return
        editorFocus = VideoWire.EditorFocus(0, editorFocus.revision + 1, editable, multiline, canCommit)
        MirrorLog.detail(TAG) { "Editor focus editable=$editable multiline=$multiline ime=$fromIme" }
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun applyText(input: VideoWire.TextInput) {
        if (!directText || !editorFocus.directText || input.revision != editorFocus.revision) return
        val connection = inputMethod?.currentInputConnection
        if (connection == null) {
            rejectDirectText()
            return
        }
        when (val operation = input.operation) {
            is VideoWire.TextOperation.Replace -> {
                if (operation.before.isNotEmpty()) {
                    val surrounding = connection.getSurroundingText(operation.before.length, 0, 0)
                    if (surrounding == null || surrounding.selectionStart != surrounding.selectionEnd ||
                        !surrounding.text.subSequence(0, surrounding.selectionStart).endsWith(operation.before)) {
                        rejectDirectText()
                        return
                    }
                    connection.deleteSurroundingText(operation.before.length, 0)
                }
                if (operation.after.isNotEmpty()) connection.commitText(operation.after, 1, null)
            }
            is VideoWire.TextOperation.Key -> {
                val code = when (operation.key) {
                    VideoWire.EditorKey.BACKSPACE -> KeyEvent.KEYCODE_DEL
                    VideoWire.EditorKey.DELETE -> KeyEvent.KEYCODE_FORWARD_DEL
                    VideoWire.EditorKey.ENTER, VideoWire.EditorKey.DONE -> KeyEvent.KEYCODE_ENTER
                }
                if (operation.key == VideoWire.EditorKey.DONE &&
                    editorAction != EditorInfo.IME_ACTION_NONE && editorAction != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    connection.performEditorAction(editorAction)
                } else repeat(operation.count) {
                    connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
            }
        }
    }

    private fun rejectDirectText() {
        directText = false
        directTextRejected = true
        publishEditor(true, editorFocus.multiline, fromIme = true)
    }

    private fun supportsDirectText(type: Int): Boolean {
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
                variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD
            InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> true
            else -> false
        }
    }

    private fun observeEditor(active: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val info = serviceInfo
            val flag = AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
            info.flags = if (active) info.flags or flag else info.flags and flag.inv()
            serviceInfo = info
        }
        if (active) refreshEditor() else onInterrupt()
    }

    override fun onInterrupt() {
        main.removeCallbacks(finishImeEditor)
        hasImeEditor = false
        directText = false
        focusedNode = null
        publishEditor(false, false)
    }

    override fun onDestroy() {
        main.removeCallbacks(finishImeEditor)
        if (connected === this) connected = null
        super.onDestroy()
    }

    companion object {
        private var editorOwner: ScreenCapture? = null
        @Volatile var connected: MirrorTouchService? = null
            private set
        const val TAG = "AuraMirrorTouch"

        fun setEditorTracking(owner: ScreenCapture, active: Boolean) {
            if (!active && editorOwner !== owner) return
            editorOwner = owner.takeIf { active }
            connected?.observeEditor(active)
        }

        fun applyText(owner: ScreenCapture, input: VideoWire.TextInput) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && editorOwner === owner) {
                connected?.applyText(input)
            }
        }
    }
}

/** Dispatch exactly one stroke at a time. A continuation shares the preceding pointer. */
internal class MirrorTouchSession(private val activeViewport: () -> VideoWire.Viewport?) {
    private data class Point(val x: Float, val y: Float)
    private data class Drag(val stroke: GestureDescription.StrokeDescription, val end: Point)

    private val main = Handler(Looper.getMainLooper())
    private val events = ArrayDeque<VideoWire.Touch>()
    private var drag: Drag? = null
    private var dispatching = false
    private var releasePending = false

    fun submit(event: VideoWire.Touch) {
        main.post {
            if (event.action == TouchAction.CANCEL) {
                invalidate()
            } else {
                if (event.action == TouchAction.DRAG_MOVE && events.lastOrNull()?.action == TouchAction.DRAG_MOVE) {
                    events.removeLast()
                }
                if (events.size < 32) events.addLast(event) else invalidate()
                drain()
            }
        }
    }

    fun release() = main.post(::invalidate)

    private fun invalidate() {
        events.clear()
        releasePending = true
        drain()
    }

    private fun drain() {
        if (dispatching) return
        if (releasePending) {
            releasePending = false
            val current = drag
            drag = null
            if (current != null) {
                val stroke = current.stroke.continueStroke(path(current.end, current.end), 0, DRAG_STEP_MS, false)
                dispatch(stroke, null, null)
                return
            }
        }
        while (events.isNotEmpty() && !dispatching) {
            val event = events.removeFirst()
            val viewport = activeViewport()
            if (viewport?.id != event.viewportId) {
                invalidate()
                return
            }
            val point = Point(event.x * (viewport.width - 1), event.y * (viewport.height - 1))
            when (event.action) {
                TouchAction.TAP -> if (drag == null) {
                    dispatch(GestureDescription.StrokeDescription(path(point, point), 0, 50), null, "tap", viewport)
                }
                TouchAction.DRAG_START -> if (drag == null) {
                    val stroke = GestureDescription.StrokeDescription(path(point, point), 0, DRAG_STEP_MS, true)
                    dispatch(stroke, Drag(stroke, point), null)
                }
                TouchAction.DRAG_MOVE, TouchAction.DRAG_END -> {
                    val current = drag ?: continue
                    val remaining = event.action == TouchAction.DRAG_MOVE
                    val stroke = current.stroke.continueStroke(path(current.end, point), 0, DRAG_STEP_MS, remaining)
                    dispatch(stroke, if (remaining) Drag(stroke, point) else null, if (remaining) null else "drag")
                }
                TouchAction.CANCEL -> Unit
            }
        }
    }

    private fun dispatch(
        stroke: GestureDescription.StrokeDescription,
        next: Drag?,
        result: String?,
        tapViewport: VideoWire.Viewport? = null,
    ) {
        val service = MirrorTouchService.connected
        if (service == null) {
            drag = null
            return
        }
        dispatching = true
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                dispatching = false
                drag = next
                if (result != null) MirrorLog.detail(MirrorTouchService.TAG) { "Delivered $result" }
                if (!releasePending && tapViewport != null && activeViewport() === tapViewport &&
                    MirrorTouchService.connected === service) {
                    service.refreshEditorAfterTap()
                }
                drain()
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                dispatching = false
                drag = null
                drain()
            }
        }, main)
        if (!accepted) {
            dispatching = false
            drag = null
            Log.w(MirrorTouchService.TAG, "Android rejected the gesture")
        }
    }

    private fun path(start: Point, end: Point) = Path().apply {
        moveTo(start.x, start.y)
        if (start != end) lineTo(end.x, end.y)
    }

    private companion object { const val DRAG_STEP_MS = 24L }
}
