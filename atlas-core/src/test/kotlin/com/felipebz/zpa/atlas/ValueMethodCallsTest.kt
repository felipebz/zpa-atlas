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
 * A method called on a value of an object type the sources declare: a local, a parameter, a package variable, an
 * attribute through SELF, through another value or through the implicit SELF, an element of a collection; with and
 * without parentheses; an override and an overload across levels; a static method and a value of an Oracle type.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ValueMethodCallsTest {
    private val temp: Path = Files.createTempDirectory("atlas-value-methods-test")
    private lateinit var db: Path

    private val ship = "db:SHOP.CRATE_T.SHIP()"

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("types.sql", """
            create or replace type crate_t as object (
              code varchar2(10),
              member procedure ship,
              member function size_of return number,
              member function label return varchar2,
              member procedure tag(p varchar2),
              static function make(p number) return crate_t
            ) not final;
            /
            create or replace type crate_list as table of crate_t;
            /
            create or replace type box_t under crate_t (
              overriding member function label return varchar2,
              member procedure tag(p number)
            );
            /
            create or replace type yard_t as object (
              main crate_t,
              items crate_list,
              member procedure run
            );
            /
            create or replace type body crate_t as
              member procedure ship is begin null; end;
              member function size_of return number is begin return 1; end;
              member function label return varchar2 is begin return code; end;
              member procedure tag(p varchar2) is begin null; end;
              static function make(p number) return crate_t is begin return crate_t('x'); end;
            end;
            /
            create or replace type body box_t as
              overriding member function label return varchar2 is begin return 'box'; end;
              member procedure tag(p number) is begin null; end;
            end;
            /
            create or replace type body yard_t as
              member procedure run is
              begin
                self.main.ship();
                self.items(1).ship();
                main.ship;
              end;
            end;
            /
        """)
        write("carton.sql", """
            create or replace type carton_t under yard_t (
              member procedure go
            );
            /
            create or replace type body carton_t as
              member procedure go is
              begin
                main.ship();
                items(1).ship;
              end;
            end;
            /
        """)
        write("depot_pkg.pks", """
            create or replace package depot_pkg is
              g_crate crate_t;
              procedure run(p_crate crate_t);
            end;
            /
        """)
        write("depot_pkg.pkb", """
            create or replace package body depot_pkg is
              type t_crates is table of crate_t index by pls_integer;
              procedure run(p_crate crate_t) is
                l_crate crate_t;
                l_box box_t;
                l_list crate_list;
                l_local t_crates;
                l_yard yard_t;
                l_json json_object_t;
                n number;
                s varchar2(100);
              begin
                l_crate.ship();
                l_crate.ship;
                p_crate.ship();
                n := l_crate.size_of;
                n := l_crate.size_of();
                l_list(1).ship();
                l_local(1).ship;
                l_yard.main.ship();
                l_yard.items(2).ship();
                s := l_crate.label();
                l_crate := l_box;
                s := l_crate.label();
                s := l_box.label();
                l_box.tag(1);
                l_box.tag('x');
                l_crate := l_crate.make(1);
                g_crate.ship();
                depot_pkg.g_crate.ship();
                s := l_json.get_string('k');
                l_json.put('k', 'v');
                l_box.tag(null);
              end;
            end;
            /
        """)
        write("other.pkb", """
            create or replace procedure dock_run is
            begin
              depot_pkg.g_crate.ship();
            end;
            /
        """)
        write("kv.sql", """
            create or replace type kv_t as object (n number,
              member procedure put(k varchar2, v number),
              member procedure put(k varchar2, v binary_double),
              member procedure put(k varchar2, v varchar2)
            );
            /
            create or replace procedure kv_run(o kv_t) is
            begin
              o.put('a', 1);
              o.put('b', 1.5);
              o.put('c', 'x');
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

    /** The uses of [path] at [line] but definitions, as `written roles status reason entity [candidates]`. */
    private fun uses(path: String, line: Int) = Fixture.query(db,
        """SELECT o.written || ' ' || o.roles || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-') ||
                  coalesce(' [' || (SELECT group_concat(k.key, ' | ') FROM (SELECT ce.key FROM occurrence_candidate oc
                  JOIN entity ce ON ce.id = oc.entity_id WHERE oc.occurrence_id = o.id ORDER BY ce.key) k) || ']', '')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = '$path' AND o.start_line = $line AND o.roles NOT IN ('DEFINITION', 'DECLARATION') ORDER BY o.start_col""")

    private val run = "db:SHOP.DEPOT_PKG.RUN(P_CRATE IN CRATE_T)@BODY"

    private fun body(line: Int) = uses("depot_pkg.pkb", line)

    @Test
    fun `a method of a local or a parameter is called, with or without parentheses, and the value is still read`() {
        assertThat(body(13)).containsExactly("l_crate.ship READ RESOLVED - $run.L_CRATE", "ship CALL RESOLVED - $ship")
        assertThat(body(14)).containsExactly("l_crate.ship READ RESOLVED - $run.L_CRATE", "ship CALL RESOLVED - $ship")
        assertThat(body(15)).containsExactly("p_crate.ship READ RESOLVED - $run.P_CRATE", "ship CALL RESOLVED - $ship")
        assertThat(body(16)).contains("size_of CALL RESOLVED - db:SHOP.CRATE_T.SIZE_OF() RETURN NUMBER")
        assertThat(body(17)).contains("size_of CALL RESOLVED - db:SHOP.CRATE_T.SIZE_OF() RETURN NUMBER")
    }

    @Test
    fun `a method of an element, of an attribute and of a package variable is called`() {
        assertThat(body(18)).containsExactly("l_list READ RESOLVED - $run.L_LIST", "ship CALL RESOLVED - $ship")
        assertThat(body(19)).containsExactly("l_local READ RESOLVED - $run.L_LOCAL", "ship CALL RESOLVED - $ship")
        assertThat(body(20)).containsExactly(
            "l_yard.main.ship READ RESOLVED - $run.L_YARD", "main READ RESOLVED - db:SHOP.YARD_T.MAIN", "ship CALL RESOLVED - $ship"
        )
        assertThat(body(21)).containsExactly(
            "l_yard.items READ RESOLVED - $run.L_YARD", "items READ RESOLVED - db:SHOP.YARD_T.ITEMS", "ship CALL RESOLVED - $ship"
        )
        assertThat(body(29)).containsExactly("g_crate.ship READ RESOLVED - db:SHOP.DEPOT_PKG.G_CRATE", "ship CALL RESOLVED - $ship")
        assertThat(body(30)).containsExactly("depot_pkg.g_crate.ship READ RESOLVED - db:SHOP.DEPOT_PKG.G_CRATE", "ship CALL RESOLVED - $ship")
        assertThat(uses("other.pkb", 3)).containsExactly("depot_pkg.g_crate.ship READ RESOLVED - db:SHOP.DEPOT_PKG.G_CRATE", "ship CALL RESOLVED - $ship")
    }

    @Test
    fun `in a type body an attribute is read through SELF or the implicit SELF, declared in the type or a supertype of another file`() {
        assertThat(uses("types.sql", 39)).containsExactly("main READ RESOLVED - db:SHOP.YARD_T.MAIN", "ship CALL RESOLVED - $ship")
        assertThat(uses("types.sql", 40)).containsExactly("items READ RESOLVED - db:SHOP.YARD_T.ITEMS", "ship CALL RESOLVED - $ship")
        assertThat(uses("types.sql", 41)).containsExactly("main READ RESOLVED - db:SHOP.YARD_T.MAIN", "ship CALL RESOLVED - $ship")
        assertThat(uses("carton.sql", 8)).containsExactly("main READ RESOLVED - db:SHOP.YARD_T.MAIN", "ship CALL RESOLVED - $ship")
        assertThat(uses("carton.sql", 9)).containsExactly("items READ RESOLVED - db:SHOP.YARD_T.ITEMS", "ship CALL RESOLVED - $ship")
    }

    @Test
    fun `the declared type decides, the overloads of every level are candidates, and the actual chooses`() {
        // A crate_t variable that holds a box_t: the index names crate_t's method, which box_t overrides at run time.
        assertThat(body(24)).contains("label CALL RESOLVED - db:SHOP.CRATE_T.LABEL() RETURN VARCHAR2")
        assertThat(body(25)).contains("label CALL RESOLVED - db:SHOP.BOX_T.LABEL() RETURN VARCHAR2")
        assertThat(body(26)).contains("tag CALL RESOLVED - db:SHOP.BOX_T.TAG(P IN NUMBER)")
        assertThat(body(27)).contains("tag CALL RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)")
        assertThat(body(33)).contains("tag CALL AMBIGUOUS AMBIGUOUS - [db:SHOP.BOX_T.TAG(P IN NUMBER) | db:SHOP.CRATE_T.TAG(P IN VARCHAR2)]")
    }

    @Test
    fun `a numeric literal takes a NUMBER parameter before a BINARY_DOUBLE one`() {
        assertThat(uses("kv.sql", 9)).contains("put CALL RESOLVED - db:SHOP.KV_T.PUT(K IN VARCHAR2,V IN NUMBER)")
        assertThat(uses("kv.sql", 10)).contains("put CALL RESOLVED - db:SHOP.KV_T.PUT(K IN VARCHAR2,V IN NUMBER)")
        assertThat(uses("kv.sql", 11)).contains("put CALL RESOLVED - db:SHOP.KV_T.PUT(K IN VARCHAR2,V IN VARCHAR2)")
    }

    @Test
    fun `a static method on a value is rejected and a method of an Oracle type leaves no call`() {
        assertThat(body(28)).containsExactly("l_crate WRITE RESOLVED - $run.L_CRATE", "l_crate.make READ RESOLVED - $run.L_CRATE",
            "make CALL UNRESOLVED WRONG_KIND -")
        assertThat(body(31)).containsExactly("s WRITE RESOLVED - $run.S", "l_json.get_string READ RESOLVED - $run.L_JSON")
        assertThat(body(32)).containsExactly("l_json.put READ RESOLVED - $run.L_JSON")
    }
}
