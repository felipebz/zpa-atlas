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
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText

/** `find_source_columns` on a depot whose tag is written from a column, a literal and what no link follows. */
class McpSourceColumnsTest {
    @TempDir
    lateinit var folder: Path

    private fun depot(): AtlasIndex {
        val sources = folder.resolve("src").createDirectory()
        sources.resolve("depot.sql").writeText("""
            create table depot (code varchar2(6), name varchar2(20));
            create table depot_log (tag varchar2(20), old_tag varchar2(20));
            create or replace procedure keep(p_tag varchar2) is
            begin
              insert into depot_log (tag) values (p_tag);
            end;
            /
            create or replace procedure run is
              r depot%rowtype;
            begin
              select * into r from depot where rownum = 1;
              keep(r.code);
              keep(r.name || '.');
              keep('NONE');
              update depot_log set old_tag = tag;
              update depot_log set tag = old_tag;
            end;
            /
        """.trimIndent() + "\n")
        val output = folder.resolve("depot.db")
        Indexer().index(IndexOptions(sources, output, compilationSchema = "YARD", threads = 1))
        return AtlasIndex(output, sources)
    }

    private fun JsonObject.key(name: String) = this[name]?.jsonObject?.get("key")?.jsonPrimitive?.content
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.content

    @Test
    fun `rows, counts, pages, hops and groups answer what AtlasIndex sourceColumns answers`() = mcp(depot()) { client ->
        suspend fun ask(block: JsonObjectBuilder.() -> Unit) = client.call("find_source_columns", args(block)).json().jsonObject["result"]!!.jsonObject
        val tag = "db:YARD.DEPOT_LOG.TAG"
        val answer = ask { put("key", tag) }
        val rows = answer["rows"]!!.jsonArray.map { it.jsonObject }
        assertThat(rows.map { "${it.key("column")} ${it.key("to")} ${it.text("via")} ${it.text("sure")}" }).containsExactly(
            "db:YARD.DEPOT.CODE $tag PARAMETER true", "db:YARD.DEPOT_LOG.OLD_TAG $tag SAME_STATEMENT true"
        )
        assertThat(rows).allSatisfy { assertThat(it).doesNotContainKeys("again", "verdict") }
        assertThat(answer["otherValues"]!!.countTexts()).containsExactly("STRING 1")
        assertThat(answer["notFollowed"]!!.countTexts()).containsExactly("READ_IN_EXPRESSION 1")
        val first = ask { put("key", tag); put("limit", 1) }
        assertThat(listOf(first.text("total"), first.text("nextOffset"))).containsExactly("2", "1")
        // Back at the column asked about: said, and not followed again.
        val far = ask { put("key", tag); put("hops", 3) }["rows"]!!.jsonArray.map { it.jsonObject }
        assertThat(far.map { "${it.text("hop")} ${it.key("column")} ${it.text("again")}" }).containsExactly(
            "1 db:YARD.DEPOT.CODE null", "1 db:YARD.DEPOT_LOG.OLD_TAG null", "2 $tag true"
        )
        val groups = ask { put("key", tag); put("group_by", strings("COLUMN")) }
        assertThat(groups.text("total")).isEqualTo("2")
        assertThat(groups["groups"]!!.jsonArray).hasSize(2)
        assertThat(groups["otherValues"]).isEqualTo(answer["otherValues"])
    }

    @Test
    fun `a record's field alone can be asked for, and a key no value is written to is refused`() = mcp(depot()) { client ->
        val rows = client.call("find_source_columns", args { put("key", "db:YARD.RUN().R"); put("field", "NAME") })
            .json().jsonObject["result"]!!.jsonObject["rows"]!!.jsonArray
        assertThat(rows.map { "${it.jsonObject.key("column")} ${it.jsonObject.text("field")}" }).containsExactly("db:YARD.DEPOT.NAME NAME")
        assertThat(client.call("find_source_columns", args { put("key", "db:YARD.DEPOT") }).error()).startsWith("db:YARD.DEPOT is a TABLE: ")
        assertThat(client.call("find_source_columns", args { put("key", "db:NO.SUCH") }).error())
            .isEqualTo("Unknown entity: db:NO.SUCH. Entity keys come from search_entities or from earlier answers.")
    }
}
