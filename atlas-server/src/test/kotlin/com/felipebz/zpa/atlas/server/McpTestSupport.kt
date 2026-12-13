//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.AtlasIndex
import io.ktor.client.plugins.*
import io.ktor.client.plugins.sse.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.*
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat

/** Runs [test] with the MCP SDK's own client, over Streamable HTTP, against the endpoint served from [atlas], counted in [metrics] when given. */
internal fun mcp(
    atlas: AtlasIndex = ServerFixture.index,
    settings: McpSettings = McpSettings(),
    metrics: AtlasMetrics? = null,
    answers: IndexAnswers? = null,
    test: suspend ApplicationTestBuilder.(Client) -> Unit
) = testApplication {
    application {
        answers?.let { IndexAnswers.install(this, it) }
        metrics?.let { atlasMetrics(it) }
        atlasModule(atlas, settings)
    }
    // The test engine sends no Host header, which /mcp refuses: a real client always sends one.
    val http = createClient { install(SSE); defaultRequest { header(HttpHeaders.Host, "localhost:8080") } }
    val client = Client(Implementation("atlas-test", "1"))
    client.connect(StreamableHttpClientTransport(http, "/mcp"))
    try {
        test(client)
    } finally {
        client.close()
    }
}

internal suspend fun Client.call(name: String, arguments: JsonObject = JsonObject(emptyMap())): CallToolResult =
    callTool(CallToolRequest(CallToolRequestParams(name = name, arguments = arguments)))

internal fun CallToolResult.text() = (content.single() as TextContent).text

internal fun CallToolResult.json(): JsonElement {
    assertThat(isError).describedAs(text()).isNotEqualTo(true)
    return Json.parseToJsonElement(text())
}

internal fun args(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject(block)

internal fun strings(vararg values: String) = JsonArray(values.map { JsonPrimitive(it) })

/** The message of a refused call, whose body is `{"error": message}` and nothing else. */
internal fun CallToolResult.error(): String {
    assertThat(isError).describedAs(text()).isTrue()
    val body = Json.parseToJsonElement(text()).jsonObject
    assertThat(body.keys).describedAs(text()).containsExactly("error")
    return body.getValue("error").jsonPrimitive.content
}

/** A count object of a tool answer (`{"READ": 3}`) as `VALUE count` strings, in order. */
internal fun JsonElement.countTexts(separator: String = " ") = jsonObject.map { (value, count) -> "$value$separator${count.jsonPrimitive.content}" }

/** An entity's name as a tool answer gives it: its `name`, else the end of its key, which then ends with it. */
internal fun JsonObject.entityName(): String = this["name"]?.jsonPrimitive?.content
    ?: getValue("key").jsonPrimitive.content.removeSuffix("@BODY").substringBefore("(").split('.', '/').last()
