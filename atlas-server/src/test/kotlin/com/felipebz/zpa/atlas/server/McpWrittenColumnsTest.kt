//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.AtlasIndex
import com.felipebz.zpa.atlas.server.McpAnswers.toolAnswer
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** `find_written_columns` on the fixture index. */
class McpWrittenColumnsTest {
    private val index: AtlasIndex get() = ServerFixture.index
    private val key = "db:HR.COMPANY.COMPANY_NAME"

    /** [answer] without the `again` of a row where it is false, as the tool leaves it out, and with the [total] it adds. */
    private fun withoutFalseAgain(answer: JsonObject, total: Int?): JsonObject {
        val result = answer.getValue("result").jsonObject
        val rows = result.getValue("rows").jsonArray.map { row -> row.jsonObject.let { if (it["again"] == JsonPrimitive(false)) JsonObject(it - "again") else it } }
        return JsonObject(answer + ("result" to JsonObject(result + ("rows" to JsonArray(rows)) + ("total" to JsonPrimitive(total)))))
    }

    @Test
    fun `find_written_columns answers what AtlasIndex writtenColumns answers, with a size and hops, a false again left out`() = mcp { client ->
        val plain = index.writtenColumns(key, countAll = true)
        assertThat(client.call("find_written_columns", args { put("key", key) }).json()).isEqualTo(withoutFalseAgain(toolAnswer(plain), plain.result!!.total))
        val far = index.writtenColumns(key, 300, 3, countAll = true)
        val followed = client.call("find_written_columns", args { put("key", key); put("size", 300); put("hops", 3) }).json().jsonObject
        assertThat(followed).isEqualTo(withoutFalseAgain(toolAnswer(far), far.result!!.total))
        assertThat(followed["result"]!!.jsonObject["rows"]!!.jsonArray).allSatisfy { assertThat(it.jsonObject["again"]).isNotEqualTo(JsonPrimitive(false)) }
    }

    @Test
    fun `find_written_columns pages on from nextOffset, in the order of the whole answer, with hops`() = mcp { client ->
        val whole = index.writtenColumns(key, null, 3, 0, 1000).result!!.rows.map { "${it.hop} ${it.from.key} ${it.column.key} ${it.via}" }
        assertThat(whole.size).isGreaterThan(1)
        val paged = ArrayList<String>()
        var offset: Int? = 0
        while (offset != null) {
            val page = client.call("find_written_columns", args { put("key", key); put("hops", 3); put("offset", offset!!); put("limit", 1) })
                .json().jsonObject["result"]!!.jsonObject
            paged += page["rows"]!!.jsonArray.map { row ->
                row.jsonObject.let { "${it["hop"]!!.jsonPrimitive.content} ${it["from"]!!.jsonObject["key"]!!.jsonPrimitive.content} " +
                    "${it["column"]!!.jsonObject["key"]!!.jsonPrimitive.content} ${it["via"]!!.jsonPrimitive.content}" }
            }
            offset = page["nextOffset"]?.jsonPrimitive?.content?.toInt()
        }
        assertThat(paged).isEqualTo(whole)
    }

    @Test
    fun `find_written_columns refuses an unknown entity and more than three hops`() = mcp { client ->
        assertThat(client.call("find_written_columns", args { put("key", "db:NO.SUCH") }).error())
            .isEqualTo("Unknown entity: db:NO.SUCH. Entity keys come from search_entities or from earlier answers.")
        assertThat(client.call("find_written_columns", args { put("key", key); put("hops", 4) }).error()).isEqualTo("hops must be between 1 and 3")
    }
}
