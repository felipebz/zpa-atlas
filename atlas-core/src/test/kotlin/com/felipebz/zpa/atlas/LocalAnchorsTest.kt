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
 * `%TYPE` and `%ROWTYPE` of declarations of the same routine, of package members and of columns, and local REF CURSOR
 * types: which datatype names are uses of an object (`TYPE_USE`), which are counted as local (`LOCAL_ANCHOR`), the uses
 * of the record fields an anchor names, and the types the places of a column's value end at.
 */
class LocalAnchorsTest {
    @TempDir
    lateinit var temp: Path

    private val db by lazy {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("tables.sql", """
            create table memo (id number(5), text varchar2(40 byte));
            create table ledger (code varchar2(8 byte), qty number(4));
        """)
        write("pk_anchor.pks", """
            create or replace package pk_anchor is
              type t_rec is record (code varchar2(7), note varchar2(30));
              g_rec t_rec;
              g_text memo.text%type;
              cursor c_led is select code, qty from ledger;
              procedure run;
              type t_rows is ref cursor;
              function open_rows return t_rows;
            end;
            /
        """)
        // A variable that takes its own name for the table it anchors on, and one that anchors on itself.
        write("p_self.prc", """
            create or replace procedure p_self is
              memo memo.text%type;
              x x%type;
              y x%type;
            begin
              select m.text into memo from memo m where m.id = 1;
              select code into x from ledger where rownum = 1;
              select code into y from ledger where rownum = 1;
            end;
            /
        """)
        write("p_locals.prc", """
            create or replace procedure p_locals is
              l_len   varchar2(5 byte);
              l_a     l_len%type;
              l_b     l_a%type;
              l_col   memo.text%type;
              l_c     l_col%type;
              l_row   ledger%rowtype;
              l_d     l_row.code%type;
              cursor c_loc is select code, qty from ledger;
              l_f     c_loc%rowtype;
              l_g     l_f.code%type;
              l_j     pk_anchor.t_rec;
              l_k     l_j.note%type;
              l_gv    pk_anchor.g_text%type;
              l_gr    pk_anchor.g_rec.code%type;
              l_pc    pk_anchor.c_led%rowtype;
              l_gl    l_gv%type;
            begin
              select code into l_a from ledger where rownum = 1;
              select code into l_b from ledger where rownum = 1;
              select text into l_c from memo where rownum = 1;
              select code into l_d from ledger where rownum = 1;
              select * into l_row from ledger where rownum = 1;
              select code, qty into l_f from ledger where rownum = 1;
              select code into l_g from ledger where rownum = 1;
              select code into l_k from ledger where rownum = 1;
              select text into l_gv from memo where rownum = 1;
              select code into l_gr from ledger where rownum = 1;
              select code, qty into l_pc from ledger where rownum = 1;
              select text into l_gl from memo where rownum = 1;
            end;
            /
        """)
        write("p_refs.prc", """
            create or replace procedure p_refs is
              type t_cur is ref cursor;
              type t_strong is ref cursor return ledger%rowtype;
              type t_pk is ref cursor return pk_anchor.c_led%rowtype;
              l_cur t_cur;
              l_strong t_strong;
              l_pk t_pk;
              l_rv l_strong%rowtype;
              l_code varchar2(8);
              procedure inner_p is
                l_in t_cur;
              begin
                null;
              end;
            begin
              open l_cur for select code from ledger;
              fetch l_cur into l_code;
              inner_p;
            end;
            /
        """)
        write("anon.sql", """
            declare
              type t_cur is ref cursor;
              l_cur t_cur;
              l_x l_cur%type;
            begin
              null;
            end;
            /
        """)
        val output = temp.resolve("anchors.db")
        val tables = shopTables(
            "MEMO" to listOf("ID" to number(5), "TEXT" to varchar2(40)),
            "LEDGER" to listOf("CODE" to varchar2(8), "QTY" to number(4))
        )
        Indexer().index(IndexOptions(sources, output, compilationSchema = "SHOP", dictionary = tables, threads = 1))
        output
    }

    /** Line, written text, entity, status and reason of each `TYPE_USE` in [path]. */
    private fun typeUses(path: String) = Fixture.query(db, """
        SELECT o.start_line || ' ' || o.written || ' ' || coalesce(replace(e.key, 'db:SHOP.', ''), '-') || ' ' || o.status || ' ' || coalesce(o.reason, '-')
        FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
        WHERE f.path = '$path' AND o.roles = 'TYPE_USE' ORDER BY o.start_line, o.start_col""")

    /** How many datatype names of [path] refer to local declarations, as counted. */
    private fun localAnchors(path: String) = Fixture.query(db, """
        SELECT c.message FROM coverage_note c JOIN source_file f ON f.id = c.file_id
        WHERE f.path = '$path' AND c.kind = 'LOCAL_ANCHOR'""").map { it.substringBefore(" ") }

    /**
     * Line, column read, source, target (and field), class, declared type, length and unit, the column the type ends at,
     * and the reason, of each place in [path].
     */
    private fun places(path: String) = Fixture.query(db, """
        SELECT p.start_line || ' ' || replace(c.key, 'db:SHOP.', '') || ' ' || p.source || ' ' || p.target_written || coalesce('.' || p.field, '') || ' ' ||
               p.class || ' ' || coalesce(p.declared_type, '-') || ' ' || coalesce(p.length || ' ' || p.length_unit, '-') || ' ' ||
               (CASE WHEN s.kind = 'COLUMN' THEN replace(s.key, 'db:SHOP.', '') ELSE '-' END) || ' ' || coalesce(p.reason, '-')
        FROM column_place p JOIN entity c ON c.id = p.column_id LEFT JOIN entity s ON s.id = p.type_source_id JOIN source_file f ON f.id = p.file_id
        WHERE f.path = '$path' ORDER BY p.start_line, p.target_written, p.field""")

    @Test
    fun `a variable named as the table it anchors on takes the column, one anchored on itself names nothing`() {
        assertThat(typeUses("p_self.prc")).containsExactly(
            // The variable is not visible in its own declaration: `memo.text` is the table's column.
            "2 memo.text MEMO.TEXT RESOLVED -",
            // Nothing else is `x`: a one-segment %TYPE names no object.
            "3 x - UNRESOLVED NOT_IN_PROJECT"
        )
        // `y x%type` names the variable declared before it.
        assertThat(localAnchors("p_self.prc")).containsExactly("1")
        assertThat(places("p_self.prc")).containsExactly(
            "6 MEMO.TEXT SELECT_INTO memo ANCHORED_TO_COLUMN memo.text%type - MEMO.TEXT -",
            "7 LEDGER.CODE SELECT_INTO x UNKNOWN x%type - - ANCHOR_UNRESOLVED",
            "8 LEDGER.CODE SELECT_INTO y UNKNOWN x%type - - ANCHOR_UNRESOLVED"
        )
    }

    @Test
    fun `an anchor on a declaration of the routine is not a use of an object, one on a column, relation, package member or record field is`() {
        assertThat(typeUses("p_locals.prc")).containsExactly(
            "5 memo.text MEMO.TEXT RESOLVED -",
            "7 ledger LEDGER RESOLVED -",
            "12 pk_anchor.t_rec PK_ANCHOR.T_REC RESOLVED -",
            // The first segment is a local record: only the field it names is used.
            "13 note PK_ANCHOR.T_REC.NOTE RESOLVED -",
            "14 pk_anchor.g_text PK_ANCHOR.G_TEXT RESOLVED -",
            "15 pk_anchor.g_rec.code PK_ANCHOR.G_REC RESOLVED -",
            "15 code PK_ANCHOR.T_REC.CODE RESOLVED -",
            "16 pk_anchor.c_led PK_ANCHOR.C_LED RESOLVED -"
        )
        // Lines 3, 4, 6, 8, 10, 11, 13 and 17 name a variable, a record, a row or a cursor of the routine.
        assertThat(localAnchors("p_locals.prc")).containsExactly("8")
    }

    @Test
    fun `a place ends at the column or size an anchor leads to, through variables, rows, cursors and package members`() {
        assertThat(places("p_locals.prc")).containsExactly(
            "19 LEDGER.CODE SELECT_INTO l_a FIXED_SIZE l_len%type 5 BYTE - -",
            "20 LEDGER.CODE SELECT_INTO l_b FIXED_SIZE l_a%type 5 BYTE - -",
            // A variable anchored on a column, and one anchored on that variable.
            "21 MEMO.TEXT SELECT_INTO l_c ANCHORED_TO_COLUMN l_col%type - MEMO.TEXT -",
            // A field of a %ROWTYPE variable of the table, and of one of a cursor.
            "22 LEDGER.CODE SELECT_INTO l_d ANCHORED_TO_COLUMN l_row.code%type - LEDGER.CODE -",
            "23 LEDGER.CODE SELECT_INTO l_row.CODE ANCHORED_TO_COLUMN ledger%rowtype - LEDGER.CODE -",
            "23 LEDGER.QTY SELECT_INTO l_row.QTY ANCHORED_TO_COLUMN ledger%rowtype - LEDGER.QTY -",
            "24 LEDGER.CODE SELECT_INTO l_f.CODE ANCHORED_TO_COLUMN c_loc%rowtype - LEDGER.CODE -",
            "24 LEDGER.QTY SELECT_INTO l_f.QTY ANCHORED_TO_COLUMN c_loc%rowtype - LEDGER.QTY -",
            "25 LEDGER.CODE SELECT_INTO l_g ANCHORED_TO_COLUMN l_f.code%type - LEDGER.CODE -",
            // A field of a record type of a package: its own size.
            "26 LEDGER.CODE SELECT_INTO l_k FIXED_SIZE l_j.note%type 30 BYTE - -",
            // A package variable anchored on a column, a field of a package record, the row of a package cursor.
            "27 MEMO.TEXT SELECT_INTO l_gv ANCHORED_TO_COLUMN pk_anchor.g_text%type - MEMO.TEXT -",
            "28 LEDGER.CODE SELECT_INTO l_gr FIXED_SIZE pk_anchor.g_rec.code%type 7 BYTE - -",
            "29 LEDGER.CODE SELECT_INTO l_pc.CODE ANCHORED_TO_COLUMN pk_anchor.c_led%rowtype - LEDGER.CODE -",
            "29 LEDGER.QTY SELECT_INTO l_pc.QTY ANCHORED_TO_COLUMN pk_anchor.c_led%rowtype - LEDGER.QTY -",
            // An anchor on a variable anchored on a package variable.
            "30 MEMO.TEXT SELECT_INTO l_gl ANCHORED_TO_COLUMN l_gv%type - MEMO.TEXT -"
        )
    }

    @Test
    fun `a REF CURSOR in a package specification is a member even inside its own specification`() {
        assertThat(typeUses("pk_anchor.pks")).contains("8 t_rows PK_ANCHOR.T_ROWS RESOLVED -")
    }

    @Test
    fun `a REF CURSOR type of a routine is local, what its RETURN clause names is used`() {
        assertThat(typeUses("p_refs.prc")).containsExactly(
            "3 ledger LEDGER RESOLVED -",
            "4 pk_anchor.c_led PK_ANCHOR.C_LED RESOLVED -",
            "5 t_cur P_REFS().T_CUR RESOLVED -",
            "6 t_strong P_REFS().T_STRONG RESOLVED -",
            "7 t_pk P_REFS().T_PK RESOLVED -",
            "11 t_cur P_REFS().T_CUR RESOLVED -"
        )
        assertThat(localAnchors("p_refs.prc")).containsExactly("1")
        assertThat(places("p_refs.prc")).containsExactly("17 LEDGER.CODE FETCH l_code FIXED_SIZE varchar2(8) 8 BYTE - -")
        // An anonymous block: the type, and the variable of that type a %TYPE names.
        assertThat(typeUses("anon.sql")).isEmpty()
        assertThat(localAnchors("anon.sql")).containsExactly("2")
        assertThat(Fixture.query(db, "SELECT key FROM entity WHERE key = 'db:SHOP.T_CUR'")).isEmpty()
    }
}
