//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

@file:OptIn(ZpaExperimentalApi::class)

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.api.annotations.ZpaExperimentalApi
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionaryKey
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.model.KeyKind
import com.felipebz.zpa.atlas.number
import com.felipebz.zpa.atlas.query.AtlasIndex
import com.felipebz.zpa.atlas.tableDictionary
import com.felipebz.zpa.atlas.varchar2
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The child tables of a key with their triggers and uses, the unit of each line of a file, a column's referencing keys
 * in brief, and the dimensions of groups, through MCP, on an orders schema.
 */
class McpChildTablesTest {
    private val temp: Path get() = ServerFixture.temp

    /** The level 1 children of `ORDERS`, each with one foreign key to its primary key; `ORDER_LINKS` has two. */
    private val children = listOf(
        "ORDER_LINES", "ORDER_NOTES", "ORDER_TAGS", "ORDER_EVENTS", "ORDER_FILES", "ORDER_SHIPS", "ORDER_BILLS", "ORDER_AUDITS",
        "ORDER_HOLDS", "ORDER_RATES"
    )

    /**
     * `ORDERS` and its twelve level 1 foreign keys (ten tables, `ORDER_LINKS` with two), two more under `ORDER_LINES`'s
     * key; triggers on `ORDER_LINES` and `ORDER_NOTES`; a package body of three routines; a Forms block on `ORDER_TAGS`.
     */
    private fun orders(): AtlasIndex {
        val folder = temp.resolve("child-tables")
        val output = folder.resolve("orders.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("pk_orders.sql"), """
            create or replace package pk_orders as
              procedure add_line(p_order number, p_line number);
              procedure add_note(p_order number, p_text varchar2);
              function count_tags(p_order number) return number;
            end;
            /
            create or replace package body pk_orders as
              procedure add_line(p_order number, p_line number) is
              begin
                insert into order_lines (order_id, line_no) values (p_order, p_line);
              end;

              procedure add_note(p_order number, p_text varchar2) is
              begin
                insert into order_notes (note_id, order_id, note_text) values (1, p_order, p_text);
                update order_notes set note_text = p_text where order_id = p_order;
              end;

              function count_tags(p_order number) return number is
                l_count number;
              begin
                select count(*) into l_count from order_tags where order_id = p_order;
                delete from order_notes where order_id = p_order;
                return l_count;
              end;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("triggers.sql"), """
            create or replace trigger trg_lines_bi before insert on order_lines for each row
            begin
              :new.line_no := nvl(:new.line_no, 1);
            end;
            /
            create or replace trigger trg_notes_au after update of note_text or delete on order_notes for each row
            begin
              null;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("tags_fmb.xml"), """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="TAGS">
            |<Block Name="ORDER_TAGS" QueryDataSourceName="ORDER_TAGS">
            |<Item Name="ORDER_ID" DataType="Number" MaximumLength="10"/>
            |<Item Name="TAG_CODE" MaximumLength="20"/>
            |</Block>
            |</FormModule></Module>""".trimMargin())
        val id = number(10)
        val text = varchar2(200)
        val childColumns = listOf("ORDER_ID" to id, "LINE_NO" to id, "NOTE_ID" to id, "NOTE_TEXT" to text, "TAG_CODE" to varchar2(20), "CREATED_BY" to varchar2(30))
        val tables = tableDictionary(
            "SHOP",
            *(listOf("ORDERS" to listOf("ORDER_ID" to id, "CUSTOMER" to text)) + children.map { it to childColumns } +
                listOf(
                    "ORDER_LINKS" to listOf("FROM_ORDER" to id, "TO_ORDER" to id, "SEQ_NO" to id),
                    "LINE_LOTS" to listOf("ORDER_ID" to id, "LINE_NO" to id, "LOT_NO" to id),
                    "LINE_MARKS" to listOf("ORDER_ID" to id, "LINE_NO" to id, "MARK_NO" to id)
                )).toTypedArray()
        )
        fun key(name: String, kind: KeyKind, table: String, columns: List<String>, references: String? = null) =
            DictionaryKey("SHOP", name, kind, "SHOP", table, columns, true, references?.let { "NO ACTION" }, references?.let { "SHOP" }, references)
        val keys = listOf(key("PK_ORDERS", KeyKind.PRIMARY_KEY, "ORDERS", listOf("ORDER_ID")), key("PK_ORDER_LINES", KeyKind.PRIMARY_KEY, "ORDER_LINES", listOf("ORDER_ID", "LINE_NO"))) +
            children.map { key("FK_${it}_ORDER", KeyKind.FOREIGN_KEY, it, listOf("ORDER_ID"), "PK_ORDERS") } +
            listOf(
                key("FK_LINKS_FROM", KeyKind.FOREIGN_KEY, "ORDER_LINKS", listOf("FROM_ORDER"), "PK_ORDERS"),
                key("FK_LINKS_TO", KeyKind.FOREIGN_KEY, "ORDER_LINKS", listOf("TO_ORDER"), "PK_ORDERS"),
                key("FK_LOTS_LINE", KeyKind.FOREIGN_KEY, "LINE_LOTS", listOf("ORDER_ID", "LINE_NO"), "PK_ORDER_LINES"),
                key("FK_MARKS_LINE", KeyKind.FOREIGN_KEY, "LINE_MARKS", listOf("ORDER_ID", "LINE_NO"), "PK_ORDER_LINES")
            )
        val dictionary = AtlasDictionary.of("orders", listOf("SHOP"), tables.relations, keys = keys)
        Indexer().index(IndexOptions(sources, output, compilationSchema = "SHOP", dictionary = dictionary, threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun JsonObject.result() = getValue("result").jsonObject

    @Test
    fun `find_referencing_keys tells each child table once, with its triggers and its uses by role`() = mcp(orders()) { client ->
        val result = client.call("find_referencing_keys", args { put("key", "db:SHOP.ORDERS"); put("depth", 2) }).json().jsonObject.result()
        assertThat(result["total"]!!.jsonPrimitive.int).isEqualTo(14)
        val tables = result["tables"]!!.jsonArray.map { it.jsonObject }
        // One per table: ORDER_LINKS has two foreign keys and one entry.
        assertThat(tables.map { it["relation"]!!.jsonObject["key"]!!.jsonPrimitive.content }).doesNotHaveDuplicates().hasSize(13)
        fun table(name: String) = tables.single { it["relation"]!!.jsonObject["key"]!!.jsonPrimitive.content == "db:SHOP.$name" }
        fun events(name: String) = table(name)["triggerEvents"]!!.jsonArray.map { e ->
            val o = e.jsonObject
            "${o["trigger"]!!.jsonObject["key"]!!.jsonPrimitive.content} ${o["timing"]!!.jsonPrimitive.content} ${o["event"]!!.jsonPrimitive.content}" +
                (o["column"]?.jsonObject?.get("key")?.jsonPrimitive?.content?.let { " $it" } ?: "")
        }
        fun roles(name: String) = table(name)["byRole"]!!.jsonArray.map { "${it.jsonObject["value"]!!.jsonPrimitive.content}=${it.jsonObject["count"]!!.jsonPrimitive.content}" }
        assertThat(events("ORDER_LINES")).containsExactly("db:SHOP.TRG_LINES_BI BEFORE INSERT")
        assertThat(events("ORDER_NOTES")).containsExactly("db:SHOP.TRG_NOTES_AU AFTER DELETE", "db:SHOP.TRG_NOTES_AU AFTER UPDATE db:SHOP.ORDER_NOTES.NOTE_TEXT")
        assertThat(roles("ORDER_NOTES")).contains("SQL_DELETE=1", "SQL_INSERT=1", "SQL_UPDATE=1")
        assertThat(table("ORDER_LINKS")["triggerEvents"]!!.jsonArray).isEmpty()
        // A page cut by limit tells the tables of its rows only.
        val page = client.call("find_referencing_keys", args { put("key", "db:SHOP.ORDERS"); put("limit", 2) }).json().jsonObject.result()
        assertThat(page["tables"]!!.jsonArray).hasSize(page["rows"]!!.jsonArray.map { it.jsonObject["table"] }.distinct().size)
    }

    @Test
    fun `get_source with path says the unit of each run of lines, once`() = mcp(orders()) { client ->
        // The package body, from the end of ADD_LINE, past the blank line between them, into ADD_NOTE.
        val result = client.call("get_source", args { put("path", "pk_orders.sql"); put("line", 10); put("end_line", 15) }).json().jsonObject.result()
        val units = result["units"]!!.jsonArray.map { u ->
            val o = u.jsonObject
            "${o["line"]!!.jsonPrimitive.content}-${o["endLine"]!!.jsonPrimitive.content} ${o["entity"]!!.jsonObject["key"]!!.jsonPrimitive.content}"
        }
        assertThat(units).containsExactly(
            "10-11 db:SHOP.PK_ORDERS.ADD_LINE(P_ORDER IN NUMBER,P_LINE IN NUMBER)@BODY",
            "12-12 db:SHOP.PK_ORDERS",
            "13-15 db:SHOP.PK_ORDERS.ADD_NOTE(P_ORDER IN NUMBER,P_TEXT IN VARCHAR2)@BODY"
        )
        assertThat(result["lines"]!!.jsonArray.first().jsonObject).doesNotContainKey("entity")
    }

    @Test
    fun `get_entity lists a column's referencing keys in brief`() = mcp(orders()) { client ->
        val answer = client.call("get_entity", args { put("key", "db:SHOP.ORDERS.ORDER_ID") }).json().jsonObject
        println("get_entity size: ${answer.toString().length}")
        val keys = answer.result()["referencedBy"]!!.jsonArray.map { it.jsonObject }
        assertThat(keys).hasSize(12)
        val links = keys.single { it["name"]!!.jsonPrimitive.content == "FK_LINKS_FROM" }
        assertThat(links["columns"]).isEqualTo(strings("FROM_ORDER"))
        assertThat(links["references"]).isEqualTo(JsonPrimitive("SHOP.PK_ORDERS"))
        assertThat(links["relation"]!!.jsonObject["key"]).isEqualTo(JsonPrimitive("db:SHOP.ORDER_LINKS"))
    }

    @Test
    fun `group_usages gives a file under path, and a Forms block's own query and DML under no statement kind`() = mcp(orders()) { client ->
        suspend fun groups(by: String) = client.call("group_usages", args {
            put("key", "db:SHOP.ORDER_TAGS"); put("group_by", JsonArray(listOf(JsonPrimitive(by), JsonPrimitive("ROLE"))))
        }).json().jsonObject.result()["groups"]!!.jsonArray.map { g ->
            val values = g.jsonObject["values"]!!.jsonArray.map { it.jsonObject }
            "${values[0]} ${values[1]["text"]!!.jsonPrimitive.content}=${g.jsonObject["count"]!!.jsonPrimitive.content}"
        }
        println("by FILE: ${groups("FILE")}")
        println("by STATEMENT_KIND: ${groups("STATEMENT_KIND")}")
        assertThat(groups("FILE")).contains("{\"path\":\"tags_fmb.xml\"} SQL_SELECT=1", "{\"path\":\"pk_orders.sql\"} SQL_SELECT=1")
        assertThat(groups("STATEMENT_KIND")).contains("{} SQL_SELECT=1", "{} SQL_DELETE=1", "{\"text\":\"SELECT\"} SQL_SELECT=1")
    }

    @Test
    fun `get_source on a Forms item says where its definition is`() = mcp(orders()) { client ->
        val error = client.call("get_source", args { put("key", "forms:TAGS/ORDER_TAGS/TAG_CODE") }).error()
        println("refusal: $error")
        assertThat(error).contains("defined by the properties of its module").contains("get_entity")
    }
}
