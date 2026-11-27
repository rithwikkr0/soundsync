package com.rithwikkr0.soundsync.session

import org.junit.Assert.*
import org.junit.Test

class PlaybackDiagnosticsTest {
    @Test fun recordsRollingRatesAndSeparatesEstimatedGapFromFeedDelay() {
        var now = 1_000_000_000L
        val diagnostics = PlaybackDiagnostics { now }
        diagnostics.underrun(40, 62)
        diagnostics.underrun(-1, 15)
        diagnostics.correction(false, 30)
        diagnostics.correction(true, 350)
        diagnostics.request("track")
        now += 1_234_000_000L
        diagnostics.playing("track")
        val sample = diagnostics.sample(1.005f, 34, 2.5, false, true to 512_000L)
        assertEquals(2, sample.underruns)
        assertEquals(22L, sample.underrunEstimateMs)
        assertEquals(77L, sample.feedDelayMs)
        assertEquals(1, sample.speedPerMinute)
        assertEquals(1, sample.seeksPerMinute)
        assertEquals(1_234L, sample.latestSelectionMs)
        assertEquals(512_000L, sample.transferBytesPerSecond)
        assertTrue(diagnostics.export(Role.GUEST, sample).contains("selection_to_play_ms=1234"))
        now += 60_000_000_000L
        val next = diagnostics.sample(1f, 0, 1.5, false, false to 0L)
        assertEquals(0, next.speedPerMinute)
        assertEquals(0, next.seeksPerMinute)
    }
}
