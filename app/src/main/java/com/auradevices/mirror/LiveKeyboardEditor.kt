package com.auradevices.mirror

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import android.widget.EditText
import com.auradevices.wire.VideoWire.EditorKey
import com.auradevices.wire.VideoWire.TextOperation

internal class LiveKeyboardEditor(
    context: Context,
    private val send: (LiveKeyboardComposition.Edit) -> Boolean,
    private val unsupported: () -> Unit,
    private val dismissed: () -> Unit,
    private val complete: () -> Boolean,
    private val sendText: (TextOperation) -> Boolean,
) : EditText(context) {
    private val composition = LiveKeyboardComposition()
    private var currentConnection: InputConnection? = null
    var multiline = true
    var useDirectText = false

    init {
        hint = "입력하면 원본 기기에 바로 반영됩니다"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        minLines = 2
        maxLines = 2
        isLongClickable = false
    }

    fun finishLocalComposition() {
        composition.finish()
        clearComposingText()
    }

    private fun enter(): Boolean = when {
        !useDirectText -> insertFromKey("\n")
        !multiline -> complete()
        else -> {
            finishLocalComposition()
            sendText(TextOperation.Key(EditorKey.ENTER))
        }
    }

    private fun backspace(): Boolean = erase(1)

    override fun onKeyPreIme(code: Int, event: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            dismissed()
            return true
        }
        return super.onKeyPreIme(code, event)
    }

    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        val tail = text?.length ?: return
        if (start >= 0 && end >= 0 && (start != tail || end != tail)) setSelection(tail)
    }

    override fun onTextContextMenuItem(id: Int) = false

    override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(info) ?: return null
        if (!multiline) {
            info.inputType = info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE.inv()
            info.imeOptions = (info.imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_DONE
        }
        currentConnection = connection
        return object : InputConnectionWrapper(connection, false) {
            override fun setComposingText(text: CharSequence, position: Int) = update(text, true, position) {
                super.setComposingText(text, position)
            }

            override fun setComposingText(text: CharSequence, position: Int, attribute: TextAttribute?) =
                update(text, true, position) { super.setComposingText(text, position, attribute) }

            override fun commitText(text: CharSequence, position: Int) = update(text, false, position) {
                super.commitText(text, position)
            }

            override fun commitText(text: CharSequence, position: Int, attribute: TextAttribute?) =
                update(text, false, position) { super.commitText(text, position, attribute) }

            override fun finishComposingText(): Boolean {
                composition.finish()
                return super.finishComposingText()
            }

            override fun setComposingRegion(start: Int, end: Int): Boolean {
                val value = this@LiveKeyboardEditor.text ?: return false
                return if (composition.isComposing) {
                    start == BaseInputConnection.getComposingSpanStart(value) &&
                        end == BaseInputConnection.getComposingSpanEnd(value)
                } else {
                    start == value.length && end == start
                }
            }

            override fun setComposingRegion(start: Int, end: Int, attribute: TextAttribute?) =
                setComposingRegion(start, end)

            override fun setSelection(start: Int, end: Int): Boolean =
                start == length() && end == length() && super.setSelection(start, end)

            override fun replaceText(start: Int, end: Int, text: CharSequence, position: Int, attribute: TextAttribute?): Boolean {
                val value = this@LiveKeyboardEditor.text ?: return false
                val from = if (composition.isComposing) BaseInputConnection.getComposingSpanStart(value) else value.length
                if (start != from || end != value.length) {
                    unsupported()
                    return false
                }
                return commitText(text, position, attribute)
            }

            override fun deleteSurroundingText(before: Int, after: Int) = delete(before, after)

            override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) = delete(before, after)

            override fun performEditorAction(action: Int): Boolean = when (action) {
                EditorInfo.IME_ACTION_DONE -> if (multiline) enter() else complete()
                EditorInfo.IME_ACTION_NONE, EditorInfo.IME_NULL,
                EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_SEARCH -> enter()
                else -> false
            }
        }
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean = when (code) {
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> enter()
        KeyEvent.KEYCODE_DEL -> backspace()
        KeyEvent.KEYCODE_FORWARD_DEL -> if (useDirectText) sendText(TextOperation.Key(EditorKey.DELETE))
            else send(LiveKeyboardComposition.Edit(listOf(KeyboardReports.delete)))
        else -> {
            val character = event.unicodeChar
            if (!event.isCtrlPressed && !event.isMetaPressed && character in 32..126) {
                insertFromKey(character.toChar().toString())
            } else {
                super.onKeyDown(code, event)
            }
        }
    }

    private inline fun update(value: CharSequence, composing: Boolean, position: Int, apply: () -> Boolean): Boolean {
        val accepted = position == 1 && if (useDirectText) {
            composition.replaceDirect(value.toString(), composing, sendText)
        } else composition.replace(value.toString(), composing, send)
        if (!accepted) {
            unsupported()
            return false
        }
        return apply()
    }

    private fun insertFromKey(value: String): Boolean {
        if (composition.isComposing) finishLocalComposition()
        return update(value, false, 1) {
            text?.append(value)
            true
        }
    }

    private fun delete(before: Int, after: Int): Boolean {
        if (after != 0 || before !in 0..160 || (composition.isComposing && before != 1)) {
            unsupported()
            return false
        }
        return before == 0 || erase(before)
    }

    private fun erase(count: Int): Boolean {
        if (composition.isComposing && count == 1) {
            val connection = currentConnection ?: return false
            val next = composition.afterBackspace()
            return update(next, true, 1) { connection.setComposingText(next, 1) }
        }
        val accepted = if (useDirectText) sendText(TextOperation.Key(EditorKey.BACKSPACE, count))
            else send(LiveKeyboardComposition.Edit(List(count) { KeyboardReports.backspace }))
        if (!accepted) return false
        val value = text ?: return true
        value.delete((value.length - count).coerceAtLeast(0), value.length)
        return true
    }
}
