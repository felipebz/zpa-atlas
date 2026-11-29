//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.query.AtlasIndex
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** A column's value passed to a routine inside an expression: counted in find_written_columns, not followed. */
class McpExpressionArgumentsTest {
    private val temp: Path get() = ServerFixture.temp

    private fun depot(): AtlasIndex {
        val folder = temp.resolve("expression-arguments")
        val output = folder.resolve("depot.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("depot.sql"), """
            create table crate (code varchar2(10), qty number(6));
            create table slot (code varchar2(10));
            create table bay (code varchar2(10));
            create table dock (code varchar2(10));
            create table lane (code varchar2(10));
            create table gate (id number(6));
            create table shelf (code varchar2(30));
            create table wrap_log (code varchar2(30));
            create or replace procedure keep(p_code varchar2) is begin insert into shelf (code) values (p_code); end;
            /
            create or replace function wrap(p varchar2) return varchar2 is begin insert into wrap_log (code) values (p); return '[' || p || ']'; end;
            /
            create or replace procedure relay(p varchar2) is begin keep(nvl(p, 'none')); end;
            /
            create or replace procedure read_crate is
              w varchar2(10);
              n number(6);
            begin
              select code, qty into w, n from crate where rownum = 1;
              keep(upper(w));
              keep('X' || w);
              keep(n + 1);
              dbms_output.put_line(upper(w));
            end;
            /
            create or replace procedure read_slot is
              v varchar2(10);
            begin
              select code into v from slot where rownum = 1;
              relay(v);
            end;
            /
            create or replace procedure read_bay is
              v varchar2(10);
            begin
              select code into v from bay where rownum = 1;
              keep(wrap(v));
            end;
            /
            create or replace procedure read_dock is
              w varchar2(10);
            begin
              select code into w from dock where rownum = 1;
              keep(w || w);
            end;
            /
            create or replace procedure read_lane is
              w varchar2(10);
            begin
              select code into w from lane where rownum = 1;
              keep(case when w is null then 'none' else 'some' end);
            end;
            /
        """.trimIndent() + "\n")
        val nl = "&#10;"
        Files.writeString(sources.resolve("gates_fmb.xml"), """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="GATES">
            |<Trigger Name="WHEN-NEW-FORM-INSTANCE" TriggerText="select id into :global.gate_id from gate where rownum = 1;${nl}keep_gate(nvl(:parameter.p_id, :global.gate_id));"/>
            |<ModuleParameter Name="P_ID" ParameterDataType="Number"/>
            |<ProgramUnit Name="KEEP_GATE" ProgramUnitType="Procedure" ProgramUnitText="PROCEDURE keep_gate(p_id number) IS${nl}BEGIN${nl}  insert into shelf (code) values (p_id);${nl}END;"/>
            |</FormModule></Module>""".trimMargin())
        Indexer().index(IndexOptions(sources, output, compilationSchema = "DEPOT", threads = 1))
        return AtlasIndex(output, sources)
    }

    /** The rows as `COLUMN via`, and `notFollowed` as `REASON=count`. */
    private suspend fun written(client: io.modelcontextprotocol.kotlin.sdk.client.Client, key: String): Pair<List<String>, List<String>> {
        val result = client.call("find_written_columns", args { put("key", key); put("hops", 3) }).json().jsonObject["result"]!!.jsonObject
        val rows = result["rows"]!!.jsonArray.map { it.jsonObject }.map { "${it["column"]!!.jsonObject["key"]!!.jsonPrimitive.content} ${it["via"]!!.jsonPrimitive.content}" }
        val notFollowed = result["notFollowed"]!!.jsonArray.map { it.jsonObject }.map { "${it["value"]!!.jsonPrimitive.content}=${it["count"]!!.jsonPrimitive.content}" }
        return rows to notFollowed
    }

    @Test
    fun `an argument that reads the value inside an expression is counted, once, at every level, and followed no further`() = mcp(depot()) { client ->
        // upper(w) and 'X' || w; Oracle's own put_line is left out.
        assertThat(written(client, "db:DEPOT.CRATE.CODE")).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION=2"))
        assertThat(written(client, "db:DEPOT.CRATE.QTY")).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION=1"))
        // Passed as is to RELAY, whose parameter goes on inside nvl(p, 'none'): counted at the second level.
        assertThat(written(client, "db:DEPOT.SLOT.CODE")).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION=1"))
        // Into WRAP as is, followed to what it writes; the argument wrap(v) of KEEP counted.
        assertThat(written(client, "db:DEPOT.BAY.CODE")).isEqualTo(listOf("db:DEPOT.WRAP_LOG.CODE PARAMETER") to listOf("READ_IN_EXPRESSION=1"))
        // The same local read twice in one argument: one argument.
        assertThat(written(client, "db:DEPOT.DOCK.CODE")).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION=1"))
        // A name read only in a CASE condition is read inside the argument too: counted.
        assertThat(written(client, "db:DEPOT.LANE.CODE")).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION=1"))
        // A Forms trigger passing nvl(:PARAMETER.P_ID, :GLOBAL.GATE_ID) to a program unit.
        assertThat(written(client, "db:DEPOT.GATE.ID")).isEqualTo(emptyList<String>() to listOf("READ_IN_EXPRESSION=1"))
    }
}
