//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import kotlin.io.path.writeText

/** What the index does not cover: for the whole index, and what may be a use of one entity that it did not tie to it. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CoverageTest {
    private val sql = """
        create or replace package depot is
          procedure keep(p_code varchar2);
        end;
        /
        create or replace package body depot is
          procedure keep(p_code varchar2) is
          begin
            null;
          end;
        end;
        /
        create or replace procedure top is
          keeper varchar2(10);
        begin
          depot.keep(keeper);
          -- the stock is kept by depot.keep at night
          missing_pkg.keep(keeper);
          dbms_output.put_line(keeper);
        end;
        /
    """.trimIndent() + "\n"

    private lateinit var index: AtlasIndex

    @BeforeAll
    fun index() {
        val temp = Files.createTempDirectory("atlas-coverage")
        val sources = temp.resolve("src").also { it.toFile().mkdirs() }
        sources.resolve("depot.sql").writeText(sql)
        sources.resolve("broken.sql").writeText("create or replace procedure broken is\nbegin\n  if then;\nend;\n/\n")
        sources.resolve("sizes.sql").writeText("create or replace procedure sizes is x number; y x%type; begin null; end;\n/\n")
        val db = temp.resolve("coverage.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        index = AtlasIndex(db, sources)
    }

    private val keep = "db:SHOP.DEPOT.KEEP(P_CODE IN VARCHAR2)"

    @Test
    fun `an unresolved name that ends in the entity's name may be a use of it, a name of Oracle's own is not`() {
        val coverage = index.entityCoverage(keep).result!!
        assertThat(coverage.name).isEqualTo("KEEP")
        assertThat(coverage.unresolved).isEqualTo(1)
        assertThat(coverage.unresolvedShown.map { "${it.path}:${it.line} ${it.written} ${it.reason}" }).containsExactly("depot.sql:17 missing_pkg.keep NOT_IN_PROJECT")
        assertThat(index.entityCoverage("db:SYS.DBMS_OUTPUT.PUT_LINE").result?.unresolved ?: 0).isZero()
    }

    @Test
    fun `a line that names the entity where the index tied no name of that spelling is a mention, a longer word is not`() {
        val coverage = index.entityCoverage(keep).result!!
        assertThat(coverage.mentionsShown.map { "${it.path}:${it.line} ${it.text}" }).containsExactly("depot.sql:16 -- the stock is kept by depot.keep at night")
        assertThat(coverage.mentions).isEqualTo(1)
        assertThat(coverage.mentionsComplete).isTrue()
    }

    @Test
    fun `a name that is the first part of a dotted name the index tied is no mention`() {
        val coverage = index.entityCoverage("db:SHOP.DEPOT").result!!
        assertThat(coverage.mentionsShown.map { "${it.path}:${it.line}" }).containsExactly("depot.sql:16")
    }

    @Test
    fun `no entity, no coverage`() {
        assertThat(index.entityCoverage("db:SHOP.NOTHING").result).isNull()
    }

    @Test
    fun `the whole index lists its files that did not parse cleanly and its notes by kind, those that may hide uses first`() {
        val coverage = index.coverage().result
        assertThat(coverage.parseProblems.map { it.path }).containsExactly("broken.sql")
        assertThat(coverage.parseProblemTotal).isEqualTo(1)
        assertThat(coverage.notes.map { it.hidesUses }).isSortedAccordingTo(compareByDescending { it })
        assertThat(coverage.unresolvedByReason.map { it.value }).contains("NOT_IN_PROJECT")
        val kind = coverage.notes.first()
        val page = index.coverageNotes(kind.kind, 0, 1).result
        assertThat(page.total).isEqualTo(kind.notes)
        assertThat(page.rows).hasSize(1)
    }
}
