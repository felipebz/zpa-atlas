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
 * An object type created more than once in a file is the one creation Oracle keeps: the last of a `CREATE OR REPLACE`,
 * the first of a plain `CREATE`. Its constructor, methods and attributes decide the calls; the same type created in two
 * files stays ambiguous.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RepeatedCreationCallsTest {
    private val temp: Path = Files.createTempDirectory("atlas-repeated-creation-test")
    private val sources: Path = Files.createDirectories(temp.resolve("src"))
    private lateinit var db: Path

    @BeforeAll
    fun build() {
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("kv_types.sql", """
            create or replace type kv_r as object (a number, member function f return number);
            /
            create or replace type kv_r as object (a varchar2(10), member function f return varchar2);
            /
            create type kv_p as object (a number, member function f return number);
            /
            create type kv_p as object (a varchar2(10), member function f return varchar2);
            /
        """)
        write("kv_own.sql", """
            create type kv_o as object (n number, member procedure f(p number), member procedure h, member procedure k, static function make(p number) return number);
            /
            create type kv_o as object (m number, member procedure f(p varchar2), member procedure h, static function make(p varchar2) return number);
            /
            create type body kv_o as
              member procedure f(p number) is begin null; end;
              member procedure k is begin null; end;
              static function make(p number) return number is begin return p; end;
              member procedure h is x number; begin f(1); self.f(2); k; x := n + self.n; end;
            end;
            /
        """)
        write("kv_nest.sql", """
            create type kv_in as object (a number, member function f(p number) return number);
            /
            create type kv_in as object (a varchar2(10), member function f(p varchar2) return varchar2);
            /
            create or replace type kv_out as object (inner kv_in);
            /
        """)
        write("kv_x1.sql", """
            create or replace type kv_x as object (a number);
            /
        """)
        write("kv_x2.sql", """
            create or replace type kv_x as object (a varchar2(10));
            /
        """)
        write("g_api.pks", """
            create or replace package g_api is
              procedure put(v varchar2);
              procedure put(v number);
              procedure put(v date);
              procedure put(v kv_x);
            end;
            /
        """)
        write("kv_run.sql", """
            create or replace procedure kv_run is
              l_replaced kv_r;
              l_plain kv_p;
              l_n number;
              l_out kv_out;
            begin
              g_api.put(kv_r('x'));
              g_api.put(l_replaced.f);
              g_api.put(l_replaced.a);
              g_api.put(kv_p(1));
              g_api.put(l_plain.f);
              g_api.put(l_plain.a);
              g_api.put(kv_x(1));
              l_n := kv_o.make(1);
              l_n := l_out.inner.f(1);
            end;
            /
        """)
        db = temp.resolve("shop.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun lineOf(text: String): Int =
        Files.readAllLines(sources.resolve("kv_run.sql")).indexOfFirst { text in it } + 1

    private fun uses(text: String) = Fixture.query(db,
        """SELECT o.written || ' ' || o.roles || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = 'kv_run.sql' AND o.start_line = ${lineOf(text)} AND o.roles NOT IN ('DEFINITION', 'DECLARATION')
           ORDER BY o.start_col""")

    private fun put(text: String, parameter: String) =
        assertThat(uses(text)).anyMatch { it.startsWith("g_api.put CALL RESOLVED") && it.endsWith("PUT(V IN $parameter)") }

    @Test
    fun `the constructor of a type created again in the file is a call of the type`() {
        assertThat(uses("g_api.put(kv_r('x'))")).contains("kv_r CALL RESOLVED - db:SHOP.KV_R")
        assertThat(uses("g_api.put(kv_p(1))")).contains("kv_p CALL RESOLVED - db:SHOP.KV_P")
    }

    @Test
    fun `the last creation of a type created or replaced again decides the method and the attribute`() {
        put("g_api.put(l_replaced.f)", "VARCHAR2")
        put("g_api.put(l_replaced.a)", "VARCHAR2")
    }

    @Test
    fun `the first creation of a type created again decides the method and the attribute`() {
        put("g_api.put(l_plain.f)", "NUMBER")
        put("g_api.put(l_plain.a)", "NUMBER")
    }

    private fun ownUses(text: String) = Fixture.query(db,
        """SELECT o.written || ' ' || o.roles || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = 'kv_own.sql' AND o.start_line = ${
            Files.readAllLines(sources.resolve("kv_own.sql")).indexOfFirst { text in it } + 1} AND o.roles NOT IN ('DEFINITION', 'DECLARATION')
           ORDER BY o.start_col""")

    @Test
    fun `a call inside a type body follows the creation that stays`() {
        assertThat(ownUses("member procedure h is x number"))
            .contains("f CALL RESOLVED - db:SHOP.KV_O.F(P IN NUMBER)", "self.f CALL RESOLVED - db:SHOP.KV_O.F(P IN NUMBER)", "k CALL RESOLVED - db:SHOP.KV_O.K()")
    }

    @Test
    fun `an attribute of the creation that stays is the type's own`() {
        assertThat(ownUses("member procedure h is x number")).contains("n READ RESOLVED - db:SHOP.KV_O.N")
    }

    @Test
    fun `a method reached through an attribute follows the creation that stays`() {
        assertThat(uses("l_n := l_out.inner.f(1);")).contains("f CALL RESOLVED - db:SHOP.KV_IN.F(P IN NUMBER) RETURN NUMBER")
    }

    @Test
    fun `a static method called through the type follows the creation that stays`() {
        assertThat(uses("l_n := kv_o.make(1);")).contains("kv_o.make CALL RESOLVED - db:SHOP.KV_O.MAKE(P IN NUMBER) RETURN NUMBER")
    }

    @Test
    fun `a type created in two files stays ambiguous`() {
        assertThat(uses("g_api.put(kv_x(1))")).anyMatch { it.startsWith("kv_x CALL AMBIGUOUS") }
    }
}
