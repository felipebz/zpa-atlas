//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

@file:OptIn(ZpaExperimentalApi::class)

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.api.annotations.ZpaExperimentalApi
import com.felipebz.zpa.api.project.ProjectExternalDatatype.LengthSemantics
import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.lookupTables
import com.felipebz.zpa.atlas.number
import com.felipebz.zpa.atlas.varchar2
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path

/** A column's value read through `LPAD` and `RPAD`: a place of the length they give it, and one whose value they or `SUBSTR` cut. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PadPlacesTest {
    private val temp: Path = Files.createTempDirectory("atlas-pad")
    private lateinit var db: Path
    private lateinit var index: AtlasIndex

    @BeforeAll
    fun build() {
        val sources = temp.resolve("src")
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("orders.sql"), """
            create table orders (order_id number(10), code varchar2(20 char), note varchar2(40 byte), amount number(8,2), label varchar2(4 char),
              lb varchar2(10 byte));
            create table orders_hist (code10 varchar2(10 char), c5 varchar2(5 char), c6 varchar2(6 char), c4 varchar2(4 char), l4 varchar2(4 char));
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("pk_pad.sql"), """
            create or replace package pk_pad as
              function padded_code(p_id number) return varchar2;
              procedure take(p_v varchar2);
              procedure out_code(p_id number, p_out out varchar2);
              procedure show_pad(p_id number, p_len number);
            end;
            /
            create or replace package body pk_pad as
              function padded_code(p_id number) return varchar2 is
                l varchar2(20 char);
              begin
                select code into l from orders where order_id = p_id;
                return rpad(l, 10);
              end;

              procedure take(p_v varchar2) is
                l1 varchar2(2 char);
              begin
                l1 := p_v;
              end;

              procedure out_code(p_id number, p_out out varchar2) is
                l varchar2(20 char);
              begin
                select code into l from orders where order_id = p_id;
                p_out := rpad(l, 10);
              end;

              procedure show_pad(p_id number, p_len number) is
                r1 varchar2(10 char); r2 varchar2(8 char); r3 varchar2(10 char); r4 varchar2(3 char); r5 varchar2(10 byte);
                r6 varchar2(5 char); r7 varchar2(10 char); r8 varchar2(3 char); r9 varchar2(10 char); r10 varchar2(12 char);
                r11 varchar2(10 char); r12 varchar2(10 char); r13 varchar2(4 char); r14 varchar2(20 char); r15 clob;
                r16 orders.code%type; r17 varchar2(10 char);
                s1 varchar2(5 char); s3 varchar2(3 char); s4 varchar2(5 char); s7 varchar2(5 byte); s8 varchar2(40 byte);
                s9 varchar2(30 char);
                a1 varchar2(10 char); p1 varchar2(10 char); f1 varchar2(10 char); o1 varchar2(10 char); k1 varchar2(10 char);
                type t_codes is table of varchar2(10 char);
                codes t_codes;
                cursor c_pad is select rpad(code, 10) v from orders;
              begin
                select rpad(code, 10) into r1 from orders where order_id = p_id;
                select rpad(code, 10) into r2 from orders where order_id = p_id;
                select lpad(label, 10) into r3 from orders where order_id = p_id;
                select rpad(label, 10) into r4 from orders where order_id = p_id;
                select rpad(code, 10) into r5 from orders where order_id = p_id;
                select rpad(code, p_len) into r6 from orders where order_id = p_id;
                select trim(rpad(code, 10)) into r7 from orders where order_id = p_id;
                select substr(rpad(code, 10), 1, 3) into r8 from orders where order_id = p_id;
                select rpad(substr(code, 1, 3), 10) into r9 from orders where order_id = p_id;
                select '#' || rpad(code, 10) into r10 from orders where order_id = p_id;
                select nvl(rpad(code, 10), 'none') into r11 from orders where order_id = p_id;
                select replace(rpad(code, 10), ' ', '_') into r12 from orders where order_id = p_id;
                select lpad(amount, 4) into r13 from orders where order_id = p_id;
                select rpad(code, 20) into r14 from orders where order_id = p_id;
                select rpad(code, 10) into r15 from orders where order_id = p_id;
                select rpad(code, 10) into r16 from orders where order_id = p_id;
                select lpad(code, 10, '*') into r17 from orders where order_id = p_id;
                select substr(code, 1, 5) into s1 from orders where order_id = p_id;
                select substr(code, -3) into s3 from orders where order_id = p_id;
                select substr(code, 16) into s4 from orders where order_id = p_id;
                select substrb(note, 1, 5) into s7 from orders where order_id = p_id;
                select substrb(code, 1, 40) into s8 from orders where order_id = p_id;
                select substr(code, 1, 25) into s9 from orders where order_id = p_id;
                select rpad(code, 10) bulk collect into codes from orders;
                open c_pad;
                fetch c_pad into k1;
                close c_pad;
                for r in (select code from orders) loop
                  a1 := lpad(r.code, 10);
                  p1 := rpad('x', 10, r.code);
                  take(rpad(r.code, 10));
                end loop;
                f1 := padded_code(p_id);
                out_code(p_id, o1);
                insert into orders_hist (code10) select rpad(code, 10) from orders;
              end;
            end;
            /
        """.trimIndent() + "\n")
        // Each a target Oracle refuses a value for, though the column's own size or a length inside the pad fits it.
        Files.writeString(sources.resolve("pk_wide.sql"), """
            create or replace procedure show_wide(p_id number, p_len number) is
              w1 varchar2(4 char); w2 varchar2(4 char); w3 varchar2(5 char); w4 orders.label%type; w5 varchar2(4 char); w6 varchar2(3 char);
              w7 varchar2(3 char); v1 varchar2(20 char);
            begin
              select substr(rpad(label, 10), 1, 8) into w1 from orders where order_id = p_id;
              select ltrim(rpad(label, 10)) into w2 from orders where order_id = p_id;
              select substr(rpad(substr(code, 1, 3), 10), 1, 8) into w3 from orders where order_id = p_id;
              select rpad(label, 10) into w4 from orders where order_id = p_id;
              select trim(rpad(label, 10)) into w5 from orders where order_id = p_id;
              select substr(rpad(label, p_len), 1, 3) into w6 from orders where order_id = p_id;
              select trim(rpad(label, p_len)) into w7 from orders where order_id = p_id;
              select note into v1 from orders where order_id = p_id;
              insert into orders_hist (code10) values (lpad(substr(v1, 1, 4), 10));
            end;
            /
        """.trimIndent() + "\n")
        // Oracle takes the padding off only when both are of blanks and the trim is of the padded end.
        Files.writeString(sources.resolve("pk_trim.sql"), """
            create or replace procedure show_trim(p_id number, p_pad varchar2) is
              b1 orders.lb%type; b2 orders.lb%type; b3 orders.lb%type; b4 orders.lb%type;
              t1 varchar2(4 char); t2 varchar2(4 char); t3 varchar2(4 char); t4 varchar2(4 char); t5 varchar2(4 char); t6 varchar2(4 char);
              t7 varchar2(4 char); t8 varchar2(4 char); t9 varchar2(4 char);
            begin
              select rpad(lb, 10) into b1 from orders where order_id = p_id;
              select rpad(lb, 5) into b2 from orders where order_id = p_id;
              select rpad(lb, 2) into b3 from orders where order_id = p_id;
              select rpad(lb, 11) into b4 from orders where order_id = p_id;
              select trim(rpad(label, 10, '*')) into t1 from orders where order_id = p_id;
              select rtrim(rpad(label, 10, ' ')) into t2 from orders where order_id = p_id;
              select trim('*' from rpad(label, 10)) into t3 from orders where order_id = p_id;
              select trim(rpad(label, 10, p_pad)) into t4 from orders where order_id = p_id;
              select rtrim(rpad(label, 10), '*') into t5 from orders where order_id = p_id;
              select trim(both ' ' from rpad(label, 10)) into t6 from orders where order_id = p_id;
              select trim(leading from rpad(label, 10)) into t7 from orders where order_id = p_id;
              select trim(trailing from rpad(label, 10)) into t8 from orders where order_id = p_id;
              select rtrim(rpad(label, 10), '* ') into t9 from orders where order_id = p_id;
            end;
            /
        """.trimIndent() + "\n")
        // A variable's lengths go on through an expression of it written to a column.
        Files.writeString(sources.resolve("pk_written.sql"), """
            create or replace procedure write_hist(p_id number) is
              v6 varchar2(20 char); v7 varchar2(20 char); v8 varchar2(20 char); v9 varchar2(20 char); va varchar2(20 char);
            begin
              select substr(code, 1, 5) into v6 from orders where order_id = p_id;
              insert into orders_hist (c5) values (upper(v6));
              select rpad(code, 5) into v7 from orders where order_id = p_id;
              insert into orders_hist (c6) values (v7 || 'x');
              select substr(code, 17) into va from orders where order_id = p_id;
              insert into orders_hist (c4) values (upper(va));
              select rpad(label, 10) into v8 from orders where order_id = p_id;
              insert into orders_hist (c4) values (trim(v8));
              select rpad(label, 10, '*') into v9 from orders where order_id = p_id;
              insert into orders_hist (l4) values (trim(v9));
            end;
            /
            create or replace procedure write_replaced(p_id number) is
              v6 varchar2(20 char);
            begin
              select substr(code, 1, 5) into v6 from orders where order_id = p_id;
              insert into orders_hist (c5) values (replace(v6, 'a', 'xx'));
            end;
            /
            create or replace procedure write_both(p_id number) is
              vb varchar2(20 char);
            begin
              select substr(note, 1, 5) into vb from orders where order_id = p_id;
              insert into orders_hist (c5) values (upper(vb));
              insert into orders_hist (c5) values (replace(vb, 'a', 'xx'));
            end;
            /
        """.trimIndent() + "\n")
        db = temp.resolve("pad.db")
        // The tables' columns, so that zpa reads the names of the queries as their columns.
        val columns = lookupTables("SHOP", "ORDERS" to listOf("ORDER_ID" to number(10), "CODE" to varchar2(20, LengthSemantics.CHAR),
            "NOTE" to varchar2(40), "AMOUNT" to number(8, 2), "LABEL" to varchar2(4, LengthSemantics.CHAR), "LB" to varchar2(10)),
            "ORDERS_HIST" to listOf("CODE10" to 10, "C5" to 5, "C6" to 6, "C4" to 4, "L4" to 4).map { (name, length) -> name to varchar2(length, LengthSemantics.CHAR) })
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", dictionary = columns, threads = 1))
        index = AtlasIndex(db, sources)
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun rows(name: String, file: String, size: Int?): List<ColumnPlace> =
        index.columnPlaces("db:SHOP.ORDERS.$name", PlaceFilter(size, Verdict.entries.toSet(), concatenated = true)).result!!.rows
            .filter { it.path == file && it.functions.isNotEmpty() }.sortedWith(compareBy({ it.line }, { it.targetWritten }))

    /** Each place of [name] read through functions, in line order: its target, source, functions, verdict, room, length and the size it takes whole. */
    private fun places(name: String, file: String = "pk_pad.sql"): List<String> = rows(name, file, null).map {
        listOfNotNull(
            it.targetWritten, it.source + if (it.bulk) " BULK" else "", it.functions.joinToString(","), "concatenated".takeIf { _ -> it.concatenated },
            it.verdict, it.verdictReason, it.room?.let { room -> "room $room" }, it.exactLength?.let { n -> "exactly $n" },
            it.kept?.let { n -> "kept $n ${it.keptUnit}" }, "up to ${it.fitsUpTo ?: "-"}"
        ).joinToString(" ")
    }

    private fun verdicts(size: Int, vararg targets: String): List<String> =
        (rows("CODE", "pk_pad.sql", size) + rows("AMOUNT", "pk_pad.sql", size) + rows("LABEL", "pk_pad.sql", size))
            .filter { it.targetWritten in targets }.map { it.targetWritten + " " + it.verdict }

    @Test
    fun `each target of a padded value compares with the pad's length, and a longer value is cut`() {
        assertThat(places("CODE")).containsExactly(
            "l1 IN_ARGUMENT RPAD SMALLER exactly 10 up to -",
            "p_out ASSIGNMENT RPAD CALLER_DECIDES exactly 10 up to -",
            "r1 SELECT_INTO RPAD CUT exactly 10 up to 10",
            "r2 SELECT_INTO RPAD SMALLER exactly 10 up to -",
            "r5 SELECT_INTO RPAD UNKNOWN UNIT_MISMATCH exactly 10 up to -",
            "r6 SELECT_INTO RPAD UNKNOWN LENGTH_NOT_LITERAL up to -",
            "r7 SELECT_INTO TRIM,RPAD CUT kept 10 CHAR up to 10",
            "r8 SELECT_INTO SUBSTR,RPAD CUT kept 3 CHAR up to 3",
            "r9 SELECT_INTO RPAD,SUBSTR CUT exactly 10 up to 3",
            "r10 SELECT_INTO RPAD concatenated CUT room 2 exactly 10 up to 10",
            "r11 SELECT_INTO NVL,RPAD CUT exactly 10 up to 10",
            "r12 SELECT_INTO REPLACE,RPAD SMALLER up to 10",
            "r14 SELECT_INTO RPAD FITS exactly 20 up to 20",
            "r15 SELECT_INTO RPAD CUT exactly 10 up to 10",
            "r16 SELECT_INTO RPAD CUT exactly 10 up to 10",
            "r17 SELECT_INTO LPAD CUT exactly 10 up to 10",
            "s1 SELECT_INTO SUBSTR CUT kept 5 CHAR up to 5",
            "s3 SELECT_INTO SUBSTR CUT kept 3 CHAR up to 3",
            "s4 SELECT_INTO SUBSTR FITS kept 5 CHAR up to 20",
            "s8 SELECT_INTO SUBSTRB UNKNOWN UNIT_MISMATCH kept 40 BYTE up to 10",
            "s9 SELECT_INTO SUBSTR FITS kept 25 CHAR up to 25",
            "codes SELECT_INTO BULK RPAD CUT exactly 10 up to 10",
            "k1 FETCH RPAD CUT exactly 10 up to 10",
            "a1 ASSIGNMENT LPAD CUT exactly 10 up to 10",
            "f1 RETURNED RPAD CUT exactly 10 up to 10",
            "o1 OUT_ARGUMENT RPAD CUT exactly 10 up to 10"
        )
        assertThat(places("LABEL")).containsExactly("r3 SELECT_INTO LPAD FITS exactly 10 up to 10", "r4 SELECT_INTO RPAD SMALLER exactly 10 up to -")
        assertThat(places("AMOUNT")).containsExactly("r13 SELECT_INTO LPAD CUT exactly 4 up to 1")
        assertThat(places("NOTE")).containsExactly("s7 SELECT_INTO SUBSTRB CUT kept 5 BYTE up to 5")
    }

    @Test
    fun `a size given decides what is cut the same way, and never what a pad's length fits`() {
        assertThat(verdicts(8, "r1", "r2", "r7", "r8", "r9", "r12", "r13", "r14", "s1", "s9")).containsExactly(
            "r1 FITS", "r2 SMALLER", "r7 FITS", "r8 CUT", "r9 CUT", "r12 FITS", "r14 FITS", "s1 CUT", "s9 FITS", "r13 CUT")
        assertThat(verdicts(3, "r4", "r8", "r9", "s1", "s3")).containsExactly("r8 FITS", "r9 FITS", "s1 FITS", "s3 FITS", "r4 SMALLER")
        // The column's own size must hold the pad's length too.
        assertThat(verdicts(8, "r16")).containsExactly("r16 SMALLER")
        assertThat(verdicts(10, "r16")).containsExactly("r16 FOLLOWS")
    }

    @Test
    fun `what a pad lengthens is not taken for the size of the column or of a part inside it`() {
        assertThat(places("LABEL", "pk_wide.sql")).containsExactly(
            "w1 SELECT_INTO SUBSTR,RPAD SMALLER kept 8 CHAR up to -",
            "w2 SELECT_INTO LTRIM,RPAD SMALLER kept 10 CHAR up to -",         // the padding is on the right
            "w4 SELECT_INTO RPAD SMALLER exactly 10 up to 10",
            "w5 SELECT_INTO TRIM,RPAD FITS kept 10 CHAR up to 4",             // the padding is taken off
            "w6 SELECT_INTO SUBSTR,RPAD CUT kept 3 CHAR up to 3",
            "w7 SELECT_INTO TRIM,RPAD UNKNOWN LENGTH_NOT_LITERAL up to -"
        )
        assertThat(places("CODE", "pk_wide.sql")).containsExactly("w3 SELECT_INTO SUBSTR,RPAD,SUBSTR SMALLER kept 8 CHAR up to -")
    }

    @Test
    fun `a pad's length compares with the bytes of a column that counts them, through a target of its type`() {
        assertThat(places("LB", "pk_trim.sql")).containsExactly(
            "b1 SELECT_INTO RPAD UNKNOWN UNIT_MISMATCH exactly 10 up to -",
            "b2 SELECT_INTO RPAD UNKNOWN UNIT_MISMATCH exactly 5 up to -",
            "b3 SELECT_INTO RPAD CUT exactly 2 up to -",
            "b4 SELECT_INTO RPAD SMALLER exactly 11 up to -"
        )
    }

    @Test
    fun `a trim takes the padding off only when both are of blanks, at the padded end`() {
        assertThat(rows("LABEL", "pk_trim.sql", null).map { "${it.targetWritten} ${it.functions.joinToString(",")} ${it.verdict}" }).containsExactly(
            "t1 TRIM,RPAD SMALLER", "t2 RTRIM,RPAD FITS", "t3 TRIM,RPAD SMALLER", "t4 TRIM,RPAD SMALLER", "t5 RTRIM,RPAD SMALLER",
            "t6 TRIM,RPAD FITS", "t7 TRIM,RPAD SMALLER", "t8 TRIM,RPAD FITS", "t9 RTRIM,RPAD FITS"
        )
    }

    /** Each column written with [name]'s value in [file]: its functions, whether concatenated, verdict, room and doubts. */
    private fun written(name: String, size: Int? = null, file: String? = null): List<String> =
        index.writtenColumns("db:SHOP.ORDERS.$name", size).result!!.rows.filter { if (file == null) it.path in setOf("pk_pad.sql", "pk_wide.sql") else it.path == file }.map {
            listOfNotNull(it.column.name, it.functions.joinToString(","), "concatenated".takeIf { _ -> it.concatenated }, it.verdict,
                it.room?.let { room -> "room $room" }, it.doubts).joinToString(" ")
        }

    @Test
    fun `an expression of a variable written to a column keeps the lengths the variable's value has`() {
        assertThat(written("CODE", file = "pk_written.sql")).containsExactlyInAnyOrder(
            "C5 UPPER,SUBSTR CUT [VALUE_CHANGED, EXPRESSION]",
            "C6 RPAD concatenated CUT room 1 [VALUE_CHANGED, EXPRESSION]",
            "C4 UPPER,SUBSTR FITS [VALUE_CHANGED, EXPRESSION]",
            "C5 REPLACE,SUBSTR SMALLER [VALUE_CHANGED, EXPRESSION]"
        )
        // Two writes of one variable are one row, of the worst verdict.
        assertThat(written("NOTE", file = "pk_written.sql")).containsExactly("C5 REPLACE,SUBSTR SMALLER [VALUE_CHANGED, EXPRESSION]")
        // The blanks a pad puts in a variable are taken off as they are around the pad itself.
        assertThat(written("LABEL", file = "pk_written.sql")).containsExactlyInAnyOrder(
            "C4 TRIM,RPAD FITS [VALUE_CHANGED, EXPRESSION]", "L4 TRIM,RPAD SMALLER [VALUE_CHANGED, EXPRESSION]")
    }

    @Test
    fun `a column written with a value cut on the way stays out of the set that grows, for that reason`() {
        val set = index.growSet("db:SHOP.ORDERS.NOTE").result!!
        assertThat(set.leftOut.map { "${it.column.name} ${it.why} ${it.verdict} ${it.doubts}" }).containsExactly(
            "CODE10 CUT CUT [EXPRESSION]", "C5 DOUBTS SMALLER [VALUE_CHANGED, EXPRESSION]")
        assertThat(set.byWhy.map { "${it.value} ${it.count}" }).containsExactly("CUT 1", "DOUBTS 1")
    }

    @Test
    fun `a padded value written to a column compares with the pad's length, read in the statement or through a variable`() {
        assertThat(written("CODE")).containsExactly("CODE10 RPAD CUT [EXPRESSION]")
        assertThat(written("CODE", 8)).containsExactly("CODE10 RPAD FITS [EXPRESSION]")
        assertThat(written("NOTE")).containsExactly("CODE10 LPAD,SUBSTR CUT [EXPRESSION]")
    }

    @Test
    fun `only a column a pad pads with is still counted`() {
        assertThat(Fixture.query(db, "SELECT message FROM coverage_note WHERE kind = 'COLUMN_VALUE_NOT_FOLLOWED' ORDER BY message")
            .map { it.substringBefore(" ") + " " + it.substringAfter(": ").substringBefore(" ") })
            .containsExactly("RECORD_ASSIGNMENT_EXPRESSION_OTHER_RPAD: 1")
    }
}
