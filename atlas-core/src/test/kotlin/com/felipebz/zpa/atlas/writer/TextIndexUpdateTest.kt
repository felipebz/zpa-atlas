//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.writer.SourceTextIndex.Origin
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.*
import kotlin.io.path.copyTo
import kotlin.io.path.name

/** The text index of a run made from the one an earlier run kept, on texts given as they are. */
class TextIndexUpdateTest {
    @TempDir
    lateinit var temp: Path

    private val db: Path get() = temp.resolve("atlas.db")
    private val kept: Path get() = SourceTextIndex.keptFor(db)

    private val texts = TreeMap(('b'..'k').associate { "$it.sql" to "-- file $it\nselect shelf\n  from $it;\n" })

    /** Makes the text index of [texts], and keeps it unless the run is [killed] before. */
    private fun run(killed: Boolean = false): SourceTextIndex {
        val index = SourceTextIndex.start(db, texts.keys.toList(), texts::getValue, keep = true)
        index.await()
        if (!killed) index.keep()
        return index
    }

    /** The rowid of the first line of each file, checked against the lines the kept index finds, in path order. */
    private fun firstRows(index: SourceTextIndex): Map<String, Long> {
        val rows = index.paths.indices.associate { index.paths[it] to index.firstRow(it) }
        val expected = index.paths.flatMap { path ->
            texts.getValue(path).lines().withIndex().filter { it.value.length >= 3 }.map { "${rows.getValue(path) + it.index}\t${it.value}" }
        }
        assertThat(Fixture.query(kept, "SELECT rowid, text FROM source_line ORDER BY rowid")).isEqualTo(expected)
        assertThat(Fixture.query(kept, "SELECT rowid, text FROM source_line WHERE source_line MATCH '\"shelf\"' ORDER BY rowid"))
            .isEqualTo(expected.filter { "shelf" in it })
        // FTS5 throws on an index that does not match its content.
        DriverManager.getConnection("jdbc:sqlite:$kept").use { connection ->
            connection.autoCommit = false
            connection.createStatement().use { it.execute("INSERT INTO source_line(source_line) VALUES ('integrity-check')") }
            connection.rollback()
        }
        return rows
    }

    private fun evenRow(index: Int) = FileSlots.DEFAULT.firstRow((index + 1) * FileSlots.DEFAULT.gap)

    private fun evenRows() = texts.keys.withIndex().associate { (index, path) -> path to evenRow(index) }

    @Test
    fun `a changed file's lines are replaced, and no other file's move`() {
        assertThat(run().origin).isEqualTo(Origin.BUILT)
        texts["c.sql"] = "-- longer now\n\nselect shelf, crate\n  from c;\n"
        val updated = run()
        assertThat(updated.origin).isEqualTo(Origin.UPDATED)
        assertThat(firstRows(updated)).isEqualTo(evenRows())
        assertThat(Fixture.query(kept, "SELECT count(*) FROM source_line WHERE source_line MATCH '\"file c\"'")).containsExactly("0")
        assertThat(run().origin).isEqualTo(Origin.KEPT)
    }

    @Test
    fun `new files share the gap between their neighbours, before the first and after the last too, and a removed one leaves its place`() {
        val before = firstRows(run())
        for (path in listOf("a.sql", "c1.sql", "c2.sql", "z.sql")) texts[path] = "select shelf from new;\n"
        texts.remove("f.sql")
        val updated = run()
        assertThat(updated.origin).isEqualTo(Origin.UPDATED)
        val after = firstRows(updated)
        assertThat(after.filterKeys { it in before }).isEqualTo(before - "f.sql")
        assertThat(after.values.toList()).isSorted()
        assertThat(after.getValue("c2.sql") - after.getValue("c1.sql")).isEqualTo(after.getValue("c1.sql") - after.getValue("c.sql"))
    }

    @Test
    fun `where new files do not fit, a few files around them move and no other`() {
        var before = firstRows(run())
        // Each new file comes just after b.sql, before the last one: it halves the gap.
        val moved = ('z' downTo 'c').map { letter ->
            texts["b$letter.sql"] = "select shelf from b$letter;\n"
            val index = run()
            assertThat(index.origin).describedAs("b$letter.sql").isEqualTo(Origin.UPDATED)
            val after = firstRows(index)
            before.count { (path, row) -> after[path] != row }.also { before = after }
        }
        assertThat(moved.take(10)).containsOnly(0)
        assertThat(moved.max()).isBetween(1, 6)
        assertThat(moved.count { it > 0 }).isLessThan(6)
        for (path in 'f'..'k') assertThat(before.getValue("$path.sql")).isEqualTo(evenRow(path - 'b'))
    }

    @Test
    fun `many new files at once move the files around them, before the first one too`() {
        for (path in 'l'..'z') texts["$path.sql"] = "null;\n"
        texts["zz.sql"] = "select shelf;\n".repeat(5000)
        val large = firstRows(run()).getValue("zz.sql")
        for (i in 1000..2100) {
            texts["a$i.sql"] = "select shelf;"
            texts["f$i.sql"] = "select shelf;"
        }
        val index = run()
        assertThat(index.origin).isEqualTo(Origin.UPDATED)
        assertThat(firstRows(index).getValue("zz.sql")).isEqualTo(large)
    }

    @Test
    fun `when making room moves most of the text, the index is built again`() {
        texts.clear()
        texts["a.sql"] = "select shelf from a;\n"
        texts["z.sql"] = "select shelf from z;\n".repeat(2000)
        run()
        // More files than the gap has slots, with fewer lines than z.sql, which has to move.
        for (i in 1000..2100) texts["b$i.sql"] = "select shelf;"
        val index = run()
        assertThat(index.origin).isEqualTo(Origin.BUILT)
        assertThat(firstRows(index).values.toList()).isSorted().doesNotHaveDuplicates()
    }

    @Test
    fun `a file that grows larger than a block goes on into the free slots after it`() {
        run()
        texts["c.sql"] = "\n".repeat(FileSlots.DEFAULT.block.toInt()) + "select shelf\n"
        val grown = run()
        assertThat(grown.origin).isEqualTo(Origin.UPDATED)
        assertThat(firstRows(grown)).isEqualTo(evenRows())

        // Left as it is, the large file does not stop an update, and a new file after it comes after its last line.
        texts["c1.sql"] = "select shelf from c1;\n"
        texts["d.sql"] = "select shelf from d;\n"
        val updated = run()
        assertThat(updated.origin).isEqualTo(Origin.UPDATED)
        val rows = firstRows(updated)
        assertThat(rows.getValue("c1.sql")).isGreaterThan(rows.getValue("c.sql") + FileSlots.DEFAULT.block + 1)
    }

    @Test
    fun `most of the text changed is built again`() {
        run()
        for (path in texts.keys.take(6)) texts[path] = "select shelf from changed;\nnull;\n"
        assertThat(run().origin).isEqualTo(Origin.BUILT)
    }

    @Test
    fun `a run killed during the update leaves a kept index the next run uses, or builds again`() {
        run()
        val bytes = Files.readAllBytes(kept)
        val manifest = Files.readString(SourceTextIndex.manifestFor(kept))
        texts["c.sql"] = "select shelf from changed;\n"

        // Killed before the update is moved into place: the kept pair is the one before.
        val killed = run(killed = true)
        assertThat(killed.origin).isEqualTo(Origin.UPDATED)
        assertThat(Files.readAllBytes(kept)).isEqualTo(bytes)
        assertThat(Files.readString(SourceTextIndex.manifestFor(kept))).isEqualTo(manifest)
        val next = run()
        assertThat(next.origin).isEqualTo(Origin.UPDATED)
        firstRows(next)

        // Killed between the two moves: the manifest names the file before.
        Files.writeString(SourceTextIndex.manifestFor(kept), manifest)
        texts["d.sql"] = "select shelf from changed too;\n"
        assertThat(run().origin).isEqualTo(Origin.BUILT)

        // Cut short while its manifest stays.
        val whole = kept.copyTo(temp.resolve("whole"))
        Files.write(kept, Files.readAllBytes(whole).copyOf((Files.size(whole) - 4096).toInt()))
        texts["e.sql"] = "select shelf from changed as well;\n"
        val built = run()
        assertThat(built.origin).isEqualTo(Origin.BUILT)
        firstRows(built)
        killed.close()
        assertThat(Files.list(temp).use { files -> files.filter { it.name.endsWith(".tmp") }.toList() }).isEmpty()
    }
}
