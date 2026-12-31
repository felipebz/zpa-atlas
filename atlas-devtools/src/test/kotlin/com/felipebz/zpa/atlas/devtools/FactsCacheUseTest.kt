//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.devtools

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.index.PhaseTimes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

/** An incremental run reads and writes in the facts cache only what it needs, and its index is a full run's. */
class FactsCacheUseTest {
    @TempDir
    lateinit var temp: Path

    private val sources: Path by lazy { Files.createDirectory(temp.resolve("src")) }
    private val db get() = temp.resolve("atlas.db")
    private val cache get() = temp.resolve("atlas.db.facts")
    private val full get() = temp.resolve("full.db")
    private var semantics = "BYTE"

    private fun options(output: Path) = IndexOptions(sources, output, compilationSchema = "HR", dictionary = Fixture.dictionary, nlsLengthSemantics = semantics, threads = 2)

    private fun write(name: String, text: String) = sources.resolve(name).writeText(text)

    /** The package whose cursor another file reads: [columns] are what it selects. */
    private fun spec(columns: String, parameters: String = "") =
        write("depot.pks", "create or replace package depot is\n  cursor c_crate is select $columns from company;\n  procedure ship$parameters;\nend;\n/\n")

    private fun body(statement: String) =
        write("depot.pkb", "create or replace package body depot is\n  procedure ship is\n  begin\n    $statement\n  end;\nend;\n/\n")

    @BeforeEach
    fun sources() {
        spec("company_name, company_name as note")
        body("null;")
        write(
            "load.prc", "create or replace procedure load is\n  l_label varchar2(20);\n  l_note varchar2(20);\nbegin\n  open depot.c_crate;\n" +
                "  fetch depot.c_crate into l_label, l_note;\n  close depot.c_crate;\nend;\n/\n"
        )
        write("pack.prc", "create or replace procedure pack is\n  l_label varchar2(20);\nbegin\n  select company_name into l_label from company;\nend;\n/\n")
    }

    /** An incremental run, checked against a full one: what it says of the facts cache. */
    private fun run(step: String): String {
        val phases = PhaseTimes()
        val report = Indexer().index(options(db), phases, incremental = true).incremental!!
        Indexer().index(options(full))
        assertThat(SameRows.compare(db, full).lines.filterNot { ": same (" in it || ": compared as " in it }).describedAs(step).isEmpty()
        return report.line().substringBefore(':') + " | " + phases.notes.single { it.startsWith("Facts cache: ") }
    }

    private fun bundles() = Fixture.query(cache, "SELECT path, hex(data) FROM bundle ORDER BY path").associate { it.substringBefore('\t') to it.substringAfter('\t') }

    private fun change(statement: String) = DriverManager.getConnection("jdbc:sqlite:$cache").use { connection -> connection.createStatement().use { it.execute(statement) } }

    @Test
    fun `a run with one changed file reads and writes only its bundle`() {
        run("first")
        val before = bundles()
        // A bundle that is read would be refused.
        change("UPDATE bundle SET data = x'00' WHERE path <> 'depot.pkb'")
        body("pack;")
        assertThat(run("a statement in a body")).isEqualTo("Incremental run | Facts cache: 0 of 4 bundles read, 1 written; the direct places of 1 files decided again")
        val after = bundles()
        assertThat(after.filterValues { it != "00" }.keys).containsExactly("depot.pkb")
        assertThat(after["depot.pkb"]).isNotEqualTo(before["depot.pkb"])
        sources.resolve("pack.prc").deleteExisting()
        body("null;")
        assertThat(run("a file removed")).contains("Facts cache: 0 of 3 bundles read, 1 written")
        assertThat(bundles().keys).containsExactly("depot.pkb", "depot.pks", "load.prc")
    }

    @Test
    fun `a key whose type changes has the places of the files that looked it up decided again`() {
        run("first")
        val places = "SELECT DISTINCT c.name FROM column_place p JOIN source_file f ON f.id = p.file_id JOIN entity c ON c.id = p.column_id WHERE f.path = 'load.prc'"
        assertThat(Fixture.query(db, places)).containsExactly("COMPANY_NAME")
        spec("id as company_name, id as note")
        assertThat(run("the cursor reads another column")).isEqualTo(
            "Incremental run | Facts cache: 1 of 4 bundles read, 1 written; the direct places of 2 files decided again"
        )
        assertThat(Fixture.query(db, places)).containsExactly("ID")
    }

    @Test
    fun `a file walked again to the same facts keeps its bundle and its places`() {
        write("ship.prc", "create or replace procedure ship is\nbegin\n  depot.ship;\nend;\n/\n")
        run("first")
        val before = bundles()
        spec("company_name, company_name as note", "(p_copies number default 1)")
        write("depot.pkb", "create or replace package body depot is\n  procedure ship(p_copies number default 1) is\n  begin\n    null;\n  end;\nend;\n/\n")
        run("a signature")
        val signature = bundles()
        assertThat(signature["ship.prc"]).isNotEqualTo(before["ship.prc"])
        assertThat(signature["pack.prc"]).isEqualTo(before["pack.prc"])

        // Its callers are walked again, and bind to the same parameters.
        spec("company_name, company_name as note", "(p_copies number default 2)")
        assertThat(run("a default")).isEqualTo("Incremental run | Facts cache: 0 of 5 bundles read, 1 written; the direct places of 1 files decided again")
        assertThat(bundles()["ship.prc"]).isEqualTo(signature["ship.prc"])
    }

    @Test
    fun `the places are decided again under another length semantics, and no file is walked`() {
        run("first")
        semantics = "CHAR"
        assertThat(run("another option")).isEqualTo("Incremental run | Facts cache: 4 of 4 bundles read, 0 written; the direct places of 4 files decided again")
        assertThat(run("the same option")).contains("0 of 4 bundles read, 0 written; the direct places of 0 files")
    }

    @Test
    fun `a bundle found damaged once it is needed has the run start over without the cache`() {
        run("first")
        change("UPDATE bundle SET data = substr(data, 1, length(data) - 1) || x'00'")
        spec("id as company_name, id as note")
        assertThat(run("damaged")).startsWith("Full run | Facts cache: 0 of 4 bundles read, 4 written")
        assertThat(run("written again")).startsWith("Incremental run")
    }
}
