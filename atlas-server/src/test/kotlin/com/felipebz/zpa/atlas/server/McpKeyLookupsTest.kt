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
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The statements that look `DEPOT` up by its two-column primary key, and what a duplicate does to each, through MCP: an
 * inline view and the query of an `INSERT` take the verdict of the block above, and only the comparisons of a reference's
 * own block look it up, not those of a subquery that correlates by its columns.
 */
class McpKeyLookupsTest {
    private val temp: Path get() = ServerFixture.temp

    private val source = """
        create or replace package pk_depot as
          procedure cases(p_yard number, p_depot number);
        end;
        /
        create or replace package body pk_depot as
          procedure cases(p_yard number, p_depot number) is
            cursor c_once(cp_yard number, cp_depot number) is select name from depot where yard_id = cp_yard and depot_no = cp_depot;
            cursor c_each(cp_yard number, cp_depot number) is select name from depot where yard_id = cp_yard and depot_no = cp_depot;
            l_a varchar2(30); l_b varchar2(30); l_c varchar2(30); l_name varchar2(30); l_label varchar2(10); l_count number;
          begin
            select name into l_a from depot where yard_id = p_yard and depot_no = p_depot;
            begin
              select name into l_b from depot where yard_id = p_yard and depot_no = p_depot;
            exception
              when too_many_rows then null;
            end;
            begin
              select name into l_c from depot where yard_id = p_yard and depot_no = p_depot;
            exception
              when others then null;
            end;
            select b.label into l_label from depot d, bin b where b.yard_id = d.yard_id and b.depot_no = d.depot_no and d.yard_id = p_yard and d.depot_no = p_depot and b.bin_no = 1;
            select count(*) into l_count from depot where yard_id = p_yard and depot_no = p_depot;
            select name into l_name from depot where yard_id = p_yard and depot_no = p_depot and rownum = 1;
            for r in (select b.label, (select d.name from depot d where d.yard_id = b.yard_id and d.depot_no = b.depot_no) depot_name from bin b) loop
              null;
            end loop;
            open c_once(p_yard, p_depot);
            fetch c_once into l_name;
            close c_once;
            for r in c_each(p_yard, p_depot) loop
              null;
            end loop;
            for r in (select d.name, b.label from depot d join bin b on b.yard_id = d.yard_id and b.depot_no = d.depot_no where d.name is not null) loop
              null;
            end loop;
            for r in (select d.name from depot d where exists (select 1 from bin b where b.yard_id = d.yard_id and b.depot_no = d.depot_no)) loop
              null;
            end loop;
            update depot set name = 'MAIN' where yard_id = p_yard and depot_no = p_depot;
            select count(*) into l_count from bin b where exists (select 1 from depot d where d.yard_id = b.yard_id and d.depot_no = b.depot_no);
            select name into l_name from depot where yard_id = nvl(:p_y, yard_id) and (depot_no = p_depot or depot_no is null);
            select v.name into l_name from (select name from depot where yard_id = p_yard and depot_no = p_depot) v;
            insert into gate_log (yard_id, note) select yard_id, name from depot where yard_id = p_yard and depot_no = p_depot;
            select name into l_name from depot where yard_id = p_yard and name is not null;
            update bin b set label = (select name from depot d where d.yard_id = b.yard_id and d.depot_no = b.depot_no) where b.yard_id = p_yard;
            select count(*) into l_count from depot d where exists (select 1 from bin b where b.yard_id = d.yard_id and b.depot_no = d.depot_no);
            select max(sum(bin_no)) into l_count from bin where yard_id = p_yard and depot_no = p_depot group by label;
            select max(label) into l_label from bin where yard_id = p_yard and depot_no = p_depot group by yard_id, depot_no;
            select max(label) into l_label from bin where yard_id = p_yard and depot_no = p_depot group by bin_no;
          end;
        end;
        /
    """.trimIndent() + "\n"

    /** `DEPOT` with a two-column primary key, `BIN` its child, `GATE_LOG` without a primary key. */
    private fun yard(): AtlasIndex {
        val folder = temp.resolve("key-lookups")
        val output = folder.resolve("yard.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("pk_depot.sql"), source)
        val id = number(6)
        val tables = tableDictionary(
            "YARD",
            "DEPOT" to listOf("YARD_ID" to id, "DEPOT_NO" to id, "NAME" to varchar2(30)),
            "BIN" to listOf("YARD_ID" to id, "DEPOT_NO" to id, "BIN_NO" to id, "LABEL" to varchar2(10)),
            "GATE_LOG" to listOf("YARD_ID" to id, "NOTE" to varchar2(100))
        )
        fun key(name: String, kind: KeyKind, table: String, columns: List<String>, references: String? = null) =
            DictionaryKey("YARD", name, kind, "YARD", table, columns, true, references?.let { "NO ACTION" }, references?.let { "YARD" }, references)
        val keys = listOf(
            key("PK_DEPOT", KeyKind.PRIMARY_KEY, "DEPOT", listOf("YARD_ID", "DEPOT_NO")),
            key("PK_BIN", KeyKind.PRIMARY_KEY, "BIN", listOf("YARD_ID", "DEPOT_NO", "BIN_NO")),
            key("FK_BIN_DEPOT", KeyKind.FOREIGN_KEY, "BIN", listOf("YARD_ID", "DEPOT_NO"), "PK_DEPOT")
        )
        val dictionary = AtlasDictionary.of("yard", listOf("YARD"), tables.relations, keys = keys)
        Indexer().index(IndexOptions(sources, output, compilationSchema = "YARD", dictionary = dictionary, threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun line(text: String) = source.lines().indexOfFirst { it.contains(text) } + 1

    private fun JsonObject.result() = getValue("result").jsonObject

    private fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.content

    /** A row in brief: line, verdict, block role and rows, caughtBy, decidedBy, then each column as compared. */
    private fun brief(row: JsonObject) = listOf(
        row.text("line"), row.text("verdict"), row.text("role"), row.text("rows") ?: "-", row.text("caughtBy") ?: "-", row.text("decidedBy") ?: "-"
    ).joinToString(" ") + " | " + row.getValue("columns").jsonArray.joinToString(", ") { column ->
        val c = column.jsonObject
        listOfNotNull(
            c.text("column"), c.text("comparedWith"), c["entity"]?.jsonObject?.text("name"),
            "OR".takeIf { c["underOr"] != null }, "OPTIONAL".takeIf { c["optional"] != null }, c.text("functions")
        ).joinToString(" ")
    }

    @Test
    fun `each lookup by the whole key says what a duplicate does to its statement`() = mcp(yard()) { client ->
        val result = client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("coverage", strings("FULL", "PARTIAL")) }).json().jsonObject.result()
        assertThat(result.getValue("columns").jsonArray.map { it.jsonPrimitive.content }).containsExactly("YARD_ID", "DEPOT_NO")
        assertThat(result.text("columnsFrom")).isEqualTo("PRIMARY_KEY")
        val rows = result.getValue("rows").jsonArray.map { it.jsonObject }
        assertThat(rows.map { it.getValue("routine").jsonObject.text("name") }.toSet()).containsExactly("CASES")
        assertThat(rows.map(::brief)).containsExactly(
            "${line("into l_a")} RAISES TOP INTO - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("into l_b")} RAISES TOP INTO TOO_MANY_ROWS - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("into l_c")} RAISES TOP INTO OTHERS - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("into l_label")} RAISES TOP INTO - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("depot_name from bin b")} RAISES SCALAR - - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("nvl(:p_y, yard_id)")} RAISES TOP INTO - - | YARD_ID VARIABLE OPTIONAL, DEPOT_NO VARIABLE P_DEPOT OR",
            "${line("select v.name")} RAISES INLINE_VIEW - - TOP | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("update bin b")} RAISES SCALAR - - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("count(*) into l_count from depot")} AGGREGATE_CHANGES TOP ONE_ROW - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("join bin b on")} DOUBLES_ROWS TOP CURSOR_LOOP - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("cursor c_each")} MORE_ROWS TOP CURSOR_LOOP - - | YARD_ID CURSOR_PARAMETER, DEPOT_NO CURSOR_PARAMETER",
            "${line("insert into gate_log")} MORE_ROWS OTHER - - TOP | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("update depot")} CHANGES_ALL TOP DML - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("cursor c_once")} TAKES_ONE TOP CURSOR_ONCE - - | YARD_ID CURSOR_PARAMETER, DEPOT_NO CURSOR_PARAMETER",
            "${line("rownum = 1")} TAKES_ONE TOP LIMITED - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("name is not null;")} PARTIAL_KEY TOP INTO - - | YARD_ID VARIABLE P_YARD, DEPOT_NO",
            "${line("from bin b where exists")} NO_EFFECT PREDICATE - - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO"
        )
        assertThat(result.getValue("byVerdict").jsonArray.map { "${it.jsonObject.text("value")}=${it.jsonObject.text("count")}" }).containsExactly(
            "RAISES=8", "AGGREGATE_CHANGES=1", "DOUBLES_ROWS=1", "MORE_ROWS=2", "CHANGES_ALL=1", "TAKES_ONE=2", "PARTIAL_KEY=1", "NO_EFFECT=1"
        )
    }

    @Test
    fun `a table a subquery correlates by its columns is not looked up there, and a GROUP BY of fixed columns returns one row`() = mcp(yard()) { client ->
        val result = client.call("find_key_lookups", args {
            put("key", "db:YARD.BIN"); put("columns", strings("YARD_ID", "DEPOT_NO")); put("coverage", strings("FULL", "PARTIAL"))
        }).json().jsonObject.result()
        // The loop over BIN with a scalar subquery on DEPOT, and the count of BIN with an EXISTS on DEPOT, read every row of BIN: not lookups.
        assertThat(result.getValue("rows").jsonArray.map { brief(it.jsonObject) }).containsExactly(
            "${line("into l_label from depot d, bin b")} RAISES TOP INTO - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("group by bin_no")} RAISES TOP INTO - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("max(sum(bin_no))")} AGGREGATE_CHANGES TOP ONE_ROW - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("group by yard_id, depot_no")} AGGREGATE_CHANGES TOP ONE_ROW - - | YARD_ID VARIABLE P_YARD, DEPOT_NO VARIABLE P_DEPOT",
            "${line("join bin b on")} DOUBLES_ROWS TOP CURSOR_LOOP - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("update bin b")} PARTIAL_KEY TOP DML - - | YARD_ID VARIABLE P_YARD, DEPOT_NO",
            "${line("select d.name from depot d where exists")} NO_EFFECT PREDICATE - - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO",
            "${line("count(*) into l_count from depot d where exists")} NO_EFFECT PREDICATE - - - | YARD_ID COLUMN YARD_ID, DEPOT_NO COLUMN DEPOT_NO"
        )
    }

    @Test
    fun `the columns asked for are the key, and the counts by verdict come in one call`() = mcp(yard()) { client ->
        val one = client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("columns", strings("yard_id")); put("verdicts", strings("RAISES")) })
            .json().jsonObject.result()
        assertThat(one.text("columnsFrom")).isEqualTo("ASKED")
        val rows = one.getValue("rows").jsonArray.map { brief(it.jsonObject) }
        assertThat(rows).contains("${line("name is not null;")} RAISES TOP INTO - - | YARD_ID VARIABLE P_YARD").hasSize(9)

        val groups = client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("group_by", strings("VERDICT")) }).json().jsonObject.result()
        assertThat(groups.getValue("groups").jsonArray.map { g ->
            "${g.jsonObject.getValue("values").jsonArray.single().jsonObject.text("text")}=${g.jsonObject.text("count")}"
        }).containsExactly("RAISES=8", "MORE_ROWS=2", "TAKES_ONE=2", "AGGREGATE_CHANGES=1", "CHANGES_ALL=1", "DOUBLES_ROWS=1", "NO_EFFECT=1")
    }

    @Test
    fun `the lookups that raise count by the handler that catches them, none a group of its own`() = mcp(yard()) { client ->
        val rows = client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("verdicts", strings("RAISES")) }).json().jsonObject.result()
            .getValue("rows").jsonArray.map { it.jsonObject.text("caughtBy") ?: "NONE" }
        val groups = client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("verdicts", strings("RAISES")); put("group_by", strings("CAUGHT_BY")) })
            .json().jsonObject.result().getValue("groups").jsonArray.associate { g ->
                g.jsonObject.getValue("values").jsonArray.single().jsonObject.text("text") to g.jsonObject.text("count")!!.toInt()
            }
        assertThat(groups).isEqualTo(rows.groupingBy { it }.eachCount()).containsKeys("NONE", "TOO_MANY_ROWS", "OTHERS")
        assertThat(client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("group_by", strings("HANDLER")) }).error())
            .isEqualTo("Unknown group_by value: HANDLER; one of VERDICT, ROUTINE, FILE, CAUGHT_BY")
    }

    @Test
    fun `a table without a primary key needs the columns`() = mcp(yard()) { client ->
        assertThat(client.call("find_key_lookups", args { put("key", "db:YARD.GATE_LOG") }).error())
            .isEqualTo("db:YARD.GATE_LOG has no primary key in the index: pass columns, the columns to look it up by.")
        assertThat(client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT"); put("columns", strings("DEPOT_ID")) }).error())
            .isEqualTo("db:YARD.DEPOT has no column DEPOT_ID; its columns: DEPOT_NO, NAME, YARD_ID")
    }

    @Test
    fun `the page's route answers from the same reader, each row with its occurrence, which the tool leaves out`() = testApplication {
        val index = yard()
        application { atlasModule(index, McpSettings()) }
        val answer = Json.parseToJsonElement(client.get("/api/key-lookups") {
            parameter("key", "db:YARD.DEPOT"); parameter("verdicts", "RAISES")
        }.bodyAsText()).jsonObject.result()
        assertThat(answer.text("total")).isEqualTo("8")
        assertThat(answer.getValue("byVerdict").jsonArray.first().jsonObject.text("count")).isEqualTo("8")
        val rows = answer.getValue("rows").jsonArray.map { it.jsonObject }
        assertThat(rows).allSatisfy { assertThat(it.text("occurrence")).isNotNull(); assertThat(it.text("verdict")).isEqualTo("RAISES") }
        assertThat(client.get("/api/key-lookups") { parameter("key", "db:YARD.DEPOT"); parameter("verdicts", "LOUD") }.status).isEqualTo(HttpStatusCode.BadRequest)
    }

    @Test
    fun `the tool's rows carry no occurrence`() = mcp(yard()) { client ->
        val rows = client.call("find_key_lookups", args { put("key", "db:YARD.DEPOT") }).json().jsonObject.result().getValue("rows").jsonArray
        assertThat(rows.map { it.jsonObject.keys }).allSatisfy { assertThat(it).doesNotContain("occurrence", "occurrenceLine", "occurrenceCode") }
    }
}
