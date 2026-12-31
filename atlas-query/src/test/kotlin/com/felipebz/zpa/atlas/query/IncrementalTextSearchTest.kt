//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What reads the lines of an index answers the same on one written by several incremental runs as on a full run's. */
class IncrementalTextSearchTest {
    @TempDir
    lateinit var temp: Path

    private val sources: Path by lazy { Files.createDirectory(temp.resolve("src")) }

    private fun write(name: String, vararg statements: String) {
        Files.writeString(
            sources.resolve("$name.prc"),
            "create or replace procedure $name is\nbegin\n  -- moves a crate\n" + statements.joinToString("") { "  $it\n" } + "  delete from crate where id = 1;\nend;\n/\n"
        )
    }

    private fun index(name: String, incremental: Boolean): AtlasIndex {
        val db = temp.resolve("$name.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 2), incremental = incremental)
        return AtlasIndex(db, sources)
    }

    /** Every page of a search, following `nextAfter`. */
    private fun AtlasIndex.pages(text: String, limit: Int, paths: PathFilter = PathFilter()): List<TextPage> =
        generateSequence(searchText(text, paths, limit = limit).result) { page ->
            page.nextAfter?.let { searchText(text, paths, after = it, limit = limit).result }
        }.toList()

    private fun List<TextPage>.withoutIds() = map { page -> page.copy(rows = page.rows.map { it.copy(id = 0) }, nextAfter = page.nextAfter?.let { 0 }) }

    /** The id of the first line of the file [name] that has the word every file has. */
    private fun AtlasIndex.idIn(name: String) = searchText("crate", PathFilter(path = "$name.prc")).result.rows.first().id

    private fun assertSameAnswers(step: String, incremental: AtlasIndex, full: AtlasIndex) {
        for (text in listOf("crate", "delete from", "procedure", "shelf", "end;")) for (limit in listOf(1, 4, 500)) {
            val pages = incremental.pages(text, limit)
            assertThat(pages.withoutIds()).describedAs("$step: $text by $limit").isEqualTo(full.pages(text, limit).withoutIds())
            assertThat(pages.flatMap { it.rows }.map { it.id }).describedAs("$step: ids of $text").isSorted().doesNotHaveDuplicates()
        }
        assertThat(incremental.pages("crate", 2, PathFilter(path = "m*.prc")).withoutIds())
            .describedAs(step).isEqualTo(full.pages("crate", 2, PathFilter(path = "m*.prc")).withoutIds())
        // The line of every occurrence, found by its file's place among the rowids.
        fun AtlasIndex.lines() = occurrenceLines(queryOccurrences(OccurrenceQuery(), limit = 500, summary = false).result.rows.map { it.id }).result.map { it.copy(id = 0) }
        val lines = incremental.lines()
        assertThat(lines).describedAs("$step: lines").isEqualTo(full.lines()).hasSizeGreaterThan(20)
        assertThat(lines.map { it.text }).describedAs("$step: lines").doesNotContainNull()
    }

    @Test
    fun `after files changed, added and removed, an incremental run's index answers as a full run's`() {
        for (name in listOf("b", "d", "f", "h", "m", "m2", "p", "r", "t", "v")) write(name)
        val first = index("incremental", true)
        assertSameAnswers("first run", first, index("full0", false))
        val place = first.idIn("r")

        val steps = listOf<Pair<String, () -> Unit>>(
            "a file gains lines" to { write("d", "null; -- shelf", "null;", "null;") },
            "a file between two others" to { write("e", "null; -- shelf") },
            "a file before the first and one after the last" to { write("a"); write("z", "null;") },
            "a file removed, another in its place" to { Files.delete(sources.resolve("f.prc")); write("g") },
            "a file loses lines, one is renamed" to { write("d"); Files.move(sources.resolve("m.prc"), sources.resolve("n.prc")) },
            "the first and the last removed" to { Files.delete(sources.resolve("a.prc")); Files.delete(sources.resolve("z.prc")) }
        )
        for ((number, step) in steps.withIndex()) {
            step.second()
            val incremental = index("incremental", true)
            assertSameAnswers(step.first, incremental, index("full${number + 1}", false))
            // The text index was updated, not built again: the lines of a file left as it was keep their ids.
            assertThat(incremental.idIn("r")).describedAs(step.first).isEqualTo(place)
        }
    }

    @Test
    fun `forty runs that each add a file after the previous one, before the same file, never build the text index again`() {
        for (name in listOf("a", "b", "purge", "r", "s", "t", "u", "v", "w")) write(name)
        val place = index("incremental", true).idIn("w")
        for (number in 1..40) {
            write("load_%04d".format(number), "null; -- shelf")
            // Built again, every file after the new one would have other ids: the last one keeps its own.
            assertThat(index("incremental", true).idIn("w")).describedAs("run $number").isEqualTo(place)
        }
        assertSameAnswers("after forty runs", AtlasIndex(temp.resolve("incremental.db"), sources), index("full", false))
    }
}
