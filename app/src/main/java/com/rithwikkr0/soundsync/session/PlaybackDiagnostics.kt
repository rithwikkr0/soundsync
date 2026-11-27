package com.rithwikkr0.soundsync.session

import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class PlaybackMetrics(
    val underruns: Int = 0,
    val underrunEstimateMs: Long = 0,
    val feedDelayMs: Long = 0,
    val speed: Float = 1f,
    val speedPerMinute: Int = 0,
    val seeksPerMinute: Int = 0,
    val transferRunning: Boolean = false,
    val transferBytesPerSecond: Long = 0,
    val latestSelectionMs: Long? = null,
)

internal class TransferMeter {
    private val active = AtomicInteger()
    private val bytes = AtomicLong()
    private var priorTime = 0L
    private var priorBytes = 0L
    fun started() { active.incrementAndGet() }
    fun finished() { active.decrementAndGet() }
    fun transferred(count: Long) { bytes.addAndGet(count) }

    fun sample(nanos: Long): Pair<Boolean, Long> {
        val current = bytes.get()
        val elapsed = nanos - priorTime
        val throughput = if (priorTime != 0L && elapsed > 0L)
            ((current - priorBytes).toDouble() * 1_000_000_000 / elapsed).toLong() else 0
        priorTime = nanos
        priorBytes = current
        return (active.get() > 0) to throughput
    }
}

internal class PlaybackDiagnostics(private val now: () -> Long) {
    private var origin = now()
    private var lastSample = -5_000_000_000L
    private var underruns = 0
    private var underrunEstimate = 0L
    private var feedDelay = 0L
    private var selection = null as Pair<String, Long>?
    private var lastSelection: Long? = null
    private val rates = ArrayDeque<Pair<Long, Boolean>>()
    private val lines = ArrayDeque<String>()

    fun reset() {
        origin = now()
        lastSample = -5_000_000_000L
        underruns = 0
        underrunEstimate = 0
        feedDelay = 0
        selection = null
        lastSelection = null
        rates.clear()
        lines.clear()
    }

    fun request(id: String) { selection = id to now(); line("selection requested") }

    fun playing(id: String) {
        val (selected, at) = selection ?: return
        if (selected != id) return
        lastSelection = (now() - at) / 1_000_000
        line("selection_to_play_ms=$lastSelection")
        selection = null
    }

    fun underrun(bufferMs: Long, sinceFeedMs: Long) {
        if (sinceFeedMs < 0) return
        underruns++
        feedDelay += sinceFeedMs
        val estimated = if (bufferMs >= 0) (sinceFeedMs - bufferMs).coerceAtLeast(0) else 0
        underrunEstimate += estimated
        line("underrun=$underruns buffer_ms=$bufferMs since_feed_ms=$sinceFeedMs estimated_gap_ms=$estimated")
    }

    fun correction(seek: Boolean, argument: Long) {
        rates.addLast(now() to seek)
        line(if (seek) "hard_seek_ms=$argument" else "speed_adjustment_basis_points=$argument")
    }

    fun sample(speed: Float, drift: Long?, rtt: Double?, buffering: Boolean, transfer: Pair<Boolean, Long>): PlaybackMetrics {
        val time = now()
        while (rates.firstOrNull()?.let { time - it.first >= 60_000_000_000L } == true) rates.removeFirst()
        val seeks = rates.count { it.second }
        val result = PlaybackMetrics(underruns, underrunEstimate, feedDelay, speed, rates.size - seeks,
            seeks, transfer.first, transfer.second, lastSelection)
        val elapsed = time - origin
        if (elapsed - lastSample >= 5_000_000_000L) {
            lastSample = elapsed
            line("speed=$speed drift_ms=$drift rtt_ms=$rtt buffering=$buffering " +
                "speed_changes_60s=${result.speedPerMinute} hard_seeks_60s=$seeks " +
                "transfer_active=${transfer.first} transfer_bytes_per_second=${transfer.second}")
        }
        return result
    }

    fun line(value: String) {
        if (lines.size == 2_000) lines.removeFirst()
        lines.addLast(String.format(Locale.ROOT, "%8d ms  %s", (now() - origin) / 1_000_000, value))
    }

    fun export(role: Role, metrics: PlaybackMetrics): String = buildString {
        appendLine("SoundSync 1.1 diagnostics")
        appendLine("role=$role")
        appendLine("underruns=${metrics.underruns} estimated_gap_total_ms=${metrics.underrunEstimateMs} total_feed_delay_ms=${metrics.feedDelayMs}")
        appendLine("latest_selection_ms=${metrics.latestSelectionMs}")
        appendLine("Times are relative to the session start. Estimated gaps describe the audio buffer, not audible Bluetooth playback.")
        lines.forEach { appendLine(it) }
    }
}

