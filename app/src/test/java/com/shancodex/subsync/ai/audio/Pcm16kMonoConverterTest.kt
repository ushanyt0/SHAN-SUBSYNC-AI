package com.shancodex.subsync.ai.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class Pcm16kMonoConverterTest {

    @Test
    fun converts48000HzMonoTo16000Hz() {
        val converter = Pcm16kMonoConverter()
        val input = ShortArray(48_000) { 12_000 }

        val output = converter.convert(input, channelCount = 1, sampleRate = 48_000)

        assertEquals(16_000, output.size)
        assertEquals(12_000, output[0].toInt())
        assertEquals(12_000, output.last().toInt())
    }

    @Test
    fun downmixesStereoToMono() {
        val converter = Pcm16kMonoConverter()
        val input = ShortArray(48) { index ->
            if (index % 2 == 0) 10_000 else 20_000
        }

        val output = converter.convert(input, channelCount = 2, sampleRate = 16_000)

        assertEquals(24, output.size)
        assertEquals(15_000, output[0].toInt())
    }

    @Test
    fun preservesResamplingContinuityAcrossChunks() {
        val converter = Pcm16kMonoConverter()
        val first = converter.convert(ShortArray(24_000) { 8_000 }, 1, 48_000)
        val second = converter.convert(ShortArray(24_000) { 8_000 }, 1, 48_000)

        assertEquals(8_000, first.size)
        assertEquals(8_000, second.size)
    }

    @Test
    fun ignoresIncompleteTrailingChannelFrame() {
        val converter = Pcm16kMonoConverter()
        val output = converter.convert(
            shortArrayOf(10_000, 20_000, 30_000),
            channelCount = 2,
            sampleRate = 16_000
        )

        assertEquals(1, output.size)
        assertEquals(15_000, output[0].toInt())
    }
}
