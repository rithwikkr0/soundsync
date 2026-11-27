package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.data.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class SongAction { PLAY, NEXT, ADD }

data class LocalTrack(val percent: Int? = null, val ready: Boolean = false, val failed: Boolean = false)

internal object CatalogWire {
    private const val PAGE_SIZE = 200
    private const val MAX_PAGE_BYTES = 1_200_000

    fun pages(snapshot: List<Song>, revision: Long, base: Long? = null, removed: List<String> = emptyList()): List<Frame> {
        val rows = snapshot.map { it.remoteJson().put("size", it.size.coerceAtLeast(0)) } +
            removed.map { JSONObject().put("remove", it) }
        val chunks = rows.chunked(PAGE_SIZE).ifEmpty { listOf(emptyList()) }
        val type = if (base == null) MessageType.CATALOG_PAGE else MessageType.CATALOG_DELTA
        return chunks.mapIndexed { index, chunk ->
            val sink = ByteArrayOutputStream()
            GZIPOutputStream(sink).use { it.write(JSONArray(chunk).toString().toByteArray(Charsets.UTF_8)) }
            Frame(type, JSONObject().put("revision", revision).put("base", base)
                .put("page", index).put("last", index == chunks.lastIndex)
                .put("gzip", Base64.getEncoder().encodeToString(sink.toByteArray())))
        }
    }

    fun rows(body: JSONObject): JSONArray {
        val compressed = Base64.getDecoder().decode(body.getString("gzip"))
        val bytes = GZIPInputStream(ByteArrayInputStream(compressed)).use { input ->
            val sink = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(sink.size() + count <= MAX_PAGE_BYTES) { "Catalog page exceeds limit" }
                sink.write(buffer, 0, count)
            }
            sink.toByteArray()
        }
        return JSONArray(bytes.toString(Charsets.UTF_8)).also { require(it.length() <= PAGE_SIZE) }
    }
}

internal class CatalogReader {
    private var revision = -1L
    private var incoming = -1L
    private var page = 0
    private var items = linkedMapOf<String, Song>()
    private var draft = linkedMapOf<String, Song>()

    fun accept(frame: Frame, rows: JSONArray): List<Song>? {
        val body = frame.body
        val next = body.getLong("revision")
        val index = body.getInt("page")
        if (next <= revision || index < 0) return null
        if (index == 0) {
            val delta = frame.type == MessageType.CATALOG_DELTA
            if (delta && body.optLong("base", -2) != revision) return null
            draft = if (delta) LinkedHashMap(items) else linkedMapOf()
            incoming = next
            page = 0
        }
        if (incoming != next || index != page) return null
        repeat(rows.length()) {
            val row = rows.getJSONObject(it)
            val removed = row.optString("remove").takeIf(String::isNotBlank)
            if (removed != null) draft.remove(removed)
            else remoteSong(row)?.let { song ->
                draft[song.id] = song.copy(size = row.optLong("size").coerceAtLeast(0))
            }
        }
        page++
        if (!body.optBoolean("last")) return null
        items = draft
        revision = next
        return items.values.toList()
    }
}

internal class HostCatalog(private val scope: CoroutineScope) {
    private class Delivery(var revision: Long = -1, var job: Job? = null)
    private val peers = mutableMapOf<ControlLink, Delivery>()
    private var songs = emptyMap<String, Song>()
    private var revision = 0L
    private var ready = false

    fun get(id: String) = songs[id]

    fun update(values: List<Song>) {
        val next = values.associateBy(Song::id)
        if (ready && next == songs) return
        val base = revision
        val changed = next.values.filter { songs[it.id] != it }
        val removed = (songs.keys - next.keys).toList()
        songs = next
        revision++
        ready = true
        peers.forEach { (peer, delivery) -> send(peer, delivery, base, changed, removed) }
    }

    fun attach(peer: ControlLink) {
        val delivery = Delivery()
        peers[peer] = delivery
        if (ready) send(peer, delivery)
    }

    fun detach(peer: ControlLink) { peers.remove(peer)?.job?.cancel() }

    fun clear() {
        peers.values.forEach { it.job?.cancel() }
        peers.clear()
        ready = false
        songs = emptyMap()
    }

    private fun send(
        peer: ControlLink, delivery: Delivery, base: Long? = null,
        changed: List<Song> = emptyList(), removed: List<String> = emptyList(),
    ) {
        val next = revision
        val useDelta = base != null && delivery.revision == base && delivery.job?.isActive != true
        val data = if (useDelta) changed else songs.values.toList()
        delivery.job?.cancel()
        delivery.job = scope.launch {
            val frames = withContext(Dispatchers.Default) {
                CatalogWire.pages(data, next, if (useDelta) base else null, if (useDelta) removed else emptyList())
            }
            for (frame in frames) if (!peer.sendCatalog(frame)) return@launch
            delivery.revision = next
        }
    }
}

