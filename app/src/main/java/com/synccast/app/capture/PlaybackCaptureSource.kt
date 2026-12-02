package com.synccast.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.synccast.app.util.DebugLogger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures internal device playback audio (USAGE_MEDIA, USAGE_GAME, USAGE_UNKNOWN)
 * via MediaProjection + AudioPlaybackCaptureConfiguration on a dedicated high-priority thread.
 */
class PlaybackCaptureSource(
    private val context: Context,
    private val mediaProjection: MediaProjection
) : AudioSource {

    companion object {
        private const val TAG = "PlaybackCapture"
    }

    override val mode: AudioSourceMode = AudioSourceMode.PLAYBACK_CAPTURE

    private val running = AtomicBoolean(false)
    override val isRunning: Boolean get() = running.get()

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @Synchronized
    override fun start(
        onChunk: (pcmBytes: ByteArray, lengthBytes: Int, captureTimestampNanos: Long) -> Unit,
        onError: (String) -> Unit
    ) {
        if (running.get()) {
            DebugLogger.w(TAG, "PlaybackCaptureSource already running")
            return
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            val msg = "RECORD_AUDIO permission missing for AudioRecord"
            DebugLogger.e(TAG, msg)
            onError(msg)
            return
        }

        val minBufBytes = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            val msg = "AudioRecord.getMinBufferSize failed (code=$minBufBytes)"
            DebugLogger.e(TAG, msg)
            onError(msg)
            return
        }

        // At least 40 ms internal buffer (8 chunks) rounded to chunk boundary to avoid overruns
        val minChunks = maxOf(8, (minBufBytes + AudioConfig.BYTES_PER_CHUNK - 1) / AudioConfig.BYTES_PER_CHUNK)
        val bufferSizeBytes = minChunks * AudioConfig.BYTES_PER_CHUNK

        val record: AudioRecord = try {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(AudioConfig.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setBufferSizeInBytes(bufferSizeBytes)
                .build()
        } catch (e: SecurityException) {
            val msg = "SecurityException creating AudioRecord: ${e.message}"
            DebugLogger.e(TAG, msg, e)
            onError(msg)
            return
        } catch (e: UnsupportedOperationException) {
            val msg = "AudioPlaybackCapture unsupported: ${e.message}"
            DebugLogger.e(TAG, msg, e)
            onError(msg)
            return
        } catch (e: Exception) {
            val msg = "AudioRecord creation failed: ${e.message}"
            DebugLogger.e(TAG, msg, e)
            onError(msg)
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            val msg = "AudioRecord failed to initialize (state=${record.state})"
            DebugLogger.e(TAG, msg)
            try {
                record.release()
            } catch (_: Exception) {
            }
            onError(msg)
            return
        }

        try {
            record.startRecording()
        } catch (e: Exception) {
            val msg = "AudioRecord.startRecording() failed: ${e.message}"
            DebugLogger.e(TAG, msg, e)
            try {
                record.release()
            } catch (_: Exception) {
            }
            onError(msg)
            return
        }

        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            val msg = "AudioRecord did not enter RECORDSTATE_RECORDING (state=${record.recordingState})"
            DebugLogger.e(TAG, msg)
            try {
                record.stop()
                record.release()
            } catch (_: Exception) {
            }
            onError(msg)
            return
        }

        audioRecord = record
        running.set(true)
        DebugLogger.i(
            TAG,
            "PlaybackCapture started: 48kHz stereo 16-bit, chunk=${AudioConfig.BYTES_PER_CHUNK}B, recBuf=${bufferSizeBytes}B"
        )

        captureThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                } catch (_: Exception) {
                }
            }

            // Pre-allocate once outside hot read loop (zero allocations in read loop)
            val chunkBuffer = ByteArray(AudioConfig.BYTES_PER_CHUNK)

            while (running.get()) {
                var offset = 0
                var readFailed = false
                while (running.get() && offset < AudioConfig.BYTES_PER_CHUNK) {
                    val bytesRead = record.read(
                        chunkBuffer,
                        offset,
                        AudioConfig.BYTES_PER_CHUNK - offset,
                        AudioRecord.READ_BLOCKING
                    )
                    if (bytesRead > 0) {
                        offset += bytesRead
                    } else if (bytesRead < 0) {
                        if (running.get()) {
                            val errMsg = "AudioRecord.read error ($bytesRead)"
                            DebugLogger.e(TAG, errMsg)
                            running.set(false)
                            onError(errMsg)
                        }
                        readFailed = true
                        break
                    } else {
                        // Zero bytes read; avoid tight spin if stopping
                        if (!running.get()) {
                            readFailed = true
                            break
                        }
                    }
                }

                if (!readFailed && offset == AudioConfig.BYTES_PER_CHUNK && running.get()) {
                    val timestampNanos = SystemClock.elapsedRealtimeNanos()
                    onChunk(chunkBuffer, AudioConfig.BYTES_PER_CHUNK, timestampNanos)
                }
            }
        }, "SyncCast-PlaybackCapture").apply {
            start()
        }
    }

    @Synchronized
    override fun stop() {
        if (!running.getAndSet(false) && audioRecord == null) {
            return
        }

        val record = audioRecord
        audioRecord = null

        try {
            record?.stop()
        } catch (_: Exception) {
        }

        val thread = captureThread
        captureThread = null
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(500)
            } catch (_: InterruptedException) {
            }
        }

        try {
            record?.release()
        } catch (_: Exception) {
        }
        DebugLogger.i(TAG, "PlaybackCapture stopped")
    }
}
