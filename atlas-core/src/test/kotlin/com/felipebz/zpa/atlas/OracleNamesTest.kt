//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** The names Oracle provides, in every role, against the names the code declares or lacks. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OracleNamesTest {
    private val temp: Path = Files.createTempDirectory("atlas-oracle-names-test")
    private lateinit var rows: List<String>

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("types.sql", """
            create or replace type json_element_t as object (id number);
            /
        """)
        write("dbms_local.pks", """
            create or replace package dbms_local is
              procedure note(p_text varchar2);
            end;
            /
        """)
        write("broken_api.prc", """
            create or replace procedure broken_api is
            begin
              update depot set code = 'X' where;
            end;
            begin
              raise_application_error(-20002, 'no');
              ghost_private;
            end;
            /
        """)
        write("yard_api.pkb", """
            create or replace package body yard_api is
              procedure run is
                v_any anydata;
                v_doc xmltype;
                v_obj json_object_t;
                v_cols dbms_sql.desc_tab4;
                v_own json_element_t;
                v_ver number;
                v_cfg sys_cfg_t;
                v_cal calendar;
                v_list sys.odcinumberlist;
              begin
                v_doc := xmltype('<a/>');
                ${'$'}if dbms_db_version.version >= 12 ${'$'}then
                v_ver := 12;
                ${'$'}end
                dbms_local.note('x');
                dbms_ghost.note('x');
                ghost_proc;
                raise_application_error(-20001, 'no');
              end;
            end;
            /
        """)
        val db = temp.resolve("yard.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "YARD", threads = 1))
        rows = DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            connection.createStatement().executeQuery(
                "SELECT lower(o.written), o.roles, o.status, coalesce(o.reason, '-') FROM occurrence o JOIN source_file f ON f.id = o.file_id " +
                    "WHERE f.path IN ('yard_api.pkb', 'broken_api.prc') AND o.roles <> 'DEFINITION' AND o.roles <> 'DECLARATION'"
            ).use { rs -> buildList { while (rs.next()) add("${rs.getString(1)} ${rs.getString(2)} ${rs.getString(3)} ${rs.getString(4)}") } }
        }
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    @Test
    fun `a type, a constructor, a STANDARD procedure and a supplied package's member are Oracle's`() {
        assertThat(rows).contains(
            "anydata TYPE_USE UNRESOLVED ORACLE_BUILT_IN",
            "xmltype TYPE_USE UNRESOLVED ORACLE_BUILT_IN",
            "json_object_t TYPE_USE UNRESOLVED ORACLE_BUILT_IN",
            "dbms_sql.desc_tab4 TYPE_USE UNRESOLVED ORACLE_BUILT_IN",
            "xmltype CALL UNRESOLVED ORACLE_BUILT_IN",
            "raise_application_error CALL UNRESOLVED ORACLE_BUILT_IN",
            "dbms_db_version.version READ UNRESOLVED ORACLE_BUILT_IN",
            "sys.odcinumberlist TYPE_USE UNRESOLVED ORACLE_BUILT_IN"
        )
    }

    @Test
    fun `a name alone in a declaration counts by its whole name as a supplied type, never by a prefix or as a function`() {
        assertThat(rows).contains("sys_cfg_t TYPE_USE UNRESOLVED NOT_IN_PROJECT", "calendar TYPE_USE UNRESOLVED NOT_IN_PROJECT")
    }

    @Test
    fun `in code that only part-parses, Oracle's procedure says so and the code's missing name stays missing`() {
        assertThat(rows).contains("raise_application_error CALL PARTIAL_SOURCE ORACLE_BUILT_IN", "ghost_private CALL PARTIAL_SOURCE NOT_IN_PROJECT")
    }

    @Test
    fun `the code's own names win, and a name the code lacks stays missing unless a supplied package's member`() {
        assertThat(rows).contains("json_element_t TYPE_USE RESOLVED -", "dbms_local.note CALL RESOLVED -", "ghost_proc CALL UNRESOLVED NOT_IN_PROJECT")
        // A member of a package named like a supplied one is Oracle's, as for calls before.
        assertThat(rows).contains("dbms_ghost.note CALL UNRESOLVED ORACLE_BUILT_IN")
    }
}
