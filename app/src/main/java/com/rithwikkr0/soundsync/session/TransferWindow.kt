package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.playback.RepeatMode
import com.rithwikkr0.soundsync.playback.nextIndex

data class CacheUsage(val bytes: Long = 0, val files: Int = 0, val stagedBytes: Long = 0, val stagedFiles: Int = 0)

enum class TransferEventKind { PREFETCH, READY, DELETE }
data class TransferEvent(val kind: TransferEventKind, val title: String, val bytes: Long = 0)

internal class TransferWindow {
    var current: String? = null
        private set
    var previous: String? = null
        private set

    fun started(id: String): Boolean {
        if (current == id) return false
        previous = current
        current = id
        return true
    }

    fun downloadOrder(queue: List<String>, focus: String?, repeat: RepeatMode, urgent: String?): List<String> {
        val index = queue.indexOf(focus)
        val next = if (index < 0) null else nextIndex(index, queue.size, repeat, automatic = false)
        val after = next?.let { nextIndex(it, queue.size, repeat, automatic = false) }
        return (listOfNotNull(focus, urgent?.takeIf(queue::contains), next?.let(queue::get),
            after?.let(queue::get), current?.takeIf(queue::contains), previous?.takeIf(queue::contains))).distinct()
    }

    fun retained(window: List<String>) = window.toSet() + setOfNotNull(current, previous)

    fun clear() { current = null; previous = null }
}

