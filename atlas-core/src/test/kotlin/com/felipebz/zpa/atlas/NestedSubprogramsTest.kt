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
 * Subprograms nested in routines and object type methods are entities, and their calls reach them: a package routine
 * with nested, overloaded and twice-nested subprograms, a forward declaration, a trigger's and an anonymous block's; a
 * type with member, static and overloaded methods and a subtype that overrides one and calls an inherited one.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NestedSubprogramsTest {
    private val temp: Path = Files.createTempDirectory("atlas-nested-subprograms-test")
    private lateinit var db: Path

    private val runAll = "db:SHOP.SHOP_PKG.RUN_ALL()@BODY"
    private val outerStep = "$runAll.OUTER_STEP(P IN NUMBER)"
    private val laterUser = "$runAll.LATER_USER()"
    private val priceNumber = "$runAll.PRICE(P IN NUMBER) RETURN NUMBER"
    private val priceText = "$runAll.PRICE(P IN VARCHAR2) RETURN NUMBER"

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("shop_types.tps", """
            create or replace type bin_t as object (
              code varchar2(10),
              member procedure note(p varchar2),
              member procedure note(p number),
              static function make(p_code varchar2) return bin_t,
              member function label return varchar2,
              member procedure show
            ) not final;
            /
            create or replace type crate_t under bin_t (
              overriding member function label return varchar2,
              member procedure run
            );
            /
        """)
        write("shop_types.tpb", """
            create or replace type body bin_t as
              member procedure note(p varchar2) is begin null; end;
              member procedure note(p number) is begin null; end;
              static function make(p_code varchar2) return bin_t is begin return bin_t(p_code); end;
              member function label return varchar2 is begin return code; end;
              member procedure show is
                l_text varchar2(10);
              begin
                note('x');
                self.note(1);
                l_text := label;
              end;
            end;
            /
            create or replace type body crate_t as
              overriding member function label return varchar2 is begin return 'c'; end;
              member procedure run is
                l_text varchar2(10);
              begin
                self.note('y');
                l_text := self.label();
                note('z');
              end;
            end;
            /
        """)
        write("shop_pkg.pks", """
            create or replace package shop_pkg is
              procedure run_all;
            end;
            /
        """)
        write("shop_pkg.pkb", """
            create or replace package body shop_pkg is
              procedure run_all is
                l_bin bin_t;
                function price(p number) return number is begin return p; end;
                function price(p varchar2) return number is begin return 1; end;
                procedure outer_step(p number) is
                  l_depth number;
                  procedure inner_step is begin null; end;
                begin
                  inner_step;
                end;
                procedure later_user is
                  procedure second_p;
                  procedure first_p is begin second_p; end;
                  procedure second_p is begin null; end;
                begin
                  first_p;
                end;
              begin
                outer_step(price(1));
                outer_step(price(null));
                later_user;
                l_bin := bin_t.make('a');
                l_bin.show();
                shop_pkg.run_all;
              end;
            end;
            /
        """)
        write("depot.sql", """
            create table depot (code varchar2(6));
            declare
              procedure drop_it(p varchar2) is begin null; end;
            begin
              drop_it('x');
            end;
            /
            create or replace trigger depot_trg before insert on depot for each row
            declare
              procedure stamp is begin null; end;
            begin
              stamp;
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

    /** Each call of [path] as `line written status reason entity container [candidates]`. */
    private fun calls(path: String) = Fixture.query(db,
        """SELECT o.start_line || ' ' || o.written || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-') || ' ' ||
                  coalesce(c.key, '-') || coalesce(' [' || (SELECT group_concat(k.key, ' | ') FROM (SELECT ce.key FROM occurrence_candidate oc
                  JOIN entity ce ON ce.id = oc.entity_id WHERE oc.occurrence_id = o.id ORDER BY ce.key) k) || ']', '')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           LEFT JOIN entity c ON c.id = o.container_entity_id
           WHERE f.path = '$path' AND o.roles = 'CALL' ORDER BY o.start_line, o.start_col""")

    @Test
    fun `a nested subprogram is called where it is visible, by overload, two levels down and through a forward declaration`() {
        assertThat(calls("shop_pkg.pkb")).containsExactly(
            "10 inner_step RESOLVED - $outerStep.INNER_STEP() $runAll",
            "14 second_p RESOLVED - $laterUser.SECOND_P() $runAll",
            "17 first_p RESOLVED - $laterUser.FIRST_P() $runAll",
            "20 outer_step RESOLVED - $outerStep $runAll",
            "20 price RESOLVED - $priceNumber $runAll",
            "21 outer_step RESOLVED - $outerStep $runAll",
            "21 price AMBIGUOUS AMBIGUOUS - $runAll [$priceNumber | $priceText]",
            "22 later_user RESOLVED - $laterUser $runAll",
            // A static method called through its type, a member method on a value of the type.
            "23 bin_t.make RESOLVED - db:SHOP.BIN_T.MAKE(P_CODE IN VARCHAR2) RETURN BIN_T $runAll",
            "24 show RESOLVED - db:SHOP.BIN_T.SHOW() $runAll",
            "25 shop_pkg.run_all RESOLVED - db:SHOP.SHOP_PKG.RUN_ALL() $runAll"
        )
    }

    @Test
    fun `a trigger's nested subprogram is an entity, an anonymous block's has none to be`() {
        assertThat(calls("depot.sql")).containsExactly(
            "5 drop_it UNRESOLVED LOCAL_SUBPROGRAM - -",
            "12 stamp RESOLVED - db:SHOP.DEPOT_TRG.STAMP() db:SHOP.DEPOT_TRG"
        )
    }

    @Test
    fun `a method is called alone or through self, an inherited one only through self, the nearest override first`() {
        assertThat(calls("shop_types.tpb")).containsExactly(
            "4 bin_t RESOLVED - db:SHOP.BIN_T db:SHOP.BIN_T",
            "9 note RESOLVED - db:SHOP.BIN_T.NOTE(P IN VARCHAR2) db:SHOP.BIN_T",
            "10 self.note RESOLVED - db:SHOP.BIN_T.NOTE(P IN NUMBER) db:SHOP.BIN_T",
            "11 label RESOLVED - db:SHOP.BIN_T.LABEL() RETURN VARCHAR2 db:SHOP.BIN_T",
            "20 self.note RESOLVED - db:SHOP.BIN_T.NOTE(P IN VARCHAR2) db:SHOP.CRATE_T",
            "21 self.label RESOLVED - db:SHOP.CRATE_T.LABEL() RETURN VARCHAR2 db:SHOP.CRATE_T",
            // Oracle does not let an inherited method be called without SELF.
            "22 note UNRESOLVED LOCAL_SUBPROGRAM - db:SHOP.CRATE_T"
        )
    }

    @Test
    fun `nested subprograms are children of what they are nested in, methods of their type, and the locals of each are theirs`() {
        assertThat(Fixture.query(db,
            """SELECT e.kind || ' ' || e.key || ' ' || p.key FROM entity e JOIN entity p ON p.id = e.parent_id
               WHERE e.kind IN ('PROCEDURE', 'FUNCTION', 'LOCAL_VARIABLE') AND p.kind <> 'PACKAGE' ORDER BY e.key""")).containsExactly(
            "FUNCTION db:SHOP.BIN_T.LABEL() RETURN VARCHAR2 db:SHOP.BIN_T",
            "FUNCTION db:SHOP.BIN_T.MAKE(P_CODE IN VARCHAR2) RETURN BIN_T db:SHOP.BIN_T",
            "PROCEDURE db:SHOP.BIN_T.NOTE(P IN NUMBER) db:SHOP.BIN_T",
            "PROCEDURE db:SHOP.BIN_T.NOTE(P IN VARCHAR2) db:SHOP.BIN_T",
            "PROCEDURE db:SHOP.BIN_T.SHOW() db:SHOP.BIN_T",
            "LOCAL_VARIABLE db:SHOP.BIN_T.SHOW().L_TEXT db:SHOP.BIN_T.SHOW()",
            "FUNCTION db:SHOP.CRATE_T.LABEL() RETURN VARCHAR2 db:SHOP.CRATE_T",
            "PROCEDURE db:SHOP.CRATE_T.RUN() db:SHOP.CRATE_T",
            "LOCAL_VARIABLE db:SHOP.CRATE_T.RUN().L_TEXT db:SHOP.CRATE_T.RUN()",
            "PROCEDURE db:SHOP.DEPOT_TRG.STAMP() db:SHOP.DEPOT_TRG",
            "PROCEDURE $laterUser $runAll",
            "PROCEDURE $laterUser.FIRST_P() $laterUser",
            "PROCEDURE $laterUser.SECOND_P() $laterUser",
            "LOCAL_VARIABLE $runAll.L_BIN $runAll",
            "PROCEDURE $outerStep $runAll",
            "PROCEDURE $outerStep.INNER_STEP() $outerStep",
            "LOCAL_VARIABLE $outerStep.L_DEPTH $outerStep",
            "FUNCTION $priceNumber $runAll",
            "FUNCTION $priceText $runAll"
        )
        // A method is declared in its type's specification and defined in its body; a nested subprogram where it is written.
        assertThat(Fixture.query(db,
            """SELECT f.path || ':' || o.start_line || ' ' || o.roles FROM occurrence o JOIN source_file f ON f.id = o.file_id
               JOIN entity e ON e.id = o.entity_id WHERE e.key IN ('db:SHOP.BIN_T.SHOW()', '$laterUser.SECOND_P()')
                 AND o.roles IN ('DEFINITION', 'DECLARATION') ORDER BY 1""")).containsExactly(
            "shop_pkg.pkb:15 DEFINITION", "shop_types.tpb:6 DEFINITION", "shop_types.tps:7 DECLARATION"
        )
    }
}
