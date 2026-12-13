//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The sessions of `/mcp`: bounded, so that agents opening them cannot exhaust the server. */
class McpSessionsTest {
    @Test
    fun `past the most sessions a new one is refused with 503, and the open ones keep answering`() =
        mcp(settings = McpSettings(maxSessions = 2)) { client ->
            val http = createClient { defaultRequest { header(HttpHeaders.Host, "localhost:8080") } }
            suspend fun initialize() = http.post("/mcp") {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                setBody("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"yard","version":"1"}}}""")
            }
            assertThat(initialize().status).isEqualTo(HttpStatusCode.OK)
            assertThat(initialize().status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            assertThat(http.get("/health").status).isEqualTo(HttpStatusCode.OK)
            assertThat(client.call("search_entities", args { put("name", "run_job") }).isError).isNotEqualTo(true)
        }
}
