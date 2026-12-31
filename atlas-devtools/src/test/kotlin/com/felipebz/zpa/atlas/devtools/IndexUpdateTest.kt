//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.devtools

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.index.PhaseTimes
import com.felipebz.zpa.atlas.index.RunProgress
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.io.path.copyTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** An incremental run writes to the index it replaces only what differs, and the index is a full run's. */
class IndexUpdateTest {
    @TempDir
    lateinit var temp: Path

    private val sources: Path by lazy {
        Files.createDirectory(temp.resolve("src")).also {
            it.resolve("crate.sql").writeText("create table crate (id number, note varchar2(40), code varchar2(10));\n")
        }
    }
    private val db: Path by lazy { Files.createDirectory(temp.resolve("index")).resolve("atlas.db") }
    private val full get() = temp.resolve("full.db")
    private var dictionary = AtlasDictionary.NONE

    private fun options(output: Path) =
        IndexOptions(sources, output, compilationSchema = if (dictionary === AtlasDictionary.NONE) "SHOP" else "HR", dictionary = dictionary, threads = 2)

    private fun write(name: String, text: String) = sources.resolve(name).writeText(text)

    /** An incremental run into [output]: what it says of the index it wrote. */
    private fun run(output: Path = db, progress: RunProgress? = null): String {
        val phases = PhaseTimes()
        Indexer(progress = progress).index(options(output), phases, incremental = true)
        return phases.notes.singleOrNull { it.startsWith("Index: ") }.orEmpty()
    }

    private fun assertSameAsFull(step: String, index: Path = db) {
        Indexer().index(options(full))
        assertThat(differences(index, full)).describedAs(step).isEmpty()
    }

    private fun differences(first: Path, second: Path) = SameRows.compare(first, second).lines.filterNot { ": same (" in it || ": compared as " in it }

    /** Runs again, checks that the index was updated, and that it is a full run's. */
    private fun update(step: String): String = run().also {
        assertThat(it).describedAs(step).startsWith("Index: updated")
        assertSameAsFull(step)
    }

    private fun caller(name: String, call: String) = write("$name.prc", "create or replace procedure $name is\nbegin\n  $call\nend;\n/\n")

    @Test
    fun `an entity goes with its last mention, and comes back with a new one`() {
        caller("load", "delete from crate where id = 1;")
        caller("ship", "delete from pallet where id = 1;\n  delete from pallet where weight = 2;")
        assertThat(run()).startsWith("Index: written whole")
        fun pallets() = Fixture.query(db, "SELECT key FROM entity WHERE key LIKE '%PALLET%' ORDER BY key")
        val keys = pallets()
        assertThat(keys).contains("db:SHOP.PALLET", "db:SHOP.PALLET.WEIGHT")

        caller("ship", "delete from pallet where id = 1;")
        update("the last mention of a column goes")
        assertThat(pallets()).isEqualTo(keys - "db:SHOP.PALLET.WEIGHT")
        caller("ship", "null;")
        update("the last mention of its table goes")
        assertThat(pallets()).isEmpty()
        assertThat(Fixture.query(db, "SELECT count(*) FROM relation WHERE from_id NOT IN (SELECT id FROM entity) OR to_id NOT IN (SELECT id FROM entity)")).containsExactly("0")
        caller("load", "delete from pallet where weight = 1;")
        update("they come back from another file")
        assertThat(pallets()).contains("db:SHOP.PALLET.WEIGHT")
    }

    @Test
    fun `a row of a file left as it was follows the file it depends on`() {
        dictionary = Fixture.dictionary
        write("print_note.prc", "create or replace procedure print_note(p_text varchar2) is\n  l_text varchar2(10);\nbegin\n  l_text := p_text;\nend;\n/\n")
        val caller = "create or replace procedure ship is\nbegin\n  for c in (select company_name from company) loop\n    print_note(c.company_name);\n  end loop;\nend;\n/\n"
        write("ship.prc", caller)
        run()
        val callLine = "SELECT DISTINCT p.call_line FROM column_place p JOIN source_file f ON f.id = p.file_id WHERE f.path = 'print_note.prc' AND p.call_line IS NOT NULL"
        assertThat(Fixture.query(db, callLine)).containsExactly("4")

        write("ship.prc", caller.replace("begin\n", "begin\n  null;\n\n"))
        assertThat(update("the call moves down")).contains("2 of 3 files written again")
        assertThat(Fixture.query(db, callLine)).containsExactly("6")
        write("ship.prc", caller.replace("print_note(c.company_name);", "null;"))
        assertThat(update("the call goes")).contains("2 of 3 files written again")
        assertThat(Fixture.query(db, callLine)).isEmpty()

    }

    @Test
    fun `a file added where no slot is free moves a few files around it`() {
        for (name in listOf("bind", "load", "pack", "ship")) caller(name, "delete from crate where id = 1;")
        run()
        fun slots() = Fixture.query(db, "SELECT path, id FROM source_file WHERE path NOT LIKE 'bind\\_%' ESCAPE '\\'")
        var before = slots()
        // Each comes right after bind.prc, before the last one: it halves the gap.
        val moving = ('z' downTo 'k').count { letter ->
            caller("bind_$letter", "bind;")
            val said = run()
            assertThat(said).describedAs("bind_$letter").startsWith("Index: updated")
            if (" 1 of " !in said) assertSameAsFull("bind_$letter")
            slots().let { now -> (now != before || " 1 of " !in said).also { before = now } }
        }
        assertThat(moving).isPositive()
        assertSameAsFull("at the end")
    }

    @Test
    fun `files changed, renamed and removed at once, and a comment that moves no row but the lines`() {
        for (name in listOf("bind", "load", "pack", "ship")) caller(name, "delete from crate where id = 1;")
        run()
        caller("load", "bind;")
        Files.move(sources.resolve("pack.prc"), sources.resolve("a_pack.prc"))
        sources.resolve("ship.prc").deleteExisting()
        assertThat(update("several at once")).contains("2 of 4 files written again and 2 removed")
        write("load.prc", sources.resolve("load.prc").readText() + "-- shelf\n")
        assertThat(update("a comment at the end")).contains("1 of 4 files written again")
        assertThat(Fixture.query(db, "SELECT count(*) FROM source_line WHERE source_line MATCH '\"shelf\"'")).containsExactly("1")
        DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            connection.createStatement().use {
                it.execute("INSERT INTO source_line(source_line) VALUES ('integrity-check')")
                it.executeQuery("PRAGMA integrity_check").use { rows -> assertThat(rows.getString(1)).isEqualTo("ok") }
            }
        }
    }

    @Test
    fun `a run killed at any step leaves an index that is whole, and that the next run updates`() {
        for (name in listOf("bind", "load", "pack")) caller(name, "delete from crate where id = 1;")
        run()
        val before = db.copyTo(temp.resolve("before.db"))
        caller("load", "bind;\n  delete from pallet where id = 1;")
        caller("mix", "load;")
        sources.resolve("pack.prc").deleteExisting()
        Indexer().index(options(full))

        // What a run killed as it says each line leaves in the folder.
        val killed = ArrayList<Pair<String, Path>>()
        val lines = object : PrintStream(OutputStream.nullOutputStream()) {
            override fun println(line: String) = synchronized(killed) {
                val folder = Files.createDirectory(temp.resolve("killed${killed.size}"))
                Files.list(db.parent).use { files -> files.toList() }.forEach {
                    try {
                        it.copyTo(folder.resolve(it.name))
                    } catch (_: NoSuchFileException) {
                        // A temporary file that went meanwhile.
                    }
                }
                killed += line to folder.resolve(db.name)
            }
        }
        val said = RunProgress(lines).use { run(progress = it) }
        assertThat(said).startsWith("Index: updated")
        assertThat(killed.map { it.first.substringBefore(']') + "]" })
            .contains("[write: compare]", "[write: copy]", "[write: entities]", "[write: rows]", "[write: commit]", "[keep]")

        var old = 0
        for ((line, index) in killed) {
            if (differences(index, before).isEmpty()) old++ else assertThat(differences(index, full)).describedAs("left at $line").isEmpty()
            // A run that ended writing the index may have left the caches of the one before.
            run(index)
            assertThat(differences(index, full)).describedAs("after $line").isEmpty()
        }
        assertThat(old).isBetween(1, killed.size - 1)
    }

    @Test
    fun `an index with too much changed, or of other tables, is written whole`() {
        for (name in listOf("bind", "load")) write("$name.prc", "create or replace procedure $name is\nbegin\n${"  -- shelf\n".repeat(110_000)}  null;\nend;\n/\n")
        run()
        write("load.prc", "\n" + sources.resolve("load.prc").readText())
        assertThat(run()).contains("% of the rows are other than before")
        assertSameAsFull("half of the rows")

        DriverManager.getConnection("jdbc:sqlite:$db").use { connection -> connection.createStatement().use { it.execute("DROP INDEX entity_parent") } }
        caller("ship", "bind;")
        assertThat(run()).contains("there is none it can update")
        assertSameAsFull("an index less")
        caller("ship", "load;")
        update("whole again")
    }
}
