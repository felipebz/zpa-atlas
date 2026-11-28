//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import kotlin.io.path.writeText

/**
 * The columns written with a column's value: in one statement, by a trigger's correlation name, through a target, a
 * parameter or a record written whole; sure or not, against a size, and followed on; and what is not followed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WrittenColumnsTest {
    private val sql = """
        create table crate (crate_id number(6), code varchar2(10), note varchar2(40));
        create table bin (bin_id number(6), code varchar2(12), label varchar2(40));
        create table bin_log (code varchar2(8), tag varchar2(20));
        create table crate_hist (crate_id number(6), code varchar2(10), note varchar2(40));
        create table ping (a varchar2(10));
        create table pong (b varchar2(10));
        create or replace trigger crate_keep after update on crate for each row
        begin
          insert into crate_hist (crate_id, code, note) values (:old.crate_id, :old.code, :old.note);
        end;
        /
        create or replace package depot as
          procedure store(p_code varchar2);
        end;
        /
        create or replace package body depot as
          procedure store(p_code varchar2) is
          begin
            insert into bin_log (code) values (p_code);
          end;
        end;
        /
        create or replace procedure move_codes(p_id number) is
          v_one varchar2(10);
          v_two varchar2(10);
          v_three varchar2(10);
          r crate%rowtype;
        begin
          insert into bin (bin_id, code) select crate_id, code from crate;
          select code into v_one from crate where crate_id = p_id;
          update bin set label = v_one where bin_id = p_id;
          depot.store(v_one);
          select code into v_two from crate where crate_id = p_id;
          v_two := 'X';
          update bin_log set tag = v_two;
          select nvl(code, '-') into v_three from crate where crate_id = p_id;
          update bin set label = v_three where bin_id = p_id;
          select * into r from crate where crate_id = p_id;
          insert into crate_hist values r;
          update crate set code = code where crate_id = p_id;
          insert into bin_log (tag) select label from bin;
          insert into ping (a) select b from pong;
          insert into pong (b) select a from ping;
        end;
        /
        create table parcel (parcel_id number(6), sku varchar2(10));
        create table shelf (shelf_id number(6), label varchar2(12));
        create or replace package ext as
          procedure remote_proc(p_v varchar2);
        end;
        /
        create or replace procedure flow(p_id number) is
          v_out varchar2(10);
          v_via varchar2(10);
        begin
          select sku into v_out from parcel where parcel_id = p_id;
          update shelf set label = v_out where shelf_id = p_id;
          ext.remote_proc(v_out);
          missing_proc(v_out);
          dbms_output.put_line(v_out);
          v_via := nvl(v_out, 'x');
          v_via := substr(v_out, 1, 2);
          v_via := lower(v_out);
          if length(v_out) > 3 then null; end if;
        end;
        /
        create table acct (bank_no number(3), branch_no number(6), acct_no number(10));
        create table treas (bank_no number(3), branch_no number(6), acct_no number(10));
        create table other (bank_no number(3));
        create or replace procedure post(p_bank number) is
          v_acct acct%rowtype;
        begin
          select * into v_acct from acct where bank_no = p_bank;
          insert into treas (bank_no, branch_no, acct_no)
            values (coalesce(v_acct.bank_no, 0), coalesce(v_acct.branch_no, 0), v_acct.acct_no);
          update other set bank_no = nvl(v_acct.bank_no, 1);
        end;
        /
        create table site (site_no number(6));
        create table lot (lot_id number(8), site_no number(6));
        create table site_copy (site_no number(6));
        create or replace procedure take_site(p_id number) is
          v_site lot.site_no%type;
        begin
          select site_no into v_site from site where site_no = p_id;
          insert into site_copy (site_no) select site_no from site;
        end;
        /
    """.trimIndent() + "\n"

    private lateinit var index: AtlasIndex

    @BeforeAll
    fun index() {
        val temp = Files.createTempDirectory("atlas-written-columns")
        val sources = temp.resolve("src").also { it.toFile().mkdirs() }
        sources.resolve("depot.sql").writeText(sql)
        val db = temp.resolve("depot.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        index = AtlasIndex(db, sources)
    }

    private fun short(key: String?) = key?.removePrefix("db:SHOP.")?.substringAfterLast(").")

    private fun rows(key: String, size: Int? = null, hops: Int = 1) = index.writtenColumns(key, size, hops).result!!.rows.map {
        listOfNotNull(
            "${it.hop} ${short(it.from.key)} -> ${short(it.column.key)} ${it.via}",
            it.through?.let { t -> "through ${short(t.key)}" }, it.parameter?.let { p -> "parameter ${short(p.key)}" },
            "line ${it.line}", if (it.sure) "sure" else "not sure ${it.doubts}", it.functions.takeIf { f -> f.isNotEmpty() }?.toString(),
            it.verdict, "again".takeIf { _ -> it.again }
        ).joinToString(" ")
    }

    @Test
    fun `each way a value gets to another column is a link, the sure ones first, the column itself left out`() {
        assertThat(rows("db:SHOP.CRATE.CODE")).containsExactly(
            "1 CRATE.CODE -> BIN.CODE SAME_STATEMENT line 29 sure FITS",
            "1 CRATE.CODE -> BIN.LABEL TARGET through V_ONE line 31 sure FITS",
            "1 CRATE.CODE -> BIN_LOG.CODE PARAMETER through V_ONE parameter P_CODE line 19 sure SMALLER",
            "1 CRATE.CODE -> CRATE_HIST.CODE TRIGGER_ROW line 9 sure FITS",
            "1 CRATE.CODE -> CRATE_HIST.CODE RECORD through R line 39 sure FITS",
            "1 CRATE.CODE -> BIN.LABEL TARGET through V_THREE line 37 not sure [VALUE_CHANGED] [NVL] FITS",
            "1 CRATE.CODE -> BIN_LOG.TAG TARGET through V_TWO line 35 not sure [TARGET_WRITTEN_ELSEWHERE] FITS"
        )
    }

    @Test
    fun `a size given is compared with each written column`() {
        val page = index.writtenColumns("db:SHOP.CRATE.CODE", 15).result!!
        assertThat(page.size).isEqualTo(15)
        assertThat(page.sizeGiven).isTrue()
        assertThat(page.rows.map { "${short(it.column.key)} ${it.type.length} ${it.verdict}" }.distinct()).containsExactly(
            "BIN.CODE 12 SMALLER", "BIN.LABEL 40 FITS", "BIN_LOG.CODE 8 SMALLER", "CRATE_HIST.CODE 10 SMALLER", "BIN_LOG.TAG 20 FITS"
        )
    }

    @Test
    fun `a field of a record read whole, inside an expression, links the column of that field alone`() {
        assertThat(rows("db:SHOP.ACCT.BANK_NO")).containsExactly(
            "1 ACCT.BANK_NO -> OTHER.BANK_NO TARGET through V_ACCT line 76 not sure [EXPRESSION] FITS",
            "1 ACCT.BANK_NO -> TREAS.BANK_NO TARGET through V_ACCT line 75 not sure [EXPRESSION] FITS"
        )
        assertThat(rows("db:SHOP.ACCT.BRANCH_NO")).containsExactly(
            "1 ACCT.BRANCH_NO -> TREAS.BRANCH_NO TARGET through V_ACCT line 75 not sure [EXPRESSION] FITS"
        )
        assertThat(rows("db:SHOP.ACCT.ACCT_NO")).containsExactly(
            "1 ACCT.ACCT_NO -> TREAS.ACCT_NO TARGET through V_ACCT line 75 sure FITS"
        )
    }

    @Test
    fun `an unresolved call and a routine without its body are not followed, Oracle's own functions and packages are no such writes`() {
        val page = index.writtenColumns("db:SHOP.PARCEL.SKU").result!!
        assertThat(page.rows.map { short(it.column.key) }).containsExactly("SHELF.LABEL")
        assertThat(page.notFollowed).containsExactly(Count("CALL_NOT_RESOLVED", 1), Count("ROUTINE_NOT_INDEXED", 1))
    }

    @Test
    fun `a column of the growing set follows the change, in the places anchored to it and as a written column`() {
        val all = PlaceFilter(size = 8, verdicts = Verdict.entries.toSet())
        fun verdicts(filter: PlaceFilter) = index.columnPlaces("db:SHOP.SITE.SITE_NO", filter).result!!.rows.map { "${it.targetWritten} ${it.placeClass} ${it.verdict} ${it.fitsUpTo}" }
        assertThat(verdicts(all)).containsExactly("v_site ANCHORED_ELSEWHERE SMALLER 6")
        val growing = setOf("db:SHOP.LOT.SITE_NO", "db:SHOP.SITE.SITE_NO")
        assertThat(verdicts(all.copy(growing = growing))).containsExactly("v_site ANCHORED_ELSEWHERE FOLLOWS null")
        val groups = index.columnPlaceGroups("db:SHOP.SITE.SITE_NO", PlaceFilter(size = 8, growing = growing)).result!!
        assertThat(groups.counts.single { it.name == "FOLLOWS" }.count to groups.fitsUpTo).isEqualTo(1 to emptyList<SizeCount>())
        fun written(growing: Set<String>) = index.writtenColumns("db:SHOP.SITE.SITE_NO", 8, growing = growing).result!!.rows.map { "${short(it.column.key)} ${it.verdict}" }
        assertThat(written(emptySet())).containsExactly("SITE_COPY.SITE_NO SMALLER")
        assertThat(written(setOf("db:SHOP.SITE_COPY.SITE_NO"))).containsExactly("SITE_COPY.SITE_NO FOLLOWS")
        assertThatThrownBy { written(setOf("db:SHOP.SITE", "db:SHOP.NO_SUCH.COL")) }.isInstanceOf(InvalidQueryException::class.java)
            .hasMessage("Not a column of the index, in growing: db:SHOP.SITE, db:SHOP.NO_SUCH.COL")
    }

    @Test
    fun `following on marks a column reached before, and stops in a cycle`() {
        assertThat(rows("db:SHOP.CRATE.CODE", hops = 3).filter { it.startsWith("2 ") })
            .containsExactly("2 BIN.LABEL -> BIN_LOG.TAG SAME_STATEMENT line 41 sure FITS again")
        assertThat(rows("db:SHOP.PING.A", hops = 3)).containsExactly(
            "1 PING.A -> PONG.B SAME_STATEMENT line 43 sure FITS",
            "2 PONG.B -> PING.A SAME_STATEMENT line 42 sure FITS again"
        )
        assertThat(index.writtenColumns("db:SHOP.CRATE.CODE", hops = 3, limit = 2).result!!.let { it.rows.size to it.nextOffset }).isEqualTo(2 to 2)
        assertThatThrownBy { index.writtenColumns("db:SHOP.CRATE.CODE", hops = 4) }.isInstanceOf(InvalidQueryException::class.java)
        assertThat(index.writtenColumns("db:NO.SUCH").result).isNull()
    }
}
