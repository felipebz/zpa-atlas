//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path

/**
 * What a subprogram nested in a routine and a type's method use, and who uses them, on a yard whose package routine
 * nests a subprogram that reads a table and whose type has a static method a package calls.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NestedSubprogramUsesTest {
    private val temp: Path = Files.createTempDirectory("atlas-nested-uses-test")
    private lateinit var index: AtlasIndex

    private val move = "db:YARD.YARD_API.MOVE(P_CODE IN VARCHAR2)@BODY"
    private val check = "$move.CHECK_DEPOT(P IN VARCHAR2)"
    private val make = "db:YARD.BIN_T.MAKE(P_CODE IN VARCHAR2) RETURN BIN_T"

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("tables.sql", """
            create table depot (code varchar2(6));
            create table gate_log (code varchar2(6));
        """)
        write("bin_t.tps", """
            create or replace type bin_t as object (
              code varchar2(10),
              static function make(p_code varchar2) return bin_t
            );
            /
        """)
        write("bin_t.tpb", """
            create or replace type body bin_t as
              static function make(p_code varchar2) return bin_t is
              begin
                insert into gate_log (code) values (p_code);
                return bin_t(p_code);
              end;
            end;
            /
        """)
        write("yard_api.pks", """
            create or replace package yard_api is
              procedure move(p_code varchar2);
            end;
            /
        """)
        write("yard_api.pkb", """
            create or replace package body yard_api is
              procedure move(p_code varchar2) is
                l_bin bin_t;
                procedure check_depot(p varchar2) is
                  n number;
                begin
                  select count(*) into n from depot where code = p;
                end;
              begin
                check_depot(p_code);
                l_bin := bin_t.make(p_code);
              end;
            end;
            /
        """)
        val db = temp.resolve("yard.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "YARD", threads = 1))
        index = AtlasIndex(db, sources)
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun uses(key: String) = index.dependencies(key).result!!.rows.map { row ->
        "${row.entity.key} ${row.count}" + row.members.joinToString("") { " [${it.entity.key} ${it.count}]" }
    }

    @Test
    fun `a nested subprogram uses what its own code uses, and the routine around it still uses all of it but its own`() {
        assertThat(uses(check)).containsExactly("db:YARD.DEPOT 2 [db:YARD.DEPOT.CODE 1]")
        assertThat(uses(move)).containsExactly("db:YARD.BIN_T 2 [$make 1]", "db:YARD.DEPOT 2 [db:YARD.DEPOT.CODE 1]")
        assertThat(index.dependencies(move).result!!.undecided).isEmpty()
    }

    @Test
    fun `a method uses what its body uses`() {
        assertThat(uses(make)).containsExactly("db:YARD.BIN_T 2", "db:YARD.GATE_LOG 2 [db:YARD.GATE_LOG.CODE 1]")
    }

    @Test
    fun `a nested subprogram's calls are its own, not uses of the package around it, and a type's method calls are uses of the type`() {
        fun used(key: String) = index.occurrences(key, UsageFilter(scope = setOf(Scope.SELF) + defaultUsageScopes(index.entity(key).result!!.kind)))
            .result!!.rows.map { "${it.written} ${it.matched?.key}" }
        assertThat(used(check)).containsExactly("check_depot $check")
        assertThat(used("db:YARD.YARD_API")).doesNotContain("check_depot $check")
        assertThat(used("db:YARD.BIN_T")).contains("bin_t.make $make")
    }
}
