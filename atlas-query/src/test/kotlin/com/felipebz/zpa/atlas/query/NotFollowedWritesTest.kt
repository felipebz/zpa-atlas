//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText

/** The writes of a column's value that go through a parameter no link follows, counted from the column. */
class NotFollowedWritesTest {
    @TempDir
    lateinit var folder: Path

    private fun indexed(sql: String): AtlasIndex {
        val sources = folder.resolve("src").createDirectory()
        sources.resolve("yard.sql").writeText(sql.trimIndent() + "\n")
        val db = folder.resolve("yard.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        return AtlasIndex(db, sources).also { LinksBothWays.assertSame(it, db) }
    }

    private fun AtlasIndex.notFollowed(column: String) = writtenColumns("db:SHOP.$column").result!!.notFollowed.map { "${it.value} ${it.count}" }
    private fun AtlasIndex.written(column: String) = writtenColumns("db:SHOP.$column").result!!.rows.map { it.column.key.removePrefix("db:SHOP.") }

    @Test
    fun `a parameter written inside an expression is counted once for each expression, unless it is linked another way`() {
        val index = indexed("""
            create table yard (code varchar2(10), label varchar2(40));
            create table yard_log (tag varchar2(40), note varchar2(40), whole varchar2(40), both varchar2(40));
            create or replace procedure keep(p_code varchar2, p_label varchar2) is
            begin
              insert into yard_log (tag, note) values (upper(p_code), p_code || '/' || p_code);
              insert into yard_log (whole) values (p_label);
              insert into yard_log (both) select p_label || y.label from yard y;
            end;
            /
            create or replace procedure run is
              v_code varchar2(10);
              v_label varchar2(40);
            begin
              select code, label into v_code, v_label from yard where rownum = 1;
              keep(v_code, v_label);
            end;
            /
        """)
        assertThat(index.written("YARD.CODE")).isEmpty()
        assertThat(index.notFollowed("YARD.CODE")).containsExactly("READ_IN_EXPRESSION 2")
        assertThat(index.written("YARD.LABEL")).containsExactly("YARD_LOG.WHOLE", "YARD_LOG.BOTH")
        assertThat(index.notFollowed("YARD.LABEL")).isEmpty()
    }

    @Test
    fun `a column passed itself is counted when the parameter's value is written to a column, there or further on`() {
        val index = indexed("""
            create table yard (code varchar2(10), name varchar2(10), note varchar2(10), place varchar2(10));
            create table yard_log (tag varchar2(40), name varchar2(10));
            create or replace function fmt(p_text varchar2) return varchar2 is
            begin
              insert into yard_log (tag) values (p_text);
              return p_text;
            end;
            /
            create or replace function hand_on(p_note varchar2) return varchar2 is
            begin
              return fmt(p_note);
            end;
            /
            create or replace function shout(p_place varchar2) return varchar2 is
            begin
              insert into yard_log (tag) values (upper(p_place));
              return p_place;
            end;
            /
            create or replace function plain(p_name varchar2) return varchar2 is
            begin
              return p_name;
            end;
            /
            create or replace procedure run is
              v_a varchar2(40);
              v_b varchar2(40);
              v_c varchar2(40);
              v_d varchar2(40);
            begin
              select fmt(code), plain(name), hand_on(note), shout(place) into v_a, v_b, v_c, v_d from yard where rownum = 1;
              insert into yard_log (name) select name from yard;
            end;
            /
            create or replace procedure keep(p_tag varchar2) is
            begin
              insert into yard_log (tag) values (p_tag);
            end;
            /
            create or replace trigger yard_bi before insert on yard for each row
            begin
              keep(:new.code);
            end;
            /
        """)
        // By the query, and by the trigger.
        assertThat(index.notFollowed("YARD.CODE")).containsExactly("COLUMN_ARGUMENT 2")
        assertThat(index.notFollowed("YARD.NOTE")).containsExactly("COLUMN_ARGUMENT 1")
        assertThat(index.notFollowed("YARD.PLACE")).containsExactly("COLUMN_ARGUMENT 1")
        // A parameter no column is written from: a link of its own, and nothing left out.
        assertThat(index.written("YARD.NAME")).containsExactly("YARD_LOG.NAME")
        assertThat(index.notFollowed("YARD.NAME")).isEmpty()
    }

    @Test
    fun `a column read inside an expression passed to a parameter written to a column is counted once for each expression`() {
        val index = indexed("""
            create table cust (cid number(6), cnote varchar2(30), cplain varchar2(30), cname varchar2(30));
            create table cust_log (cname varchar2(30));
            create table gone (gcode varchar2(30), gold varchar2(30));
            create or replace function fmt(p varchar2) return varchar2 is
            begin
              insert into cust_log (cname) values (p);
              return p;
            end;
            /
            create or replace function hand_on(p_on varchar2) return varchar2 is
            begin
              return fmt(p_on);
            end;
            /
            create or replace function plain(p_plain varchar2) return varchar2 is
            begin
              return p_plain;
            end;
            /
            create or replace procedure keep(p_tag varchar2) is
            begin
              insert into cust_log (cname) values (p_tag);
            end;
            /
            create or replace procedure use_fmt is
              v varchar2(30);
            begin
              select fmt(upper(cnote)) into v from cust where cid = 1;
              select hand_on(cnote || '/' || cnote) into v from cust where cid = 1;
              select plain(upper(cplain)) into v from cust where cid = 1;
              insert into cust_log (cname) select cname from cust;
            end;
            /
            create or replace trigger gone_bi before update on gone for each row
            begin
              keep(upper(:new.gcode));
              keep(upper(:old.gold));
            end;
            /
        """)
        // By the call, and by the parameter handed on; the column twice in one expression is one.
        assertThat(index.notFollowed("CUST.CNOTE")).containsExactly("READ_IN_EXPRESSION 2")
        assertThat(index.notFollowed("GONE.GCODE")).containsExactly("READ_IN_EXPRESSION 1")
        assertThat(index.notFollowed("GONE.GOLD")).containsExactly("READ_IN_EXPRESSION 1")
        // A parameter no column is written from.
        assertThat(index.notFollowed("CUST.CPLAIN")).isEmpty()
        assertThat(index.sourceColumns("db:SHOP.CUST_LOG.CNAME").result!!.notFollowed).containsExactly(Count("READ_IN_EXPRESSION", 4))
    }
}
