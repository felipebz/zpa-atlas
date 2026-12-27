//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import kotlin.io.path.writeText

/**
 * A column's value passed from one parameter on to another, followed level by level into the columns the last one is
 * written to: each parameter once, and the calls that bind nothing counted.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ParameterChainTest {
    private val sql = """
        create table crate (code varchar2(10), tag varchar2(10), note varchar2(10), mark varchar2(10), back varchar2(10));
        create table shelf (code varchar2(10));
        create table bin (tag varchar2(10));
        create table rack (note varchar2(12));
        create or replace procedure keep(p_code varchar2) is
        begin
          insert into shelf (code) values (p_code);
        end;
        /
        create or replace procedure outer(p varchar2) is
        begin
          keep(p);
        end;
        /
        create or replace procedure top is
          w varchar2(10);
        begin
          select code into w from crate where rownum = 1;
          outer(w);
        end;
        /
        create or replace procedure third(p_tag varchar2) is
        begin
          insert into bin (tag) values (p_tag);
        end;
        /
        create or replace procedure second(p_b varchar2) is
        begin
          third(p_b);
        end;
        /
        create or replace procedure first(p_a varchar2) is
        begin
          second(p_a);
        end;
        /
        create or replace procedure start_tag is
          w varchar2(10);
        begin
          select tag into w from crate where rownum = 1;
          first(w);
        end;
        /
        create or replace package ping_pong is
          procedure ping(p_n varchar2, p_depth number);
          procedure pong(p_n varchar2, p_depth number);
        end;
        /
        create or replace package body ping_pong is
          procedure ping(p_n varchar2, p_depth number) is
          begin
            if p_depth > 0 then pong(p_n, p_depth - 1); end if;
            insert into rack (note) values (p_n);
          end;
          procedure pong(p_n varchar2, p_depth number) is
          begin
            ping(p_n, p_depth);
          end;
        end;
        /
        create or replace procedure start_note is
          w varchar2(10);
        begin
          select note into w from crate where rownum = 1;
          ping_pong.ping(w, 3);
        end;
        /
        create or replace procedure hand_on(p_m varchar2) is
        begin
          remote_api.store(p_m);
        end;
        /
        create or replace procedure start_mark is
          w varchar2(10);
        begin
          select mark into w from crate where rownum = 1;
          hand_on(w);
        end;
        /
        create or replace procedure write_back(p_v varchar2) is
        begin
          update crate set back = p_v;
        end;
        /
        create or replace procedure relay(p_r varchar2) is
        begin
          write_back(p_r);
        end;
        /
        create or replace procedure start_back is
          w varchar2(10);
        begin
          select back into w from crate where rownum = 1;
          relay(w);
        end;
        /
        create table depot (code varchar2(10));
        create table ledger (code varchar2(10));
        create or replace procedure f10(p10 varchar2) is
        begin
          insert into ledger (code) values (p10);
        end;
        /
        create or replace procedure f9(p9 varchar2) is
        begin
          f10(p9);
          f10(p9);
          f10(p9);
          f10(p9);
          f10(p9);
        end;
        /
        create or replace procedure f8(p8 varchar2) is
        begin
          f9(p8);
          f9(p8);
          f9(p8);
          f9(p8);
          f9(p8);
        end;
        /
        create or replace procedure f7(p7 varchar2) is
        begin
          f8(p7);
          f8(p7);
          f8(p7);
          f8(p7);
          f8(p7);
        end;
        /
        create or replace procedure f6(p6 varchar2) is
        begin
          f7(p6);
          f7(p6);
          f7(p6);
          f7(p6);
          f7(p6);
        end;
        /
        create or replace procedure f5(p5 varchar2) is
        begin
          f6(p5);
          f6(p5);
          f6(p5);
          f6(p5);
          f6(p5);
        end;
        /
        create or replace procedure f4(p4 varchar2) is
        begin
          f5(p4);
          f5(p4);
          f5(p4);
          f5(p4);
          f5(p4);
        end;
        /
        create or replace procedure f3(p3 varchar2) is
        begin
          f4(p3);
          f4(p3);
          f4(p3);
          f4(p3);
          f4(p3);
        end;
        /
        create or replace procedure f2(p2 varchar2) is
        begin
          f3(p2);
          f3(p2);
          f3(p2);
          f3(p2);
          f3(p2);
        end;
        /
        create or replace procedure f1(p1 varchar2) is
        begin
          f2(p1);
          f2(p1);
          f2(p1);
          f2(p1);
          f2(p1);
        end;
        /
        create or replace procedure start_fan is
          w varchar2(10);
        begin
          select code into w from depot where rownum = 1;
          f1(w);
        end;
        /
    """.trimIndent() + "\n"

    private lateinit var index: AtlasIndex

    @BeforeAll
    fun index() {
        val temp = Files.createTempDirectory("atlas-parameter-chain")
        val sources = temp.resolve("src").also { it.toFile().mkdirs() }
        sources.resolve("chain.sql").writeText(sql)
        val db = temp.resolve("chain.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        index = AtlasIndex(db, sources)
    }

    private fun short(key: String?) = key?.removePrefix("db:SHOP.")?.replace(Regex("\\([^)]*\\)"), "")

    private fun rows(key: String) = index.writtenColumns(key, hops = 3).result!!.rows.map {
        "${it.hop} ${short(it.column.key)} ${it.via} ${(it.passedThrough.orEmpty() + listOfNotNull(it.parameter)).joinToString(" > ") { p -> short(p.key)!! }}" +
            if (it.sure) " sure" else " not sure ${it.doubts}"
    }

    @Test
    fun `a parameter passed on is followed into the parameter it is passed to, and its writes`() {
        assertThat(rows("db:SHOP.CRATE.CODE")).containsExactly("1 SHELF.CODE PARAMETER OUTER.P > KEEP.P_CODE sure")
        assertThat(rows("db:SHOP.CRATE.TAG")).containsExactly("1 BIN.TAG PARAMETER FIRST.P_A > SECOND.P_B > THIRD.P_TAG sure")
    }

    @Test
    fun `a parameter passed on many times keeps one pass per origin, so the chain grows with the parameters`() {
        val started = System.nanoTime()
        assertThat(rows("db:SHOP.DEPOT.CODE")).containsExactly(
            "1 LEDGER.CODE PARAMETER F1.P1 > F2.P2 > F3.P3 > F4.P4 > F5.P5 > F6.P6 > F7.P7 > F8.P8 > F9.P9 > F10.P10 sure"
        )
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2_000)
    }

    @Test
    fun `routines that call each other with the same parameter end`() {
        assertThat(rows("db:SHOP.CRATE.NOTE")).containsExactly("1 RACK.NOTE PARAMETER PING_PONG.PING.P_N sure")
    }

    @Test
    fun `a pass to a call the index does not resolve is counted`() {
        val page = index.writtenColumns("db:SHOP.CRATE.MARK").result!!
        assertThat(page.rows).isEmpty()
        assertThat(page.notFollowed).containsExactly(Count("CALL_NOT_RESOLVED", 1))
    }

    @Test
    fun `a chain that writes the column asked about leaves it out`() {
        assertThat(rows("db:SHOP.CRATE.BACK")).isEmpty()
    }

    @Test
    fun `every link is the same read from the column written`() = LinksBothWays.assertSame(index, index.database)
}
