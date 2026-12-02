package com.synccast.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePipelineTest {

    @Test
    fun audioConfig_matches5msStereo48kHzPcm16() {
        assertEquals(48_000, AudioConfig.SAMPLE_RATE)
        assertEquals(2, AudioConfig.CHANNELS)
        assertEquals(240, AudioConfig.FRAMES_PER_CHUNK)
        assertEquals(480, AudioConfig.SAMPLES_PER_CHUNK)
        assertEquals(960, AudioConfig.BYTES_PER_CHUNK)
    }

    @Test
    fun toneGenerator_emitsClickAtOneSecondAndSineBetweenClicks() {
        val buffer = ByteArray(AudioConfig.BYTES_PER_CHUNK)
        val stats = PcmMeterMath.MutableChunkStats()

        // Frame 0 has the 1-second sharp click superimposed on 440 Hz sine
        val nextAfterZero = ToneGeneratorSource.fillChunk(buffer, 0L)
        assertEquals(240L, nextAfterZero)
        PcmMeterMath.computeChunkStats(buffer, buffer.size, stats)
        assertEquals(240, stats.frameCount)
        assertEquals(stats.peakLeft, stats.peakRight)
        assertTrue("Expected sharp click peak > 20000 at t=0s, got ${stats.peakLeft}", stats.peakLeft > 20_000)

        // Frame 2400 (50 ms in) has pure 440 Hz sine (amplitude ~6553)
        ToneGeneratorSource.fillChunk(buffer, 2400L)
        PcmMeterMath.computeChunkStats(buffer, buffer.size, stats)
        assertTrue(
            "Expected pure sine peak around 6553 at t=50ms, got ${stats.peakLeft}",
            stats.peakLeft in 6400..6600
        )

        // Frame 48_000 (exact 1.000 s boundary) has click again
        ToneGeneratorSource.fillChunk(buffer, 48_000L)
        PcmMeterMath.computeChunkStats(buffer, buffer.size, stats)
        assertTrue("Expected sharp click peak > 20000 at t=1.0s, got ${stats.peakLeft}", stats.peakLeft > 20_000)
    }

    @Test
    fun pcmMeterMath_computesAccurateStereoPeaksAndSumSquares() {
        val buffer = ByteArray(AudioConfig.BYTES_PER_CHUNK)
        // Set frame 0: Left = +10000, Right = -20000
        val l: Short = 10_000
        val r: Short = -20_000
        buffer[0] = (l.toInt() and 0xFF).toByte()
        buffer[1] = ((l.toInt() shr 8) and 0xFF).toByte()
        buffer[2] = (r.toInt() and 0xFF).toByte()
        buffer[3] = ((r.toInt() shr 8) and 0xFF).toByte()

        val stats = PcmMeterMath.MutableChunkStats()
        PcmMeterMath.computeChunkStats(buffer, buffer.size, stats)

        assertEquals(240, stats.frameCount)
        assertEquals(10_000, stats.peakLeft)
        assertEquals(20_000, stats.peakRight)
        assertEquals(10_000L * 10_000L, stats.sumSquaresLeft)
        assertEquals(20_000L * 20_000L, stats.sumSquaresRight)
    }

    @Test
    fun silenceDetector_warnsOnlyAfter3SecondsWhenCaptureSilentAndOtherAppPlaying() {
        val detector = SilenceDetector()
        val t0 = 1_000_000_000L
        detector.reset(t0)

        // At +2.5s of silence while Spotify plays -> NOT yet > 3s
        detector.onChunkPeak(0, t0 + 2_500_000_000L)
        assertFalse(
            detector.shouldShowBlockedWarning(
                isPlaybackCaptureMode = true,
                hasReceivedAnyChunk = true,
                otherAppPlaying = true,
                nowNanos = t0 + 2_500_000_000L
            )
        )

        // At +3.1s of silence while another app plays -> SHOULD warn
        assertTrue(
            detector.shouldShowBlockedWarning(
                isPlaybackCaptureMode = true,
                hasReceivedAnyChunk = true,
                otherAppPlaying = true,
                nowNanos = t0 + 3_100_000_000L
            )
        )

        // If no other app is playing -> should NOT warn
        assertFalse(
            detector.shouldShowBlockedWarning(
                isPlaybackCaptureMode = true,
                hasReceivedAnyChunk = true,
                otherAppPlaying = false,
                nowNanos = t0 + 3_100_000_000L
            )
        )

        // If in ToneGenerator mode -> should NOT warn
        assertFalse(
            detector.shouldShowBlockedWarning(
                isPlaybackCaptureMode = false,
                hasReceivedAnyChunk = true,
                otherAppPlaying = true,
                nowNanos = t0 + 3_100_000_000L
            )
        )

        // Once audio resumes -> warning clears immediately
        detector.onChunkPeak(5000, t0 + 3_200_000_000L)
        assertFalse(
            detector.shouldShowBlockedWarning(
                isPlaybackCaptureMode = true,
                hasReceivedAnyChunk = true,
                otherAppPlaying = true,
                nowNanos = t0 + 3_250_000_000L
            )
        )
    }
}
