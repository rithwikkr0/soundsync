package com.rithwikkr0.soundsync.sync

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

internal class PlaybackDeadline : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val revision = AtomicLong()
    private val worker = Executors.newSingleThreadExecutor { action ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            action.run()
        }, "SoundSync playback clock").apply { isDaemon = true }
    }
    private var pending: Future<*>? = null

    fun submit(target: Long, start: () -> Unit) {
        cancel()
        val version = revision.get()
        pending = worker.submit {
            while (revision.get() == version && !Thread.currentThread().isInterrupted) {
                val remaining = target - SystemClock.elapsedRealtimeNanos()
                if (remaining <= 0L) {
                    main.post { if (revision.get() == version) start() }
                    break
                }
                if (remaining > 2 * MILLIS) LockSupport.parkNanos(remaining - 2 * MILLIS)
            }
        }
    }

    fun cancel() { revision.incrementAndGet(); pending?.cancel(true) }

    override fun close() { cancel(); worker.shutdownNow() }
}

