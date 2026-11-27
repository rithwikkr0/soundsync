package com.rithwikkr0.soundsync.data

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.rithwikkr0.soundsync.R
import kotlinx.coroutines.channels.awaitClose
import org.json.JSONArray
import org.json.JSONObject

data class Song(
    val uri: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0,
    val art: String? = null,
    val added: Long = 0,
    val size: Long = 0,
    val modified: Long = 0,
    val id: String = java.util.UUID.nameUUIDFromBytes(uri.toByteArray(Charsets.UTF_8)).toString(),
) {
    fun mediaItem(): MediaItem = MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setAlbumTitle(album).setArtworkUri(art?.toUri()).build()).build()

    fun json(): JSONObject = JSONObject().put("uri", uri).put("title", title)
        .put("artist", artist).put("album", album).put("ms", durationMs).put("art", art)
        .put("added", added).put("size", size).put("modified", modified)

    companion object {
        fun fromJson(row: JSONObject) = Song(
            row.getString("uri"), row.getString("title"), row.optString("artist"),
            row.optString("album"), row.optLong("ms"), row.optString("art").ifBlank { null },
            row.optLong("added"), row.optLong("size"), row.optLong("modified"),
        )
    }
}

class Library(private val context: Context) {
    private val resolver = context.contentResolver
    private val imports = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    internal fun changes() = kotlinx.coroutines.flow.callbackFlow {
        val observer = object : android.database.ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        val registered = runCatching {
            resolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        }.isSuccess
        imports.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose {
            imports.unregisterOnSharedPreferenceChangeListener(listener)
            if (registered) resolver.unregisterContentObserver(observer)
        }
    }

    fun songs(mediaAllowed: Boolean): List<Song> {
        val saved = JSONArray(imports.getString("songs", "[]"))
        val imported = List(saved.length()) { Song.fromJson(saved.getJSONObject(it)) }
        return if (mediaAllowed) (mediaStore() + imported).distinctBy { it.uri } else imported
    }

    fun import(uris: List<Uri>): Int {
        val valid = uris.mapNotNull { uri -> runCatching { readDocument(uri) }.getOrNull() }
        val rows = JSONArray()
        (valid + songs(false)).distinctBy { it.uri }.forEach { rows.put(it.json()) }
        imports.edit { putString("songs", rows.toString()) }
        return uris.size - valid.size
    }

    private fun mediaStore(): List<Song> {
        val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = arrayOf("_id", "title", "artist", "album", "duration", "album_id",
            "date_added", "_size", "date_modified")
        return resolver.query(audio, cols, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val album = cursor.getLong(5)
                    val albumUri = if (Build.VERSION.SDK_INT >= 29 && album > 0) {
                        ContentUris.withAppendedId(
                            MediaStore.Audio.Albums.getContentUri(MediaStore.VOLUME_EXTERNAL), album
                        ).toString()
                    } else null
                    add(Song(
                        ContentUris.withAppendedId(audio, cursor.getLong(0)).toString(),
                        cursor.getString(1).orEmpty().ifBlank { context.getString(R.string.unknown_track) },
                        cursor.getString(2).orEmpty().takeUnless { it == "<unknown>" }.orEmpty(),
                        cursor.getString(3).orEmpty().takeUnless { it == "<unknown>" }.orEmpty(),
                        cursor.getLong(4), albumUri, cursor.getLong(6), cursor.getLong(7),
                        cursor.getLong(8),
                    ))
                }
            }
        }.orEmpty()
    }

    private fun readDocument(uri: Uri): Song {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val (name, size) = resolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
        )?.use {
            if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null
        } ?: (context.getString(R.string.unknown_track) to 0L)
        val metadata = MediaMetadataRetriever()
        return try {
            metadata.setDataSource(context, uri)
            val art = metadata.embeddedPicture?.takeIf { it.size <= 4_000_000 }?.let { image ->
                val folder = java.io.File(context.cacheDir, "artwork").apply { mkdirs() }
                java.io.File(folder, java.util.UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString())
                    .apply { writeBytes(image) }.toURI().toString()
            }
            Song(uri.toString(),
                metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: name,
                metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
                art, System.currentTimeMillis() / 1000, size)
        } finally {
            metadata.release()
        }
    }
}

