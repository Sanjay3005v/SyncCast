package com.synccast.app.capture

enum class AudioSourceMode(val displayName: String) {
    PLAYBACK_CAPTURE("App Audio Capture"),
    TONE_GENERATOR("Test Tone (440 Hz + 1s Click)")
}

/**
 * Abstraction for host audio capture sources (MediaProjection playback capture vs test tone).
 *
 * Implementations run on a dedicated high-priority thread and deliver 5 ms stereo 48 kHz
 * 16-bit PCM chunks (960 bytes) via [onChunk] using a pre-allocated buffer (zero allocations
 * in the hot audio loop). Consumers must process or copy [pcmBytes] before [onChunk] returns.
 */
interface AudioSource {
    val mode: AudioSourceMode
    val isRunning: Boolean

    fun start(
        onChunk: (pcmBytes: ByteArray, lengthBytes: Int, captureTimestampNanos: Long) -> Unit,
        onError: (String) -> Unit
    )

    fun stop()
}
