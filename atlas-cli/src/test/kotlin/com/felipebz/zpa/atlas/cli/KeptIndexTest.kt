//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import kotlin.io.path.*

/** An `index --incremental` run with nothing changed leaves the index as it is; any change has it written again. */
class KeptIndexTest {
    @TempDir
    lateinit var directory: Path

    private val sources get() = directory.resolve("src")
    private val out get() = directory.resolve("atlas.db")

    /** Every file of the index's folder, with what a rewrite changes of it. */
    private val beside get() = directory.listDirectoryEntries().filter { it.isRegularFile() }
        .associate { it.name to Files.readAttributes(it, "fileKey,lastModifiedTime,size") }

    @BeforeEach
    fun sources() {
        sources.createDirectory()
        sources.resolve("depot.sql").writeText("create or replace procedure depot_job is\nbegin\n  null;\nend;\n/\n")
        sources.resolve("yard.sql").writeText("create or replace procedure yard_job is\nbegin\n  depot_job;\nend;\n/\n")
        sources.resolve("orders_fmb.xml").writeText(
            """<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="ORDERS">
               |<Trigger Name="WHEN-NEW-FORM-INSTANCE" TriggerText="depot_job;"/></FormModule></Module>""".trimMargin()
        )
        // Read, but no module: left out with a note.
        sources.resolve("broken_fmb.xml").writeText("<Module")
        assertThat(index()).startsWith("Full run: no facts cache yet")
    }

    /** The line of an incremental `index` with [options] into [target] that says what it did. */
    private fun index(vararg options: String, target: Path = out): String = lines(*options, target = target).single { it.startsWith("Full run") || it.startsWith("Incremental run") }

    private fun lines(vararg options: String, target: Path = out): List<String> {
        val stderr = ByteArrayOutputStream()
        val original = System.err
        System.setErr(PrintStream(stderr, true, Charsets.UTF_8))
        try {
            val code = execute(arrayOf("index", "--sources", sources.toString(), "--out", target.toString(), "--threads", "2", "--incremental", *options)) { null }
            assertThat(code).describedAs(stderr.toString(Charsets.UTF_8)).isZero()
            return stderr.toString(Charsets.UTF_8).lines()
        } finally {
            System.setErr(original)
        }
    }

    private fun assertKept(vararg options: String) {
        val before = beside
        assertThat(index(*options)).isEqualTo("Incremental run: the index is kept as it was: the 3 files and the options are the same as in the run that wrote it")
        assertThat(beside).isEqualTo(before)
    }

    /** The run after a change writes the index again, and the one after it has nothing to do. */
    private fun assertWritten(line: String, vararg options: String) {
        val before = beside
        assertThat(index(*options)).startsWith(line)
        assertThat(beside["atlas.db"]).isNotEqualTo(before["atlas.db"])
        assertThat(index(*options)).startsWith("Incremental run: the index is kept as it was")
    }

    private fun paths(): List<String> = DriverManager.getConnection("jdbc:sqlite:$out").use { connection ->
        connection.createStatement().executeQuery("SELECT path FROM source_file ORDER BY path").use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
    }

    @Test
    fun `with nothing changed the run ends before it reads the sources, and writes no file`() {
        assertKept()
        val lines = lines("--phase-times")
        assertThat(lines.filter { it.startsWith("[") }).allMatch { it.startsWith("[unchanged] ") }
        assertThat(lines).anyMatch { it.trim().startsWith("checking whether anything changed ") }
    }

    @Test
    fun `a source changed, added or removed has the index written again`() {
        assertKept()
        // The same size and modification time: only the content tells.
        val depot = sources.resolve("depot.sql")
        val time = depot.getLastModifiedTime()
        depot.writeText(depot.readText().replace("null;", "NULL;"))
        depot.setLastModifiedTime(time)
        assertWritten("Incremental run: walked 1 of 3 files (1 changed")
        sources.resolve("gate.sql").writeText("begin\n  yard_job;\nend;\n/\n")
        assertWritten("Incremental run: walked 1 of 4 files (0 changed, 1 new")
        assertThat(paths()).contains("gate.sql")
        sources.resolve("gate.sql").deleteExisting()
        assertWritten("Incremental run: walked 0 of 3 files (0 changed, 0 new, 0 affected), 1 removed")
        assertThat(paths()).doesNotContain("gate.sql")
    }

    @Test
    fun `a file left out counts too, when it was read`() {
        assertKept()
        sources.resolve("broken_fmb.xml").writeText("<Module version=\"122010300\" xmlns=\"http://xmlns.oracle.com/Forms\"><FormModule Name=\"BROKEN\"/></Module>")
        assertWritten("Incremental run: walked 1 of 4 files (0 changed, 1 new")
    }

    @Test
    fun `an option changed has the index written again`() {
        assertKept()
        // The facts cache does not depend on it, the index does.
        assertWritten("Incremental run: walked 0 of 3 files", "--nls-length-semantics", "CHAR")
        assertWritten("Full run: the facts cache was written with another --compilation-schema", "--compilation-schema", "YARD")
    }

    @Test
    fun `an index deleted, or replaced by another one, is written again`() {
        assertKept()
        out.deleteExisting()
        assertThat(index()).startsWith("Incremental run: walked 0 of 3 files")
        assertKept()

        // The index of another run on the same sources, given the time of the one it replaces.
        val other = directory.resolve("other.db")
        index(target = other)
        val time = out.getLastModifiedTime()
        Files.move(other, out, StandardCopyOption.REPLACE_EXISTING)
        out.setLastModifiedTime(time)
        assertWritten("Incremental run: walked 0 of 3 files")
    }

    @Test
    fun `an index written without the option is not the kept one`() {
        assertKept()
        execute(arrayOf("index", "--sources", sources.toString(), "--out", out.toString(), "--compilation-schema", "YARD")) { null }
        assertWritten("Incremental run: walked 0 of 3 files")
    }

    @Test
    fun `a record or a file kept beside the index that is damaged or gone has the index written again`() {
        assertKept()
        for (name in listOf("atlas.db.kept", "atlas.db.facts", "atlas.db.text", "atlas.db.text.manifest")) {
            val file = directory.resolve(name)
            file.writeBytes(file.readBytes().let { it.copyOf(it.size - 1) })
            assertThat(index()).describedAs("$name cut").doesNotContain("the index is kept")
            assertKept()
            file.deleteExisting()
            assertThat(index()).describedAs("$name deleted").doesNotContain("the index is kept")
            assertKept()
        }
    }
}
