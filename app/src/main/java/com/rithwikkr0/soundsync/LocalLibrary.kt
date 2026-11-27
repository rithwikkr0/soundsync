package com.rithwikkr0.soundsync

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject

data class Song(val uri: String, val title: String, val durationMs: Long) {
    fun mediaItem(): MediaItem = MediaItem.Builder().setMediaId(uri).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build()
}

class LocalLibrary(private val context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    fun load(): List<Song> {
        val rows = JSONArray(prefs.getString("songs", "[]"))
        return List(rows.length()) { i ->
            rows.getJSONObject(i).let { Song(it.getString("uri"), it.getString("title"), it.optLong("ms")) }
        }
    }

    @Synchronized fun save(songs: List<Song>) {
        val rows = JSONArray()
        songs.forEach { rows.put(JSONObject().put("uri", it.uri).put("title", it.title).put("ms", it.durationMs)) }
        prefs.edit().putString("songs", rows.toString()).apply()
    }

    fun import(uri: Uri): Song {
        val resolver = context.contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "Audio track"
        val metadata = MediaMetadataRetriever()
        return try {
            metadata.setDataSource(context, uri)
            val title = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val ms = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            Song(uri.toString(), title?.takeIf { it.isNotBlank() } ?: filename, ms?.toLongOrNull() ?: 0)
        } finally { metadata.release() }
    }
}
