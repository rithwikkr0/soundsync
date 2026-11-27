package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.playback.RepeatMode
import com.rithwikkr0.soundsync.playback.nextIndex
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
) {
    private var hostQueue = emptyList<Song>()
    private var focus: String? = null
    private var urgent: String? = null
    private val localStatuses = mutableMapOf<String, LocalTrack>()
    private var repeat = RepeatMode.OFF
    private var shuffle = false
    private var window = emptyList<String>()
    private var lastPlaying: String? = null
    private var autoDelete = true
    private val offered = ConcurrentHashMap<String, Pair<Offer, File>>()
    private val offeredByPeer = ConcurrentHashMap<String, Set<String>>()
    private val peerStatuses = mutableMapOf<String, MutableMap<String, TransferStatus>>()
    private var sourceJob: Job? = null
    private var sourceCleanup: Job? = null
    private var guestQueue = emptyList<Song>()
    private var guestOffers = linkedMapOf<String, Offer>()
    private val downloaded = mutableMapOf<String, Pair<String, Song>>()
    private val failed = mutableSetOf<String>()
    private var downloadJob: Job? = null
    private var cacheCleanup: Job? = null
    private var guestStatus: TransferStatus? = null
    private var guestDownloadId: String? = null

    fun configure(delete: Boolean) { autoDelete = delete }

    fun update(queue: List<Song>, trackId: String?, shuffled: Boolean, mode: RepeatMode, requested: String? = null) {
        if (host() == null) return
        val active = trackId?.takeIf { id -> queue.any { it.id == id } } ?: queue.firstOrNull()?.id
        if (hostQueue == queue && focus == active && shuffle == shuffled && repeat == mode && urgent == requested) return
        urgent = requested
        hostQueue = queue
        focus = active
        shuffle = shuffled
        repeat = mode
        val standard = priority(queue, active, mode)
        window = (listOfNotNull(active, requested?.takeIf { target -> queue.any { it.id == target } }) + standard).distinct()
        sourceJob?.cancel()
        sourceCleanup?.cancel()
        offered.keys.retainAll(window.toSet())
        peerStatuses.values.forEach { it.keys.retainAll(window.toSet()) }
        host()?.links?.forEach { sendCatalog(it) }
        sourceJob = scope.launch {
            for (id in window) {
                if (offered.containsKey(id)) continue
                val song = hostQueue.firstOrNull { it.id == id } ?: continue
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
                host()?.links?.forEach { offer(it, result.first) }
                changed()
            }
            val retain = offered.values.map { it.first.hash }.toSet()
            sourceCleanup = scope.launch(kotlinx.coroutines.Dispatchers.IO) { storage.pruneSources(retain) }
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
        val file = offered.values.firstOrNull { it.first.hash == hash }?.second
        if (remote == null || hash !in offeredByPeer[id].orEmpty() || file?.isFile != true) {
            wire.output.writeBoolean(false)
            wire.output.flush()
            return
        }
        file.inputStream().buffered().use {
            wire.output.writeBoolean(true)
            wire.output.flush()
            TransferBytes.send(it, wire.output)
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
        return peers.isNotEmpty() && (offered[id] == null ||
            peers.any { peerStatuses[it.id]?.get(id)?.ready != true })
    }

    fun localSong(id: String) = downloaded[id]?.second

    fun localStates() = localStatuses.toMap()

    fun guestStatus(): TransferStatus? = guestStatus

    fun readCatalog(body: JSONObject) {
        val incoming = body.optJSONArray("queue") ?: return
        val order = body.optJSONArray("window") ?: return
        val rows = List(incoming.length().coerceAtMost(MAX_QUEUE)) { incoming.optJSONObject(it) }
            .mapNotNull { it?.let(::remoteSong) }.distinctBy { it.id }
        guestQueue = rows
        window = List(order.length().coerceAtMost(5)) { order.optString(it) }.filter { id -> rows.any { it.id == id } }
        focus = window.firstOrNull()
        shuffle = body.optBoolean("shuffled")
        repeat = RepeatMode.entries.find { it.name == body.optString("repeat") } ?: RepeatMode.OFF
        failed.clear()
        guestOffers.keys.retainAll(window.toSet())
        val next = window.firstOrNull { it !in downloaded }
        if (guestDownloadId != null && guestDownloadId != next &&
            window.indexOf(guestDownloadId) !in 0..window.indexOf(next)
        ) {
            localStatuses.remove(guestDownloadId)
            downloadJob?.cancel()
            downloadJob = null
            guestDownloadId = null
        }
        onGuestQueue(rows, shuffle, repeat)
    }

    fun receiveOffer(offer: Offer) {
        if (offer.song.id !in window) return
        guestOffers[offer.song.id] = offer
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
                val offer = window.firstNotNullOfOrNull { id ->
                    guestOffers[id]?.takeUnless { id in downloaded || id in failed }
                } ?: break
                val id = offer.song.id
                guestDownloadId = id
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

    fun guestPlaying(id: String) {
        if (id == lastPlaying) return
        val previous = lastPlaying
        lastPlaying = id
        if (!autoDelete) return
        val keepIds = window.toSet() + setOfNotNull(id, previous)
        val keepHashes = keepIds.mapNotNull { key ->
            downloaded[key]?.first
        }.toSet()
        downloaded.keys.retainAll(keepIds)
        localStatuses.keys.retainAll(keepIds)
        cacheCleanup?.cancel()
        cacheCleanup = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            delay(150)
            storage.prune(keepHashes)
        }
    }

    fun guestDisconnected() {
        downloadJob?.cancel()
        downloadJob = null
        guestDownloadId = null
        guestStatus = null
        failed.clear()
    }

    fun stop(clearingGuest: Boolean) {
        val oldSource = sourceJob
        val oldDownload = downloadJob
        oldSource?.cancel()
        oldDownload?.cancel()
        sourceJob = null
        downloadJob = null
        cacheCleanup?.cancel()
        sourceCleanup?.cancel()
        hostQueue = emptyList()
        guestQueue = emptyList()
        offerReset()
        val delete = clearingGuest && autoDelete
        scope.launch {
            oldSource?.join()
            oldDownload?.join()
            if (host() == null && guest() == null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    storage.pruneSources(emptySet())
                    if (delete) storage.prune(emptySet())
                }
            }
        }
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
        lastPlaying = null
        guestStatus = null
        guestDownloadId = null
        failed.clear()
    }

    private fun priority(queue: List<Song>, track: String?, repeat: RepeatMode): List<String> {
        val index = queue.indexOfFirst { it.id == track }
        if (index < 0) return emptyList()
        val next = nextIndex(index, queue.size, repeat, automatic = false)
        val following = next?.let { nextIndex(it, queue.size, repeat, automatic = false) }
        val previous = (index - 1).takeIf { it >= 0 } ?: queue.lastIndex.takeIf { repeat == RepeatMode.ALL }
        return listOfNotNull(index, next, following, previous).distinct().map { queue[it].id }
    }

    companion object { const val MAX_QUEUE = 80 }
}

