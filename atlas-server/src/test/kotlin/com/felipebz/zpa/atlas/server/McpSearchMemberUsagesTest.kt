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

/** The member uses a search hit of a package tells, next to the uses of its own name. */
class McpSearchMemberUsagesTest {
    private fun yard(): AtlasIndex {
        val folder = ServerFixture.temp.resolve("search-member-usages")
        val output = folder.resolve("yard.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("yard_api.sql"), """
            create or replace package yard_api as
              procedure move(p_bin number);
              function count_bins return number;
            end;
            /
            create or replace package body yard_api as
              procedure move(p_bin number) is begin null; end;
              function count_bins return number is begin return 0; end;
            end;
            /
        """.trimIndent())
        Files.writeString(sources.resolve("callers.sql"), """
            create or replace procedure load_yard is
            begin
              yard_api.move(1);
              yard_api.move(2);
            end;
            /
            create or replace procedure report_yard is
              n number;
            begin
              n := yard_api.count_bins;
            end;
            /
        """.trimIndent())
        Indexer().index(IndexOptions(sources, output, compilationSchema = "SHOP", threads = 1))
        return AtlasIndex(output, sources)
    }

    @Test
    fun `a package hit counts the uses of its members apart from its own name, and a routine hit has none`() = mcp(yard()) { client ->
        val rows = client.call("search_entities", args { put("name", "yard_api") }).json().jsonObject["result"]!!.jsonObject["rows"]!!.jsonArray.map { it.jsonObject }
        val pack = rows.single { it["kind"]!!.jsonPrimitive.content == "PACKAGE" }
        assertThat(pack["usages"]!!.jsonPrimitive.long).isEqualTo(0)
        assertThat(pack["memberUsages"]!!.jsonPrimitive.long).isEqualTo(3)
        val move = client.call("search_entities", args { put("name", "yard_api.move") }).json().jsonObject["result"]!!.jsonObject["rows"]!!.jsonArray.map { it.jsonObject }
        assertThat(move).isNotEmpty
        assertThat(move.all { "memberUsages" !in it }).isTrue()
    }
}
