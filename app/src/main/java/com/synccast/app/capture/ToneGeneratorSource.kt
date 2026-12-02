package com.synccast.app.capture

import android.os.Process
import android.os.SystemClock
import com.synccast.app.util.DebugLogger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Fallback/test AudioSource generating a continuous 440 Hz stereo sine wave
 * plus a sharp 1 ms click burst once every 1.000 second (48,000 frames).
 *
 * Outputs 5 ms chunks (240 frames = 960 bytes) at 200 chunks/sec with zero allocations in the loop.
 */
class ToneGeneratorSource : AudioSource {

    companion object {
        private const val TAG = "ToneGenerator"
        private const val TONE_FREQ_HZ = 440.0
        private const val TONE_AMPLITUDE = 6553.0 // ~ -14 dBFS
        private const val CLICK_AMPLITUDE = 26000.0 // ~ -2 dBFS sharp click peak
        private const val CLICK_FRAMES = 48 // 1 ms sharp burst at 48 kHz
        private const val TWO_PI = 2.0 * PI

        /**
         * Fills [pcmBytes] with [AudioConfig.FRAMES_PER_CHUNK] stereo 16-bit LE frames
         * starting at [startFrameIndex]. Pure primitive math, zero allocations.
         * Returns the next frame index (`startFrameIndex + FRAMES_PER_CHUNK`).
         */
        fun fillChunk(pcmBytes: ByteArray, startFrameIndex: Long): Long {
            var frameIdx = startFrameIndex
            var byteOffset = 0
            val sampleRateD = AudioConfig.SAMPLE_RATE.toDouble()

            var i = 0
            while (i < AudioConfig.FRAMES_PER_CHUNK) {
                val frameInSecond = (frameIdx % AudioConfig.SAMPLE_RATE).toInt()
                val phase = (TWO_PI * TONE_FREQ_HZ * (frameIdx % AudioConfig.SAMPLE_RATE)) / sampleRateD
                var sampleValue = TONE_AMPLITUDE * sin(phase)

                // Superimpose a sharp broadband click at the start of every 1-second boundary
                if (frameInSecond < CLICK_FRAMES) {
                    val decay = exp(-frameInSecond / 10.0)
                    val polarity = if ((frameInSecond and 1) == 0) 1.0 else -0.6
                    sampleValue += CLICK_AMPLITUDE * decay * polarity
                }

                val clamped = sampleValue.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val lo = (clamped and 0xFF).toByte()
                val hi = ((clamped shr 8) and 0xFF).toByte()

                // Left channel
                pcmBytes[byteOffset] = lo
                pcmBytes[byteOffset + 1] = hi
                // Right channel (identical stereo)
                pcmBytes[byteOffset + 2] = lo
                pcmBytes[byteOffset + 3] = hi

                byteOffset += AudioConfig.BYTES_PER_FRAME
                frameIdx++
                i++
            }
            return frameIdx
        }
    }

    override val mode: AudioSourceMode = AudioSourceMode.TONE_GENERATOR

    private val running = AtomicBoolean(false)
    override val isRunning: Boolean get() = running.get()

    private var generatorThread: Thread? = null

    @Synchronized
    override fun start(
        onChunk: (pcmBytes: ByteArray, lengthBytes: Int, captureTimestampNanos: Long) -> Unit,
        onError: (String) -> Unit
    ) {
        if (running.get()) {
            DebugLogger.w(TAG, "ToneGeneratorSource already running")
            return
        }

        running.set(true)
        DebugLogger.i(TAG, "ToneGenerator started (440 Hz + 1s click, 5ms / 960B chunks)")

        generatorThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {
            }

            // Pre-allocate once outside hot loop (zero allocations in loop)
            val chunkBuffer = ByteArray(AudioConfig.BYTES_PER_CHUNK)
            val startNanos = SystemClock.elapsedRealtimeNanos()
            var chunkIndex = 0L
            var frameIndex = 0L

            while (running.get()) {
                val targetNanos = startNanos + (chunkIndex + 1) * AudioConfig.CHUNK_DURATION_NANOS
                frameIndex = fillChunk(chunkBuffer, frameIndex)

                // Pace accurately at 5 ms per chunk (200 chunks/sec)
                while (running.get()) {
                    val remaining = targetNanos - SystemClock.elapsedRealtimeNanos()
                    if (remaining <= 0L) break
                    if (remaining > 200_000L) {
                        LockSupport.parkNanos(remaining - 100_000L)
                    } else {
                        LockSupport.parkNanos(20_000L)
                    }
                }

                if (running.get()) {
                    val emitNanos = SystemClock.elapsedRealtimeNanos()
                    onChunk(chunkBuffer, AudioConfig.BYTES_PER_CHUNK, emitNanos)
                    chunkIndex++
                }
            }
        }, "SyncCast-ToneGenerator").apply {
            start()
        }
    }

    @Synchronized
    override fun stop() {
        if (!running.getAndSet(false)) {
            return
        }
        val thread = generatorThread
        generatorThread = null
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(500)
            } catch (_: InterruptedException) {
            }
        }
        DebugLogger.i(TAG, "ToneGenerator stopped")
    }
}
