//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.query.AtlasIndex
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** What a value search on a depot's order status could not compare with the value asked, through MCP. */
class McpNotComparedTest {
    private val temp: Path get() = ServerFixture.temp

    /**
     * `ORDERS.STATUS` set to 13 in every way the index does not compare with 13 (a parameter fed 13 by a call, a local
     * assigned 13, a constant declared 13, another column, a record written whole, an expression, a bind, a write whose
     * statement gives no value, a Forms item assigned 13 and saved by its block), and once as the literal 13.
     * `TAGS.TAG` and `LOG_CODE`'s parameter only ever get literals; `SET_FLAG`'s second parameter has a default.
     */
    private fun depot(): AtlasIndex {
        val folder = temp.resolve("depot-not-compared")
        val output = folder.resolve("depot.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("tables.sql"), """
            create table orders (id number(10), status number(3), note varchar2(20));
            create table codes (code number(3), name varchar2(20));
            create table tags (tag varchar2(20));
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("depot_api.sql"), """
            create or replace package depot_api is
              c_cancelled constant number := 13;
              procedure set_status(p_id number, p_status number);
              procedure set_flag(p_id number, p_flag number default 0);
              procedure log_code(p_code number);
            end;
            /
            create or replace package body depot_api is
              procedure set_status(p_id number, p_status number) is
              begin
                update orders set status = p_status where id = p_id;
              end;
              procedure set_flag(p_id number, p_flag number default 0) is
              begin
                update orders set status = 13 where id = p_id;
                insert into tags (tag) values ('13');
              end;
              procedure log_code(p_code number) is
              begin
                null;
              end;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("depot_more.sql"), """
            create or replace procedure depot_more(p_id number) is
              l_status number;
              r orders%rowtype;
            begin
              depot_api.set_status(p_id, 13);
              depot_api.log_code(13);
              l_status := 13;
              update orders set status = l_status where id = p_id;
              update orders set status = depot_api.c_cancelled where id = p_id;
              insert into orders (id, status) select p_id, code from codes where rownum = 1;
              r.status := 13;
              insert into orders values r;
              update orders set status = status + 1 where id = p_id;
              update orders set (status) = (select code from codes union all select 13 from dual) where id = p_id;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("depot_fix.sql"), "update orders set status = :new_status where id = 1;\n")
        Files.writeString(sources.resolve("depot_fmb.xml"), """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="DEPOT_DESK">
            |<Block Name="ORDERS" QueryDataSourceName="ORDERS">
            |<Item Name="ID" DataType="Number" MaximumLength="10"/>
            |<Item Name="STATUS" DataType="Number" MaximumLength="3"/>
            |<Trigger Name="WHEN-NEW-RECORD-INSTANCE" TriggerText=":orders.status := 13;"/>
            |</Block>
            |</FormModule></Module>""".trimMargin())
        Indexer().index(IndexOptions(sources, output, compilationSchema = "DEPOT", threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun JsonObject.result() = getValue("result").jsonObject

    @Test
    fun `a search for 13 in the status finds the one literal and counts what else could carry it`() = mcp(depot()) { client ->
        val result = client.call("find_value_sites", args {
            put("key", "db:DEPOT.ORDERS.STATUS"); put("value_kind", "NUMBER"); put("value", "13")
        }).json().jsonObject.result()
        assertThat(result.getValue("total").toString()).isEqualTo("1")
        assertThat(result.getValue("notCompared").toString()).isEqualTo(
            """{"names":{"COLUMN":1,"CONSTANT":1,"PARAMETER":1,"RECORD":1,"VARIABLE":1},"expressions":1,"binds":1,""" +
                """"withoutValue":{"set operator or *":1},"formsItems":1}"""
        )
    }

    @Test
    fun `the counts follow the files the search keeps`() = mcp(depot()) { client ->
        val result = client.call("get_values", args {
            put("key", "db:DEPOT.ORDERS.STATUS"); putJsonArray("exclude_paths") { add(JsonPrimitive("depot_more.sql")) }
        }).json().jsonObject.result()
        assertThat(result.getValue("notCompared").toString()).isEqualTo("""{"names":{"PARAMETER":1},"binds":1,"formsItems":1}""")
    }

    @Test
    fun `a column written only with literals has nothing left to compare`() = mcp(depot()) { client ->
        val result = client.call("find_value_sites", args {
            put("key", "db:DEPOT.TAGS.TAG"); put("value_kind", "STRING"); put("value", "14")
        }).json().jsonObject.result()
        assertThat(result.getValue("total").toString()).isEqualTo("0")
        assertThat(result).doesNotContainKey("notCompared")
    }

    @Test
    fun `a parameter passed only literals has nothing left to compare`() = mcp(depot()) { client ->
        val result = client.call("get_values", args { put("key", "db:DEPOT.DEPOT_API.LOG_CODE(P_CODE IN NUMBER).P_CODE") }).json().jsonObject.result()
        assertThat(result.getValue("groups").jsonArray).hasSize(1)
        assertThat(result).doesNotContainKey("notCompared")
    }

    @Test
    fun `a parameter with a default says so`() = mcp(depot()) { client ->
        val result = client.call("get_values", args { put("key", "db:DEPOT.DEPOT_API.SET_FLAG(P_ID IN NUMBER,P_FLAG IN NUMBER).P_FLAG") }).json().jsonObject.result()
        assertThat(result.getValue("notCompared").toString()).isEqualTo("""{"parameterDefault":true}""")
    }

    @Test
    fun `the Forms item's own writes are where its value is`() = mcp(depot()) { client ->
        val result = client.call("find_usages", args {
            put("key", "forms:DEPOT/ORDERS/STATUS"); putJsonArray("roles") { add(JsonPrimitive("WRITE")) }
        }).json().jsonObject.result()
        assertThat(result.getValue("rows").jsonArray.map { it.jsonObject.getValue("written").toString() }).contains("\":orders.status\"")
    }
}
