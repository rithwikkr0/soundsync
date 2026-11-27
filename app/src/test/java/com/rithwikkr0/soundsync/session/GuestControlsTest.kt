package com.rithwikkr0.soundsync.session

import org.junit.Assert.*
import org.junit.Test

class GuestControlsTest {
    @Test fun commandsAreOrderedAndLimitedPerGuest() {
        val gate = CommandWindow()
        for (sequence in 1L..5L) assertTrue(gate.accept(sequence, 0))
        assertFalse(gate.accept(6, 999_999_999))
        assertFalse(gate.accept(5, 1_000_000_000))
        assertFalse(gate.accept(6, 1_000_000_000))
        assertTrue(gate.accept(7, 1_000_000_000))
        assertTrue(CommandWindow().accept(1, 0))
    }
}

