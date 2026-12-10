//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * A call zpa keeps local (a dynamic text with a part not known, a package body whose specification is outside the
 * project) is resolved by the project's overloads, narrowed by the types zpa gives its actuals.
 */
class DynamicSqlCallNarrowingTest {
    @TempDir
    lateinit var temp: Path

    private val byNumber = "RESOLVED - G_API.TAG(K IN VARCHAR2,V IN NUMBER)"
    private val byVarchar2 = "RESOLVED - G_API.TAG(K IN VARCHAR2,V IN VARCHAR2)"
    private val both = "AMBIGUOUS AMBIGUOUS - [G_API.TAG(K IN VARCHAR2,V IN NUMBER) | G_API.TAG(K IN VARCHAR2,V IN VARCHAR2)]"

    private fun procedure(vararg statements: String) =
        "create or replace procedure p_use is\n  l_text varchar2(100);\n  l_cond varchar2(30);\n  l_tab varchar2(30);\nbegin\n" +
            statements.joinToString("") { "  $it\n" } + "end;\n/\n"

    /** `status reason entity [candidates]` of each call of `g_api.tag` in [unit], in order. */
    private fun tagCalls(unit: String): List<String> {
        val src = Files.createDirectories(temp.resolve("src"))
        Files.writeString(src.resolve("g_api.sql"), API)
        Files.writeString(src.resolve("unit.sql"), unit)
        val db = temp.resolve("atlas.db")
        val yard = shopTables("YARD_T" to listOf("AMOUNT" to number(), "LABEL" to varchar2(10)))
        Indexer().index(IndexOptions(src, db, compilationSchema = "SHOP", dictionary = yard, threads = 1))
        return Fixture.query(db, """
            SELECT o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(replace(e.key, 'db:SHOP.', ''), '-') ||
                   coalesce(' [' || (SELECT group_concat(replace(c.key, 'db:SHOP.', ''), ' | ') FROM
                       (SELECT ce.key FROM occurrence_candidate oc JOIN entity ce ON ce.id = oc.entity_id WHERE oc.occurrence_id = o.id ORDER BY ce.key) c) || ']', '')
            FROM occurrence o LEFT JOIN entity e ON e.id = o.entity_id JOIN source_file f ON f.id = o.file_id
            WHERE f.path = 'unit.sql' AND o.written = 'g_api.tag' AND o.roles LIKE '%CALL%' ORDER BY o.start_line, o.start_col""")
    }

    @Test
    fun `a call of a complete dynamic text takes the overload the type of a column selects`() {
        assertThat(tagCalls(procedure(
            "execute immediate 'select g_api.tag(''k'', y.amount) from yard_t y' into l_text;",
            "execute immediate 'select g_api.tag(''k'', y.label) from yard_t y' into l_text;"
        ))).containsExactly(byNumber, byVarchar2)
    }

    @Test
    fun `a call of a dynamic text with a part not known takes the overload its actuals select`() {
        assertThat(tagCalls(procedure(
            "execute immediate 'select g_api.tag(''k'', y.amount) from yard_t y where ' || l_cond || ' = 1' into l_text;",
            "execute immediate 'select g_api.tag(''k'', y.label) from yard_t y where ' || l_cond || ' = 1' into l_text;",
            "execute immediate 'select g_api.tag(''k'', 1) from dual where ' || l_cond || ' = 1' into l_text;",
            "execute immediate 'select g_api.tag(''k'', ''x'') from dual where ' || l_cond || ' = 1' into l_text;"
        ))).containsExactly(byNumber, byVarchar2, byNumber, byVarchar2)
    }

    @Test
    fun `a call of a dynamic text stays ambiguous while an actual has no type`() {
        assertThat(tagCalls(procedure(
            "execute immediate 'select g_api.tag(''k'', ' || l_cond || ') from dual' into l_text;",
            "execute immediate 'select g_api.tag(''k'', y.amount) from ' || l_tab || ' y' into l_text;",
            "execute immediate 'select g_api.tag(''k'', z.amount) from zz_t z where ' || l_cond || ' = 1' into l_text;"
        ))).containsExactly(both, both, both)
    }

    @Test
    fun `a call of a package body whose specification is outside the project takes the overload its actuals select`() {
        assertThat(tagCalls(
            "create or replace package body box_t as\n  procedure run is\n    l_text varchar2(100);\n  begin\n" +
                "    select g_api.tag('k', 1) into l_text from dual;\n" +
                "    select g_api.tag('k', y.label) into l_text from yard_t y;\n" +
                "    select g_api.tag('k', z.amount) into l_text from zz_t z;\n" +
                "  end;\nend;\n/\n"
        )).containsExactly(byNumber, byVarchar2, both)
    }

    private companion object {
        const val API = "create or replace package g_api as\n  function tag(k varchar2, v number) return varchar2;\n  function tag(k varchar2, v varchar2) return varchar2;\nend;\n/\n"
    }
}
