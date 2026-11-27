package com.rithwikkr0.soundsync.playback

import kotlin.random.Random

enum class RepeatMode { OFF, ALL, ONE;
    fun next() = entries[(ordinal + 1) % entries.size]
}

fun <T> List<T>.move(from: Int, to: Int): List<T> =
    if (from !in indices || to !in indices || from == to) this
    else toMutableList().apply { add(to, removeAt(from)) }

fun <T> List<T>.orderedShuffle(current: T?, random: Random = Random.Default): List<T> {
    val index = indexOf(current)
    return if (index < 0) shuffled(random)
    else listOf(this[index]) + filterIndexed { i, _ -> i != index }.shuffled(random)
}

fun nextIndex(current: Int, count: Int, repeat: RepeatMode, automatic: Boolean): Int? =
    when {
        count == 0 -> null
        current !in 0 until count -> 0
        automatic && repeat == RepeatMode.ONE -> current
        current + 1 < count -> current + 1
        repeat == RepeatMode.ALL -> 0
        else -> null
    }

