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

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NameDecisionsTest {
    private val temp: Path = Files.createTempDirectory("atlas-name-decisions-test")
    private lateinit var db: Path

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("item.sql", "create table item (code varchar2(4), qty number);")
        write("tally_api.pks", """
            create or replace package tally_api is
              type t_nums is table of number index by pls_integer;
            end;
            /
        """)
        write("tally_log.prc", """
            create or replace procedure tally_log(p number) is
            begin
              null;
            end;
            /
        """)
        write("tally.prc", """
            create or replace procedure tally(p_nums in tally_api.t_nums) is
              type t_rec is record (code varchar2(4), qty number);
              l_list tally_api.t_nums;
              l_rec t_rec;
              cursor c_item(cp_code varchar2) is select code, qty from item where code = cp_code;
              l_total number := 0;
            begin
              l_list(1) := 10;
              l_total := l_total + l_list(1) + p_nums(1);
              for r in c_item('A') loop
                l_total := l_total + r.qty;
              end loop;
              l_rec := t_rec('A', 1);
              tally_log(l_total);
            end;
            /
        """)
        write("nest_run.prc", """
            create or replace procedure nest_run is
              l_id number;
              l_txt varchar2(20);
              function next_id return number is begin return 7; end;
              function label(p number) return varchar2 is begin return 'x'; end;
              procedure step is begin null; end;
            begin
              l_id := next_id;
              l_txt := label(l_id);
              step;
            end;
            /
        """)
        write("ledger.sql", """
            create or replace package ledger is
              g_limit number := 100;
              procedure post(p_amt number);
              function balance return number;
            end;
            /
            create or replace package body ledger is
              procedure post(p_amt number) is begin null; end;
              function balance return number is begin return 0; end;
              procedure run is
                l_bal number;
              begin
                post(1);
                ledger.post(2);
                l_bal := balance;
                l_bal := ledger.balance + ledger.g_limit;
              end;
            end;
            /
        """)
        write("vault.pks", """
            create or replace package vault is
              g_limit number := 100;
              function size_of return number;
              procedure seal(p_code varchar2);
            end;
            /
        """)
        write("vault.pkb", """
            create or replace package body vault is
              function size_of return number is begin return 1; end;
              procedure seal(p_code varchar2) is begin null; end;
              procedure check_all is
                n number;
              begin
                seal('x');
                n := size_of;
                n := vault.size_of() + g_limit;
              end;
            end;
            /
        """)
        write("depot.sql", """
            create table depot (code varchar2(6));
            create or replace trigger depot_trg before insert on depot for each row
            declare
              procedure stamp is begin null; end;
            begin
              stamp;
              depot_trg.stamp;
            end;
            /
        """)
        write("tray.tps", """
            create or replace type tray_t as object (
              qty number,
              member procedure bump,
              member function total return number,
              member procedure run
            );
            /
        """)
        write("tray.tpb", """
            create or replace type body tray_t as
              member procedure bump is begin qty := qty + 1; end;
              member function total return number is begin return qty; end;
              member procedure run is
                n number;
              begin
                self.bump();
                n := self.total();
                self.qty := 5;
                n := self.qty;
              end;
            end;
            /
        """)
        write("crate.sql", """
            create or replace type crate_t as object (
              qty number,
              constructor function crate_t(p_qty number) return self as result,
              member function copy_of return crate_t
            );
            /
            create or replace type body crate_t as
              constructor function crate_t(p_qty number) return self as result is
              begin self.qty := p_qty; return; end;
              member function copy_of return crate_t is
              begin return crate_t(qty); end;
            end;
            /
        """)
        write("partial.pkb", """
            create or replace package body dispatch is
              procedure send(p_ids tally_api.t_nums) is
                l_ids tally_api.t_nums;
              begin
                l_ids(1) := 0;
                l_ids(1) := p_ids(1);
                tally_log(l_ids.count);
              end;
              procedure load is
                n number;
              begin
                select code into n from &&owner..item;
              end;
            end;
            /
        """)
        val nl = "&amp;#10;"
        fun unit(name: String, vararg lines: String) =
            """<ProgramUnit Name="$name" ProgramUnitText="${lines.joinToString(nl)}"/>"""
        write("ship_desk_fmb.xml", """
            <?xml version="1.0" encoding="UTF-8"?>
            <Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="SHIP_DESK">
            <Trigger Name="WHEN-NEW-FORM-INSTANCE" TriggerText="p_run;"/>
            ${unit("FN_FEE",
            "FUNCTION fn_fee(p_qty number) RETURN number IS",
            "  TYPE t_qty IS TABLE OF number INDEX BY PLS_INTEGER;",
            "  l_qty t_qty;",
            "BEGIN",
            "  l_qty(1) := p_qty;",
            "  RETURN l_qty(1) * 2;",
            "END;")}
            ${unit("FN_STAMP", "FUNCTION fn_stamp RETURN varchar2 IS", "BEGIN", "  RETURN 'x';", "END;")}
            ${unit("P_RUN",
            "PROCEDURE p_run IS",
            "  v_fee number;",
            "  v_stamp varchar2(10);",
            "BEGIN",
            "  v_fee := fn_fee(1);",
            "  v_stamp := fn_stamp;",
            "END;")}
            </FormModule></Module>
        """)
        write("bins.sql", """
            create or replace package bins is
              empty_bin exception;
              procedure check_bin;
            end;
            /
            create or replace package body bins is
              procedure check_bin is
                empty_bin exception;
                pragma exception_init(empty_bin, -20001);
              begin
                raise empty_bin;
              exception when empty_bin then null;
              end;
            end;
            /
        """)
        write("stock_fmb.xml", """
            <?xml version="1.0" encoding="UTF-8"?>
            <Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="STOCK">
            ${unit("BIN_API", "PACKAGE bin_api IS", "  empty_bin EXCEPTION;", "  PROCEDURE check_bin;", "END;")}
            ${unit("BIN_API", "PACKAGE BODY bin_api IS",
            "  PROCEDURE check_bin IS",
            "    empty_bin EXCEPTION;",
            "  BEGIN",
            "    RAISE empty_bin;",
            "  EXCEPTION WHEN empty_bin THEN NULL;",
            "  END;",
            "END;")}
            ${unit("P_LOAD", "PROCEDURE p_load IS",
            "  CURSOR lines(p number) IS SELECT code FROM item WHERE qty = p;",
            "  CURSOR all_codes IS SELECT code FROM item;",
            "  v_code varchar2(4);",
            "BEGIN",
            "  FOR r IN p_load.lines(abs(1)) LOOP NULL; END LOOP;",
            "  FOR r IN p_load.all_codes LOOP NULL; END LOOP;",
            "  OPEN p_load.lines(2);",
            "  FETCH p_load.lines INTO v_code;",
            "  CLOSE p_load.lines;",
            "  OPEN p_load.all_codes;",
            "  CLOSE p_load.all_codes;",
            "END;")}
            </FormModule></Module>
        """)
        write("pr_yard.prc", """
            create or replace procedure pr_yard(p_id number) is
              l_n number;
              procedure keep_row(p_v number) is begin null; end;
              function next_no(p_v number) return number is begin return p_v + 1; end;
            begin
              &&hidden
              keep_row(p_id);
              l_n := next_no(p_id);
            end;
            /
        """)
        db = temp.resolve("names.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    /** Each call of [path] as `line written status reason entity`. */
    private fun calls(path: String) = Fixture.query(db,
        """SELECT o.start_line || ' ' || o.written || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = '$path' AND o.roles = 'CALL' ORDER BY o.start_line, o.start_col""")

    /** The uses of [path] at [line] that are not definitions or local variables, as `entity roles`. */
    private fun uses(path: String, line: Int) = Fixture.query(db,
        """SELECT coalesce(e.key, '-') || ' ' || o.roles FROM occurrence o JOIN source_file f ON f.id = o.file_id
           LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = '$path' AND o.start_line = $line AND o.roles NOT IN ('DEFINITION', 'DECLARATION')
             AND coalesce(e.kind, '-') NOT IN ('LOCAL_VARIABLE', 'LOCAL_CONSTANT') ORDER BY o.start_col""")

    @Test
    fun `a local collection, a parameter, a cursor in a FOR with arguments and a local record type are no calls`() {
        assertThat(calls("tally.prc")).containsExactly("14 tally_log RESOLVED - db:SHOP.TALLY_LOG(P IN NUMBER)")
    }

    @Test
    fun `a nested subprogram is called alone, a function of it without arguments too`() {
        val run = "db:SHOP.NEST_RUN()"
        assertThat(calls("nest_run.prc")).containsExactly(
            "8 next_id RESOLVED - $run.NEXT_ID() RETURN NUMBER",
            "9 label RESOLVED - $run.LABEL(P IN NUMBER) RETURN VARCHAR2",
            "10 step RESOLVED - $run.STEP()"
        )
    }

    @Test
    fun `a member of the package specification is called from its body, alone or qualified, in the same file or another`() {
        val post = "db:SHOP.LEDGER.POST(P_AMT IN NUMBER)"
        val balance = "db:SHOP.LEDGER.BALANCE()"
        assertThat(calls("ledger.sql")).containsExactly(
            "13 post RESOLVED - $post",
            "14 ledger.post RESOLVED - $post",
            "15 balance RESOLVED - $balance",
            "16 ledger.balance RESOLVED - $balance"
        )
        val seal = "db:SHOP.VAULT.SEAL(P_CODE IN VARCHAR2)"
        val sizeOf = "db:SHOP.VAULT.SIZE_OF()"
        assertThat(calls("vault.pkb")).containsExactly(
            "7 seal RESOLVED - $seal",
            "8 size_of RESOLVED - $sizeOf",
            "9 vault.size_of RESOLVED - $sizeOf"
        )
    }

    @Test
    fun `a package name as the first segment of a variable is a read of the variable, no call`() {
        assertThat(uses("ledger.sql", 16)).containsExactly(
            "db:SHOP.LEDGER.BALANCE() CALL", "db:SHOP.LEDGER.G_LIMIT READ"
        )
        assertThat(uses("vault.pkb", 9)).contains("db:SHOP.VAULT.G_LIMIT READ")
    }

    @Test
    fun `a constructor does not hide subsequent references to the object type`() {
        assertThat(uses("crate.sql", 4)).contains("db:SHOP.CRATE_T TYPE_USE")
        assertThat(uses("crate.sql", 10)).contains("db:SHOP.CRATE_T TYPE_USE")
        assertThat(calls("crate.sql")).contains("11 crate_t RESOLVED - db:SHOP.CRATE_T")
    }

    @Test
    fun `a collection in a recovered body is not a missing call or package`() {
        assertThat(calls("partial.pkb")).singleElement().asString().startsWith("7 tally_log PARTIAL_SOURCE")
        assertThat(Fixture.query(db, "SELECT key FROM entity WHERE key LIKE 'db:~.L_IDS%'")).isEmpty()
    }

    @Test
    fun `a nested subprogram called in part-hidden code stays a call of the code's own subprogram`() {
        // The hidden text may declare another subprogram of the name: none is chosen, and none is outside the project.
        assertThat(calls("pr_yard.prc")).containsExactly(
            "7 keep_row UNRESOLVED LOCAL_SUBPROGRAM -",
            "8 next_no UNRESOLVED LOCAL_SUBPROGRAM -"
        )
    }

    @Test
    fun `a trigger name as the first segment leaves the qualified call to the project`() {
        val stamp = "db:SHOP.DEPOT_TRG.STAMP()"
        assertThat(calls("depot.sql")).containsExactly(
            "6 stamp RESOLVED - $stamp",
            "7 depot_trg.stamp UNRESOLVED NOT_IN_PROJECT db:~.DEPOT_TRG.STAMP"
        )
    }

    @Test
    fun `SELF calls a method and SELF's attribute is a use of the attribute, never an entity of its own`() {
        assertThat(calls("tray.tpb")).containsExactly(
            "7 self.bump RESOLVED - db:SHOP.TRAY_T.BUMP()",
            "8 self.total RESOLVED - db:SHOP.TRAY_T.TOTAL() RETURN NUMBER"
        )
        assertThat(uses("tray.tpb", 9)).containsExactly("db:SHOP.TRAY_T.QTY WRITE")
        assertThat(uses("tray.tpb", 10)).containsExactly("db:SHOP.TRAY_T.QTY READ")
        assertThat(Fixture.query(db, "SELECT key FROM entity WHERE key LIKE 'db:%.SELF%' OR key LIKE 'db:%.TRAY_T.SELF%'")).isEmpty()
    }

    @Test
    fun `a Forms program unit is called by the module's code, its own collection is no call`() {
        assertThat(calls("ship_desk_fmb.xml").map { it.substringAfter(' ') }).containsExactlyInAnyOrder(
            "p_run RESOLVED - forms:SHIP_DESK/P_RUN",
            "fn_fee RESOLVED - forms:SHIP_DESK/FN_FEE",
            "fn_stamp RESOLVED - forms:SHIP_DESK/FN_STAMP"
        )
    }

    @Test
    fun `a local exception hides the package exception in PL SQL`() {
        assertThat(exceptionUses("bins.sql")).isEmpty()
    }

    @Test
    fun `a local exception hides the package exception in Forms`() {
        assertThat(exceptionUses("stock_fmb.xml")).isEmpty()
    }

    private fun exceptionUses(path: String) = Fixture.query(db, """
        SELECT o.roles FROM occurrence o JOIN source_file f ON f.id = o.file_id
        WHERE f.path = '$path' AND lower(o.written) = 'empty_bin' AND o.roles NOT IN ('DEFINITION', 'DECLARATION')
    """)

    @Test
    fun `a Forms cursor qualified by its procedure is not a call in FOR, OPEN, FETCH or CLOSE, but its argument can be`() {
        assertThat(calls("stock_fmb.xml").map { it.substringAfter(' ').substringBefore(' ') }).containsExactly("abs")
    }
}
