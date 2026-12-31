//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.index.ListFacts
import com.felipebz.zpa.atlas.model.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*

/** A file with more rows in a table than a block of ids holds. */
class LargeFileRowsTest {
    @TempDir
    lateinit var temp: Path

    private val span = SourceSpan(1, 0, 1, 4)

    private fun file(path: String, occurrences: Int): FileFacts {
        val key = "db:SHOP.${path.substringBefore('.').uppercase()}"
        return FileFacts(
            path, "", 4, "UTF-8", ParseStatus.OK, 0, "SHOP", listOf(UnitFact(UnitKind.PROCEDURE, path, key, span, "SHOP")), emptyList(),
            Collections.nCopies(occurrences, OccurrenceFact(0, key, null, span, path, key, setOf(Role.READ), Status.RESOLVED, Origin.STATIC, null)),
            listOf(EntityFact(key, EntityKind.PROCEDURE, "SHOP", path, null, path, false, 0)), emptyList(), emptyList()
        )
    }

    @Test
    fun `its rows go on into the free ids after its block, and the next file's come after them`() {
        val block = 1 shl 20
        val files = listOf(file("a.prc", 2), file("b.prc", block + 5), file("c.prc", 3))
        val db = temp.resolve("atlas.db")
        SourceTextIndex.start(db, files.map { it.path }, { "text" }).use { text ->
            AtlasWriter.writeAtomically(db, text) { writer ->
                writer.write(RunInfo("1", "1", "/src", "auto", null, "SHOP", startedAt = "", finishedAt = ""), ListFacts(files), emptyList(), emptyList(), emptyList(), { "text" })
            }
        }
        val gap = 1024L
        assertThat(
            Fixture.query(
                db, """SELECT f.path, count(*), min(o.id), max(o.id), count(DISTINCT u.name), min(u.id) FROM occurrence o
                       JOIN source_file f ON f.id = o.file_id JOIN unit u ON u.id = o.unit_id AND u.file_id = f.id GROUP BY f.id ORDER BY f.id"""
            )
        ).containsExactly(
            "a.prc\t2\t${gap * block + 1}\t${gap * block + 2}\t1\t${gap * block + 1}",
            "b.prc\t${block + 5}\t${2 * gap * block + 1}\t${2 * gap * block + block + 5}\t1\t${2 * gap * block + 1}",
            "c.prc\t3\t${3 * gap * block + 1}\t${3 * gap * block + 3}\t1\t${3 * gap * block + 1}"
        )
    }
}
