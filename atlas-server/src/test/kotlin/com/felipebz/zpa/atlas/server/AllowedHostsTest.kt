//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.Fixture
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.testing.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AllowedHostsTest {
    private suspend fun HttpClient.status(path: String, host: String) = get(path) { header(HttpHeaders.Host, host) }.status

    @Test
    fun `a page, the API and MCP refuse a Host the server does not know, and the health probe answers any`() = testApplication {
        application { atlasModule(ServerFixture.index, allowedHosts = listOf("atlas.lan")) }
        for (path in listOf("/", "/entity", "/api/run", "/api/source?path=x&line=1", "/mcp")) {
            assertThat(client.status(path, "rebound.example:8080")).describedAs(path).isEqualTo(HttpStatusCode.Forbidden)
        }
        assertThat(client.status("/health", "10.1.2.3:8080")).isEqualTo(HttpStatusCode.OK)
        for (host in listOf("atlas.lan", "ATLAS.LAN:8080", "localhost:8080", "127.0.0.1", "[::1]:8080")) {
            assertThat(client.status("/api/run", host)).describedAs(host).isEqualTo(HttpStatusCode.OK)
        }
        assertThat(client.status("/api/run", "atlas.lan.example")).isEqualTo(HttpStatusCode.Forbidden)
    }

    @Test
    fun `with projects and a base path, the list, each project and MCP refuse it too`() = testApplication {
        val project = ServedProject("yard", ServerFixture.database, Fixture.sources)
        application { atlasProjectsModule(listOf(project), McpSettings(), null, BasePath.parse("/atlas")) }
        for (path in listOf("/atlas/", "/atlas/api/projects", "/atlas/p/yard/", "/atlas/p/yard/api/run", "/atlas/mcp")) {
            assertThat(client.status(path, "rebound.example")).describedAs(path).isEqualTo(HttpStatusCode.Forbidden)
        }
        assertThat(client.status("/atlas/health", "10.1.2.3")).isEqualTo(HttpStatusCode.OK)
        assertThat(client.status("/atlas/p/yard/api/run", "localhost")).isEqualTo(HttpStatusCode.OK)
    }

    @Test
    fun `the host of the public URL is accepted`() {
        assertThat(acceptedHosts(listOf("atlas.lan"), AuthSettings("https://id.example.com", "https://atlas.example.com/atlas", basePath = BasePath.parse("/atlas"))))
            .containsExactly("localhost", "127.0.0.1", "[::1]", "atlas.lan", "atlas.example.com")
    }
}
