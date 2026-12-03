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
import com.felipebz.zpa.atlas.query.AtlasIndex
import com.felipebz.zpa.atlas.tableDictionary
import com.felipebz.zpa.atlas.varchar2
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** `find_written_columns` with together, and `find_column_places` taking its set, on a yard schema. */
class McpGrowSetTest {
    private val temp: Path get() = ServerFixture.temp
    private val code = "db:YARD.ORDERS.DEPOT_CODE"

    /**
     * ORDERS.DEPOT_CODE references DEPOT.CODE, which SHIPMENT.DEPOT_CODE and RETURNS.DEPOT_CODE (already long enough)
     * reference too. The code is written surely into ORDER_LOG, which writes it back (a loop), and changed by a function
     * into NOTE; SHIPMENT's code is written into SHIP_LOG. A procedure reads the code into a variable of SHIP_LOG's type.
     */
    private fun yard(): AtlasIndex {
        val folder = temp.resolve("yard-grow")
        val output = folder.resolve("yard.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("copies.prc"), """
            create or replace procedure copies is
              v_code ship_log.code%type;
            begin
              insert into order_log (code) select depot_code from orders;
              insert into orders (depot_code) select code from order_log;
              insert into note (text) select upper(depot_code) from orders;
              insert into ship_log (code) select depot_code from shipment;
              select depot_code into v_code from orders where rownum = 1;
            end;
            /
        """.trimIndent() + "\n")
        val code = varchar2(6)
        val tables = tableDictionary(
            "YARD",
            "DEPOT" to listOf("CODE" to code),
            "ORDERS" to listOf("DEPOT_CODE" to code),
            "SHIPMENT" to listOf("DEPOT_CODE" to code),
            "RETURNS" to listOf("DEPOT_CODE" to varchar2(12)),
            "ORDER_LOG" to listOf("CODE" to code),
            "NOTE" to listOf("TEXT" to code),
            "SHIP_LOG" to listOf("CODE" to code)
        )
        fun key(name: String, kind: KeyKind, table: String, references: String? = null) =
            DictionaryKey("YARD", name, kind, "YARD", table, listOf(if (table == "DEPOT") "CODE" else "DEPOT_CODE"), true,
                references?.let { "NO ACTION" }, references?.let { "YARD" }, references)
        val keys = listOf(
            key("PK_DEPOT", KeyKind.PRIMARY_KEY, "DEPOT"),
            key("FK_ORDERS_DEPOT", KeyKind.FOREIGN_KEY, "ORDERS", "PK_DEPOT"),
            key("FK_SHIPMENT_DEPOT", KeyKind.FOREIGN_KEY, "SHIPMENT", "PK_DEPOT"),
            key("FK_RETURNS_DEPOT", KeyKind.FOREIGN_KEY, "RETURNS", "PK_DEPOT")
        )
        val dictionary = AtlasDictionary.of("yard", listOf("YARD"), tables.relations, keys = keys)
        Indexer().index(IndexOptions(sources, output, compilationSchema = "YARD", dictionary = dictionary, threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun JsonObject.result() = getValue("result").jsonObject
    private fun JsonElement.text(name: String) = jsonObject[name]?.jsonPrimitive?.content
    private fun JsonElement.entityKey(name: String) = jsonObject[name]?.jsonObject?.get("key")?.jsonPrimitive?.content

    @Test
    fun `the set follows the foreign key both ways and the sure written columns, round after round, and says what it leaves out`() = mcp(yard()) { client ->
        val set = client.call("find_written_columns", args { put("key", code); put("size", 10); put("together", true) }).json().jsonObject.result()
        assertThat(set.getValue("members").jsonArray.map { "${it.text("round")} ${it.entityKey("column")} ${it.text("reason")} ${it.entityKey("from")}" })
            .containsExactly(
                "1 db:YARD.DEPOT.CODE PARENT db:YARD.ORDERS.DEPOT_CODE",
                "1 db:YARD.ORDER_LOG.CODE WRITTEN db:YARD.ORDERS.DEPOT_CODE",
                "2 db:YARD.SHIPMENT.DEPOT_CODE CHILD db:YARD.DEPOT.CODE",
                "3 db:YARD.SHIP_LOG.CODE WRITTEN db:YARD.SHIPMENT.DEPOT_CODE"
            )
        assertThat(set.getValue("members").jsonArray.first().text("foreignKey")).isEqualTo("YARD.FK_ORDERS_DEPOT")
        assertThat(listOf(set.text("total"), set.text("rounds"))).containsExactly("4", "3")
        assertThat(set.getValue("leftOut").jsonArray.map { "${it.entityKey("column")} ${it.text("why")} ${it.text("reason")}" })
            .containsExactly("db:YARD.RETURNS.DEPOT_CODE FITS CHILD", "db:YARD.NOTE.TEXT DOUBTS WRITTEN")
        assertThat(set["stopped"]).isNull()
        // Paged: the second member on.
        val rest = client.call("find_written_columns", args { put("key", code); put("size", 10); put("together", true); put("offset", 1); put("limit", 2) })
            .json().jsonObject.result()
        assertThat(rest.getValue("members").jsonArray.map { it.entityKey("column") }).containsExactly("db:YARD.ORDER_LOG.CODE", "db:YARD.SHIPMENT.DEPOT_CODE")
        assertThat(rest.text("nextOffset")).isEqualTo("3")
    }

    @Test
    fun `the places take the set as growing with together, and the set refuses what does not go with it`() = mcp(yard()) { client ->
        fun verdict(answer: JsonObject) = answer.result().getValue("rows").jsonArray.single { it.text("targetWritten") == "v_code" }.text("verdict")
        assertThat(verdict(client.call("find_column_places", args { put("key", code); put("size", 10) }).json().jsonObject)).isEqualTo("SMALLER")
        val together = client.call("find_column_places", args { put("key", code); put("size", 10); put("together", true) }).json().jsonObject
        // The variable follows the set now: no longer listed, counted as FOLLOWS.
        assertThat(together.result().getValue("rows").jsonArray).isEmpty()
        assertThat(together.result().getValue("counts").jsonArray.single { it.text("name") == "FOLLOWS" }.text("count")).isEqualTo("1")
        assertThat(together.result().getValue("together").jsonObject.text("members")).isEqualTo("4")
        assertThat(client.call("find_written_columns", args { put("key", code); put("together", true); put("hops", 2) }).error())
            .isEqualTo("together takes neither group_by, hops nor growing: the set follows every link until none joins")
    }
}
