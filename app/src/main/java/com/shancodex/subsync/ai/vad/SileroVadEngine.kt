package com.shancodex.subsync.ai.vad

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.shancodex.subsync.ai.audio.PcmAudioChunk
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Streaming Silero VAD v6.2.1 runner.
 *
 * Accepts bounded 16 kHz mono PCM16 chunks from MediaAudioDecoder. It keeps
 * only one 512-sample frame, 64 samples of model context and the recurrent
 * LSTM state; the movie audio is never accumulated in memory.
 *
 * Create/use/close this object on a worker thread. It is not thread-safe.
 */
class SileroVadEngine(
    modelFilePath: String,
    private val threshold: Float = 0.5f
) : Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private val sessionOptions: OrtSession.SessionOptions
    private val session: OrtSession
    private val assembler = SpeechIntervalAssembler(threshold = threshold)
    private val frame = ShortArray(FRAME_SAMPLES)
    private val context = ShortArray(CONTEXT_SAMPLES)
    private var frameFill = 0
    private var state = FloatArray(STATE_SIZE)
    private var finished = false

    init {
        require(threshold in 0f..1f)
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        sessionOptions = options
        session = try {
            environment.createSession(modelFilePath, options)
        } catch (error: Exception) {
            options.close()
            throw error
        }
    }

    /** Returns intervals that became final while processing this chunk. */
    fun accept(chunk: PcmAudioChunk): List<SpeechInterval> {
        check(!finished) { "VAD stream has already been finished" }
        require(chunk.sampleRate == SAMPLE_RATE) {
            "Silero VAD expects mono 16 kHz PCM; received ${chunk.sampleRate} Hz"
        }

        val completed = ArrayList<SpeechInterval>()
        for (sample in chunk.samples) {
            frame[frameFill++] = sample
            if (frameFill == FRAME_SAMPLES) {
                completed += inferFrame()
                frameFill = 0
            }
        }
        return completed
    }

    /** Flushes a final partial frame and closes any speech interval. */
    fun finish(): List<SpeechInterval> {
        if (finished) return emptyList()
        finished = true
        val completed = ArrayList<SpeechInterval>()
        if (frameFill > 0) {
            for (index in frameFill until FRAME_SAMPLES) frame[index] = 0
            completed += inferFrame()
            frameFill = 0
        }
        completed += assembler.finish()
        return completed
    }

    private fun inferFrame(): List<SpeechInterval> {
        val input = FloatArray(INPUT_SAMPLES)
        for (index in context.indices) input[index] = context[index] / 32768f
        for (index in frame.indices) {
            input[CONTEXT_SAMPLES + index] = frame[index] / 32768f
        }

        val inputTensor = OnnxTensor.createTensor(
            environment, directFloatBuffer(input), longArrayOf(1, INPUT_SAMPLES.toLong())
        )
        val stateTensor = OnnxTensor.createTensor(
            environment, directFloatBuffer(state), longArrayOf(2, 1, 128)
        )
        val sampleRateBuffer = ByteBuffer.allocateDirect(Long.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asLongBuffer()
        sampleRateBuffer.put(SAMPLE_RATE.toLong()).rewind()
        val sampleRateTensor = OnnxTensor.createTensor(
            environment, sampleRateBuffer, longArrayOf()
        )

        var probability = 0f
        try {
            session.run(
                mapOf(
                    "input" to inputTensor,
                    "state" to stateTensor,
                    "sr" to sampleRateTensor
                )
            ).use { result ->
                val output = result[0].value as Array<FloatArray>
                val nextState = result[1].value as Array<Array<FloatArray>>
                probability = output[0][0]
                var offset = 0
                for (layer in nextState) {
                    for (batch in layer) {
                        for (value in batch) state[offset++] = value
                    }
                }
            }
        } finally {
            inputTensor.close()
            stateTensor.close()
            sampleRateTensor.close()
        }

        for (index in context.indices) {
            context[index] = frame[FRAME_SAMPLES - CONTEXT_SAMPLES + index]
        }
        return assembler.accept(probability)
    }

    private fun directFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(values); rewind() }

    /** Stops without flushing a partial frame; used when the analysis is cancelled. */
    fun cancel() {
        finished = true
        frameFill = 0
    }

    override fun close() {
        try {
            if (!finished) finish()
        } finally {
            session.close()
            sessionOptions.close()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 512
        private const val CONTEXT_SAMPLES = 64
        private const val INPUT_SAMPLES = FRAME_SAMPLES + CONTEXT_SAMPLES
        private const val STATE_SIZE = 2 * 128
    }
}
