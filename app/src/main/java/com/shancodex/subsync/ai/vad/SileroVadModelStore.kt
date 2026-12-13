package com.shancodex.subsync.ai.vad

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Installs the pinned Silero VAD model once. After the first successful download,
 * inference works offline. Call from a worker thread, never the main thread.
 */
object SileroVadModelStore {
    const val MODEL_VERSION = "6.2.1"
    private const val MODEL_FILE_NAME = "silero_vad_v6.2.1.onnx"
    private const val MODEL_URL =
        "https://raw.githubusercontent.com/snakers4/silero-vad/v6.2.1/src/silero_vad/data/silero_vad.onnx"
    private const val EXPECTED_SHA256 =
        "1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3"

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models"), MODEL_FILE_NAME)

    fun isInstalled(context: Context): Boolean {
        val file = modelFile(context)
        return file.isFile && sha256(file) == EXPECTED_SHA256
    }

    /**
     * Downloads to a temporary file, verifies SHA-256, then atomically renames.
     * A failed or interrupted download never replaces a previously valid model.
     */
    fun install(context: Context, onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }): File {
        val destination = modelFile(context)
        if (isInstalled(context)) return destination

        val directory = destination.parentFile
            ?: throw IllegalStateException("Model directory is unavailable")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("Cannot create the AI model directory")
        }

        val temporary = File(directory, "$MODEL_FILE_NAME.download")
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "GET"
            instanceFollowRedirects = true
        }

        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Model download failed: HTTP ${connection.responseCode}")
            }
            val total = connection.contentLengthLong
            var downloaded = 0L
            connection.inputStream.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        onProgress(downloaded, total)
                    }
                    output.fd.sync()
                }
            }

            val actualHash = sha256(temporary)
            check(actualHash == EXPECTED_SHA256) {
                "Silero model checksum mismatch; downloaded model was discarded"
            }
            if (destination.exists() && !destination.delete()) {
                throw IllegalStateException("Cannot replace the old AI model")
            }
            check(temporary.renameTo(destination)) {
                "Cannot finalize the downloaded AI model"
            }
            return destination
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
