package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.playback.RepeatMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal data class TransferStatus(val percent: Int? = null, val issue: Int? = null) {
    val ready: Boolean get() = percent == 100 && issue == null
}

internal class GroupTransfer(
    private val scope: CoroutineScope,
    private val storage: TransferStore,
    private val host: () -> LanHost?,
    private val guest: () -> Pair<Invite, ControlLink>?,
    private val changed: () -> Unit,
    private val onGuestQueue: (List<Song>, Boolean, RepeatMode) -> Unit,
    private val report: (Int) -> Unit,
    private val log: (TransferEvent) -> Unit,
) {
    private var hostQueue = emptyList<Song>()
    private var focus: String? = null
    private var urgent: String? = null
    private val localStatuses = mutableMapOf<String, LocalTrack>()
    private var repeat = RepeatMode.OFF
    private var shuffle = false
    private var window = emptyList<String>()
    private val retention = TransferWindow()
    private data class TransferPacing(val playing: Boolean, val urgent: Set<String>)
    @Volatile private var pacing = TransferPacing(false, emptySet())
    private var audible = false
    private var remainingMs = 0L

    fun playbackProgress(playing: Boolean, remaining: Long) {
        audible = playing
        remainingMs = remaining
        refreshPacing()
    }

    fun transferSample(now: Long) = storage.meter.sample(now)

    private fun refreshPacing() {
        if (host() == null) return
        val next = window.firstOrNull { it != focus && it != urgent }
        pacing = TransferPacing(audible, setOfNotNull(focus, urgent, next.takeIf { remainingMs <= 20_000 }))
    }
    private val titles = mutableMapOf<String, String>()
    val previousPlaying get() = retention.previous
    private var autoDelete = true
    private val offered = ConcurrentHashMap<String, Pair<Offer, File>>()
    private val offeredByPeer = ConcurrentHashMap<String, Set<String>>()
    private val peerStatuses = mutableMapOf<String, MutableMap<String, TransferStatus>>()
    private var sourceJob: Job? = null
    private var sourceCleanup: Job? = null
    private var endingCleanup: Job? = null

    suspend fun awaitCleanup() { endingCleanup?.join() }
    private var guestQueue = emptyList<Song>()
    private var guestOffers = linkedMapOf<String, Offer>()
    private val downloaded = mutableMapOf<String, Pair<String, Song>>()
    private val failed = mutableSetOf<String>()
    private var downloadJob: Job? = null
    private var cacheCleanup: Job? = null
    private var guestStatus: TransferStatus? = null
    private var guestDownloadId: String? = null

    fun configure(delete: Boolean) { autoDelete = delete }

    fun update(queue: List<Song>, trackId: String?, shuffled: Boolean, mode: RepeatMode, requested: String? = null, force: Boolean = false) {
        if (host() == null) return
        val active = trackId?.takeIf { id -> queue.any { it.id == id } } ?: queue.firstOrNull()?.id
        if (!force && hostQueue == queue && focus == active && shuffle == shuffled && repeat == mode && urgent == requested) return
        urgent = requested
        hostQueue = queue
        focus = active
        shuffle = shuffled
        repeat = mode
        window = retention.downloadOrder(queue.map(Song::id), active, mode, requested)
        val protected = retention.retained(window)
        refreshPacing()
        sourceJob?.cancel()
        sourceCleanup?.cancel()
        offered.keys.retainAll(protected)
        peerStatuses.values.forEach { it.keys.retainAll(protected) }
        host()?.links?.forEach { sendCatalog(it) }
        sourceJob = scope.launch {
            for (id in window) {
                if (offered.containsKey(id)) continue
                val song = hostQueue.firstOrNull { it.id == id } ?: continue
                if (id != focus) log(TransferEvent(TransferEventKind.PREFETCH, song.title))
                val result = try {
                    storage.stage(song)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    if (id == focus) report(if (failure is StorageLow) R.string.storage_low else R.string.source_unreadable)
                    changed()
                    continue
                }
                offered[id] = result
                titles[result.first.hash] = song.title
                log(TransferEvent(TransferEventKind.READY, song.title, result.first.size))
                host()?.links?.forEach { offer(it, result.first) }
                changed()
            }
            if (autoDelete) {
                val retain = offered.values.map { it.first.hash }.toSet()
                sourceCleanup = scope.launch {
                    val removed = withContext(Dispatchers.IO) { storage.pruneSources(retain) }
                    recordDeleted(removed)
                }
            }
        }
        changed()
    }

    fun newPeer(peer: ControlLink) {
        peerStatuses.remove(peer.id)
        offeredByPeer.remove(peer.id)
        sendCatalog(peer)
    }

    fun peerLeft(peer: ControlLink) {
        peerStatuses.remove(peer.id)
        offeredByPeer.remove(peer.id)
    }

    private fun sendCatalog(peer: ControlLink) {
        val queue = JSONArray()
        hostQueue.forEach { queue.put(it.remoteJson()) }
        peer.send(Frame(MessageType.QUEUE_UPDATE, JSONObject().put("queue", queue)
            .put("window", JSONArray(window)).put("shuffled", shuffle).put("repeat", repeat.name)))
        offeredByPeer[peer.id] = emptySet()
        window.forEach { id -> offered[id]?.let { offer(peer, it.first) } }
    }

    private fun offer(peer: ControlLink, offer: Offer) {
        offeredByPeer.compute(peer.id) { _, hashes -> hashes.orEmpty() + offer.hash }
        peer.send(Frame(MessageType.TRACK_OFFER, offer.json()))
    }

    fun serve(wire: Wire) {
        val id = wire.input.readUTF()
        val key = wire.input.readUTF()
        val hash = wire.input.readUTF()
        val remote = host()?.authenticate(id, key)
        val entry = offered.values.firstOrNull { it.first.hash == hash }
        val file = entry?.second
        if (remote == null || hash !in offeredByPeer[id].orEmpty() || file?.isFile != true) {
            wire.output.writeBoolean(false)
            wire.output.flush()
            return
        }
        val thread = android.os.Process.myTid()
        val originalPriority = android.os.Process.getThreadPriority(thread)
        storage.meter.started()
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            file.inputStream().buffered().use {
                wire.output.writeBoolean(true)
                wire.output.flush()
                TransferBytes.send(it, wire.output) { bytes ->
                    storage.meter.transferred(bytes.toLong())
                    val policy = pacing
                    val priority = offered.values.any { item -> item.first.hash == hash && item.first.song.id in policy.urgent }
                    if (policy.playing && !priority) {
                        wire.output.flush()
                        Thread.sleep(bytes * 1_000L / (512 * 1024))
                    }
                }
            }
        } finally {
            storage.meter.finished()
            android.os.Process.setThreadPriority(originalPriority)
        }
    }

    fun hostStatus(peer: ControlLink, body: JSONObject) {
        val id = body.optString("id")
        val hash = body.optString("hash")
        val current = offered[id]?.first ?: return
        if (current.hash != hash || hash !in offeredByPeer[peer.id].orEmpty()) return
        val issue = when (body.optString("status")) {
            "storage" -> R.string.storage_low
            "failed" -> R.string.transfer_failed
            else -> null
        }
        val percent = body.optInt("percent", -1).takeIf { it in 0..100 }
        peerStatuses.getOrPut(peer.id) { mutableMapOf() }[id] = TransferStatus(percent, issue)
        changed()
    }

    fun statusFor(peer: String): TransferStatus? = focus?.let { peerStatuses[peer]?.get(it) }

    fun hasPending(id: String): Boolean {
        val peers = host()?.links.orEmpty()
        return offered[id] == null || peers.any { peerStatuses[it.id]?.get(id)?.ready != true }
    }

    fun hostSong(song: Song): Song = offered[song.id]?.second?.let { song.copy(uri = it.toURI().toString()) } ?: song

    fun localSong(id: String) = downloaded[id]?.second

    fun localStates() = localStatuses.toMap()

    fun guestStatus(): TransferStatus? = guestStatus

    fun readCatalog(body: JSONObject) {
        val incoming = body.optJSONArray("queue") ?: return
        val order = body.optJSONArray("window") ?: return
        val rows = List(incoming.length().coerceAtMost(MAX_QUEUE)) { incoming.optJSONObject(it) }
            .mapNotNull { it?.let(::remoteSong) }.distinctBy { it.id }
        guestQueue = rows
        window = List(order.length().coerceAtMost(6)) { order.optString(it) }.filter { id -> rows.any { it.id == id } }
        focus = window.firstOrNull()
        shuffle = body.optBoolean("shuffled")
        repeat = RepeatMode.entries.find { it.name == body.optString("repeat") } ?: RepeatMode.OFF
        failed.clear()
        guestOffers.keys.retainAll(retention.retained(window))
        val next = window.firstOrNull { it !in downloaded }
        if (guestDownloadId != null && guestDownloadId != next &&
            window.indexOf(guestDownloadId) !in 0..window.indexOf(next)
        ) {
            localStatuses.remove(guestDownloadId)
            downloadJob?.cancel()
            storage.cancelDownload()
            downloadJob = null
            guestDownloadId = null
        }
        onGuestQueue(rows, shuffle, repeat)
        pruneGuest()
    }

    fun receiveOffer(offer: Offer) {
        if (offer.song.id !in window) return
        guestOffers[offer.song.id] = offer
        titles[offer.hash] = offer.song.title
        if (downloaded[offer.song.id]?.first != offer.hash) downloaded.remove(offer.song.id)
        failed.remove(offer.song.id)
        if (downloaded.containsKey(offer.song.id)) {
            sendStatus(offer, 100, "ready")
        } else startDownload()
    }

    private fun startDownload() {
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            while (true) {
                val (invite, link) = guest() ?: break
                val wanted = window.firstOrNull { it !in downloaded && it !in failed } ?: break
                val offer = guestOffers[wanted] ?: break
                val id = offer.song.id
                guestDownloadId = id
                if (id != focus) log(TransferEvent(TransferEventKind.PREFETCH, offer.song.title))
                try {
                    var lastPercent = -10
                    sendStatus(offer, 0, "progress")
                    val song = storage.find(offer) ?: downloadWithRetry(invite, link, offer) { percent ->
                        if (percent >= lastPercent + 5) {
                            lastPercent = percent
                            scope.launch { if (guest()?.second === link) sendStatus(offer, percent, "progress") }
                        }
                    }
                    if (guest()?.second !== link) break
                    downloaded[id] = offer.hash to song
                    log(TransferEvent(TransferEventKind.READY, offer.song.title, offer.size))
                    sendStatus(offer, 100, "ready")
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    if (error is IOException && error !is StorageLow && !link.live) break
                    if (error !is StorageLow) android.util.Log.w("SoundSyncTransfer", "Could not verify received audio", error)
                    failed.add(id)
                    sendStatus(offer, null, if (error is StorageLow) "storage" else "failed")
                } finally { if (guestDownloadId == id) guestDownloadId = null }
            }
        }
    }

    private suspend fun downloadWithRetry(
        invite: Invite, link: ControlLink, offer: Offer, progress: (Int) -> Unit,
    ): Song {
        repeat(2) { attempt ->
            try {
                return storage.download(invite, link, offer, progress)
            } catch (error: IOException) {
                if (error is StorageLow || !link.live) throw error
                delay(300L * (attempt + 1))
            }
        }
        return storage.download(invite, link, offer, progress)
    }

    private fun sendStatus(offer: Offer, percent: Int?, mode: String) {
        val link = guest()?.second ?: return
        localStatuses[offer.song.id] = LocalTrack(percent, mode == "ready", mode == "failed" || mode == "storage")
        if (offer.song.id == focus) {
            val issue = when (mode) {
                "storage" -> R.string.storage_low
                "failed" -> R.string.transfer_failed
                else -> null
            }
            guestStatus = TransferStatus(percent, issue)
        }
        link.send(Frame(MessageType.TRACK_READY, JSONObject().put("id", offer.song.id).put("hash", offer.hash)
            .put("percent", percent).put("status", mode)))
        changed()
    }

    fun playing(id: String) {
        if (!retention.started(id)) return
        if (host() != null) update(hostQueue, focus, shuffle, repeat, urgent, force = true)
        else pruneGuest()
    }

    private fun pruneGuest() {
        if (!autoDelete || retention.current == null) return
        val keepIds = retention.retained(window)
        val keepHashes = keepIds.flatMap { id -> listOfNotNull(downloaded[id]?.first, guestOffers[id]?.hash) }.toSet()
        downloaded.keys.retainAll(keepIds)
        localStatuses.keys.retainAll(keepIds)
        cacheCleanup?.cancel()
        cacheCleanup = scope.launch {
            delay(150)
            val removed = withContext(Dispatchers.IO) { storage.prune(keepHashes) }
            recordDeleted(removed)
            changed()
        }
    }

    private fun recordDeleted(removed: Map<String, Long>, names: Map<String, String> = titles) {
        removed.forEach { (hash, bytes) -> log(TransferEvent(TransferEventKind.DELETE, names[hash] ?: hash.take(8), bytes)) }
    }

    fun guestDisconnected() {
        downloadJob?.cancel()
        storage.cancelDownload()
        downloadJob = null
        guestDownloadId = null
        guestStatus = null
        failed.clear()
    }

    fun stop() {
        val oldSource = sourceJob
        val oldDownload = downloadJob
        oldSource?.cancel()
        oldDownload?.cancel()
        storage.cancelDownload()
        sourceJob = null
        downloadJob = null
        cacheCleanup?.cancel()
        sourceCleanup?.cancel()
        hostQueue = emptyList()
        guestQueue = emptyList()
        val names = titles.toMap()
        offerReset()
        val delete = autoDelete
        endingCleanup = if (delete) scope.launch {
            oldSource?.join()
            oldDownload?.join()
            if (host() == null && guest() == null) {
                val removed = withContext(Dispatchers.IO) {
                    listOf(storage.pruneSources(emptySet()), storage.prune(emptySet()))
                }
                removed.forEach { recordDeleted(it, names) }
            }
        } else null
    }

    private fun offerReset() {
        offered.clear()
        offeredByPeer.clear()
        peerStatuses.clear()
        guestOffers.clear()
        downloaded.clear()
        window = emptyList()
        localStatuses.clear()
        urgent = null
        focus = null
        retention.clear()
        titles.clear()
        audible = false
        pacing = TransferPacing(false, emptySet())
        guestStatus = null
        guestDownloadId = null
        failed.clear()
    }

    companion object { const val MAX_QUEUE = 80 }
}

