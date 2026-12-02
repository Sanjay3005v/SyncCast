package com.synccast.app.capture

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

data class CaptureMetrics(
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val rmsLeft: Float = 0f,
    val rmsRight: Float = 0f,
    val chunksPerSecond: Double = 0.0,
    val totalChunks: Long = 0L,
    val isSilent: Boolean = true,
    val captureBlockedWarning: Boolean = false
)

/**
 * Pure PCM 16-bit stereo math helpers with zero heap allocations.
 */
object PcmMeterMath {
    const val MAX_PCM_AMPLITUDE = 32768f

    class MutableChunkStats {
        var peakLeft: Int = 0
        var peakRight: Int = 0
        var sumSquaresLeft: Long = 0L
        var sumSquaresRight: Long = 0L
        var frameCount: Int = 0
    }

    fun computeChunkStats(pcmBytes: ByteArray, lengthBytes: Int, out: MutableChunkStats) {
        var maxL = 0
        var maxR = 0
        var sumSqL = 0L
        var sumSqR = 0L
        var frames = 0

        var i = 0
        val limit = lengthBytes - (lengthBytes % AudioConfig.BYTES_PER_FRAME)
        while (i < limit) {
            // Little-endian signed 16-bit stereo: L_lo, L_hi, R_lo, R_hi
            val l = ((pcmBytes[i].toInt() and 0xFF) or (pcmBytes[i + 1].toInt() shl 8)).toShort().toInt()
            val r = ((pcmBytes[i + 2].toInt() and 0xFF) or (pcmBytes[i + 3].toInt() shl 8)).toShort().toInt()

            val absL = abs(l)
            val absR = abs(r)
            if (absL > maxL) maxL = absL
            if (absR > maxR) maxR = absR

            sumSqL += l.toLong() * l.toLong()
            sumSqR += r.toLong() * r.toLong()
            frames++
            i += AudioConfig.BYTES_PER_FRAME
        }

        out.peakLeft = maxL
        out.peakRight = maxR
        out.sumSquaresLeft = sumSqL
        out.sumSquaresRight = sumSqR
        out.frameCount = frames
    }
}

/**
 * Pure silence detector for diagnosing apps that disallow AudioPlaybackCapture.
 * Triggers warning when playback capture receives silence for > 3 seconds while another app plays.
 */
class SilenceDetector(
    private val silenceThresholdPcm: Int = DEFAULT_SILENCE_THRESHOLD_PCM,
    private val warningDelayNanos: Long = DEFAULT_WARNING_DELAY_NANOS
) {
    companion object {
        const val DEFAULT_SILENCE_THRESHOLD_PCM = 16 // ~ -66 dBFS
        const val DEFAULT_WARNING_DELAY_NANOS = 3_000_000_000L // 3 seconds
    }

    @Volatile
    private var lastNonSilentNanos: Long = 0L

    fun reset(nowNanos: Long) {
        lastNonSilentNanos = nowNanos
    }

    fun onChunkPeak(peakPcm: Int, timestampNanos: Long) {
        if (peakPcm > silenceThresholdPcm) {
            lastNonSilentNanos = timestampNanos
        }
    }

    fun shouldShowBlockedWarning(
        isPlaybackCaptureMode: Boolean,
        hasReceivedAnyChunk: Boolean,
        otherAppPlaying: Boolean,
        nowNanos: Long
    ): Boolean {
        if (!isPlaybackCaptureMode || !hasReceivedAnyChunk || !otherAppPlaying) {
            return false
        }
        val silentDurationNanos = nowNanos - lastNonSilentNanos
        return silentDurationNanos > warningDelayNanos
    }
}

/**
 * Aggregates real-time audio levels and chunk rates lock-free on the audio thread
 * (zero allocations) and publishes UI snapshots at 20 Hz on a background coroutine.
 */
class CaptureStatsTracker(
    private val isOtherAudioPlayingProvider: () -> Boolean,
    private val clockNanosProvider: () -> Long = { SystemClock.elapsedRealtimeNanos() }
) {
    constructor(context: Context) : this(
        isOtherAudioPlayingProvider = {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am == null) {
                false
            } else {
                am.isMusicActive || am.activePlaybackConfigurations.any { cfg ->
                    val usage = cfg.audioAttributes.usage
                    usage == AudioAttributes.USAGE_MEDIA ||
                        usage == AudioAttributes.USAGE_GAME ||
                        usage == AudioAttributes.USAGE_UNKNOWN
                }
            }
        }
    )

    companion object {
        private const val UI_POLL_INTERVAL_MS = 50L
        private const val RATE_WINDOW_SLOTS = 20 // 20 * 50 ms = 1.00 second rolling window
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var samplerJob: Job? = null

    private val _metrics = MutableStateFlow(CaptureMetrics())
    val metrics: StateFlow<CaptureMetrics> = _metrics.asStateFlow()

    // Single-producer scratch buffer for audio thread (zero allocations)
    private val scratchStats = PcmMeterMath.MutableChunkStats()
    private val silenceDetector = SilenceDetector()

    private val windowPeakLeft = AtomicInteger(0)
    private val windowPeakRight = AtomicInteger(0)
    private val windowSumSqLeft = AtomicLong(0L)
    private val windowSumSqRight = AtomicLong(0L)
    private val windowFrames = AtomicLong(0L)
    private val totalChunks = AtomicLong(0L)

    @Volatile
    private var playbackCaptureMode: Boolean = false

    fun startTracking(isPlaybackCaptureMode: Boolean) {
        stopTracking()
        playbackCaptureMode = isPlaybackCaptureMode
        resetCounters()

        val startNanos = clockNanosProvider()
        silenceDetector.reset(startNanos)

        samplerJob = scope.launch {
            val chunkCountRing = LongArray(RATE_WINDOW_SLOTS)
            val timeRing = LongArray(RATE_WINDOW_SLOTS)
            var slotIdx = 0
            var filledSlots = 0

            chunkCountRing[0] = 0L
            timeRing[0] = startNanos

            while (isActive) {
                delay(UI_POLL_INTERVAL_MS)
                val nowNanos = clockNanosProvider()

                val peakLInt = windowPeakLeft.getAndSet(0)
                val peakRInt = windowPeakRight.getAndSet(0)
                val sumSqL = windowSumSqLeft.getAndSet(0L)
                val sumSqR = windowSumSqRight.getAndSet(0L)
                val frames = windowFrames.getAndSet(0L)
                val currentTotalChunks = totalChunks.get()

                val peakL = (peakLInt / PcmMeterMath.MAX_PCM_AMPLITUDE).coerceIn(0f, 1f)
                val peakR = (peakRInt / PcmMeterMath.MAX_PCM_AMPLITUDE).coerceIn(0f, 1f)
                val rmsL = if (frames > 0L) {
                    (sqrt(sumSqL.toDouble() / frames.toDouble()).toFloat() / PcmMeterMath.MAX_PCM_AMPLITUDE).coerceIn(0f, 1f)
                } else 0f
                val rmsR = if (frames > 0L) {
                    (sqrt(sumSqR.toDouble() / frames.toDouble()).toFloat() / PcmMeterMath.MAX_PCM_AMPLITUDE).coerceIn(0f, 1f)
                } else 0f

                // Compute rolling chunks/sec over up to 1 second
                val oldestIdx = if (filledSlots < RATE_WINDOW_SLOTS) 0 else (slotIdx + 1) % RATE_WINDOW_SLOTS
                val oldestChunks = chunkCountRing[oldestIdx]
                val oldestTime = timeRing[oldestIdx]

                slotIdx = (slotIdx + 1) % RATE_WINDOW_SLOTS
                chunkCountRing[slotIdx] = currentTotalChunks
                timeRing[slotIdx] = nowNanos
                if (filledSlots < RATE_WINDOW_SLOTS) filledSlots++

                val dtNanos = nowNanos - oldestTime
                val chunksPerSec = if (dtNanos > 0L) {
                    (currentTotalChunks - oldestChunks) * 1_000_000_000.0 / dtNanos.toDouble()
                } else 0.0

                val isSilent = maxOf(peakLInt, peakRInt) <= SilenceDetector.DEFAULT_SILENCE_THRESHOLD_PCM
                val blockedWarning = silenceDetector.shouldShowBlockedWarning(
                    isPlaybackCaptureMode = playbackCaptureMode,
                    hasReceivedAnyChunk = currentTotalChunks > 0L,
                    otherAppPlaying = isOtherAudioPlayingProvider(),
                    nowNanos = nowNanos
                )

                _metrics.value = CaptureMetrics(
                    peakLeft = peakL,
                    peakRight = peakR,
                    rmsLeft = rmsL,
                    rmsRight = rmsR,
                    chunksPerSecond = chunksPerSec,
                    totalChunks = currentTotalChunks,
                    isSilent = isSilent,
                    captureBlockedWarning = blockedWarning
                )
            }
        }
    }

    fun stopTracking() {
        samplerJob?.cancel()
        samplerJob = null
        resetCounters()
        _metrics.value = CaptureMetrics()
    }

    /**
     * Called directly from the high-priority audio capture/generator thread.
     * Performs ZERO heap allocations and ZERO blocking operations.
     */
    fun onAudioChunk(pcmBytes: ByteArray, lengthBytes: Int, timestampNanos: Long) {
        PcmMeterMath.computeChunkStats(pcmBytes, lengthBytes, scratchStats)

        updateAtomicMax(windowPeakLeft, scratchStats.peakLeft)
        updateAtomicMax(windowPeakRight, scratchStats.peakRight)
        windowSumSqLeft.addAndGet(scratchStats.sumSquaresLeft)
        windowSumSqRight.addAndGet(scratchStats.sumSquaresRight)
        windowFrames.addAndGet(scratchStats.frameCount.toLong())
        totalChunks.incrementAndGet()

        val maxPeak = if (scratchStats.peakLeft > scratchStats.peakRight) {
            scratchStats.peakLeft
        } else {
            scratchStats.peakRight
        }
        silenceDetector.onChunkPeak(maxPeak, timestampNanos)
    }

    private fun updateAtomicMax(target: AtomicInteger, candidate: Int) {
        while (true) {
            val prev = target.get()
            if (candidate <= prev) return
            if (target.compareAndSet(prev, candidate)) return
        }
    }

    private fun resetCounters() {
        windowPeakLeft.set(0)
        windowPeakRight.set(0)
        windowSumSqLeft.set(0L)
        windowSumSqRight.set(0L)
        windowFrames.set(0L)
        totalChunks.set(0L)
    }
}
