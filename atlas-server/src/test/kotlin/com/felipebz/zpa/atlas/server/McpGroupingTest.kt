//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.query.AtlasIndex
import io.modelcontextprotocol.kotlin.sdk.client.Client
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The groups of `find_written_columns` and `find_column_places`, against the rows they count, on a depot schema. */
class McpGroupingTest {
    private val temp: Path get() = ServerFixture.temp
    private val code = "db:YARD.DEPOT.CODE"

    /**
     * The depot's code, written into BIN at two sites in two files (by one statement, and through a variable), into
     * GATE_LOG and ARCHIVE (through a variable, and changed by a function); read into a character item of each of two Forms modules, one shorter than the code.
     */
    private fun yard(): AtlasIndex {
        val folder = temp.resolve("yard-grouping")
        val output = folder.resolve("yard.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("tables.sql"), """
            create table depot (code varchar2(6), name varchar2(20));
            create table bin (code varchar2(4));
            create table gate_log (depot_code varchar2(10));
            create table archive (code varchar2(6));
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("copy_a.prc"), """
            create or replace procedure copy_a is
            begin
              insert into bin (code) select code from depot;
              insert into gate_log (depot_code) select code from depot;
              insert into archive (code) select upper(code) from depot;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("copy_b.prc"), """
            create or replace procedure copy_b is
              v_code varchar2(6);
            begin
              select code into v_code from depot where rownum = 1;
              insert into bin (code) values (v_code);
              insert into archive (code) values (v_code);
            end;
            /
        """.trimIndent() + "\n")
        for ((module, length) in listOf("DESK_A" to 4, "DESK_B" to 10)) {
            Files.writeString(sources.resolve("${module.lowercase()}_fmb.xml"), """
                |<?xml version="1.0" encoding="UTF-8"?>
                |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="$module">
                |<Block Name="CTRL" DatabaseBlock="false">
                |<Item Name="CODE" DatabaseItem="false" DataType="Char" MaximumLength="$length"/>
                |</Block>
                |<ProgramUnit Name="READ_CODE" ProgramUnitType="Procedure" ProgramUnitText="PROCEDURE read_code IS&#10;BEGIN&#10;  select code into :ctrl.code from depot where rownum = 1;&#10;END;"/>
                |</FormModule></Module>""".trimMargin())
        }
        Indexer().index(IndexOptions(sources, output, compilationSchema = "YARD", threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun JsonObject.result() = getValue("result").jsonObject
    private fun JsonElement.text(name: String) = jsonObject[name]?.jsonPrimitive?.content
    private fun JsonElement.entityKey(name: String) = jsonObject[name]?.jsonObject?.get("key")?.jsonPrimitive?.content

    /** Each group of [answer] as its values joined by `|` (an entity's key, a path or a text), with its count. */
    private fun groups(answer: JsonObject) = answer.result().getValue("groups").jsonArray.associate { group ->
        group.jsonObject.getValue("values").jsonArray.joinToString("|") { it.entityKey("entity") ?: it.text("path") ?: it.text("text") ?: "" } to
            group.text("count")!!.toInt()
    }

    private suspend fun Client.answer(tool: String, arguments: JsonObject) = call(tool, arguments).json().jsonObject

    @Test
    fun `the written columns count every row by column and by file, as the rows give them, with writes, sure and verdict`() = mcp(yard()) { client ->
        val rows = client.answer("find_written_columns", args { put("key", code); put("limit", 1) })
        assertThat(rows.result().text("total")).isEqualTo("5")
        val all = client.answer("find_written_columns", args { put("key", code) }).result().getValue("rows").jsonArray
        assertThat(all).hasSize(5)
        val byColumn = client.answer("find_written_columns", args { put("key", code); put("group_by", strings("COLUMN")) })
        assertThat(groups(byColumn)).isEqualTo(all.groupingBy { it.entityKey("column")!! }.eachCount())
        assertThat(byColumn.result().text("total")).isEqualTo("5")
        val bin = byColumn.result().getValue("groups").jsonArray.single { it.jsonObject.getValue("values").jsonArray.single().entityKey("entity") == "db:YARD.BIN.CODE" }
        assertThat(listOf(bin.text("count"), bin.text("writes"), bin.text("sure"), bin.text("verdict"))).containsExactly("2", "2", "true", "SMALLER")
        // A column with a sure row and a row with doubts is sure, as its rows say.
        val archive = all.filter { it.entityKey("column") == "db:YARD.ARCHIVE.CODE" }.map { it.text("sure") }
        assertThat(archive).containsExactlyInAnyOrder("true", null)
        assertThat(byColumn.result().getValue("groups").jsonArray.single { it.jsonObject.getValue("values").jsonArray.single().entityKey("entity") == "db:YARD.ARCHIVE.CODE" }
            .text("sure")).isEqualTo("true")
        val byFile = client.answer("find_written_columns", args { put("key", code); put("group_by", strings("FILE")) })
        assertThat(groups(byFile)).isEqualTo(all.groupingBy { it.text("path")!! }.eachCount()).containsEntry("copy_b.prc", 2).containsEntry("copy_a.prc", 3)
        val both = client.answer("find_written_columns", args { put("key", code); put("group_by", strings("COLUMN", "FILE")) })
        assertThat(groups(both)).isEqualTo(all.groupingBy { it.entityKey("column") + "|" + it.text("path") }.eachCount())
    }

    @Test
    fun `the places count by target, file, verdict and column read, under the filters of the rows`() = mcp(yard()) { client ->
        val rows = client.answer("find_column_places", args { put("key", code) }).result().getValue("rows").jsonArray
        assertThat(rows.map { it.text("path") }).contains("desk_a_fmb.xml", "desk_b_fmb.xml")
        val target = client.answer("find_column_places", args { put("key", code); put("group_by", strings("TARGET")) })
        // A target inside its row's container comes without key: the container's key, a dot and its name.
        fun targetKey(row: JsonElement) = row.jsonObject["target"]?.jsonObject?.let { t ->
            t["key"]?.jsonPrimitive?.content ?: "${row.entityKey("container")}.${t.getValue("name").jsonPrimitive.content}"
        } ?: row.text("targetWritten")!!
        assertThat(groups(target)).isEqualTo(rows.groupingBy { targetKey(it) }.eachCount())
        assertThat(groups(target)).containsKeys("forms:DESK_A/CTRL/CODE", "forms:DESK_B/CTRL/CODE")
        val fileVerdict = client.answer("find_column_places", args { put("key", code); put("group_by", strings("FILE", "VERDICT")) })
        assertThat(groups(fileVerdict)).isEqualTo(rows.groupingBy { it.text("path") + "|" + it.text("verdict") }.eachCount())
        assertThat(groups(client.answer("find_column_places", args { put("key", code); put("group_by", strings("COLUMN")) })))
            .isEqualTo(mapOf(code to rows.size))
        val smaller = client.answer("find_column_places", args { put("key", code); put("verdicts", strings("SMALLER")); put("group_by", strings("FILE")) })
        assertThat(groups(smaller)).isEqualTo(rows.filter { it.text("verdict") == "SMALLER" }.groupingBy { it.text("path")!! }.eachCount())
            .containsEntry("desk_a_fmb.xml", 1).doesNotContainKey("desk_b_fmb.xml")
        assertThat(smaller.result().text("total")).isEqualTo(rows.count { it.text("verdict") == "SMALLER" }.toString())
    }

    @Test
    fun `a refused dimension names the ones accepted`() = mcp(yard()) { client ->
        assertThat(client.call("find_written_columns", args { put("key", code); put("group_by", strings("ROUTINE")) }).error())
            .isEqualTo("Unknown group_by value: ROUTINE; one of COLUMN, FILE")
        assertThat(client.call("find_column_places", args { put("key", code); put("group_by", strings("ROUTINE")) }).error())
            .isEqualTo("Unknown group_by value: ROUTINE; one of TARGET, FILE, VERDICT, COLUMN")
    }
}
