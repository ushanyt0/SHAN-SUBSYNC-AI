package com.shancodex.subsync.ai.vad

/** A detected speech region on the decoded audio timeline, in milliseconds. */
data class SpeechInterval(
    val startMs: Long,
    val endMs: Long
) {
    init {
        require(startMs >= 0L)
        require(endMs > startMs)
    }
}
