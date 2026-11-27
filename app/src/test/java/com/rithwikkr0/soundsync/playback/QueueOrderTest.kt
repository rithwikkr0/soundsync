package com.rithwikkr0.soundsync.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class QueueOrderTest {
    @Test fun movesItemsWithoutLosingOrAddingEntries() {
        assertEquals(listOf("b", "c", "a"), listOf("a", "b", "c").move(0, 2))
        assertEquals(listOf("a", "b"), listOf("a", "b").move(0, 3))
    }

    @Test fun shuffleKeepsCurrentTrackFirstAndPreservesDuplicates() {
        val original = listOf("a", "b", "b", "c", "d", "e")
        val shuffled = original.orderedShuffle("b", Random(42))
        assertEquals("b", shuffled.first())
        assertEquals(original.sorted(), shuffled.sorted())
        assertEquals(shuffled, original.orderedShuffle("b", Random(42)))
    }

    @Test fun repeatOneAffectsOnlyAutomaticAdvance() {
        assertEquals(1, nextIndex(1, 3, RepeatMode.ONE, true))
        assertEquals(2, nextIndex(1, 3, RepeatMode.ONE, false))
        assertEquals(0, nextIndex(2, 3, RepeatMode.ALL, true))
        assertNull(nextIndex(2, 3, RepeatMode.OFF, true))
        assertNull(nextIndex(0, 0, RepeatMode.ALL, true))
    }
}

