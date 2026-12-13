package com.shancodex.subsync.ai.vad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechIntervalAssemblerTest {

    @Test
    fun closesSpeechAfterMinimumSilenceAndAddsPadding() {
        val assembler = SpeechIntervalAssembler()
        repeat(10) { assertTrue(assembler.accept(0.9f).isEmpty()) }

        var completed = emptyList<SpeechInterval>()
        repeat(4) { completed = assembler.accept(0.1f) }

        assertEquals(listOf(SpeechInterval(startMs = 0L, endMs = 350L)), completed)
    }

    @Test
    fun discardsSpeechShorterThanMinimumDuration() {
        val assembler = SpeechIntervalAssembler()
        repeat(4) { assembler.accept(0.9f) }
        repeat(5) { assembler.accept(0.1f) }

        assertTrue(assembler.finish().isEmpty())
    }

    @Test
    fun hysteresisKeepsSpeechActiveBetweenThresholds() {
        val assembler = SpeechIntervalAssembler()
        repeat(9) { assembler.accept(0.8f) }
        repeat(3) { assembler.accept(0.42f) }
        var completed = emptyList<SpeechInterval>()
        repeat(4) { completed = assembler.accept(0.1f) }

        assertEquals(listOf(SpeechInterval(startMs = 0L, endMs = 414L)), completed)
    }

    @Test
    fun finishClosesSpeechAtEndOfStream() {
        val assembler = SpeechIntervalAssembler()
        repeat(10) { assembler.accept(0.9f) }

        assertEquals(listOf(SpeechInterval(startMs = 0L, endMs = 350L)), assembler.finish())
        assertTrue(assembler.finish().isEmpty())
    }

    @Test
    fun rejectsInvalidProbability() {
        val assembler = SpeechIntervalAssembler()
        try {
            assembler.accept(1.2f)
            throw AssertionError("Expected invalid probability to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
