//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.Fixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** Colors of whole texts: kept for the next requests, and bounded within one request. */
class SourceColorsTest {
    private val db: Path = SharedFixtureIndex.db

    /** Colors each line of a text as one span, and remembers the texts it was asked to color. */
    private class Colorer : CodeColorer {
        val texts = ArrayList<String>()

        override fun colors(text: String, ccflags: String?, databaseVersion: String?): List<List<Int>> {
            synchronized(texts) { texts += text }
            return text.lines().mapIndexed { i, line -> listOf(i + 1, 0, i + 1, line.length, 0) }
        }
    }

    private fun wholeText(path: String) = Files.readString(Fixture.sources.resolve(path))

    @Test
    fun `a whole text is colored once, then its kept colors answer every request`() {
        val colorer = Colorer()
        val index = AtlasIndex(db, Fixture.sources, colorer = colorer)
        val first = index.source("hr/pack_calls.pks", 2, 1, colors = true).result!!
        val again = index.source("hr/pack_calls.pks", 5, 0, colors = true).result!!
        val file = index.file("hr/pack_calls.pks", colors = true).result!!
        assertThat(colorer.texts).containsExactly(wholeText("hr/pack_calls.pks"))
        assertThat(first.colors).isEqualTo(first.lines.map { listOf(listOf(0, it.text.length, 0)) })
        assertThat(again.colors).isEqualTo(again.lines.map { listOf(listOf(0, it.text.length, 0)) })
        assertThat(file.colors).hasSize(file.lines.size)
    }

    @Test
    fun `past its budget a reader colors each line of another file alone, unless that file's colors are kept`() {
        val colorer = Colorer()
        val cache = ColorCache()
        DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            val kept = SourceReader(connection, Fixture.sources, null, cache)
            kept.lineColors(colorer, kept.served("hr/ty_shapes.typ"), mapOf(1 to "x"))
            colorer.texts.clear()

            val reader = SourceReader(connection, Fixture.sources, null, cache, wholeTextChars = 1)
            val calls = reader.served("hr/pack_calls.pks")!!
            reader.lineColors(colorer, calls, mapOf(2 to calls.lines[1]))
            val proc = reader.served("hr/proc_standalone.prc")!!
            val alone = reader.lineColors(colorer, proc, mapOf(3 to proc.lines[2]))
            reader.lineColors(colorer, reader.served("hr/ty_shapes.typ"), mapOf(1 to "x"))
            assertThat(colorer.texts).containsExactly(wholeText("hr/pack_calls.pks"), proc.lines[2])
            assertThat(alone).isEqualTo(mapOf(3 to listOf(listOf(0, proc.lines[2].length, 0))))
        }
    }

    @Test
    fun `the cache drops the least recently used texts past its size, and keeps no text bigger than half of it`() {
        val cache = ColorCache(maxInts = 12)
        val span = listOf(1, 0, 1, 4, 2)
        cache.put("a", listOf(span))
        cache.put("b", listOf(span))
        assertThat(cache["a"]).isEqualTo(listOf(span))
        cache.put("c", listOf(span))
        assertThat(cache["b"]).isNull()
        assertThat(cache["a"]).isEqualTo(listOf(span))
        assertThat(cache["c"]).isEqualTo(listOf(span))
        cache.put("d", listOf(span, span))
        assertThat(cache["d"]).isNull()
    }
}
