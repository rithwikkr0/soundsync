package com.rithwikkr0.soundsync.session

import com.rithwikkr0.soundsync.data.Song
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    @Test fun sendsCompressedMetadataInOrderedPagesAndAppliesDelta() {
        val songs = List(420) { Song("private/location/$it", "Song $it", "Artist", "Album", 44L, size = 8_000_000) }
        val full = CatalogWire.pages(songs, 1)
        assertEquals(3, full.size)
        val reader = CatalogReader()
        for (frame in full.dropLast(1)) assertNull(reader.accept(frame, CatalogWire.rows(frame.body)))
        val result = reader.accept(full.last(), CatalogWire.rows(full.last().body))!!
        assertEquals(songs.map(Song::id), result.map(Song::id))
        assertEquals(8_000_000L, result.last().size)
        assertTrue(result.all { it.uri.isEmpty() })
        val revised = songs[1].copy(title = "Renamed")
        val delta = CatalogWire.pages(listOf(revised), 2, 1, listOf(songs.first().id)).single()
        val changed = reader.accept(delta, CatalogWire.rows(delta.body))!!
        assertEquals(419, changed.size)
        assertEquals("Renamed", changed.first().title)
    }
}

