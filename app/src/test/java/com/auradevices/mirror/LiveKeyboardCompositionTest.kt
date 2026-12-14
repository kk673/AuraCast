package com.auradevices.mirror

import com.auradevices.wire.VideoWire.TextOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveKeyboardCompositionTest {
    private val composition = LiveKeyboardComposition()
    private val sent = mutableListOf<LiveKeyboardComposition.Edit>()

    private fun replace(text: String, composing: Boolean = true): Boolean = composition.replace(text, composing) {
        sent.add(it)
    }

    @Test fun sendsEachKoreanKeyOnceWhileComposingAndOnCommit() {
        for (value in listOf("ㅎ", "하", "한", "한ㄱ", "한그", "한글")) assertTrue(replace(value))
        assertEquals(List(6) { 1 }, sent.map { it.strokes.size })
        assertTrue(sent.all { it.korean == true })
        assertTrue(replace("한글", composing = false))
        assertEquals(KeyboardReports.encode("한글", true), sent.flatMap { it.strokes })
    }

    @Test fun movesFinalConsonantWithoutDeletingAlreadySentKeys() {
        assertTrue(replace("각"))
        assertTrue(replace("가가"))
        assertEquals(KeyboardReports.encode("가가", true)?.takeLast(1), sent.last().strokes)
    }

    @Test fun composingBackspaceUndoesOnlyOneJamo() {
        assertTrue(replace("한글"))
        for (value in listOf("한그", "한ㄱ", "한")) {
            assertEquals(value, composition.afterBackspace())
            assertTrue(replace(value))
            assertEquals(listOf(KeyboardReports.backspace), sent.last().strokes)
        }
    }

    @Test fun commitsLatinCompositionWithoutRepeatingLettersAndKeepsEnter() {
        assertTrue(replace("Aur"))
        assertTrue(replace("Aura"))
        assertTrue(replace("Aura", composing = false))
        assertTrue(replace("\n", composing = false))
        assertEquals(listOf(false, false, null), sent.map { it.korean })
        assertEquals(KeyboardReports.encode("Aura\n", false), sent.flatMap { it.strokes })
    }

    @Test fun doesNotAdvanceTheComposingStateWhenTheQueueRejectsInput() {
        assertTrue(replace("하"))
        assertFalse(composition.replace("한", true) { false })
        assertTrue(replace("한"))
        assertEquals(KeyboardReports.encode("ㄴ", true), sent.last().strokes)
    }

    @Test fun refusesKoreanReplacementAcrossCommittedSyllables() {
        assertTrue(replace("한글"))
        assertFalse(replace("가"))
        assertEquals(1, sent.size)
    }

    @Test fun directInputSendsComposedSyllablesAndMixedTextWithoutLayoutSwitches() {
        val sent = mutableListOf<TextOperation>()
        assertTrue(composition.replaceDirect("하", true, sent::add))
        assertTrue(composition.replaceDirect("한", true, sent::add))
        assertTrue(composition.replaceDirect("한글", true, sent::add))
        assertTrue(composition.replaceDirect("한글", false, sent::add))
        assertTrue(composition.replaceDirect(" Aura 123!", false, sent::add))
        assertEquals(listOf(
            TextOperation.Replace("", "하"),
            TextOperation.Replace("하", "한"),
            TextOperation.Replace("", "글"),
            TextOperation.Replace("", " Aura 123!"),
        ), sent)
    }

    @Test fun directInputPreservesUnicodePairsWhenReplacingComposition() {
        val sent = mutableListOf<TextOperation>()
        assertTrue(composition.replaceDirect("한😀", true, sent::add))
        assertEquals("한", composition.afterBackspace())
        assertFalse(composition.replaceDirect("한😄", true) { false })
        assertTrue(composition.replaceDirect("한😄", true, sent::add))
        assertEquals(TextOperation.Replace("😀", "😄"), sent.last())
    }
}
