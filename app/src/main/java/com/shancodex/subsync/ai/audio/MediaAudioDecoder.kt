package com.shancodex.subsync.ai.audio

import android.content.ContentResolver
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

data class AudioTrackInfo(
    val trackIndex: Int,
    val mimeType: String,
    val sampleRate: Int,
    val channelCount: Int,
    val durationUs: Long
)

data class PcmAudioChunk(
    val presentationTimeUs: Long,
    val sampleRate: Int,
    val samples: ShortArray
)

data class AudioDecodeResult(
    val trackInfo: AudioTrackInfo,
    val outputSampleCount: Long,
    val cancelled: Boolean
)

/**
 * Decodes one selected video's first audio track incrementally.
 *
 * Call from a worker thread, never from the Android main thread. PCM is emitted
 * in bounded chunks and is not retained by this class after the callback returns.
 */
class MediaAudioDecoder {

    fun decodeFirstAudioTrack(
        contentResolver: ContentResolver,
        videoUri: Uri,
        onPcmChunk: (PcmAudioChunk) -> Unit,
        isCancelled: () -> Boolean = { false },
        onProgress: (positionUs: Long, durationUs: Long) -> Unit = { _, _ -> }
    ): AudioDecodeResult {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false

        try {
            extractor.setDataSource(contentResolver, videoUri, null)

            var selectedTrack = -1
            var inputFormat: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    selectedTrack = index
                    inputFormat = format
                    break
                }
            }

            val format = inputFormat
                ?: throw IllegalArgumentException("This video does not contain an audio track")
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Audio MIME type is missing")
            val initialSampleRate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 0)
            val initialChannels = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 0)
            val durationUs = format.getLongOrDefault(MediaFormat.KEY_DURATION, 0L)

            require(initialSampleRate > 0 && initialChannels > 0) {
                "Audio track has an invalid sample rate or channel count"
            }

            val trackInfo = AudioTrackInfo(
                trackIndex = selectedTrack,
                mimeType = mime,
                sampleRate = initialSampleRate,
                channelCount = initialChannels,
                durationUs = durationUs
            )

            extractor.selectTrack(selectedTrack)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            codecStarted = true

            var outputSampleRate = initialSampleRate
            var outputChannels = initialChannels
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var converter = Pcm16kMonoConverter()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputEosQueued = false
            var outputEosSeen = false
            var outputSampleCount = 0L

            while (!outputEosSeen && !isCancelled()) {
                if (!inputEosQueued) {
                    val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                            ?: throw IllegalStateException("Decoder input buffer is unavailable")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEosQueued = true
                        } else {
                            val sampleTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                sampleSize,
                                sampleTimeUs,
                                extractor.sampleFlags
                            )
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val decodedFormat = codec.outputFormat
                        outputSampleRate = decodedFormat.getIntegerOrDefault(
                            MediaFormat.KEY_SAMPLE_RATE, outputSampleRate
                        )
                        outputChannels = decodedFormat.getIntegerOrDefault(
                            MediaFormat.KEY_CHANNEL_COUNT, outputChannels
                        )
                        pcmEncoding = decodedFormat.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT
                        )
                        converter.reset()
                    }
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    else -> if (outputIndex >= 0) {
                        val endOfStream =
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                        if (bufferInfo.size > 0) {
                            val outputBuffer = codec.getOutputBuffer(outputIndex)
                                ?: throw IllegalStateException("Decoder output buffer is unavailable")
                            val decodedPcm = readPcm16(
                                outputBuffer,
                                bufferInfo.offset,
                                bufferInfo.size,
                                pcmEncoding
                            )
                            val mono16k = converter.convert(
                                decodedPcm,
                                outputChannels,
                                outputSampleRate
                            )
                            if (mono16k.isNotEmpty()) {
                                onPcmChunk(
                                    PcmAudioChunk(
                                        presentationTimeUs = bufferInfo.presentationTimeUs,
                                        sampleRate = Pcm16kMonoConverter.TARGET_SAMPLE_RATE,
                                        samples = mono16k
                                    )
                                )
                                outputSampleCount += mono16k.size
                            }
                            onProgress(bufferInfo.presentationTimeUs, durationUs)
                        }

                        codec.releaseOutputBuffer(outputIndex, false)
                        if (endOfStream) outputEosSeen = true
                    }
                }
            }

            return AudioDecodeResult(
                trackInfo = trackInfo,
                outputSampleCount = outputSampleCount,
                cancelled = isCancelled()
            )
        } finally {
            if (codecStarted) {
                try { codec?.stop() } catch (_: IllegalStateException) { }
            }
            try { codec?.release() } catch (_: Exception) { }
            try { extractor.release() } catch (_: Exception) { }
        }
    }

    private fun readPcm16(
        source: java.nio.ByteBuffer,
        offset: Int,
        size: Int,
        encoding: Int
    ): ShortArray {
        val buffer = source.duplicate().order(ByteOrder.nativeOrder())
        buffer.position(offset)
        buffer.limit(offset + size)

        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val count = size / 4
                ShortArray(count) {
                    val value = buffer.float.coerceIn(-1f, 1f)
                    (value * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                }
            }
            AudioFormat.ENCODING_PCM_16BIT -> {
                val count = size / 2
                ShortArray(count) { buffer.short }
            }
            else -> throw UnsupportedOperationException(
                "Unsupported decoder PCM encoding: $encoding"
            )
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback

    private fun MediaFormat.getLongOrDefault(key: String, fallback: Long): Long =
        if (containsKey(key)) getLong(key) else fallback

    companion object {
        private const val TIMEOUT_US = 10_000L
    }
}
