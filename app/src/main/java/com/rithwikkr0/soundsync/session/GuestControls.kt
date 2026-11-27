package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.R

enum class QueueEdit { REMOVE, MOVE }

data class GuestNotice(val sequence: Long, val name: String, val action: GuestAction)

enum class GuestAction(val label: Int) {
    PLAYED(R.string.guest_played), PAUSED(R.string.guest_paused), SOUGHT(R.string.guest_sought),
    SKIPPED(R.string.guest_skipped), PREVIOUS(R.string.guest_previous), PICKED(R.string.guest_picked),
    PLAY_NEXT(R.string.guest_play_next), ADDED(R.string.guest_added), REMOVED(R.string.guest_removed),
    MOVED(R.string.guest_moved),
}

internal class CommandWindow {
    private var newest = 0L
    private val acceptedAt = ArrayDeque<Long>()

    fun accept(sequence: Long, nowNanos: Long): Boolean {
        if (sequence <= newest) return false
        newest = sequence
        while (acceptedAt.isNotEmpty() && nowNanos - acceptedAt.first() >= 1_000_000_000L) {
            acceptedAt.removeFirst()
        }
        if (acceptedAt.size >= 5) return false
        acceptedAt.addLast(nowNanos)
        return true
    }
}

