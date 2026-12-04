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

/** `find_dependencies` on a depot whose package reads a table, writes a column of another and calls a routine elsewhere. */
class McpDependenciesTest {
    private val temp: Path get() = ServerFixture.temp

    private fun depot(): AtlasIndex {
        val folder = temp.resolve("depot-dependencies")
        val output = folder.resolve("depot.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        val app = Files.createDirectories(sources.resolve("app"))
        val test = Files.createDirectories(sources.resolve("test"))
        Files.writeString(app.resolve("tables.sql"), """
            create table depot (code varchar2(6), name varchar2(20));
            create table bin (code varchar2(6));
        """.trimIndent() + "\n")
        Files.writeString(app.resolve("audit_row.prc"), """
            create or replace procedure audit_row(p_code varchar2) is
            begin
              null;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(app.resolve("depot_api.pkb"), """
            create or replace package body depot_api is
              procedure note(p_code varchar2) is
              begin
                null;
              end;

              procedure move(p_code varchar2) is
                v_name depot.name%type;
              begin
                select name into v_name from depot where code = p_code;
                update bin set code = p_code;
                note(p_code);
                audit_row(p_code);
              end;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(test.resolve("depot_api_test.pkb"), """
            create or replace package body depot_api is
              procedure check_bin is
              begin
                delete from bin;
              end;
            end;
            /
        """.trimIndent() + "\n")
        Indexer().index(IndexOptions(sources, output, compilationSchema = "DEPOT", threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun JsonObject.result() = getValue("result").jsonObject
    private fun JsonElement.key() = jsonObject.getValue("entity").jsonObject.getValue("key").jsonPrimitive.content

    @Test
    fun `the tables with their columns and the routines called, compact, without the package's own procedure`() = mcp(depot()) { client ->
        val answer = client.call("find_dependencies", args { put("key", "db:DEPOT.DEPOT_API"); put("exclude_paths", strings("test/")) }).json().jsonObject
        val rows = answer.result().getValue("rows").jsonArray
        assertThat(rows.map { it.key() }).containsExactlyInAnyOrder("db:DEPOT.DEPOT", "db:DEPOT.BIN", "db:DEPOT.AUDIT_ROW(P_CODE IN VARCHAR2)")
        val bin = rows.single { it.key() == "db:DEPOT.BIN" }.jsonObject
        assertThat(bin.getValue("roles").jsonObject.getValue("SQL_UPDATE").jsonPrimitive.int).isEqualTo(2)
        assertThat(bin.getValue("members").jsonArray.map { it.key() }).containsExactly("db:DEPOT.BIN.CODE")
        // Compact: a row without other statuses or origins leaves them out.
        assertThat(bin).doesNotContainKeys("statuses", "origins")
        assertThat(answer.result().getValue("total").jsonPrimitive.int).isEqualTo(3)
    }

    @Test
    fun `the path filter leaves a file's uses out of the rows and the counts`() = mcp(depot()) { client ->
        suspend fun bin(arguments: JsonObject) = client.call("find_dependencies", arguments).json().jsonObject.result().getValue("rows").jsonArray
            .single { it.key() == "db:DEPOT.BIN" }.jsonObject.getValue("roles").jsonObject.mapValues { it.value.jsonPrimitive.int }
        assertThat(bin(args { put("key", "db:DEPOT.DEPOT_API") })).containsEntry("SQL_DELETE", 1)
        assertThat(bin(args { put("key", "db:DEPOT.DEPOT_API"); put("exclude_paths", strings("test/")) })).doesNotContainKey("SQL_DELETE")
    }

    @Test
    fun `a page at a time goes on at the next offset`() = mcp(depot()) { client ->
        val page = client.call("find_dependencies", args { put("key", "db:DEPOT.DEPOT_API"); put("limit", 1) }).json().jsonObject.result()
        assertThat(page.getValue("rows").jsonArray).hasSize(1)
        assertThat(page.getValue("nextOffset").jsonPrimitive.int).isEqualTo(1)
    }

    @Test
    fun `a column is refused with why`() = mcp(depot()) { client ->
        assertThat(client.call("find_dependencies", args { put("key", "db:DEPOT.BIN.CODE") }).error()).contains("COLUMN", "holds no code")
    }
}
