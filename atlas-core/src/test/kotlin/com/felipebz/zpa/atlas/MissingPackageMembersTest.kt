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

/** The members of a package no source declares, read or written without parentheses, without a dictionary. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MissingPackageMembersTest {
    private val temp: Path = Files.createTempDirectory("atlas-missing-members-test")
    private lateinit var rows: List<String>

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("tables.sql", "create table depot (code varchar2(6), qty number);")
        write("yard_api.pks", """
            create or replace package yard_api is
              g_known number;
              procedure p(a number);
            end;
            /
        """)
        write("yard_two.pkb", """
            create or replace package body yard_two is
              procedure run is
                n number;
                r depot%rowtype;
              begin
                n := pkg_missing.g_val;
                n := pkg_missing.get_val();
                if pkg_missing.g_flag then null; end if;
                pkg_missing.g_out := 1;
                yard_api.p(a => pkg_missing.g_named);
                n := pkg_missing.g_rec.f;
                n := yard.pkg_missing.g_schema;
                n := yard_api.g_known;
                n := yard_api.g_lost;
                select qty into n from depot d where d.code = pkg_missing.g_sql and depot.qty > 0;
                r.qty := 1;
                select max(qty) into n from depot o group by code order by (select max(x.qty) from depot x where x.code = o.code);
                n := dbms_sql.native;
              end;
            end;
            /
        """)
        write("broken_yard.prc", """
            create or replace procedure broken_yard(p_row depot%rowtype) is
              n number;
            begin
              select c.qty, p_row.qty, dbms_sql.native into n, n, n from &&yard_owner..depot c where c.code = p_row.code;
            end;
            /
        """)
        val db = temp.resolve("yard.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "YARD", threads = 1))
        rows = DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            connection.createStatement().executeQuery(
                "SELECT o.written, o.roles, o.status, coalesce(o.reason, '-'), coalesce(e.key, '-') FROM occurrence o " +
                    "LEFT JOIN entity e ON e.id = o.entity_id JOIN source_file f ON f.id = o.file_id WHERE f.path IN ('yard_two.pkb', 'broken_yard.prc')"
            ).use { rs -> buildList { while (rs.next()) add((1..5).joinToString(" ") { rs.getString(it) }) } }
        }
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    @Test
    fun `a read or write of a missing package's member is a use of that package, as a call is`() {
        assertThat(rows).contains(
            "pkg_missing.g_val READ UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING",
            "pkg_missing.g_flag READ UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING",
            "pkg_missing.g_out WRITE UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING",
            "pkg_missing.g_named READ UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING",
            "pkg_missing.g_rec.f READ UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING",
            "yard.pkg_missing.g_schema READ UNRESOLVED NOT_IN_PROJECT db:YARD.PKG_MISSING",
            "pkg_missing.g_sql READ UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING",
            "dbms_sql.native READ UNRESOLVED ORACLE_BUILT_IN db:~.DBMS_SQL"
        )
        // The call names the member under the same package entity.
        assertThat(rows).contains("pkg_missing.get_val CALL UNRESOLVED NOT_IN_PROJECT db:~.PKG_MISSING.GET_VAL")
    }

    @Test
    fun `the project's packages, local records and the statement's relations keep their names`() {
        assertThat(rows).contains("yard_api.g_known READ RESOLVED - db:YARD.YARD_API.G_KNOWN", "yard_api.g_lost READ UNRESOLVED UNKNOWN_MEMBER -")
        assertThat(rows).contains("r.qty WRITE RESOLVED - db:YARD.YARD_TWO.RUN()@BODY.R")
        assertThat(rows).noneMatch { it.startsWith("depot.qty ") }
        // An outer query's alias read from a subquery of its ORDER BY.
        assertThat(rows).noneMatch { it.endsWith("db:~.O") }
    }

    @Test
    fun `in code that only part-parses, an alias or a parameter written with a dot is no missing package`() {
        assertThat(rows.filter { it.endsWith("db:~.C") || it.endsWith("db:~.P_ROW") }).isEmpty()
        assertThat(rows).contains("dbms_sql.native READ PARTIAL_SOURCE ORACLE_BUILT_IN db:~.DBMS_SQL")
    }
}
