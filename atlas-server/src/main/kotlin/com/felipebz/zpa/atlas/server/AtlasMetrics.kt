//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.IndexObserver
import com.felipebz.zpa.atlas.query.RunStamp
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.metrics.micrometer.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.util.*
import io.micrometer.core.instrument.*
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics
import io.micrometer.core.instrument.binder.system.FileDescriptorMetrics
import io.micrometer.core.instrument.binder.system.ProcessorMetrics
import io.micrometer.core.instrument.binder.system.UptimeMetrics
import io.micrometer.core.instrument.config.MeterFilter
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.prometheus.metrics.core.metrics.Info
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit

/**
 * What a server measures, for Prometheus: its requests by route, its MCP tool calls, the index it serves, the
 * sign-ins and token checks when authentication is on, the build, and the JVM and process. No label takes a value
 * from a request (a key, a path, a searched text, a user): each has a few values known in advance.
 *
 * Nothing is read for a scrape: the index metrics are those of the last time the server opened the file to answer.
 */
class AtlasMetrics : AutoCloseable {
    internal val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    private val gc = JvmGcMetrics()
    private val indexInfo: Info

    init {
        registry.config().meterFilter(HttpTags).meterFilter(Buckets)
        listOf(ClassLoaderMetrics(), JvmMemoryMetrics(), gc, JvmThreadMetrics(), ProcessorMetrics(), UptimeMetrics(), FileDescriptorMetrics())
            .forEach { it.bindTo(registry) }
        // Info metrics: Micrometer has none, and the exposition takes the `_info` suffix off a gauge's name.
        Info.builder().name("atlas_build").help("The build of the server").labelNames("version", "revision")
            .register(registry.prometheusRegistry).addLabelValues(ATLAS_VERSION, ATLAS_REVISION)
        indexInfo = Info.builder().name("atlas_index").help("The index each project serves, as the server last opened it")
            .labelNames("project", "schema_version", "atlas_version", "zpa_version").register(registry.prometheusRegistry)
    }

    /** The metrics in the Prometheus text format. */
    fun scrape(): String = registry.scrape()

    /** What tells these metrics each time the index of [project] is opened ([DEFAULT_PROJECT] for `--db`). */
    fun index(project: String): IndexObserver = IndexMetrics(project)

    /** The answers that read an index running now on [answers]' threads, and those waiting for one. */
    internal fun answers(answers: IndexAnswers) {
        Gauge.builder("atlas.index.answers.active", answers) { it.active.toDouble() }
            .description("Answers reading an index now").register(registry)
        Gauge.builder("atlas.index.answers.waiting", answers) { it.waiting.toDouble() }
            .description("Answers waiting for a thread to read an index").register(registry)
    }

    internal fun toolCall(tool: String, outcome: ToolOutcome, nanos: Long) {
        Counter.builder("atlas.mcp.tool.calls").description("MCP tool calls, by how each ended").tags("tool", tool, "outcome", outcome.label)
            .register(registry).increment()
        Timer.builder(TOOL_DURATION).description("How long MCP tool calls took").tag("tool", tool).register(registry)
            .record(nanos, TimeUnit.NANOSECONDS)
    }

    internal fun resultCut(tool: String) {
        Counter.builder("atlas.mcp.results.cut").description("MCP tool answers cut to fit the size limit").tag("tool", tool)
            .register(registry).increment()
    }

    internal fun authEvent(kind: AuthKind, outcome: AuthOutcome) {
        Counter.builder("atlas.auth.events").description("Sign-ins, access token checks and session refreshes, by outcome")
            .tags("kind", kind.label, "outcome", outcome.label).register(registry).increment()
    }

    override fun close() {
        gc.close()
        registry.close()
    }

    private inner class IndexMetrics(private val project: String) : IndexObserver {
        private val failures = Counter.builder("atlas.index.open.failures")
            .description("Times the index could not be opened, or was of another schema version").tag("project", project).register(registry)

        @Volatile
        private var shown: Pair<Int, RunStamp>? = null

        @Volatile
        private var finished = Double.NaN

        override fun opened(schemaVersion: Int, run: RunStamp) {
            val now = schemaVersion to run
            if (shown == now) return
            synchronized(this) {
                val before = shown
                if (before == now) return
                before?.let { (version, stamp) -> indexInfo.remove(project, version.toString(), stamp.atlasVersion, stamp.zpaVersion) }
                indexInfo.addLabelValues(project, schemaVersion.toString(), run.atlasVersion, run.zpaVersion)
                finished = epochSeconds(run.finishedAt)
                if (before == null) {
                    Gauge.builder("atlas.index.finished.timestamp", this) { it.finished }.description("When the served index was written")
                        .baseUnit("seconds").tag("project", project).strongReference(true).register(registry)
                }
                shown = now
            }
        }

        override fun failed(error: Exception) = failures.increment()
    }

    /** The HTTP requests' timer keeps the route, method and status: neither the address nor the exception's class. */
    private object HttpTags : MeterFilter {
        override fun map(id: Meter.Id): Meter.Id {
            if (id.name != HTTP_REQUESTS) return id
            return id.replaceTags(id.tags.filter { it.key != "address" && it.key != "throwable" }.map {
                if (it.key == "route" && it.value == "n/a") Tag.of("route", UNMATCHED) else it
            })
        }
    }

    /** A dozen fixed buckets for the timers, from 5 ms to 30 s, rather than Micrometer's many. */
    private object Buckets : MeterFilter {
        private val buckets = DistributionStatisticConfig.builder()
            .serviceLevelObjectives(*BUCKET_SECONDS.map { it * NANOS_PER_SECOND }.toDoubleArray())
            .build()

        override fun configure(id: Meter.Id, config: DistributionStatisticConfig): DistributionStatisticConfig =
            if (id.name == HTTP_REQUESTS || id.name == TOOL_DURATION) buckets.merge(config) else config
    }

    internal enum class ToolOutcome(val label: String) { OK("ok"), INVALID_ARGUMENTS("invalid_arguments"), ERROR("error"), REFUSED("refused") }

    internal enum class AuthKind(val label: String) { PAGE_LOGIN("page_login"), BEARER_TOKEN("bearer_token"), SESSION_REFRESH("session_refresh") }

    internal enum class AuthOutcome(val label: String) { ACCEPTED("accepted"), REFUSED("refused"), UNAVAILABLE("unavailable") }

    companion object {
        /** The project label of the index of `serve --db`. */
        const val DEFAULT_PROJECT = "default"

        internal const val HTTP_REQUESTS = "atlas.http.server.requests"
        internal const val UNMATCHED = "unmatched"
        private const val TOOL_DURATION = "atlas.mcp.tool.duration"
        private const val NANOS_PER_SECOND = 1e9
        private val BUCKET_SECONDS = listOf(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0)

        private fun epochSeconds(timestamp: String): Double = try {
            Instant.parse(timestamp).toEpochMilli() / 1000.0
        } catch (_: DateTimeParseException) {
            Double.NaN
        }
    }
}

/** The metrics of a server, [metrics], and the port of the listener that serves them at `/metrics`, [port]. */
class MetricsEndpoint(val metrics: AtlasMetrics, val port: Int)

/** Where a server listens: [host] and [port], and, with [metrics], the port of `/metrics` on the same host. */
class Listeners(val host: String, val port: Int, val metrics: MetricsEndpoint? = null)

private val MetricsKey = AttributeKey<AtlasMetrics>("AtlasMetrics")

/**
 * Counts what this application serves in [metrics]: each request by route, method and status
 * ([AtlasMetrics.HTTP_REQUESTS]; a request no route takes is [AtlasMetrics.UNMATCHED]) and, for the module installed
 * after it, the MCP tool calls and the authentication events. Installed before the module, as its first plugin.
 */
fun Application.atlasMetrics(metrics: AtlasMetrics) {
    attributes.put(MetricsKey, metrics)
    metrics.answers(IndexAnswers.of(this))
    install(MicrometerMetrics) {
        registry = metrics.registry
        metricName = AtlasMetrics.HTTP_REQUESTS
        // The JVM and process binders are AtlasMetrics' own, and its filters set the buckets before any meter exists.
        meterBinders = emptyList()
        registerDistributionStatisticConfig = false
    }
}

/** The metrics [atlasMetrics] installed, or null when nothing is counted. */
internal fun Application.atlasMetricsOrNull(): AtlasMetrics? = attributes.getOrNull(MetricsKey)

private val PROMETHEUS_TEXT = ContentType.parse("text/plain; version=0.0.4").withCharset(Charsets.UTF_8)

/**
 * The listener of `/metrics`, apart from the server's own: no authentication and no base path, so a scraper needs no
 * token, and the metrics are not reached through the address the server is published at.
 */
private fun metricsServer(endpoint: MetricsEndpoint, host: String) = embeddedServer(CIO, host = host, port = endpoint.port) {
    routing {
        get("/metrics") { call.respondText(endpoint.metrics.scrape(), PROMETHEUS_TEXT) }
    }
}

/**
 * The servers `serve` starts: the one of [module], counted in the metrics when there are some, and their listener.
 */
internal fun atlasServers(listeners: Listeners, module: Application.() -> Unit): List<EmbeddedServer<*, *>> {
    val server = embeddedServer(CIO, host = listeners.host, port = listeners.port) {
        listeners.metrics?.let { atlasMetrics(it.metrics) }
        module()
    }
    return listOfNotNull(server, listeners.metrics?.let { metricsServer(it, listeners.host) })
}

/**
 * Starts [servers] and blocks until the first, the server's own, stops; the others stop with it.
 *
 * @throws AuthDiscoveryException when the server's issuer's discovery document cannot be read
 */
internal fun runServers(servers: List<EmbeddedServer<*, *>>) {
    val others = servers.drop(1)
    try {
        others.forEach { it.start(wait = false) }
        servers.first().start(wait = true)
    } catch (e: Throwable) {
        throw generateSequence(e) { it.cause }.filterIsInstance<AuthDiscoveryException>().firstOrNull() ?: e
    } finally {
        others.forEach { it.stop() }
    }
}
