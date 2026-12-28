package app.rho.ui.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioPlaybackStateTest {
    @Test
    fun progressFraction_handlesZeroAndBounds() {
        assertEquals(0f, computeAudioProgressFraction(500L, 0L), 0.0001f)
        assertEquals(0f, computeAudioProgressFraction(-100L, 1000L), 0.0001f)
        assertEquals(0.25f, computeAudioProgressFraction(250L, 1000L), 0.0001f)
        assertEquals(1f, computeAudioProgressFraction(2000L, 1000L), 0.0001f)
    }

    @Test
    fun formatClockSeconds_formatsMinutesAndHours() {
        assertEquals("00:00", formatClockSeconds(0L))
        assertEquals("00:00", formatClockSeconds(-500L))
        assertEquals("00:09", formatClockSeconds(9_500L))
        assertEquals("03:45", formatClockSeconds(225_000L))
        assertEquals("1:02:03", formatClockSeconds(3_723_000L))
    }

    @Test
    fun formatAudioTime_usesPlaceholderForUnknownDuration() {
        assertEquals("00:00 / --:--", formatAudioTime(0L, 0L))
        assertEquals("00:12 / 03:45", formatAudioTime(12_000L, 225_000L))
    }

    @Test
    fun resolveResumePositionMs_preservesMidTrackAndResetsAtEnd() {
        assertEquals(0L, resolveResumePositionMs(null, 10_000L))
        assertEquals(0L, resolveResumePositionMs(-500L, 10_000L))
        assertEquals(3_500L, resolveResumePositionMs(3_500L, 10_000L))
        assertEquals(3_500L, resolveResumePositionMs(3_500L, 0L))
        assertEquals(0L, resolveResumePositionMs(10_000L, 10_000L))
        assertEquals(0L, resolveResumePositionMs(12_000L, 10_000L))
    }

    @Test
    fun pruneAudioPositions_dropsZeroAndCapsSize() {
        val raw = mapOf("a" to 0L, "b" to 100L, "c" to 200L, "d" to 300L)
        assertEquals(mapOf("c" to 200L, "d" to 300L), pruneAudioPositions(raw, maxEntries = 2))
    }
}
