package com.rithwikkr0.soundsync.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import com.rithwikkr0.soundsync.data.Library
import com.rithwikkr0.soundsync.data.Song
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

internal data class Offer(val song: Song, val hash: String, val size: Long) {
    fun json(): JSONObject = song.remoteJson().put("hash", hash).put("size", size)

    companion object {
        private val format = Regex("[a-f0-9]{64}")

        fun fromJson(body: JSONObject): Offer? {
            val song = remoteSong(body) ?: return null
            val hash = body.optString("hash")
            val size = body.optLong("size")
            return if (format.matches(hash) && size in 1..TransferBytes.MAX_SIZE) Offer(song, hash, size) else null
        }
    }
}

internal fun Song.remoteJson(): JSONObject = JSONObject().put("id", id).put("title", title.take(320))
    .put("artist", artist.take(200)).put("album", album.take(200)).put("duration", durationMs)

internal fun remoteSong(body: JSONObject): Song? {
    val id = body.optString("id")
    if (id.isEmpty() || id.length > 2048) return null
    val title = body.optString("title").take(320)
    if (title.isBlank()) return null
    return Song(uri = "", title = title, artist = body.optString("artist").take(200),
        album = body.optString("album").take(200), durationMs = body.optLong("duration").coerceAtLeast(0),
        id = id)
}

internal class StorageLow : IOException("Insufficient storage for audio")

internal class TransferStore(private val context: Context) {
    val meter = TransferMeter()

    private companion object {
        val filesWorker = java.util.concurrent.Executors.newFixedThreadPool(2) { work ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                work.run()
            }, "SoundSync file worker").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
    private val received = File(context.filesDir, "session-audio")
    private val staged = File(context.cacheDir, "session-source")
    private val resolver = context.contentResolver
    private val known = ConcurrentHashMap<String, Record>()
    private val audioCache = ConcurrentHashMap<String, Stamp>()
    private val receiving = java.util.concurrent.atomic.AtomicReference<Socket?>()

    fun cancelDownload() { receiving.getAndSet(null)?.let { runCatching { it.close() } } }
    private data class Stamp(val size: Long, val modified: Long)
    private data class Record(val stamp: Stamp, val hash: String, val file: File?)

    init {
        received.mkdirs()
        staged.mkdirs()
    }

    suspend fun stage(song: Song): Pair<Offer, File> = withContext(filesWorker) {
        val fingerprint = fingerprint(song)
        val cached = known[song.uri]
        if (fingerprint != null && cached?.stamp == fingerprint && cached.file?.isFile == true) {
            return@withContext Offer(song, cached.hash, cached.file.length()) to cached.file
        }
        val coroutine = currentCoroutineContext()
        val temporary = File.createTempFile("source-", ".part", staged)
        try {
            val (hash, size) = open(song).buffered().use { input ->
                temporary.outputStream().buffered().use { output ->
                    checkSpace(staged, fingerprint?.size ?: song.size)
                    TransferBytes.digest(input, output) { coroutine.ensureActive() }
                }
            }
            if (size <= 0) throw IOException("Empty audio file")
            val complete = File(staged, "$hash.audio")
            if (complete.isFile && complete.length() == size) temporary.delete()
            else if (!temporary.renameTo(complete)) throw IOException("Cannot commit audio file")
            if (fingerprint != null) known[song.uri] = Record(fingerprint, hash, complete)
            Offer(song, hash, size) to complete
        } finally {
            temporary.delete()
        }
    }

    suspend fun find(offer: Offer): Song? = withContext(filesWorker) {
        val file = File(received, "${offer.hash}.audio")
        val coroutine = currentCoroutineContext()
        if (file.isFile && file.length() == offer.size) {
            val stamp = Stamp(file.length(), file.lastModified())
            val saved = audioCache[offer.hash]
            if (saved == stamp || file.inputStream().buffered().use { input ->
                    TransferBytes.digest(input) { coroutine.ensureActive() }.first == offer.hash
                }) {
                audioCache[offer.hash] = stamp
                return@withContext offer.song.copy(uri = file.toURI().toString())
            }
            file.delete()
        }
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        val local = runCatching {
            Library(context).songs(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
        }.getOrDefault(emptyList())
        for (song in local) {
            if (song.size != offer.size) continue
            coroutine.ensureActive()
            val stamp = fingerprint(song)
            val cached = known[song.uri]
            val hash = if (stamp != null && cached?.stamp == stamp) cached.hash else {
                val measured = try {
                    open(song).buffered().use { TransferBytes.digest(it) { coroutine.ensureActive() }.first }
                } catch (_: IOException) { continue }
                catch (_: SecurityException) { continue }
                if (stamp != null) known[song.uri] = Record(stamp, measured, null)
                measured
            }
            if (hash == offer.hash) return@withContext offer.song.copy(uri = song.uri, art = song.art)
        }
        null
    }

    suspend fun download(invite: Invite, peer: ControlLink, offer: Offer, progress: (Int) -> Unit): Song =
        withContext(filesWorker) {
            checkSpace(received, offer.size)
            val coroutine = currentCoroutineContext()
            val temp = File.createTempFile("receive-", ".part", received)
            try {
                val socket = Socket()
                meter.started()
                try {
                    receiving.set(socket)
                    coroutine.ensureActive()
                    socket.connect(InetSocketAddress(invite.address(), invite.port), 4_000)
                    socket.soTimeout = 15_000
                    val wire = Wire(socket)
                    wire.output.apply {
                        writeInt(ProtocolCodec.DATA)
                        writeUTF(peer.id)
                        writeUTF(peer.key)
                        writeUTF(offer.hash)
                        flush()
                    }
                    if (!wire.input.readBoolean()) throw IOException("The host no longer offers this song")
                    var previous = 0L
                    temp.outputStream().buffered().use { output ->
                        TransferBytes.receive(wire.input, output, offer.size, offer.hash) { count ->
                            coroutine.ensureActive()
                            meter.transferred(count - previous)
                            previous = count
                            progress((count * 100 / offer.size).toInt().coerceAtMost(99))
                        }
                    }
                } finally {
                    meter.finished()
                    receiving.compareAndSet(socket, null)
                    runCatching { socket.close() }
                }
                coroutine.ensureActive()
                val target = File(received, "${offer.hash}.audio")
                if (!temp.renameTo(target)) throw IOException("Cannot commit downloaded audio")
                audioCache[offer.hash] = Stamp(target.length(), target.lastModified())
                offer.song.copy(uri = target.toURI().toString())
            } finally {
                temp.delete()
            }
        }

    fun usage(): CacheUsage {
        val downloads = audioFiles(received)
        val sources = audioFiles(staged)
        return CacheUsage(downloads.sumOf(File::length), downloads.size, sources.sumOf(File::length), sources.size)
    }

    fun prune(keep: Set<String>): Map<String, Long> = deleteOutside(received, keep).also { removed ->
        removed.keys.forEach(audioCache::remove)
    }

    fun pruneSources(keep: Set<String>): Map<String, Long> = deleteOutside(staged, keep).also {
        known.entries.removeAll { it.value.file?.isFile == false }
    }

    private fun audioFiles(directory: File) = directory.listFiles()?.filter { it.extension == "audio" }.orEmpty()

    private fun deleteOutside(directory: File, keep: Set<String>): Map<String, Long> = buildMap {
        for (file in audioFiles(directory)) {
            val hash = file.nameWithoutExtension
            if (hash in keep) continue
            val size = file.length()
            if (file.delete()) put(hash, size)
        }
    }

    private fun fingerprint(song: Song): Stamp? {
        val uri = song.uri.toUri()
        return runCatching {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val sizeColumn = cursor.getColumnIndex("_size")
                val modifiedColumn = listOf("last_modified", "date_modified")
                    .map(cursor::getColumnIndex).firstOrNull { it >= 0 } ?: return@use null
                if (sizeColumn < 0) return@use null
                val size = cursor.getLong(sizeColumn)
                val modified = cursor.getLong(modifiedColumn)
                if (size > 0 && modified > 0) Stamp(size, modified) else null
            }
        }.getOrNull()
    }

    private fun open(song: Song) = resolver.openInputStream(song.uri.toUri())
        ?: throw IOException("The audio file is unavailable")

    // Use currently free bytes so prefetch does not evict other app caches.
    @android.annotation.SuppressLint("UsableSpace")
    private fun checkSpace(folder: File, size: Long) {
        if (size < 0 || folder.usableSpace - 16 * 1024 * 1024 < size) throw StorageLow()
    }
}

