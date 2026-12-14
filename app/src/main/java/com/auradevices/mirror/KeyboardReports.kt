package com.auradevices.mirror

import com.auradevices.wire.VideoWire.Navigation

internal object KeyboardReports {
    const val ANSI_LAYOUT: Byte = 1
    const val US_COUNTRY_CODE: Byte = 33
    data class Stroke(
        val usage: Int, val shifted: Boolean = false, val control: Boolean = false, val command: Boolean = false,
        val globe: Boolean = false,
    ) {
        fun report() = byteArrayOf(
            ((if (shifted) 2 else 0) or (if (control) 1 else 0) or (if (command) 8 else 0)).toByte(),
            if (globe) 1 else 0, usage.toByte(), 0, 0, 0, 0, 0,
        )
    }

    data class Step(
        val stroke: Stroke,
        val holdMillis: Long = 45,
        val releaseAfter: Boolean = true,
        val settleMillis: Long = 0,
    )

    val neutral = ByteArray(8)
    val backspace = Stroke(0x2A)
    val enter = Stroke(0x28)
    val delete = Stroke(0x4C)
    val pageUp = Stroke(0x4B)
    val pageDown = Stroke(0x4E)
    val switchKeyboard = Stroke(0x2C, control = true)
    val switchWithCapsLock = listOf(Step(Stroke(0x39), holdMillis = 65, settleMillis = 120))
    val switchWithHeldControl = listOf(
        Step(Stroke(0, control = true), holdMillis = 70, releaseAfter = false),
        Step(switchKeyboard, holdMillis = 85, releaseAfter = false),
        Step(Stroke(0, control = true), settleMillis = 120),
    )

    fun iPadNavigation(action: Navigation): List<Step> {
        val key = when (action) {
            Navigation.BACK -> return listOf(Step(Stroke(0x2F, command = true))) // Command + [
            Navigation.HOME -> 0x0B // H
            Navigation.RECENTS -> 0x52 // Up Arrow
        }
        return globeChord(key)
    }

    fun iPadControlCenter(): List<Step> = globeChord(0x06) // C

    private fun globeChord(key: Int): List<Step> {
        val held = Stroke(0, globe = true)
        return listOf(
            Step(held, releaseAfter = false),
            Step(Stroke(key, globe = true), holdMillis = 65, releaseAfter = false),
            Step(held, holdMillis = 25),
        )
    }

    private val application = intArrayOf(
        0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, // Generic Desktop / Keyboard
    )
    private val modifiers = intArrayOf(
        0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, // Modifier bits
        0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
    )
    private val reservedByte = intArrayOf(0x75, 0x08, 0x95, 0x01, 0x81, 0x03)
    private val globeByte = intArrayOf(
        0x05, 0x0C, 0x0A, 0x9D, 0x02, // Consumer page, AC Keyboard Layout Select
        0x75, 0x01, 0x95, 0x01, 0x81, 0x02, // Globe in the same report as the other key
        0x75, 0x07, 0x81, 0x03, // Remaining seven bits of the byte
    )
    private val keysAndLeds = intArrayOf(
        0x05, 0x08, 0x19, 0x01, 0x29, 0x05, // Keyboard LEDs
        0x75, 0x01, 0x95, 0x05, 0x91, 0x02,
        0x75, 0x03, 0x95, 0x01, 0x91, 0x03,
        0x05, 0x07, 0x19, 0x00, 0x29, 0x65, // Keys
        0x15, 0x00, 0x25, 0x65, 0x75, 0x08, 0x95, 0x06, 0x81, 0x00,
    )
    private val physicalLayout = intArrayOf(
        0x05, 0x0C, 0x0A, 0xC0, 0x02, 0xA1, 0x02, // Extended Keyboard Attributes logical collection
        0x0A, 0xC3, 0x02, // Keyboard Physical Layout
        0x15, 0x00, 0x25, 0x06, 0x75, 0x08, 0x95, 0x01, 0xB1, 0x03, // One constant feature byte
        0xC0,
    )

    private val reportId = intArrayOf(0x85, PointerReports.KEYBOARD_REPORT_ID)
    private val fields = modifiers + reservedByte + keysAndLeds
    val descriptor = (application + reportId + fields + 0xC0).map(Int::toByte).toByteArray()
    val descriptorWithLayout = (application + reportId + fields + physicalLayout + 0xC0)
        .map(Int::toByte).toByteArray()
    val standaloneDescriptor = (application + fields + 0xC0).map(Int::toByte).toByteArray()
    val descriptorWithGlobe = (application + reportId + modifiers + globeByte + keysAndLeds + physicalLayout + 0xC0)
        .map(Int::toByte).toByteArray()

    fun encode(text: String, koreanLayout: Boolean): List<Stroke>? {
        if (text.length > 160) return null
        return buildList {
            for (char in text) {
                if (char in '가'..'힣' || char in 'ㄱ'..'ㅣ') {
                    if (!koreanLayout) return null
                    val keys = if (char in '가'..'힣') {
                        val syllable = char - '가'
                        initial[syllable / 588] + medial[syllable / 28 % 21] + terminal[syllable % 28]
                    } else {
                        jamo[char - 'ㄱ']
                    }
                    keys.forEach { add(ascii(it) ?: return null) }
                } else {
                    if (koreanLayout && (char in 'a'..'z' || char in 'A'..'Z')) return null
                    add(ascii(char) ?: return null)
                }
            }
        }
    }

    fun eraseComposingKey(text: String): String {
        val char = text.lastOrNull() ?: return text
        val prefix = text.dropLast(1)
        return prefix + when (char) {
            in '가'..'힣' -> {
                val syllable = char - '가'
                val initialIndex = syllable / 588
                val medialIndex = syllable / 28 % 21
                val terminalIndex = syllable % 28
                when {
                    terminalIndex != 0 -> {
                        val shorter = terminal.indexOf(terminal[terminalIndex].dropLast(1))
                        ('가' + (syllable - terminalIndex + shorter)).toString()
                    }
                    medial[medialIndex].length > 1 -> {
                        val shorter = medial.indexOf(medial[medialIndex].dropLast(1))
                        ('가' + (initialIndex * 588 + shorter * 28)).toString()
                    }
                    else -> ('ㄱ' + jamo.indexOf(initial[initialIndex])).toString()
                }
            }
            in 'ㄱ'..'ㅣ' -> {
                val shorter = jamo.indexOf(jamo[char - 'ㄱ'].dropLast(1))
                if (shorter >= 0) ('ㄱ' + shorter).toString() else ""
            }
            else -> ""
        }
    }

    private fun ascii(char: Char): Stroke? {
        if (char in 'a'..'z') return Stroke(4 + (char - 'a'))
        if (char in 'A'..'Z') return Stroke(4 + (char - 'A'), shifted = true)
        return when (char) {
            '\n' -> enter
            ' ' -> Stroke(0x2C)
            else -> {
                val plainIndex = plain.indexOf(char)
                if (plainIndex >= 0) return Stroke(usages[plainIndex])
                val shiftedIndex = shifted.indexOf(char)
                if (shiftedIndex >= 0) Stroke(usages[shiftedIndex], true) else null
            }
        }
    }

    private const val plain = "1234567890-=[]\\;',`./"
    private const val shifted = "!@#\$%^&*()_+{}|:\"<~>?"
    private val usages = intArrayOf(
        0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27,
        0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x36, 0x35, 0x37, 0x38,
    )
    private val initial = "r R s e E f a q Q t T d w W c z x v g".split(' ')
    private val medial = "k o i O j p u P h hk ho hl y n nj np nl b m ml l".split(' ')
    private val terminal = ("- r R rt s sw sg e f fr fa fq ft fx fv fg a q qt t T d w c z x v g")
        .split(' ').map { if (it == "-") "" else it }
    private val jamo = "r R rt s sw sg e E f fr fa fq ft fx fv fg a q Q qt t T d w W c z x v g"
        .split(' ') + medial
}
