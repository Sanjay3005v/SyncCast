package com.synccast.app.capture

/**
 * Shared PCM audio configuration constants for SyncCast.
 * Format: 48 kHz, Stereo, 16-bit signed little-endian PCM, 5 ms chunks.
 * 240 frames x 2 channels x 2 bytes/sample = 960 bytes per chunk (200 chunks/sec).
 */
object AudioConfig {
    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 2
    const val BYTES_PER_SAMPLE = 2
    const val BYTES_PER_FRAME = CHANNELS * BYTES_PER_SAMPLE // 4 bytes
    const val CHUNK_DURATION_MS = 5
    const val CHUNK_DURATION_NANOS = 5_000_000L
    const val FRAMES_PER_CHUNK = SAMPLE_RATE * CHUNK_DURATION_MS / 1000 // 240 frames
    const val SAMPLES_PER_CHUNK = FRAMES_PER_CHUNK * CHANNELS // 480 samples
    const val BYTES_PER_CHUNK = FRAMES_PER_CHUNK * BYTES_PER_FRAME // 960 bytes
}
