package com.shancodex.subsync.ai.audio

/**
 * Converts interleaved signed PCM16 audio into mono 16 kHz PCM16.
 *
 * The converter is stateful: keep one instance for the whole audio stream so
 * resampling remains continuous across decoder output buffers.
 */
class Pcm16kMonoConverter {
    private var configuredSampleRate: Int = 0
    private var configuredChannels: Int = 0
    private var totalInputFrames: Long = 0L
    private var nextOutputPosition: Double = 0.0
    private var previousSample: Float? = null
    private var previousPosition: Long = 0L

    fun reset() {
        configuredSampleRate = 0
        configuredChannels = 0
        totalInputFrames = 0L
        nextOutputPosition = 0.0
        previousSample = null
        previousPosition = 0L
    }

    fun convert(
        interleavedPcm16: ShortArray,
        channelCount: Int,
        sampleRate: Int
    ): ShortArray {
        require(channelCount > 0) { "channelCount must be positive" }
        require(sampleRate > 0) { "sampleRate must be positive" }

        if (configuredSampleRate == 0) {
            configuredSampleRate = sampleRate
            configuredChannels = channelCount
        } else {
            require(configuredSampleRate == sampleRate && configuredChannels == channelCount) {
                "Audio format changed; call reset() before converting the new format"
            }
        }

        val frameCount = interleavedPcm16.size / channelCount
        if (frameCount == 0) return ShortArray(0)

        val output = ShortArray(
            (frameCount.toDouble() * TARGET_SAMPLE_RATE / sampleRate).toInt() + 2
        )
        var outputSize = 0
        val step = sampleRate.toDouble() / TARGET_SAMPLE_RATE

        for (frame in 0 until frameCount) {
            var sum = 0f
            val frameOffset = frame * channelCount
            for (channel in 0 until channelCount) {
                sum += interleavedPcm16[frameOffset + channel] / 32768f
            }
            val current = (sum / channelCount).coerceIn(-1f, 1f)
            val currentPosition = totalInputFrames + frame

            val previous = previousSample
            if (previous == null) {
                output[outputSize++] = toPcm16(current)
                nextOutputPosition = step
            } else {
                while (nextOutputPosition <= currentPosition.toDouble()) {
                    val span = (currentPosition - previousPosition).toDouble()
                    val fraction = if (span <= 0.0) 1.0
                    else ((nextOutputPosition - previousPosition) / span).coerceIn(0.0, 1.0)
                    val interpolated = previous + ((current - previous) * fraction.toFloat())
                    output[outputSize++] = toPcm16(interpolated)
                    nextOutputPosition += step
                }
            }

            previousSample = current
            previousPosition = currentPosition
        }

        totalInputFrames += frameCount
        return output.copyOf(outputSize)
    }

    private fun toPcm16(value: Float): Short {
        val scaled = (value * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        return scaled.toShort()
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000
    }
}
