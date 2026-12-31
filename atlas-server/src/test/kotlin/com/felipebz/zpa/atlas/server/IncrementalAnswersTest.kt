//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.index.PhaseTimes
import com.felipebz.zpa.atlas.query.AtlasIndex
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** An index whose ids come from several runs answers as a full run's, but for the ids. */
class IncrementalAnswersTest {
    @TempDir
    lateinit var temp: Path

    private val sources: Path get() = temp.resolve("src")
    private val incremental: Path get() = temp.resolve("incremental.db")
    private val full: Path get() = temp.resolve("full.db")

    /** Indexes the sources into [output]: what the run says of how it wrote the index. */
    private fun index(output: Path, incremental: Boolean): String {
        val phases = PhaseTimes()
        Indexer().index(IndexOptions(sources, output, compilationSchema = "HR", dictionary = Fixture.dictionary, threads = 4), phases, incremental = incremental)
        return phases.notes.singleOrNull { it.startsWith("Index: ") }.orEmpty()
    }

    private fun edit(path: String, from: String, to: String) {
        val text = sources.resolve(path).readText()
        assertThat(text).contains(from)
        sources.resolve(path).writeText(text.replaceFirst(from, to))
    }

    /** Gives the entities ids in the reverse order of their keys, for the next run to keep: the furthest from what a full run gives them. */
    private fun reverseEntityIds() = DriverManager.getConnection("jdbc:sqlite:$incremental").use { connection ->
        connection.createStatement().use {
            it.executeUpdate("UPDATE entity SET id = -id")
            it.executeUpdate("UPDATE entity SET id = id + 1 - (SELECT min(id) FROM entity)")
            // The other rows still have the ids from before: the next run has to make them all again.
            it.executeUpdate("UPDATE file_checksum SET source = ''")
        }
    }

    @OptIn(ExperimentalPathApi::class)
    @Test
    fun `after files changed, were added, removed and renamed, every answer is a full run's, page after page`() {
        Fixture.sources.copyToRecursively(sources, followLinks = false, overwrite = false)
        index(incremental, true)
        reverseEntityIds()
        index(incremental, true)
        val untouched = occurrencesOf("hr/views_lineage.sql")
        // Open while the runs replace the index.
        val open = AtlasIndex(incremental, sources)
        assertThat(open.entity("db:HR.ADDED_CALLER").result).isNull()
        val steps = listOf(
            {
                edit("hr/pack_process.pkb", "  procedure write_log(p_msg varchar2) is\n  begin\n", "  procedure write_log(p_msg varchar2) is\n  begin\n    null;\n\n")
                sources.resolve("hr/added_caller.prc").writeText("create or replace procedure added_caller is\nbegin\n  pack_process.run_job(1, 'a', 2, sysdate);\nend;\n/\n")
            },
            {
                Files.delete(sources.resolve("hr/imp_echo_b.prc"))
                edit("hr/pack_process.pks", "function f_next return number;", "function f_next(p_step number default 1) return number;")
            },
            {
                Files.move(sources.resolve("hr/imp_echo_a.prc"), sources.resolve("hr/echo_renamed.prc"))
                sources.resolve("a_first.prc").writeText("create or replace procedure a_first(p_id number) is\nbegin\n  update company set company_name = 'A' where id = p_id;\n  added_caller;\nend;\n/\n")
            }
        )
        for (step in steps) {
            step()
            assertThat(index(incremental, true)).startsWith("Index: updated")
            assertThat(occurrencesOf("hr/views_lineage.sql")).isEqualTo(untouched)
        }
        index(full, false)
        val keys = Fixture.query(incremental, "SELECT key FROM entity ORDER BY id")
        assertThat(keys).isNotEqualTo(keys.sorted()).hasSameSizeAs(Fixture.query(full, "SELECT key FROM entity"))

        // An update adds the relations at the end of their table: no answer may follow the order they are in.
        DriverManager.getConnection("jdbc:sqlite:$incremental").use { connection -> connection.createStatement().use { it.executeUpdate("UPDATE relation SET rowid = -rowid") } }
        val answers = answers(incremental, open)
        val expected = answers(full, AtlasIndex(full, sources))
        assertThat(answers.keys).isEqualTo(expected.keys).hasSizeGreaterThan(3000)
        assertThat(answers.filter { (asked, answer) -> expected[asked] != answer }.map { (asked, answer) -> "$asked\n  $answer\n  ${expected[asked]}" }).isEmpty()
        assertThat(answers.keys.count { "after=" in it }).isGreaterThan(100)
    }

    private fun occurrencesOf(path: String) =
        Fixture.query(incremental, "SELECT o.id, o.unit_id, o.entity_id, o.statement_id, o.written FROM occurrence o JOIN source_file f ON f.id = o.file_id WHERE f.path = '$path'")

    /** The answers of the API and of the tools served from [index], the one of [database], by what was asked, without the ids of rows. */
    private fun answers(database: Path, index: AtlasIndex): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        val entities = Fixture.query(database, "SELECT key, kind FROM entity WHERE external = 0 ORDER BY key").map { it.substringBefore('\t') to it.substringAfter('\t') }
        val columns = entities.filter { it.second == "COLUMN" }.map { it.first }
        val targets = entities.filter { it.second in setOf("PARAMETER", "LOCAL_VARIABLE", "PACKAGE_VARIABLE") }.map { it.first }.filterIndexed { i, _ -> i % 5 == 0 }
        val code = entities.filter { it.second !in setOf("COLUMN", "PARAMETER", "LOCAL_VARIABLE", "LOCAL_CONSTANT", "RECORD_FIELD", "ATTRIBUTE") }.map { it.first }
        val valued = Fixture.query(database, "SELECT DISTINCT e.key FROM entity e JOIN call_argument a ON a.parameter_entity_id = e.id ORDER BY e.key") + columns
        val files = Fixture.query(database, "SELECT path FROM source_file ORDER BY path")
        mcp(index) { client ->
            suspend fun ask(path: String, vararg parameters: Pair<String, String>): JsonObject {
                val response = client(this, path, parameters.toList())
                val asked = "$path ${parameters.toList()}"
                val answer = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                found[asked.replace(Regex("\\(after, \\d+\\)"), "after=${found.keys.count { it.startsWith(asked.substringBefore(", (after")) }}")] = withoutIds(answer).toString()
                return answer
            }

            /** Every page, following `nextAfter`. */
            suspend fun pages(path: String, vararg parameters: Pair<String, String>) {
                var after: String? = null
                do {
                    val page = ask(path, *(parameters.toList() + listOfNotNull(after?.let { "after" to it })).toTypedArray())
                    after = page["result"]?.jsonObject?.get("nextAfter")?.jsonPrimitive?.contentOrNull
                } while (after != null)
            }

            suspend fun tool(name: String, arguments: JsonObject) {
                val answer = client.call(name, arguments).text()
                found["$name $arguments"] = withoutIds(Json.parseToJsonElement(answer)).toString()
            }

            for (key in code) {
                pages("occurrences", "key" to key, "scope" to "SELF,IMPLEMENTATIONS,CHILDREN,VIEWS", "limit" to "7")
                ask("occurrences/groups", "key" to key, "scope" to "SELF,CHILDREN,VIEWS", "groupBy" to "ENTITY,CONTAINER,STATUS")
                ask("entity", "key" to key)
                ask("impact", "key" to key)
                ask("impact/graph", "key" to key)
                ask("dependencies", "key" to key)
                tool("find_usages", args { put("key", key); put("limit", 40) })
            }
            for (key in columns + targets) {
                ask("entity", "key" to key)
                pages("occurrences", "key" to key, "scope" to "SELF,IMPLEMENTATIONS,VIEWS", "limit" to "5")
                ask("source-columns", "key" to key, "hops" to "2")
            }
            for (key in columns) {
                ask("written-columns", "key" to key, "hops" to "2")
                ask("places", "key" to key)
                tool("find_column_places", args { put("key", key); put("group_by", strings("TARGET", "COLUMN")) })
            }
            for (key in valued) for (group in ask("values", "key" to key)["result"]?.jsonArray.orEmpty()) {
                fun named(field: String) = (group.jsonObject[field] as? JsonObject)?.get("key")?.jsonPrimitive?.content
                fun text(field: String) = group.jsonObject[field]?.jsonPrimitive?.contentOrNull
                pages("value-sites", "key" to key, "limit" to "2", *listOf("kind" to text("valueKind"), "value" to text("value"), "entity" to named("entity"),
                    "field" to text("field"), "column" to named("column"), "columnReason" to text("columnReason")).mapNotNull { (name, value) -> value?.let { name to it } }.toTypedArray())
            }
            for (path in files) {
                ask("file", "path" to path)
                pages("query", "path" to path, "limit" to "40")
            }
            for (name in listOf("*", "pack*", "run_job", "id")) pages("query", "name" to name, "statuses" to "AMBIGUOUS,RESOLVED", "limit" to "200")
            for (text in listOf("company", "begin", "pack_")) pages("text", "text" to text, "limit" to "25")
            ask("query/groups", "name" to "*", "groupBy" to "ENTITY,FILE", "limit" to "500")
            ask("top-packages")
            for (word in listOf("id", "pack", "run")) ask("entities", "q" to word, "limit" to "200")
        }
        return found
    }

    private suspend fun client(test: ApplicationTestBuilder, path: String, parameters: List<Pair<String, String>>): HttpResponse =
        test.client.get("/api/$path") {
            header(HttpHeaders.Host, "localhost:8080")
            parameters.forEach { (name, value) -> parameter(name, value) }
        }

    /** [answer] without the ids of rows, nor when and from what file its index was written. */
    private fun withoutIds(answer: JsonElement): JsonElement = when (answer) {
        is JsonObject -> JsonObject(answer.filterKeys { it != "run" }.mapValues { (name, value) ->
            if (name in ROW_IDS && (value as? JsonPrimitive)?.longOrNull != null) JsonPrimitive("id") else withoutIds(value)
        })
        is JsonArray -> JsonArray(answer.map(::withoutIds))
        else -> answer
    }

    private companion object {
        val ROW_IDS = setOf("id", "occurrence", "nextAfter")
    }
}
