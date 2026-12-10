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

/**
 * A creation a file repeats and Oracle does not keep gives the index nothing: no unit, entity, member, occurrence,
 * declared text or call. The creation that stays has the plain key; creations in different files stay two entities.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DroppedCreationFactsTest {
    private val temp: Path = Files.createTempDirectory("atlas-dropped-creation-test")
    private val sources: Path = Files.createDirectories(temp.resolve("src"))
    private lateinit var db: Path

    @BeforeAll
    fun build() {
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("zz_defs.sql", """
            create or replace function zz_f(p number default 1) return varchar2 is
            begin
              zz_helper(1);
              return 'first';
            end;
            /
            create or replace function zz_f(p number default 2) return varchar2 is
            begin
              return 'second';
            end;
            /
            create function zz_g(p number default 3) return number is
            begin
              return 1;
            end;
            /
            create function zz_g(p number default 4) return number is
            begin
              zz_helper(2);
              return 2;
            end;
            /
            create or replace type kv_t as object (n number, member function m return number);
            /
            create or replace type kv_t as object (n varchar2(10), member function m2 return varchar2);
            /
            create type kv_p as object (n number, member function a return number);
            /
            create type kv_p as object (n date, member function b return number);
            /
            create or replace package zz_pk is
              procedure a;
            end;
            /
            create or replace package zz_pk is
              procedure b;
            end;
            /
            create or replace package body zz_pk is
              procedure b is begin zz_helper(3); end;
            end;
            /
        """)
        write("dc_body.sql", """
            create or replace procedure dc_log(p varchar2) is begin null; end;
            /
            create or replace package dc_cfg is
              g_mode varchar2(10);
            end;
            /
            create or replace package body dc_cfg is
            begin
              dc_log('init');
              g_mode := 'x';
            end;
            /
            create or replace package dc_only is
              c constant number := 1;
            end;
            /
            create or replace package body dc_only is
              g_private number := 0;
            end;
            /
        """)
        write("zz_use.sql", """
            create or replace procedure zz_helper(p number) is begin null; end;
            /
            create or replace procedure zz_run is
              v kv_t;
              w kv_p;
              l varchar2(10);
              n number;
            begin
              l := zz_f(1);
              n := zz_g(1);
              l := kv_t('x').m2;
              l := v.m2;
              n := w.a;
              zz_x(1);
            end;
            /
        """)
        write("zz_x1.sql", "create or replace procedure zz_x(p number) is begin null; end;\n/")
        write("zz_x2.sql", "create or replace procedure zz_x(p number) is begin null; end;\n/")
        db = temp.resolve("shop.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun line(file: String, text: String, occurrence: Int = 1): Int =
        Files.readAllLines(sources.resolve(file)).withIndex().filter { text in it.value }[occurrence - 1].index + 1

    private fun entities(like: String) = Fixture.query(db, "SELECT key FROM entity WHERE key LIKE '$like' ESCAPE '\\' ORDER BY key")

    private fun definitions(key: String) = Fixture.query(db,
        """SELECT o.roles || ' ' || o.start_line FROM occurrence o JOIN entity e ON e.id = o.entity_id
           WHERE e.key = '$key' AND o.roles IN ('DEFINITION', 'DECLARATION') ORDER BY o.start_line""")

    private fun uses(file: String, text: String) = Fixture.query(db,
        """SELECT o.written || ' ' || o.roles || ' ' || o.status || ' ' || coalesce(e.key, '-')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = '$file' AND o.start_line = ${line(file, text)} AND o.roles NOT IN ('DEFINITION', 'DECLARATION')
           ORDER BY o.start_col""")

    private fun declaredText(key: String) = Fixture.query(db,
        "SELECT coalesce(d.datatype, '-') || ' ' || coalesce(d.value, '-') FROM declared_text d JOIN entity e ON e.id = d.entity_id WHERE e.key = '$key'")

    @Test
    fun `the file keeps the units of the creations that stay`() {
        assertThat(Fixture.query(db, "SELECT u.kind || ' ' || u.name || ' ' || u.start_line FROM unit u JOIN source_file f ON f.id = u.file_id WHERE f.path = 'zz_defs.sql' ORDER BY u.start_line"))
            .containsExactly(
                "FUNCTION ZZ_F ${line("zz_defs.sql", "function zz_f", 2)}",
                "FUNCTION ZZ_G ${line("zz_defs.sql", "function zz_g", 1)}",
                "TYPE KV_T ${line("zz_defs.sql", "type kv_t", 2)}",
                "TYPE KV_P ${line("zz_defs.sql", "type kv_p", 1)}",
                "PACKAGE ZZ_PK ${line("zz_defs.sql", "package zz_pk", 2)}",
                "PACKAGE_BODY ZZ_PK ${line("zz_defs.sql", "package body zz_pk")}"
            )
    }

    @Test
    fun `nothing is read from the body of a creation that does not stay`() {
        val first = line("zz_defs.sql", "function zz_f", 1)
        val second = line("zz_defs.sql", "function zz_g", 2)
        assertThat(Fixture.query(db, "SELECT o.start_line FROM occurrence o JOIN source_file f ON f.id = o.file_id WHERE f.path = 'zz_defs.sql' AND o.start_line BETWEEN $first AND ${first + 5}"))
            .isEmpty()
        assertThat(Fixture.query(db, "SELECT o.start_line FROM occurrence o JOIN source_file f ON f.id = o.file_id WHERE f.path = 'zz_defs.sql' AND o.start_line BETWEEN $second AND ${second + 6}"))
            .isEmpty()
    }

    @Test
    fun `a package body the file creates once is read even without subprograms`() {
        assertThat(Fixture.query(db, "SELECT u.kind || ' ' || u.name FROM unit u JOIN source_file f ON f.id = u.file_id WHERE f.path = 'dc_body.sql' ORDER BY u.start_line"))
            .containsExactly("PROCEDURE DC_LOG", "PACKAGE DC_CFG", "PACKAGE_BODY DC_CFG", "PACKAGE DC_ONLY", "PACKAGE_BODY DC_ONLY")
    }

    @Test
    fun `the initialization of a package body without subprograms keeps its call and its write`() {
        assertThat(uses("dc_body.sql", "dc_log('init')")).containsExactly("dc_log CALL RESOLVED db:SHOP.DC_LOG(P IN VARCHAR2)")
        assertThat(uses("dc_body.sql", "g_mode := 'x'")).containsExactly("g_mode WRITE RESOLVED db:SHOP.DC_CFG.G_MODE")
    }

    @Test
    fun `a function that stays has the plain key, one definition and its own declared text`() {
        assertThat(entities("db:SHOP.ZZ\\_F(%").filter { !it.endsWith(".P") }).containsExactly("db:SHOP.ZZ_F(P IN NUMBER)")
        assertThat(entities("db:SHOP.ZZ\\_G(%").filter { !it.endsWith(".P") }).containsExactly("db:SHOP.ZZ_G(P IN NUMBER)")
        assertThat(definitions("db:SHOP.ZZ_F(P IN NUMBER)")).containsExactly("DEFINITION ${line("zz_defs.sql", "function zz_f", 2)}")
        assertThat(definitions("db:SHOP.ZZ_G(P IN NUMBER)")).containsExactly("DEFINITION ${line("zz_defs.sql", "function zz_g", 1)}")
        assertThat(declaredText("db:SHOP.ZZ_F(P IN NUMBER)")).containsExactly("varchar2 -")
        assertThat(declaredText("db:SHOP.ZZ_F(P IN NUMBER).P")).containsExactly("number 2")
        assertThat(declaredText("db:SHOP.ZZ_G(P IN NUMBER).P")).containsExactly("number 3")
    }

    @Test
    fun `calls reach the function that stays`() {
        assertThat(uses("zz_use.sql", "l := zz_f(1)")).contains("zz_f CALL RESOLVED db:SHOP.ZZ_F(P IN NUMBER)")
        assertThat(uses("zz_use.sql", "n := zz_g(1)")).contains("zz_g CALL RESOLVED db:SHOP.ZZ_G(P IN NUMBER)")
    }

    @Test
    fun `an object type that stays has its own members only`() {
        assertThat(entities("db:SHOP.KV\\_T.%")).containsExactly("db:SHOP.KV_T.M2() RETURN VARCHAR2", "db:SHOP.KV_T.N")
        assertThat(entities("db:SHOP.KV\\_P.%")).containsExactly("db:SHOP.KV_P.A() RETURN NUMBER", "db:SHOP.KV_P.N")
        assertThat(definitions("db:SHOP.KV_T")).containsExactly("DEFINITION ${line("zz_defs.sql", "type kv_t", 2)}")
        assertThat(definitions("db:SHOP.KV_P")).containsExactly("DEFINITION ${line("zz_defs.sql", "type kv_p", 1)}")
        assertThat(definitions("db:SHOP.KV_T.N")).containsExactly("DEFINITION ${line("zz_defs.sql", "type kv_t", 2)}")
        assertThat(declaredText("db:SHOP.KV_T.N")).containsExactly("varchar2(10) -")
        assertThat(declaredText("db:SHOP.KV_P.N")).containsExactly("number -")
    }

    @Test
    fun `methods are called on the type that stays`() {
        assertThat(uses("zz_use.sql", "l := kv_t('x').m2;")).anyMatch { it.startsWith("m2 CALL RESOLVED") && it.endsWith("db:SHOP.KV_T.M2() RETURN VARCHAR2") }
        assertThat(uses("zz_use.sql", "l := v.m2;")).anyMatch { it.startsWith("m2 CALL RESOLVED") && it.endsWith("db:SHOP.KV_T.M2() RETURN VARCHAR2") }
        assertThat(uses("zz_use.sql", "n := w.a;")).anyMatch { it.startsWith("a CALL RESOLVED") && it.endsWith("db:SHOP.KV_P.A() RETURN NUMBER") }
    }

    @Test
    fun `a package specification that stays has its own members and its body is read`() {
        assertThat(entities("db:SHOP.ZZ\\_PK%")).containsExactly("db:SHOP.ZZ_PK", "db:SHOP.ZZ_PK.B()", "db:SHOP.ZZ_PK.B()@BODY")
        assertThat(definitions("db:SHOP.ZZ_PK")).contains("DECLARATION ${line("zz_defs.sql", "package zz_pk", 2)}")
        assertThat(uses("zz_defs.sql", "procedure b is begin zz_helper(3)")).contains("zz_helper CALL RESOLVED db:SHOP.ZZ_HELPER(P IN NUMBER)")
    }

    @Test
    fun `a function created in two files stays two entities and its call ambiguous`() {
        assertThat(entities("db:SHOP.ZZ\\_X(%").filter { !it.endsWith(".P") }).containsExactly("db:SHOP.ZZ_X(P IN NUMBER)", "db:SHOP.ZZ_X(P IN NUMBER)#2")
        assertThat(uses("zz_use.sql", "zz_x(1)")).anyMatch { it.startsWith("zz_x CALL AMBIGUOUS") }
    }
}
