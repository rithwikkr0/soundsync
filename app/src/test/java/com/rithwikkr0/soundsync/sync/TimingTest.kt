package com.rithwikkr0.soundsync.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TimingTest {
    @Test fun confidenceUsesLowDelaySamplesAndRejectsOutliers() {
        val clock = ClockEstimator()
        val offset = 4_830 * MILLIS
        for (i in 0..14) {
            val sent = (10_000 + i * 25) * MILLIS
            val outlier = i % 3 == 0
            val expected = offset + if (outlier) 125 * MILLIS else 0
            clock.sample(sent, sent + expected + 4 * MILLIS, sent + expected + 5 * MILLIS,
                sent + (if (outlier) 136 else 9) * MILLIS)
            if (i < 9) assertNull(clock.estimate)
        }
        val reading = checkNotNull(clock.estimate)
        assertTrue(abs(reading.offset - offset) <= MILLIS)
        assertEquals(8 * MILLIS, reading.rtt)
        val sent = 16_000 * MILLIS
        clock.sample(sent, sent + offset + 4 * MILLIS, sent + offset + 5 * MILLIS, sent + 155 * MILLIS)
        assertEquals(reading, clock.estimate)
    }

    @Test fun usesMedianHysteresisAndCapsSpeedAndHardSeeks() {
        val drift = DriftController()
        drift.reset(0)
        repeat(4) { assertEquals(Correction.None, drift.correct(1_000, 1_220, (it + 1) * 1_000 * MILLIS)) }
        assertEquals(Correction.Speed(1.005f), drift.correct(1_000, 1_220, 5_000 * MILLIS))
        assertEquals(Correction.None, drift.correct(1_000, 1_900, 6_000 * MILLIS))
        drift.correct(1_000, 1_900, 7_000 * MILLIS)
        assertEquals(Correction.Seek(1_900), drift.correct(1_000, 1_900, 8_000 * MILLIS))
        repeat(9) { assertFalse(drift.correct(1_000, 1_900, (it + 9) * 1_000 * MILLIS) is Correction.Seek) }
        assertEquals(Correction.Seek(1_900), drift.correct(1_000, 1_900, 18_000 * MILLIS))
    }

    @Test fun requiresPersistentDriftToStartAndReturnsToNormalInsideHysteresis() {
        val drift = DriftController()
        for (i in 1..5) assertEquals(Correction.None, drift.correct(1_000, 1_027, i * 1_000 * MILLIS))
        listOf(31L, 28L, 70L).forEachIndexed { i, error ->
            assertEquals(Correction.None, drift.correct(1_000, 1_000 + error, (i + 6) * 1_000 * MILLIS))
        }
        assertTrue(drift.correct(1_000, 1_080, 9_000 * MILLIS) is Correction.Speed)
        drift.correct(1_000, 1_080, 10_000 * MILLIS)
        repeat(2) { drift.correct(1_000, 1_010, (11 + it) * 1_000 * MILLIS) }
        assertEquals(Correction.Speed(1f), drift.correct(1_000, 1_010, 13_000 * MILLIS))
    }

    @Test fun hostAndGuestLoopbackUsesFutureDeadlineAndCatchesUpAfterFileTransfer() {
        val host = HostEngine()
        val guest = GuestEngine()
        val clock = FakeClock(guestLag = 3_250 * MILLIS)
        val transport = FakeTransport(clock, guest)
        repeat(12) {
            transport.exchangePing((3 + it % 2) * MILLIS)
            clock.advance(45 * MILLIS)
        }
        val offset = checkNotNull(guest.clock.estimate).offset
        val play = host.schedule("track", 2_500, true, clock.hostTime)
        val hostPlan = play.plan(clock.hostTime, 0L, 0, 180 * MILLIS, 60_000L)
        val guestPlan = transport.deliver(play, 6 * MILLIS, advance = 37)
        assertEquals(hostPlan.time, guestPlan.time + offset + 37 * MILLIS)
        assertEquals(2_500L, guestPlan.position)

        clock.advance(2_000 * MILLIS)
        val late = play.plan(clock.guestTime, offset, 37, 180 * MILLIS, 60_000L)
        assertEquals(clock.guestTime + 180 * MILLIS, late.time)
        assertEquals(play.positionAt(late.time + offset + 37 * MILLIS, 0L, 0), late.position)
        val controller = DriftController()
        controller.reset(late.time)
        repeat(4) { controller.correct(late.position - 300, late.position, late.time + it * 1_000 * MILLIS) }
        val correction = controller.correct(late.position - 300, late.position, late.time + 4_000 * MILLIS)
        assertEquals(Correction.Seek(late.position), correction)

        val pause = host.schedule(play.id, 4_800, false, clock.hostTime)
        val pausePlan = transport.deliver(pause, 6 * MILLIS)
        assertEquals(4_800L, pause.positionAt(pausePlan.time + 1_500 * MILLIS, offset, 0))
        assertFalse(guest.accept(play.sequence))
    }

    private class FakeClock(private val guestLag: Long) {
        var hostTime = 20_000 * MILLIS
            private set
        val guestTime get() = hostTime - guestLag
        fun advance(amount: Long) { hostTime += amount }
    }

    private class FakeTransport(private val clock: FakeClock, private val guest: GuestEngine) {
        fun exchangePing(delay: Long) {
            val sent = clock.guestTime
            clock.advance(delay)
            val received = clock.hostTime
            clock.advance(MILLIS)
            val replied = clock.hostTime
            clock.advance(delay)
            guest.clock.sample(sent, received, replied, clock.guestTime)
        }

        fun deliver(timeline: Timeline, delay: Long, advance: Int = 0): StartPlan {
            clock.advance(delay)
            assertTrue(guest.accept(timeline.sequence))
            return timeline.plan(clock.guestTime, checkNotNull(guest.clock.estimate).offset, advance,
                180 * MILLIS, 60_000L)
        }
    }
}

