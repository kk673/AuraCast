package com.auradevices.mirror

import com.auradevices.wire.VideoWire.TextOperation

internal class LiveKeyboardComposition {
    data class Edit(val strokes: List<KeyboardReports.Stroke>, val korean: Boolean? = null)

    private var composing = ""
    val isComposing get() = composing.isNotEmpty()

    fun afterBackspace(): String {
        if (composing.length >= 2 && composing.last().isLowSurrogate() &&
            composing[composing.lastIndex - 1].isHighSurrogate()) return composing.dropLast(2)
        return KeyboardReports.eraseComposingKey(composing)
    }

    fun finish() {
        composing = ""
    }

    fun replaceDirect(text: String, composingUpdate: Boolean, send: (TextOperation) -> Boolean): Boolean {
        if (text.length > 160) return false
        if (composing != text) {
            var shared = composing.commonPrefixWith(text).length
            if (shared > 0 && composing[shared - 1].isHighSurrogate()) shared--
            if (!send(TextOperation.Replace(composing.substring(shared), text.substring(shared)))) return false
        }
        composing = if (composingUpdate) text else ""
        return true
    }

    fun replace(text: String, composingUpdate: Boolean, send: (Edit) -> Boolean): Boolean {
        val combined = composing + text
        val hasKorean = combined.any { it in '가'..'힣' || it in 'ㄱ'..'ㅣ' }
        val hasLatin = combined.any { it in 'a'..'z' || it in 'A'..'Z' }
        if (hasKorean && hasLatin) return false

        val before = KeyboardReports.encode(composing, hasKorean) ?: return false
        val after = KeyboardReports.encode(text, hasKorean) ?: return false
        var shared = 0
        while (shared < before.size && shared < after.size && before[shared] == after[shared]) shared++

        // The host can already have committed earlier syllables from a longer composing span.
        if (hasKorean && shared < before.size) {
            val committedPrefix = KeyboardReports.encode(composing.dropLast(1), true)?.size ?: return false
            if (shared < committedPrefix) return false
        }

        val strokes = List(before.size - shared) { KeyboardReports.backspace } + after.drop(shared)
        val korean = when {
            hasKorean -> true
            hasLatin -> false
            else -> null
        }
        if (strokes.isNotEmpty() && !send(Edit(strokes, korean))) return false
        composing = if (composingUpdate) text else ""
        return true
    }
}
