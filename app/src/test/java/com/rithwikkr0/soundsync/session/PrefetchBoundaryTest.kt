package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.playback.RepeatMode
import com.rithwikkr0.soundsync.playback.orderedShuffle
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PrefetchBoundaryTest {
    @Test fun sixTracksRepeatAllWithShuffleKeepExactlyThePlaybackWindow() {
        val tracks = listOf("a", "b", "c", "d", "e", "f")
        runQueue(tracks)
        val shuffled = tracks.orderedShuffle(tracks.first(), Random(7))
        assertNotEquals(tracks, shuffled)
        runQueue(shuffled)
    }

    @Test fun aSkipKeepsThePreviouslyAudibleTrackAndPrioritizesTheTarget() {
        val planner = TransferWindow()
        val order = listOf("a", "b", "c", "d", "e", "f")
        planner.started("a")
        planner.started("b")
        val request = planner.downloadOrder(order, "e", RepeatMode.ALL, null)
        assertEquals("e", request.first())
        assertTrue(request.containsAll(listOf("a", "b")))
        planner.started("e")
        val after = planner.downloadOrder(order, "e", RepeatMode.ALL, null)
        assertEquals(listOf("e", "f", "a", "b"), after)
        assertEquals("b", planner.previous)
    }

    private fun runQueue(order: List<String>) {
        val files = TransferWindow()
        val transport = FakeTransport()
        repeat(8) { time ->
            val i = time % order.size
            val now = order[i]
            if (time > 0) assertTrue("Next file verified before boundary", transport.guest.contains(now))
            files.started(now)
            val window = files.downloadOrder(order, now, RepeatMode.ALL, null)
            transport.sync(window)
            val expected = setOf(now, order[(i + 1) % 6], order[(i + 2) % 6]) +
                if (time > 0) setOf(order[(i + 5) % 6]) else emptySet()
            assertEquals(expected, transport.host)
            assertEquals(expected, transport.guest)
        }
    }

    private class FakeTransport {
        val host = linkedSetOf<String>()
        val guest = linkedSetOf<String>()

        fun sync(order: List<String>) {
            for (id in order) {
                host.add(id)
                guest.add(id)
            }
            host.retainAll(order.toSet())
            guest.retainAll(order.toSet())
        }
    }
}

