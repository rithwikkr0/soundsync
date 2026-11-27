package com.rithwikkr0.soundsync.sync

import kotlin.math.abs

internal const val MILLIS = 1_000_000L
internal const val PLAY_LEAD = 450 * MILLIS
internal const val CALIBRATION_ID = "@click"
internal const val CLICK_DURATION = 60_000L

internal data class ClockEstimate(val offset: Long, val rtt: Long)

internal class ClockEstimator {
    private val samples = ArrayDeque<ClockEstimate>()
    private var attempts = 0
    var estimate: ClockEstimate? = null
        private set

    fun sample(guestSent: Long, hostReceived: Long, hostSent: Long, guestReceived: Long): ClockEstimate? {
        if (guestReceived < guestSent || hostSent < hostReceived) return estimate
        val delay = (guestReceived - guestSent) - (hostSent - hostReceived)
        if (delay !in 0..1_000 * MILLIS) return estimate
        attempts++
        val best = samples.minOfOrNull { it.rtt }
        val old = estimate
        val threshold = best?.let { maxOf(24 * MILLIS, it * 4) }
        if (old != null && threshold != null && delay > threshold) {
            if (attempts % 5 != 0) return old
        }
        val offset = (hostReceived - guestSent) / 2 + (hostSent - guestReceived) / 2
        samples.addLast(ClockEstimate(offset, delay))
        if (samples.size > 20) samples.removeFirst()
        if (attempts < 10 || samples.size < 5) return null
        val bestFive = samples.sortedBy { it.rtt }.take(5)
        val median = bestFive.map { it.offset }.sorted()[bestFive.size / 2]
        val center = if (old == null) median else old.offset + (median - old.offset) / 4
        return ClockEstimate(center, bestFive[bestFive.size / 2].rtt).also { estimate = it }
    }
}

internal data class Timeline(
    val sequence: Long,
    val id: String,
    val position: Long,
    val atHost: Long,
    val playing: Boolean,
) {
    fun localStart(offset: Long, advanceMs: Int): Long = atHost - offset - advanceMs * MILLIS

    fun positionAt(local: Long, offset: Long, advanceMs: Int): Long =
        position + if (playing) ((local - localStart(offset, advanceMs)) / MILLIS).coerceAtLeast(0) else 0
}

internal class HostEngine {
    private var sequence = 0L

    fun schedule(id: String, position: Long, playing: Boolean, now: Long, preferred: Long? = null): Timeline {
        val start = preferred?.takeIf { it >= now + 70 * MILLIS } ?: now + PLAY_LEAD
        return Timeline(++sequence, id, position, start, playing)
    }

    fun stop(): Long = ++sequence
}

internal class GuestEngine {
    val clock = ClockEstimator()
    private var sequence = 0L
    fun accept(value: Long): Boolean {
        if (value <= sequence) return false
        sequence = value
        return true
    }
}

internal data class StartPlan(val time: Long, val position: Long)

internal fun Timeline.plan(
    now: Long, offset: Long, advance: Int, prepareTime: Long, duration: Long,
): StartPlan {
    val target = localStart(offset, advance)
    val time = if (target >= now + 8 * MILLIS) target else now + prepareTime
    val atPosition = positionAt(time, offset, advance).coerceIn(0, duration.coerceAtLeast(0))
    return StartPlan(time, atPosition)
}

internal sealed interface Correction {
    data object None : Correction
    data class Speed(val multiplier: Float) : Correction
    data class Seek(val position: Long) : Correction
}

internal class DriftController {
    private var lastSeek: Long? = null
    private var quietUntil = 0L
    private var speed = 1f
    private val errors = ArrayDeque<Long>()

    fun correct(actual: Long, expected: Long, now: Long): Correction {
        errors.addLast(expected - actual)
        if (errors.size > 5) errors.removeFirst()
        if (now < quietUntil || errors.size < 5) return Correction.None
        val error = errors.sorted()[2]
        if (abs(error) > 250 && (lastSeek == null || now - checkNotNull(lastSeek) >= 10_000 * MILLIS)) {
            lastSeek = now
            reset(now)
            return Correction.Seek(expected)
        }
        val sameDirection = (speed > 1f && error > 0) || (speed < 1f && error < 0)
        val adjust = abs(error) >= 30 || sameDirection && abs(error) > 18
        val target = if (adjust) (1f + error / 30_000f).coerceIn(0.995f, 1.005f) else 1f
        if (target == speed || target != 1f && abs(speed - target) < 0.0007f) return Correction.None
        speed = target
        return Correction.Speed(target)
    }

    fun reset(now: Long) {
        quietUntil = now + 3_000 * MILLIS
        errors.clear()
        speed = 1f
    }
}

