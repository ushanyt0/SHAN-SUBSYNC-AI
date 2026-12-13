package com.shancodex.subsync.ai.vad

import android.content.Context
import android.net.Uri
import com.shancodex.subsync.ai.audio.AudioDecodeResult
import com.shancodex.subsync.ai.audio.MediaAudioDecoder

data class VadAnalysisResult(
    val audio: AudioDecodeResult,
    val speechIntervals: List<SpeechInterval>
)

/**
 * End-to-end AI-2 entry point. Run on a worker thread.
 * Downloads/verifies the small model on first use, then analyzes fully offline.
 */
class SileroVadAnalyzer(
    private val decoder: MediaAudioDecoder = MediaAudioDecoder()
) {
    fun analyze(
        context: Context,
        videoUri: Uri,
        isCancelled: () -> Boolean = { false },
        onModelDownloadProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        onAudioProgress: (positionUs: Long, durationUs: Long) -> Unit = { _, _ -> }
    ): VadAnalysisResult {
        val modelFile = SileroVadModelStore.install(context, onModelDownloadProgress)
        val engine = SileroVadEngine(modelFile.absolutePath)
        val intervals = ArrayList<SpeechInterval>()

        try {
            val decodeResult = decoder.decodeFirstAudioTrack(
                context = context,
                videoUri = videoUri,
                onPcmChunk = { chunk -> intervals.addAll(engine.accept(chunk)) },
                isCancelled = isCancelled,
                onProgress = onAudioProgress
            )

            if (decodeResult.cancelled || isCancelled()) {
                engine.cancel()
            } else {
                intervals.addAll(engine.finish())
            }

            return VadAnalysisResult(
                audio = decodeResult,
                speechIntervals = intervals.toList()
            )
        } finally {
            engine.close()
        }
    }
}
