//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

@file:OptIn(ZpaExperimentalApi::class)

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.api.annotations.ZpaExperimentalApi
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.number
import com.felipebz.zpa.atlas.shopTables
import com.felipebz.zpa.atlas.varchar2
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * A column that is an argument of a routine of the sources is no lookup of its table by that column and no join with
 * the other table the routine reads; an argument of an Oracle built-in still is, shown with its functions.
 */
class KeyLookupFunctionArgumentTest {
    @TempDir
    lateinit var temp: Path

    private val source = """
        create or replace package setting_pkg as
          function value(a varchar2, b varchar2, c varchar2) return varchar2;
        end;
        /
        create or replace package body setting_pkg as
          function value(a varchar2, b varchar2, c varchar2) return varchar2 is
          begin
            return c;
          end;
        end;
        /
        create or replace procedure run_shop(i_company number, i_id number, i_kind varchar2) is
        begin
          for r_join in (select t.name from t, p
                          where to_char(p.kind_code) = setting_pkg.value('KIND', t.company, 'X')
                            and t.company = i_company
                            and t.id = i_id) loop
            null;
          end loop;
          for r_upper in (select t.name from t where upper(t.company) = i_company and t.id = i_id) loop
            null;
          end loop;
          for r_only in (select t.name from t where setting_pkg.value('KIND', t.company, 'X') = i_kind and t.id = i_id) loop
            null;
          end loop;
          for r_both in (select t.name from t where upper(t.company) = i_kind and t.company = i_company and t.id = i_id) loop
            null;
          end loop;
          for r_outer in (select t.name from t where upper(setting_pkg.value('KIND', t.company, 'X')) = i_kind and t.id = i_id) loop
            null;
          end loop;
          for r_inner in (select t.name from t where setting_pkg.value('KIND', upper(t.company), 'X') = i_kind and t.id = i_id) loop
            null;
          end loop;
        end;
        /
    """.trimIndent() + "\n"

    /** A body parsed only in part: the substitution variable stops the parser in its first statement. */
    private val partial = """
        create or replace package pk_t is
          procedure run_t(i_v varchar2, i_id number);
        end;
        /
        create or replace package body pk_t is
          procedure run_t(i_v varchar2, i_id number) is
            n number;
          begin
            select count(*) into n from &&owner..other_t x where x.id = i_id;
            select t.id into n from t where upper(t.company) = i_v and t.id = i_id;
          end;
        end;
        /
    """.trimIndent() + "\n"

    private fun line(text: String) = source.lines().indexOfFirst { it.contains(text) } + 1

    /** `T`, whose key is `(COMPANY, ID)`, looked up in each loop of [source]; each by the line of its table reference. */
    private fun lookups(text: String = source, folder: String = "src"): Map<Int, String> {
        val sources = temp.resolve(folder)
        val output = temp.resolve("$folder.db")
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("run_shop.sql"), text)
        val id = number(6)
        val tables = shopTables(
            "T" to listOf("COMPANY" to id, "ID" to id, "NAME" to varchar2(30)),
            "P" to listOf("KIND_CODE" to id)
        )
        Indexer().index(IndexOptions(sources, output, compilationSchema = "SHOP", dictionary = tables, threads = 1))
        val page = AtlasIndex(output, sources).keyLookups(
            "db:SHOP.T", listOf("COMPANY", "ID"), KeyLookupFilter(coverage = LookupCoverage.entries.toSet())
        ).result!!
        return page.rows.associate { row ->
            row.occurrenceLine!! to row.verdict + " | " + row.columns.joinToString(", ") { column ->
                listOfNotNull(column.column, column.comparedWith, column.entity?.name, column.functions).joinToString(" ")
            }
        }
    }

    private val rows by lazy { lookups() }

    private fun row(marker: String) = rows.getValue(line("for $marker"))

    @Test
    fun `a routine that reads the other table only through an argument is no join, and COMPANY is shown compared with the variable`() {
        assertThat(row("r_join")).isEqualTo("MORE_ROWS | COMPANY VARIABLE I_COMPANY, ID VARIABLE I_ID")
    }

    @Test
    fun `a column read through a built-in still covers its key, with the function shown, and the column read directly comes first`() {
        assertThat(row("r_upper")).isEqualTo("MORE_ROWS | COMPANY VARIABLE I_COMPANY UPPER, ID VARIABLE I_ID")
        assertThat(row("r_both")).isEqualTo("MORE_ROWS | COMPANY VARIABLE I_COMPANY, ID VARIABLE I_ID")
    }

    @Test
    fun `a column read through a built-in in code parsed only in part still covers its key, whatever its other side`() {
        val rows = lookups(partial, "partial")
        val line = partial.lines().indexOfFirst { it.contains("upper(t.company)") } + 1
        assertThat(rows.getValue(line)).isEqualTo("MORE_ROWS | COMPANY UNKNOWN UPPER, ID UNKNOWN")
    }

    @Test
    fun `a column that is only an argument of a routine, alone or with a built-in around it or inside it, leaves the key partial`() {
        assertThat(row("r_only")).isEqualTo("PARTIAL_KEY | COMPANY, ID VARIABLE I_ID")
        assertThat(row("r_outer")).isEqualTo("PARTIAL_KEY | COMPANY, ID VARIABLE I_ID")
        assertThat(row("r_inner")).isEqualTo("PARTIAL_KEY | COMPANY, ID VARIABLE I_ID")
    }
}
