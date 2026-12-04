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

/** The path filter of every tool that lists code, on a yard with its code in src/app/, its tests in src/test/ and a Forms module. */
class McpPathFilterTest {
    private val temp: Path get() = ServerFixture.temp

    private fun yard(): AtlasIndex {
        val folder = temp.resolve("yard-paths")
        val output = folder.resolve("yard.db")
        val sources = folder.resolve("code")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        val app = Files.createDirectories(sources.resolve("src/app"))
        val test = Files.createDirectories(sources.resolve("src/test"))
        val forms = Files.createDirectories(sources.resolve("src/forms"))
        Files.writeString(app.resolve("tables.sql"), """
            create table depot (code varchar2(6), name varchar2(20), constraint depot_pk primary key (code));
            create table bin (code varchar2(6), depot_code varchar2(6));
            create table gate_log (code varchar2(6));
        """.trimIndent() + "\n")
        Files.writeString(app.resolve("yard_api.pks"), """
            create or replace package yard_api is
              procedure move(p_code varchar2);
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(app.resolve("yard_api.pkb"), """
            create or replace package body yard_api is
              procedure move(p_code varchar2) is
                v_name depot.name%type;
              begin
                select name into v_name from depot where code = p_code;
                insert into bin (code, depot_code) values (p_code, p_code);
              end;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(app.resolve("nightly.prc"), """
            create or replace procedure nightly is
              v_short varchar2(4);
            begin
              select code into v_short from depot where code = 'A1';
              yard_api.move('A1');
              insert into bin (code) select code from depot;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(test.resolve("test_yard.prc"), """
            create or replace procedure test_yard is
              v_tiny varchar2(3);
            begin
              select code into v_tiny from depot where code = 'T9';
              yard_api.move('T9');
              insert into bin (code, depot_code) values ('T9', 'T9');
              insert into gate_log (code) select code from depot;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(forms.resolve("desk_fmb.xml"), """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="DESK">
            |<Block Name="CTRL" DatabaseBlock="false">
            |<Item Name="CODE" DatabaseItem="false" DataType="Char" MaximumLength="4"/>
            |</Block>
            |<ProgramUnit Name="READ_CODE" ProgramUnitType="Procedure" ProgramUnitText="PROCEDURE read_code IS&#10;BEGIN&#10;  select code into :ctrl.code from depot where code = 'F1';&#10;  yard_api.move('F1');&#10;END;"/>
            |</FormModule></Module>""".trimMargin())
        Indexer().index(IndexOptions(sources, output, compilationSchema = "YARD", threads = 1))
        return AtlasIndex(output, sources)
    }

    private suspend fun Client.answer(tool: String, arguments: JsonObject) = call(tool, arguments).json().jsonObject

    private fun JsonObject.result() = getValue("result").jsonObject
    private fun JsonElement.text(name: String) = jsonObject[name]?.jsonPrimitive?.content
    private fun JsonObject.paths(list: String = "rows") = result().getValue(list).jsonArray.map { it.text("path")!! }
    private fun JsonObject.groupPaths() = result().getValue("groups").jsonArray.associate { group ->
        group.jsonObject.getValue("values").jsonArray.single().text("path")!! to group.text("count")!!.toInt()
    }

    /** [base] with nothing more, keeping src/app/, and leaving src/test/ out. */
    private fun filters(base: JsonObjectBuilder.() -> Unit) = listOf(
        args(base),
        args { base(); put("paths", strings("src/app/")) },
        args { base(); put("exclude_paths", strings("src/test/")) }
    )

    private suspend fun Client.answers(tool: String, base: JsonObjectBuilder.() -> Unit) = filters(base).map { answer(tool, it) }

    @Test
    fun `find_usages and group_usages list and count only the files kept`() = mcp(yard()) { client ->
        val (all, app, noTests) = client.answers("find_usages") { put("key", "db:YARD.YARD_API") }
        assertThat(all.paths()).contains("src/test/test_yard.prc", "src/forms/desk_fmb.xml")
        assertThat(app.paths()).isNotEmpty.allMatch { it.startsWith("src/app/") }
        assertThat(noTests.paths()).isEqualTo(all.paths().filter { !it.startsWith("src/test/") })
        for (answer in listOf(all, app, noTests)) {
            assertThat(answer.result().text("total")!!.toInt()).isEqualTo(answer.paths().size)
        }
        assertThat(listOf(all, app, noTests).map { it.result().getValue("facets").jsonObject.getValue("byRole").jsonObject.getValue("CALL").jsonPrimitive.int })
            .containsExactly(3, 1, 2)
        assertThat(noTests["included"]).isEqualTo(all["included"])
        val groups = client.answers("group_usages") { put("key", "db:YARD.YARD_API"); put("group_by", strings("FILE")) }
        for ((grouped, listed) in groups.zip(listOf(all, app, noTests))) {
            assertThat(grouped.groupPaths()).isEqualTo(listed.paths().groupingBy { it }.eachCount())
            assertThat(grouped.result().text("totalGroups")!!.toInt()).isEqualTo(listed.paths().distinct().size)
        }
    }

    @Test
    fun `get_values counts only the values written in the files kept, and find_value_sites lists only those`() = mcp(yard()) { client ->
        fun groups(answer: JsonObject) = answer.result().getValue("groups").jsonArray.map { "${it.text("valueKind")} ${it.text("value")} ${it.text("count")}" }
        val (all, app, noTests) = client.answers("get_values") { put("key", "db:YARD.BIN.CODE") }
        assertThat(groups(all)).contains("STRING T9 1", "NAME P_CODE 1")
        assertThat(groups(app)).doesNotContain("STRING T9 1").contains("NAME P_CODE 1")
        assertThat(groups(noTests)).isEqualTo(groups(app))
        assertThat(listOf(all, noTests).map { it.result().text("totalGroups")!!.toInt() }).containsExactly(groups(all).size, groups(noTests).size)
        val sites = client.answers("find_value_sites") { put("key", "db:YARD.BIN.CODE"); put("value_kind", "STRING"); put("value", "T9") }
        assertThat(sites.map { it.result().text("total") }).containsExactly("1", "0", "0")
        assertThat(sites[2].paths()).isEmpty()
    }

    @Test
    fun `find_key_lookups counts by verdict and groups only the lookups in the files kept`() = mcp(yard()) { client ->
        val (all, app, noTests) = client.answers("find_key_lookups") { put("key", "db:YARD.DEPOT"); put("columns", strings("CODE")) }
        assertThat(all.paths()).contains("src/test/test_yard.prc", "src/forms/desk_fmb.xml")
        assertThat(app.paths()).isNotEmpty.allMatch { it.startsWith("src/app/") }
        assertThat(noTests.paths()).isEqualTo(all.paths().filter { !it.startsWith("src/test/") })
        for (answer in listOf(all, app, noTests)) {
            val byVerdict = answer.result().getValue("byVerdict").jsonObject.values.sumOf { it.jsonPrimitive.int }
            assertThat(listOf(answer.result().text("total")!!.toInt(), byVerdict)).containsOnly(answer.paths().size)
        }
        val byFile = client.answers("find_key_lookups") { put("key", "db:YARD.DEPOT"); put("columns", strings("CODE")); put("group_by", strings("FILE")) }
        assertThat(byFile[2].groupPaths()).isEqualTo(noTests.paths().groupingBy { it }.eachCount())
    }

    @Test
    fun `find_column_places counts, fitsUpTo and groups follow the places kept, and the together set does not change`() = mcp(yard()) { client ->
        val (all, app, noTests) = client.answers("find_column_places") { put("key", "db:YARD.DEPOT.CODE") }
        fun counts(answer: JsonObject) = answer.result().getValue("counts").jsonArray.associate { it.text("name") to it.text("count")!!.toInt() }
        fun fits(answer: JsonObject) = answer.result()["fitsUpTo"]?.jsonArray.orEmpty().map { "${it.text("size")}:${it.text("count")}" }
        assertThat(all.paths()).containsExactlyInAnyOrder("src/app/nightly.prc", "src/test/test_yard.prc", "src/forms/desk_fmb.xml")
        assertThat(listOf(all, app, noTests).map { counts(it)["SMALLER"] }).containsExactly(3, 1, 2)
        assertThat(listOf(all, app, noTests).map { it.result().text("total") }).containsExactly("3", "1", "2")
        assertThat(fits(all)).containsExactly("3:1", "4:2")
        assertThat(fits(noTests)).containsExactly("4:2")
        val byFile = client.answers("find_column_places") { put("key", "db:YARD.DEPOT.CODE"); put("group_by", strings("FILE")) }
        assertThat(byFile[1].groupPaths()).isEqualTo(mapOf("src/app/nightly.prc" to 1))
        val together = client.answers("find_column_places") { put("key", "db:YARD.DEPOT.CODE"); put("size", 8); put("together", true) }
        assertThat(together[0].result().getValue("together").jsonObject.getValue("members").jsonPrimitive.int).isGreaterThanOrEqualTo(2)
        assertThat(together[2].result()["together"]).isEqualTo(together[0].result()["together"])
        assertThat(together[2].paths()).noneMatch { it.startsWith("src/test/") }
    }

    @Test
    fun `find_impact does not follow a use in a file left out`() = mcp(yard()) { client ->
        val (all, app, noTests) = client.answers("find_impact") { put("key", "db:YARD.DEPOT") }
        fun names(answer: JsonObject) = answer.result().getValue("nodes").jsonArray.map { (it.text("name") ?: it.text("path"))!! }
        assertThat(names(all)).contains("YARD.TEST_YARD", "YARD.NIGHTLY")
        assertThat(names(noTests)).isEqualTo(names(all) - "YARD.TEST_YARD")
        assertThat(names(app)).contains("YARD.NIGHTLY").doesNotContain("YARD.TEST_YARD")
        assertThat(names(app).size).isLessThan(names(noTests).size)
        for (answer in listOf(all, app, noTests)) {
            assertThat(answer.result().text("total")!!.toInt()).isEqualTo(names(answer).size)
            assertThat(answer.result().getValue("stops").jsonObject.values.sumOf { it.jsonPrimitive.int }).isEqualTo(names(answer).size)
        }
    }

    @Test
    fun `find_occurrences, group_occurrences and search_text keep the files of paths and drop those of exclude_paths`() = mcp(yard()) { client ->
        val (all, app, noTests) = client.answers("find_occurrences") { put("entity", "db:YARD.DEPOT") }
        assertThat(app.paths()).isNotEmpty.allMatch { it.startsWith("src/app/") }
        assertThat(noTests.paths()).isEqualTo(all.paths().filter { !it.startsWith("src/test/") })
        assertThat(listOf(all, app, noTests).map { it.result().text("total")!!.toInt() }).isEqualTo(listOf(all, app, noTests).map { it.paths().size })
        // path and paths together: a file matches both; patterns with * match the whole path.
        val both = client.answer("find_occurrences", args { put("entity", "db:YARD.DEPOT"); put("path", "src/"); put("paths", strings("*.prc", "src/forms/")); put("exclude_paths", strings("*/test/*")) })
        assertThat(both.paths()).isNotEmpty.allMatch { it == "src/app/nightly.prc" || it == "src/forms/desk_fmb.xml" }
        assertThat(client.call("find_occurrences", args { put("exclude_paths", strings("src/test/")) }).error()).contains("needs at least one filter")
        assertThat(client.call("find_occurrences", args { put("entity", "db:YARD.DEPOT"); put("paths", strings("")) }).error()).contains("no empty pattern")

        val groups = client.answers("group_occurrences") { put("group_by", strings("FILE")) }
        assertThat(groups[0].groupPaths().keys).contains("src/test/test_yard.prc", "src/forms/desk_fmb.xml")
        assertThat(groups[1].groupPaths()).isEqualTo(groups[0].groupPaths().filterKeys { it.startsWith("src/app/") })
        assertThat(groups[2].groupPaths()).isEqualTo(groups[0].groupPaths().filterKeys { !it.startsWith("src/test/") })
        assertThat(groups.map { it["wholeIndex"] != null }).containsExactly(true, false, false)
        assertThat(groups.map { it.result().text("totalGroups")!!.toInt() }).isEqualTo(groups.map { it.groupPaths().size })

        val (text, textApp, textNoTests) = client.answers("search_text") { put("text", "depot") }
        assertThat(text.paths()).contains("src/test/test_yard.prc")
        assertThat(textApp.paths()).isNotEmpty.allMatch { it.startsWith("src/app/") }
        assertThat(textNoTests.paths()).isEqualTo(text.paths().filter { !it.startsWith("src/test/") })
        assertThat(listOf(text, textApp, textNoTests).map { it.result().text("total")!!.toInt() }).isEqualTo(listOf(text, textApp, textNoTests).map { it.paths().size })
        assertThat(textNoTests.result()["narrow"]).isNull()
    }
}
