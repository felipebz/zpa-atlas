//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.Fixture
import com.felipebz.zpa.atlas.query.AtlasIndex
import io.ktor.client.request.*
import io.ktor.server.testing.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import java.time.Instant

class MetricsTest {
    @TempDir
    lateinit var temp: Path

    private val metrics = AtlasMetrics()

    @AfterEach
    fun close() = metrics.close()

    /** The value of the series [series] (its name and labels as the text format writes them), or null without it. */
    private fun value(series: String): Double? =
        metrics.scrape().lines().firstOrNull { it.startsWith("$series ") }?.substringAfterLast(' ')?.toDouble()

    private fun serve(index: AtlasIndex, basePath: BasePath = BasePath.ROOT, test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            atlasMetrics(metrics)
            atlasModule(index, basePath = basePath)
        }
        test()
    }

    @Test
    fun `without a metrics endpoint serve starts no listener but its own`() {
        assertThat(atlasServers(Listeners("127.0.0.1", 0)) {}).hasSize(1)
        assertThat(atlasServers(Listeners("127.0.0.1", 0, MetricsEndpoint(metrics, 0))) {}).hasSize(2)
    }

    @Test
    fun `the metrics answer on their own listener and not on the server's port`() {
        val servers = atlasServers(Listeners("127.0.0.1", 0, MetricsEndpoint(metrics, 0))) { atlasModule(ServerFixture.index) }
        servers.forEach { it.start(wait = false) }
        try {
            val (main, scrape) = servers.map { server -> runBlocking { server.engine.resolvedConnectors().single().port } }
            val http = HttpClient.newHttpClient()
            fun get(port: Int) = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port/metrics")).build(), HttpResponse.BodyHandlers.ofString())
            val answer = get(scrape)
            assertThat(answer.statusCode()).isEqualTo(200)
            assertThat(answer.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain")
            assertThat(answer.body()).contains("atlas_build_info{", "jvm_memory_used_bytes", "process_uptime_seconds")
            assertThat(get(main).statusCode()).isEqualTo(404)
        } finally {
            servers.forEach { it.stop() }
        }
    }

    @Test
    fun `a request is counted by its route's template, not its path or query`() = serve(ServerFixture.index) {
        client.get("/api/source?path=shop/secret.sql&line=1")
        assertThat(metrics.scrape()).contains("route=\"/api/source\"").doesNotContain("secret", "address=", "throwable=")
        assertThat(value("atlas_http_server_requests_seconds_count{method=\"GET\",route=\"/api/source\",status=\"400\"}")).isEqualTo(1.0)
    }

    @Test
    fun `a request no route takes is counted under one value, not its path`() = serve(ServerFixture.index, BasePath.parse("/atlas")) {
        client.get("/nowhere/at/all")
        assertThat(metrics.scrape()).doesNotContain("nowhere")
        assertThat(value("atlas_http_server_requests_seconds_count{method=\"GET\",route=\"unmatched\",status=\"404\"}")).isEqualTo(1.0)
    }

    @Test
    fun `a tool call with an invalid argument is counted as such for its tool`() = mcp(metrics = metrics) { client ->
        client.call("get_source", args { put("path", "hr/pack_process.pkb"); put("line", 0) })
        assertThat(value("atlas_mcp_tool_calls_total{outcome=\"invalid_arguments\",tool=\"get_source\"}")).isEqualTo(1.0)
        assertThat(value("atlas_mcp_tool_duration_seconds_count{tool=\"get_source\"}")).isEqualTo(1.0)
    }

    @Test
    fun `the finished time is that of the served index, and follows a new index without a restart`() {
        val database = temp.resolve("shop.db")
        written(database, "2026-03-01T10:00:00Z")
        val index = AtlasIndex(database, Fixture.sources, observer = metrics.index("shop"))
        serve(index) {
            client.get("/health")
            assertThat(value("atlas_index_finished_timestamp_seconds{project=\"shop\"}")).isEqualTo(Instant.parse("2026-03-01T10:00:00Z").epochSecond.toDouble())
            assertThat(metrics.scrape()).contains("atlas_index_info{atlas_version=")
            written(database, "2026-03-02T08:30:00Z")
            client.get("/api/run")
            assertThat(value("atlas_index_finished_timestamp_seconds{project=\"shop\"}")).isEqualTo(Instant.parse("2026-03-02T08:30:00Z").epochSecond.toDouble())
            assertThat(metrics.scrape().lines().filter { it.startsWith("atlas_index_info{") }).hasSize(1)
            assertThat(value("atlas_index_open_failures_total{project=\"shop\"}")).isEqualTo(0.0)
        }
    }

    @Test
    fun `an index that does not open or is of another schema version is a failure, as for health`() {
        val stale = temp.resolve("stale.db")
        written(stale, "2026-03-01T10:00:00Z")
        DriverManager.getConnection("jdbc:sqlite:$stale").use { it.createStatement().execute("UPDATE run SET schema_version = 1") }
        serve(AtlasIndex(stale, null, observer = metrics.index("shop"))) { client.get("/health") }
        serve(AtlasIndex(temp.resolve("missing.db"), null, observer = metrics.index("depot"))) { client.get("/health") }
        assertThat(value("atlas_index_open_failures_total{project=\"shop\"}")).isEqualTo(1.0)
        assertThat(value("atlas_index_open_failures_total{project=\"depot\"}")).isEqualTo(1.0)
    }

    /** Puts at [database] a copy of the fixture index finished at [finishedAt], as `index` replaces the file it writes. */
    private fun written(database: Path, finishedAt: String) {
        val next = Files.createTempFile(temp, "next", ".db")
        Files.copy(ServerFixture.database, next, StandardCopyOption.REPLACE_EXISTING)
        DriverManager.getConnection("jdbc:sqlite:$next").use { it.prepareStatement("UPDATE run SET finished_at = ?").apply { setString(1, finishedAt) }.executeUpdate() }
        Files.move(next, database, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
