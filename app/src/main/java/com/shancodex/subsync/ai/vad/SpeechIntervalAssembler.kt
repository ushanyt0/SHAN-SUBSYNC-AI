package com.shancodex.subsync.ai.vad

/**
 * Converts frame-level VAD probabilities into stable speech intervals.
 * Uses separate start/end thresholds (hysteresis) to avoid rapid toggling.
 */
class SpeechIntervalAssembler(
    private val sampleRate: Int = SAMPLE_RATE,
    private val frameSamples: Int = FRAME_SAMPLES,
    private val threshold: Float = 0.5f,
    private val negativeThreshold: Float = 0.35f,
    minSpeechDurationMs: Long = 250L,
    minSilenceDurationMs: Long = 100L,
    speechPaddingMs: Long = 30L
) {
    private val minSpeechSamples = minSpeechDurationMs * sampleRate / 1_000L
    private val minSilenceSamples = minSilenceDurationMs * sampleRate / 1_000L
    private val paddingSamples = speechPaddingMs * sampleRate / 1_000L

    private var processedSamples = 0L
    private var speechStart: Long? = null
    private var lastSpeechEnd = 0L
    private var silenceStart: Long? = null

    init {
        require(sampleRate > 0)
        require(frameSamples > 0)
        require(threshold in 0f..1f)
        require(negativeThreshold in 0f..threshold)
        require(minSpeechDurationMs >= 0L)
        require(minSilenceDurationMs >= 0L)
        require(speechPaddingMs >= 0L)
    }

    fun accept(probability: Float): List<SpeechInterval> {
        require(probability.isFinite() && probability in 0f..1f)
        val frameStart = processedSamples
        val frameEnd = frameStart + frameSamples
        processedSamples = frameEnd

        val activeStart = speechStart
        if (activeStart == null) {
            if (probability >= threshold) {
                speechStart = (frameStart - paddingSamples).coerceAtLeast(0L)
                lastSpeechEnd = frameEnd
            }
            return emptyList()
        }

        if (probability >= negativeThreshold) {
            lastSpeechEnd = frameEnd
            silenceStart = null
            return emptyList()
        }

        val silenceAt = silenceStart ?: frameStart.also { silenceStart = it }
        if (frameEnd - silenceAt < minSilenceSamples) return emptyList()

        return closeCurrentInterval()
    }

    fun finish(): List<SpeechInterval> =
        if (speechStart == null) emptyList() else closeCurrentInterval()

    private fun closeCurrentInterval(): List<SpeechInterval> {
        val start = speechStart ?: return emptyList()
        val end = (lastSpeechEnd + paddingSamples).coerceAtMost(processedSamples)
        speechStart = null
        silenceStart = null
        lastSpeechEnd = 0L

        return if (end - start >= minSpeechSamples) {
            listOf(
                SpeechInterval(
                    startMs = start * 1_000L / sampleRate,
                    endMs = end * 1_000L / sampleRate
                )
            )
        } else {
            emptyList()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 512 // 32 ms at 16 kHz
    }
}
