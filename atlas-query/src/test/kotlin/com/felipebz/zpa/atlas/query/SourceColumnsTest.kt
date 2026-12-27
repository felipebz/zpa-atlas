//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText

/** The links of a column as a text each, but for what depends on a size, from the column and from where they end. */
internal object LinksBothWays {
    /**
     * Asserts that every link [AtlasIndex.writtenColumns] gives from a column of the index [db], one hop away, is one
     * [AtlasIndex.sourceColumns] gives from the column written, the same in all but the size, and the other way round.
     */
    fun assertSame(index: AtlasIndex, db: Path) {
        val columns = DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            connection.query("SELECT key FROM entity WHERE kind = 'COLUMN' ORDER BY key") { it.getString(1) }
        }
        val forward = columns.flatMap { key ->
            index.writtenColumns(key, limit = 1000).result!!.rows.map {
                listOf(it.from.key, it.column.key, it.via, it.through?.key, it.written, it.parameter?.key, it.passedThrough?.map { p -> p.key }, it.path, it.line, it.writes,
                    it.viaView, it.sure, it.doubts, it.functions, it.concatenated).toString()
            }
        }
        val backward = columns.flatMap { key ->
            index.sourceColumns(key, limit = 1000).result!!.rows.map {
                listOf(it.column.key, it.to.key, it.via, it.through?.key, it.written, it.parameter?.key, it.passedThrough?.map { p -> p.key }, it.path, it.line, it.writes,
                    it.viaView, it.sure, it.doubts, it.functions, it.concatenated).toString()
            }
        }
        assertThat(forward).isNotEmpty()
        assertThat(backward).containsExactlyInAnyOrderElementsOf(forward)
    }
}

/** The columns whose value lands in a column or a PL/SQL target, and what lands there that is no column. */
class SourceColumnsTest {
    @TempDir
    lateinit var folder: Path

    private val shop = """
        create table orders (order_id number(10), code varchar2(20 char), status varchar2(3 char));
        create table order_hist (order_id number(10), code varchar2(20 char), note varchar2(60 char), status varchar2(3 char), loaded date);
        create table order_feed (code varchar2(20 char));
        create table order_arch (code varchar2(20 char));
        create sequence order_hist_seq;
        create or replace trigger order_feed_bi before insert on order_feed for each row
        begin
          insert into order_hist (code, loaded) values (:new.code, sysdate);
        end;
        /
        create or replace package order_copy is
          procedure keep(p_code varchar2, p_note varchar2);
          procedure copy_one(p_id number);
          function element_text(p_id number) return varchar2;
        end;
        /
        create or replace package body order_copy is
          c_open constant varchar2(3) := 'OPN';
          procedure keep(p_code varchar2, p_note varchar2) is
          begin
            insert into order_hist (order_id, code, note, status) values (order_hist_seq.nextval, p_code, upper(p_note), c_open);
          end;
          procedure copy_one(p_id number) is
            v_code orders.code%type;
            v_status varchar2(3);
          begin
            select code, status into v_code, v_status from orders where order_id = p_id;
            keep(v_code, v_code || '-' || v_status);
            insert into order_hist (order_id, code) select order_id, substr(code, 1, 10) from orders where order_id = p_id;
          end;
          function element_text(p_id number) return varchar2 is
            v_text varchar2(100);
          begin
            select '<code>' || code || '</code>' into v_text from orders where order_id = p_id;
            return v_text;
          end;
        end;
        /
        create or replace procedure archive_codes is
        begin
          insert into order_arch (code) select code from order_hist;
        end;
        /
    """.trimIndent() + "\n"

    /** The [sql] indexed: the index, and its file. */
    private fun indexed(sql: String): Pair<AtlasIndex, Path> {
        val sources = folder.resolve("src").createDirectory()
        sources.resolve("shop.sql").writeText(sql)
        val db = folder.resolve("shop.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        return AtlasIndex(db, sources) to db
    }

    private fun short(key: String?) = key?.removePrefix("db:SHOP.")?.replace(Regex("\\([^)]*\\)(@BODY)?"), "")

    private fun rows(page: SourceColumnsPage) = page.rows.map {
        listOfNotNull(
            "${it.hop} ${short(it.to.key)} <- ${short(it.column.key)} ${it.via}", it.through?.let { t -> "through ${short(t.key)}" },
            it.parameter?.let { p -> "parameter ${short(p.key)}" }, it.passedThrough?.let { chain -> "after ${chain.map { p -> short(p.key) }}" },
            it.field?.let { field -> "field $field" }, "line ${it.line}", if (it.sure) "sure" else "not sure ${it.doubts}",
            it.functions.takeIf { f -> f.isNotEmpty() }?.toString(), "concatenated".takeIf { _ -> it.concatenated }, "again".takeIf { _ -> it.again }
        ).joinToString(" ")
    }

    private fun AtlasIndex.sources(key: String, field: String? = null, hops: Int = 1) = sourceColumns("db:SHOP.$key", field, hops).result!!

    private fun counts(page: SourceColumnsPage) = page.otherValues.map { "${it.value} ${it.count}" } to page.notFollowed.map { "${it.value} ${it.count}" }

    @Test
    fun `each column whose value is written to the one asked about is a row, and what is no column is counted by its value's kind`() {
        val (index, _) = indexed(shop)
        val code = index.sources("ORDER_HIST.CODE")
        assertThat(rows(code)).containsExactly(
            "1 ORDER_HIST.CODE <- ORDERS.CODE PARAMETER through ORDER_COPY.COPY_ONE.V_CODE parameter ORDER_COPY.KEEP.P_CODE line 21 sure",
            "1 ORDER_HIST.CODE <- ORDER_FEED.CODE TRIGGER_ROW line 8 sure",
            "1 ORDER_HIST.CODE <- ORDERS.CODE SAME_STATEMENT line 29 not sure [EXPRESSION] [SUBSTR]"
        )
        assertThat(counts(code)).isEqualTo(emptyList<String>() to emptyList<String>())
        assertThat(code.rows.map { it.type.length }).containsOnly(20)

        val note = index.sources("ORDER_HIST.NOTE")
        assertThat(rows(note)).isEmpty()
        assertThat(counts(note)).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION 1"))

        val id = index.sources("ORDER_HIST.ORDER_ID")
        assertThat(rows(id)).containsExactly("1 ORDER_HIST.ORDER_ID <- ORDERS.ORDER_ID SAME_STATEMENT line 29 sure")
        // The sequence's NEXTVAL, a constant, SYSDATE: a name each, as the values written to the column give them.
        for (page in listOf(id, index.sources("ORDER_HIST.STATUS"), index.sources("ORDER_HIST.LOADED"))) {
            assertThat(counts(page)).isEqualTo(listOf("NAME 1") to emptyList<String>())
        }
        assertThat(index.sources("ORDER_HIST.STATUS").rows + index.sources("ORDER_HIST.LOADED").rows).isEmpty()
        assertThat(index.values("db:SHOP.ORDER_HIST.STATUS").result!!.map { "${it.valueKind} ${it.value}" }).containsExactly("NAME C_OPEN")
    }

    @Test
    fun `a variable's row is the column read into it`() {
        val (index, _) = indexed(shop)
        assertThat(rows(index.sources("ORDER_COPY.ELEMENT_TEXT(P_ID IN NUMBER)@BODY.V_TEXT")))
            .containsExactly("1 ORDER_COPY.ELEMENT_TEXT.V_TEXT <- ORDERS.CODE TARGET line 34 not sure [VALUE_CHANGED] concatenated")
    }

    @Test
    fun `two hops go on from each source column, a page and groups count them all`() {
        val (index, _) = indexed(shop)
        val page = index.sources("ORDER_ARCH.CODE", hops = 2)
        assertThat(rows(page)).containsExactly(
            "1 ORDER_ARCH.CODE <- ORDER_HIST.CODE SAME_STATEMENT line 41 sure",
            "2 ORDER_HIST.CODE <- ORDERS.CODE PARAMETER through ORDER_COPY.COPY_ONE.V_CODE parameter ORDER_COPY.KEEP.P_CODE line 21 sure",
            "2 ORDER_HIST.CODE <- ORDER_FEED.CODE TRIGGER_ROW line 8 sure",
            "2 ORDER_HIST.CODE <- ORDERS.CODE SAME_STATEMENT line 29 not sure [EXPRESSION] [SUBSTR]"
        )
        val second = index.sourceColumns("db:SHOP.ORDER_ARCH.CODE", hops = 2, offset = 1, limit = 2).result!!
        assertThat(second.rows).isEqualTo(page.rows.subList(1, 3))
        assertThat(second.total to second.nextOffset).isEqualTo(4 to 3)
        val groups = index.sourceColumnGroups("db:SHOP.ORDER_ARCH.CODE", hops = 2, dimensions = listOf(WrittenDimension.COLUMN)).result!!
        assertThat(groups.groups.map { "${short(it.values.single().entity!!.key)} ${it.count} ${it.writes} ${it.sure}" })
            .containsExactly("ORDERS.CODE 2 2 true", "ORDER_FEED.CODE 1 1 true", "ORDER_HIST.CODE 1 1 true")
        assertThat(groups.total).isEqualTo(4)
        val files = index.sourceColumnGroups("db:SHOP.ORDER_ARCH.CODE", hops = 2, dimensions = listOf(WrittenDimension.FILE)).result!!
        assertThat(files.groups.map { "${it.values.single().path} ${it.count}" }).containsExactly("shop.sql 4")
    }

    @Test
    fun `the links read backward are those read forward`() {
        val (index, db) = indexed(shop)
        LinksBothWays.assertSame(index, db)
    }

    @Test
    fun `a parameter's rows are the columns passed to it, by a target, through other parameters or by a call in SQL`() {
        val (index, _) = indexed("""
            create table yard (yard_id number(6), code varchar2(10), name varchar2(40));
            create table yard_log (tag varchar2(40));
            create or replace function fmt(p_text varchar2) return varchar2 is
            begin
              insert into yard_log (tag) values (p_text);
              return p_text;
            end;
            /
            create or replace procedure hand_on(p_code varchar2) is
              v_out varchar2(40);
            begin
              v_out := fmt(p_code);
            end;
            /
            create or replace procedure run(p_id number) is
              v_code varchar2(10);
              v_out varchar2(40);
            begin
              select code into v_code from yard where yard_id = p_id;
              hand_on(v_code);
              v_out := fmt('none');
              v_out := fmt(upper(v_code));
              select fmt(name) into v_out from yard where yard_id = p_id;
            end;
            /
        """.trimIndent() + "\n")
        val text = index.sources("FMT(P_TEXT IN VARCHAR2).P_TEXT")
        assertThat(rows(text)).containsExactly(
            "1 FMT.P_TEXT <- YARD.CODE PARAMETER through RUN.V_CODE parameter FMT.P_TEXT after [HAND_ON.P_CODE] line 12 sure",
            "1 FMT.P_TEXT <- YARD.NAME PARAMETER parameter FMT.P_TEXT line 23 sure"
        )
        assertThat(counts(text)).isEqualTo(listOf("STRING 1") to listOf("READ_IN_EXPRESSION 1"))
        // From the column the parameter is written to, the call in SQL is no link, as it is none from YARD.NAME: it is counted.
        val tag = index.sources("YARD_LOG.TAG")
        assertThat(rows(tag)).containsExactly("1 YARD_LOG.TAG <- YARD.CODE PARAMETER through RUN.V_CODE parameter FMT.P_TEXT after [HAND_ON.P_CODE] line 5 sure")
        assertThat(counts(tag)).isEqualTo(listOf("STRING 1") to listOf("READ_IN_EXPRESSION 1", "COLUMN_ARGUMENT 1"))
        // HAND_ON's local takes what the call gives, which the index does not hold.
        assertThat(counts(index.sources("HAND_ON(P_CODE IN VARCHAR2).V_OUT"))).isEqualTo(emptyList<String>() to listOf("ASSIGNED 1"))
    }

    @Test
    fun `a record's rows say the field each column is read into, and one field can be asked for`() {
        val (index, _) = indexed("""
            create table yard (yard_id number(6), code varchar2(10));
            create or replace procedure load_yard is
              r yard%rowtype;
            begin
              select * into r from yard where rownum = 1;
              r.code := 'X';
            end;
            /
        """.trimIndent() + "\n")
        val record = "LOAD_YARD().R"
        assertThat(rows(index.sources(record))).containsExactly(
            "1 LOAD_YARD.R <- YARD.CODE TARGET field CODE line 5 sure", "1 LOAD_YARD.R <- YARD.YARD_ID TARGET field YARD_ID line 5 sure"
        )
        val id = index.sources(record, field = "YARD_ID")
        assertThat(rows(id)).containsExactly("1 LOAD_YARD.R <- YARD.YARD_ID TARGET field YARD_ID line 5 sure")
        assertThat(counts(id).second).isEmpty()
        assertThat(counts(index.sources(record, field = "CODE")).second).containsExactly("ASSIGNED 1")
    }

    @Test
    fun `a name the code sets, with no column read into it, is counted as assigned, a constant and an initial value as names`() {
        val (index, _) = indexed(shop + """
            create or replace procedure copy_twice(p_id number) is
              v1 varchar2(20);
              v2 varchar2(20);
              v3 varchar2(20);
              v4 varchar2(20);
              v_first varchar2(20) := 'NONE';
              c_last constant varchar2(20) := 'LAST';
            begin
              select code into v1 from orders where order_id = p_id;
              v2 := v1;
              insert into order_arch (code) values (v2);
              v3 := order_copy.element_text(p_id);
              insert into order_arch (code) values (v3);
              v4 := lower(v1);
              insert into order_arch (code) values (v4);
              order_copy.keep(v2, null);
              update order_hist set status = v_first where order_id = p_id;
              update order_hist set status = c_last where order_id = p_id;
            end;
            /
        """.trimIndent() + "\n")
        val arch = index.sources("ORDER_ARCH.CODE")
        // What the function returns is followed: a link, not an assignment.
        assertThat(rows(arch)).containsExactly(
            "1 ORDER_ARCH.CODE <- ORDER_HIST.CODE SAME_STATEMENT line 41 sure",
            "1 ORDER_ARCH.CODE <- ORDERS.CODE TARGET through COPY_TWICE.V3 line 56 not sure [VALUE_CHANGED] concatenated"
        )
        assertThat(counts(arch)).isEqualTo(emptyList<String>() to listOf("ASSIGNED 2"))
        // Passed to the parameter the column is written from; and asked about itself, the same.
        assertThat(counts(index.sources("ORDER_HIST.CODE"))).isEqualTo(emptyList<String>() to listOf("ASSIGNED 1"))
        assertThat(counts(index.sources("COPY_TWICE(P_ID IN NUMBER).V2"))).isEqualTo(emptyList<String>() to listOf("ASSIGNED 1"))
        assertThat(counts(index.sources("ORDER_HIST.STATUS"))).isEqualTo(listOf("NAME 3") to emptyList<String>())
    }

    @Test
    fun `a parameter the code sets counts beside what its calls pass, a record's field set as the field written`() {
        val (index, _) = indexed("""
            create table yard (code varchar2(10), name varchar2(10));
            create table yard_log (tag varchar2(10), name varchar2(10));
            create or replace procedure keep(p_tag in out varchar2) is
              r yard%rowtype;
            begin
              p_tag := lower(p_tag);
              insert into yard_log (tag) values (p_tag);
              r.name := upper(p_tag);
              insert into yard_log (name) values (r.name);
              update yard_log set name = r.code;
            end;
            /
            create or replace procedure run is
              v_code varchar2(10);
            begin
              select code into v_code from yard where rownum = 1;
              keep(v_code);
            end;
            /
        """.trimIndent() + "\n")
        val tag = index.sources("YARD_LOG.TAG")
        assertThat(tag.rows.map { short(it.column.key) }).containsExactly("YARD.CODE")
        assertThat(counts(tag)).isEqualTo(emptyList<String>() to listOf("ASSIGNED 1"))
        // The record's fields stand for the columns of its type; NAME is set, CODE is not.
        assertThat(index.sources("YARD_LOG.NAME").rows.map { "${short(it.column.key)} ${it.doubts}" }).containsExactly("YARD.CODE [TYPE_ONLY]", "YARD.NAME [TYPE_ONLY]")
    }

    @Test
    fun `an expression that reads a name the code sets is counted once as assigned, beside what its other reads give`() {
        val (index, _) = indexed(shop + """
            create or replace procedure copy_more(p_id number) is
              v_expr varchar2(20);
              v_other varchar2(20);
              v_code varchar2(20);
              v_first varchar2(20) := 'NONE';
              c_last constant varchar2(20) := 'LAST';
            begin
              v_expr := 'A' || to_char(p_id);
              v_other := lower(v_expr);
              insert into order_arch (code) values (upper(v_expr));
              insert into order_arch (code) values (v_expr || v_other || v_expr);
              insert into order_arch (code) values (upper(v_first) || c_last);
              update order_feed set code = upper(v_first);
              select code into v_code from orders where order_id = p_id;
              update order_feed set code = v_code || v_expr;
              order_copy.keep(upper(v_expr), null);
              order_copy.keep(v_code || v_expr, null);
              order_copy.keep(upper(v_first), null);
            end;
            /
        """.trimIndent() + "\n")
        assertThat(counts(index.sources("ORDER_ARCH.CODE"))).isEqualTo(listOf("EXPRESSION 1") to listOf("ASSIGNED 2"))
        val feed = index.sources("ORDER_FEED.CODE")
        assertThat(rows(feed)).containsExactly("1 ORDER_FEED.CODE <- ORDERS.CODE TARGET through COPY_MORE.V_CODE line 58 not sure [EXPRESSION]")
        assertThat(counts(feed)).isEqualTo(listOf("EXPRESSION 1") to listOf("ASSIGNED 1"))
        // Passed to the parameter the column is written from.
        assertThat(counts(index.sources("ORDER_HIST.CODE"))).isEqualTo(listOf("EXPRESSION 1") to listOf("READ_IN_EXPRESSION 1", "ASSIGNED 2"))
    }

    @Test
    fun `values of every kind, and a write without a value, are counted`() {
        val (index, _) = indexed("""
            create table depot (depot_id number(6), code varchar2(10), place varchar2(10));
            create or replace procedure fill(p_code varchar2, p_unused varchar2) is
              v_text varchar2(10);
              v_code varchar2(10);
            begin
              insert into depot (code) values ('A');
              insert into depot (code) values (null);
              insert into depot (code) values (default);
              insert into depot (code) values (p_unused);
              insert into depot (code) values (v_text || '1');
              update depot set code = code || 'x';
              update depot set (code, place) = (select 'a', 'b' from dual union select 'c', 'd' from dual);
              select code into v_code from depot where rownum = 1;
              update depot set code = v_code;
            end;
            /
        """.trimIndent() + "\n")
        val page = index.sources("DEPOT.CODE")
        // What the column gives itself, in an expression or through a variable, is no row.
        assertThat(rows(page)).isEmpty()
        assertThat(counts(page)).isEqualTo(listOf("DEFAULT 1", "EXPRESSION 1", "NAME 1", "NULL 1", "SELF 2", "STRING 1") to listOf("NO_VALUE 1"))
    }

    @Test
    fun `a call of an overload the arguments do not decide is counted`() {
        val (index, _) = indexed("""
            create table yard (code varchar2(10));
            create table yard_log (tag varchar2(40));
            create or replace package keeper is
              procedure keep(p_tag varchar2);
              procedure keep(p_tag varchar2, p_n number default 1);
              procedure run;
            end;
            /
            create or replace package body keeper is
              procedure keep(p_tag varchar2) is
              begin
                insert into yard_log (tag) values (p_tag);
              end;
              procedure keep(p_tag varchar2, p_n number default 1) is
              begin
                null;
              end;
              procedure run is
                v_code varchar2(10);
              begin
                select code into v_code from yard where rownum = 1;
                keep(v_code);
              end;
            end;
            /
        """.trimIndent() + "\n")
        assertThat(index.writtenColumns("db:SHOP.YARD.CODE").result!!.notFollowed).containsExactly(Count("CALL_NOT_RESOLVED", 1))
        assertThat(counts(index.sources("YARD_LOG.TAG"))).isEqualTo(emptyList<String>() to listOf("CALL_NOT_RESOLVED 1"))
    }

    @Test
    fun `an entity no value is written to is refused, an unknown one is not found`() {
        val (index, _) = indexed(shop)
        assertThatThrownBy { index.sources("ORDER_HIST") }.isInstanceOf(InvalidQueryException::class.java).hasMessageStartingWith("db:SHOP.ORDER_HIST is a TABLE: ")
        assertThatThrownBy { index.sources("ORDER_HIST.CODE", field = "CODE") }.isInstanceOf(InvalidQueryException::class.java)
        assertThatThrownBy { index.sources("ORDER_HIST.CODE", hops = 4) }.isInstanceOf(InvalidQueryException::class.java)
        assertThat(index.sourceColumns("db:NO.SUCH").result).isNull()
    }
}
