//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.extract.FileExtractor
import com.felipebz.zpa.atlas.writer.FileSlots
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

/** The ids an incremental run takes from the index it replaces. */
class StableIdsTest {
    @TempDir
    lateinit var temp: Path

    private val sources: Path by lazy { Files.createDirectory(temp.resolve("src")) }
    private val db get() = temp.resolve("atlas.db")

    private fun write(name: String, vararg statements: String) = sources.resolve("$name.prc").writeText(
        "create or replace procedure $name(p_id number) is\n  v_note crate.note%type;\nbegin\n  select note into v_note from crate where id = p_id;\n" +
            "  execute immediate 'select 1 from dual' into v_note;\n" + statements.joinToString("") { "  $it\n" } + "  no_such_routine(v_note);\nend;\n/\n"
    )

    private fun index(output: Path = db, incremental: Boolean = true, slots: FileSlots = FileSlots.DEFAULT) =
        Indexer(Instant::now, { _, extractor: FileExtractor -> listOf(extractor) }, null, slots)
            .index(IndexOptions(sources, output, compilationSchema = "SHOP", threads = 2), incremental = incremental)

    /** The rows of the files [names], with their ids and those they name. */
    private fun rowsOf(vararg names: String): Map<String, List<String>> {
        val files = names.joinToString(",", "(", ")") { "'$it.prc'" }
        val inFiles = "(SELECT id FROM source_file WHERE path IN $files)"
        return listOf("unit", "sql_statement", "occurrence", "column_place", "coverage_note").associateWith {
            Fixture.query(db, "SELECT * FROM $it WHERE file_id IN $inFiles ORDER BY id")
        } + mapOf(
            "source_file" to Fixture.query(db, "SELECT * FROM source_file WHERE path IN $files ORDER BY id"),
            "query_block" to Fixture.query(db, "SELECT * FROM query_block WHERE statement_id IN (SELECT id FROM sql_statement WHERE file_id IN $inFiles) ORDER BY id"),
            "source_line" to Fixture.query(db, "SELECT rowid, * FROM source_line WHERE file_id IN $inFiles ORDER BY rowid")
        )
    }

    private fun entities() = Fixture.query(db, "SELECT key, id FROM entity").associate { it.substringBefore('\t') to it.substringAfter('\t') }

    @Test
    fun `a file added between two others leaves the ids of their rows and of every entity as they were`() {
        for (name in listOf("bind", "load", "pack", "ship")) write(name)
        index()
        val rows = rowsOf("bind", "load", "pack", "ship")
        val entities = entities()
        assertThat(rows).allSatisfy { table, its -> assertThat(its).describedAs(table).isNotEmpty() }

        write("ledger", "bind(p_id);", "delete from pallet where id = p_id;")
        index()
        assertThat(rowsOf("bind", "load", "pack", "ship")).isEqualTo(rows)
        assertThat(entities()).containsAllEntriesOf(entities).hasSizeGreaterThan(entities.size)

        // One changed and one removed: the others stay, and what is gone leaves its ids.
        write("load", "null;")
        sources.resolve("bind.prc").deleteExisting()
        index()
        val left = rowsOf("pack", "ship")
        assertThat(left.getValue("occurrence")).isEqualTo(rows.getValue("occurrence").takeLast(left.getValue("occurrence").size))
        assertThat(entities().filterKeys { it in entities }).isEqualTo(entities.filterKeys { "BIND" !in it })
    }

    @Test
    fun `an index of another numbering, or one that cannot be read, is numbered anew`() {
        for (name in listOf("bind", "load")) write(name)
        index()
        val entities = entities()
        // As an index of a build that counted the rows of every file from 1.
        DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            connection.createStatement().use {
                it.executeUpdate("UPDATE unit SET id = (SELECT count(*) FROM unit u WHERE u.id <= unit.id)")
                it.executeUpdate("UPDATE entity SET id = id + 1000")
            }
        }
        index()
        assertThat(entities()).isEqualTo(entities)
        Files.writeString(db, "not an index")
        index()
        assertThat(entities()).isEqualTo(entities)
    }

    @Test
    fun `files with more rows than a block, between others with little room, keep every row right`() {
        val slots = FileSlots(block = 4, gap = 16)
        for (name in listOf("bind", "load", "pack")) write(name)
        index(slots = slots)
        assertSameContent("first")
        // Each file is of several blocks, more by its rows than by its lines, and comes just before the same one.
        for (number in 1..6) {
            write("load_$number", *Array(4 * number) { "update crate set note = v_note || p_id, id = p_id where id = $it and note = v_note;" })
            val before = Fixture.query(db, "SELECT o.id, o.written FROM occurrence o JOIN source_file f ON f.id = o.file_id WHERE f.path = 'bind.prc'")
            index(slots = slots)
            assertSameContent("file $number")
            assertThat(Fixture.query(db, "SELECT o.id, o.written FROM occurrence o JOIN source_file f ON f.id = o.file_id WHERE f.path = 'bind.prc'"))
                .describedAs("file $number").isEqualTo(before)
        }
        assertThat(Fixture.query(db, "SELECT max(n) FROM (SELECT count(*) AS n FROM occurrence GROUP BY file_id)").single().toInt()).isGreaterThan(100)
    }

    /** What the rows of the index say is what a full run's do, each in its file and in the same order. */
    private fun assertSameContent(step: String) {
        val full = temp.resolve("full.db")
        index(full, incremental = false)
        for (sql in listOf(
            Fixture.OCCURRENCES,
            "SELECT f.path, u.name, s.start_line, s.kind FROM sql_statement s JOIN unit u ON u.id = s.unit_id JOIN source_file f ON f.id = s.file_id AND f.id = u.file_id ORDER BY s.id",
            "SELECT f.path, s.start_line, b.start_line, b.role FROM query_block b JOIN sql_statement s ON s.id = b.statement_id JOIN source_file f ON f.id = s.file_id ORDER BY b.id",
            "SELECT f.path, c.key, p.start_line, p.target_written, s.kind FROM column_place p JOIN entity c ON c.id = p.column_id JOIN sql_statement s ON s.id = p.statement_id JOIN source_file f ON f.id = p.file_id ORDER BY p.id",
            "SELECT f.path, o.start_line, w.value FROM written_value w JOIN occurrence o ON o.id = w.occurrence_id JOIN source_file f ON f.id = o.file_id ORDER BY o.id",
            "SELECT f.path, l.line, l.text, e.key FROM source_line l JOIN source_file f ON f.id = l.file_id LEFT JOIN entity e ON e.id = l.entity_id ORDER BY l.rowid",
            "SELECT f.path, l.line FROM source_line l JOIN source_file f ON f.id = l.file_id WHERE source_line MATCH '\"update\"' ORDER BY l.rowid"
        )) assertThat(Fixture.query(db, sql)).describedAs("$step: $sql").isEqualTo(Fixture.query(full, sql))
    }
}
