//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.AtlasIndex
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.*
import kotlinx.serialization.json.*
import java.util.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.http.content.TextContent as HttpText

/**
 * The settings of `/mcp`.
 *
 * @param heartbeat how often an open event stream gets a comment, so idle connections are not dropped on the way
 * @param maxAnswerChars the longest tool answer, in characters; a longer one keeps its first rows
 * @param maxSessions the most sessions open at once; past it, a new one is refused with 503 until one ends
 * @param sessionIdleTimeout how long a session stays open without a request
 */
data class McpSettings(
    val heartbeat: Duration = 30.seconds,
    val maxAnswerChars: Int = McpAnswers.MAX_CHARS,
    val maxSessions: Int = MAX_SESSIONS,
    val sessionIdleTimeout: Duration = 10.minutes
) {
    companion object {
        /** Enough for the agents of a team, and few enough that open sessions cannot exhaust the server's memory. */
        const val MAX_SESSIONS = 1_000
    }
}

/**
 * Mounts MCP over Streamable HTTP at `/mcp`: read-only tools over the same [AtlasIndex] calls as `/api`, each answer
 * the JSON of the call's result in its `Answer` envelope. Requests whose `Host` or `Origin` names none of [hosts] are
 * refused. The token check of [AuthSettings] is not here: it answers before this route is reached. The calls are
 * counted when [atlasMetrics] was installed before.
 */
fun Application.atlasMcp(index: AtlasIndex, settings: McpSettings, hosts: List<String>, basePath: BasePath = BasePath.ROOT) {
    val tools = AtlasMcpTools(index, settings.maxAnswerChars, IndexAnswers.of(this), atlasMetricsOrNull())
    mountMcp(settings, hosts, basePath) { atlasMcpServer(tools) }
}

/**
 * `/mcp` as [atlasMcp] mounts it, each session served by a new [server], at most [McpSettings.maxSessions] at once, each
 * closed after [McpSettings.sessionIdleTimeout] without a request.
 */
internal fun Application.mountMcp(settings: McpSettings, hosts: List<String>, basePath: BasePath, server: () -> Server) {
    install(ClosedToolSchemas) { path = basePath.of("/mcp") }
    mcpStreamableHttp(
        path = basePath.of("/mcp"),
        allowedHosts = hosts,
        // With hosts of its own the SDK checks no Origin: check it against the same names.
        allowedOrigins = hosts.map { "http://$it" },
        sseHeartbeatConfig = { period = settings.heartbeat },
        sessionIdleTimeout = settings.sessionIdleTimeout,
        maxSessions = settings.maxSessions
    ) { server() }
}

/**
 * Adds `"additionalProperties": false` to every input schema of a `tools/list` answer on `/mcp`. The tools refuse an
 * argument they do not know; the SDK's `ToolSchema` has no field to say so, so the answer's JSON is completed here.
 */
private class ClosedToolSchemasConfig {
    /** The path of the MCP endpoint, under the base path. */
    var path = "/mcp"
}

private val ClosedToolSchemas = createApplicationPlugin("ClosedToolSchemas", ::ClosedToolSchemasConfig) {
    val path = pluginConfig.path
    // Installed before the SDK's ContentNegotiation, so the answer is still the SDK's object here, not compressed bytes.
    onCallRespond { call, body ->
        if (call.request.path() != path || body !is JSONRPCResponse || body.result !is ListToolsResult) return@onCallRespond
        transformBody {
            val answer = McpJson.encodeToJsonElement(JSONRPCResponse.serializer(), body).jsonObject
            val result = answer.getValue("result").jsonObject
            val closed = JsonArray(result.getValue("tools").jsonArray.map { tool ->
                val schema = tool.jsonObject.getValue("inputSchema").jsonObject
                JsonObject(tool.jsonObject + ("inputSchema" to JsonObject(schema + ("additionalProperties" to JsonPrimitive(false)))))
            })
            val text = McpJson.encodeToString(JsonElement.serializer(), JsonObject(answer + ("result" to JsonObject(result + ("tools" to closed)))))
            HttpText(text, ContentType.Application.Json)
        }
    }
}

private val BUILD = Properties().apply {
    AtlasMcpTools::class.java.getResourceAsStream("/zpa-atlas-server.properties")?.use { load(it) }
}

/** The version of this build, as `initialize` reports it. */
internal val ATLAS_VERSION: String = BUILD.getProperty("version", "unknown")

/** The commit this build is of, or `unknown` when the build was not told. */
internal val ATLAS_REVISION: String = BUILD.getProperty("revision", "unknown")

/**
 * One MCP server with [tools], for one session: the SDK creates one per session, and every session shares the same
 * tools, their schemas and descriptions built once.
 */
internal fun atlasMcpServer(tools: AtlasMcpTools): Server {
    val server = Server(
        Implementation(name = "zpa-atlas", version = ATLAS_VERSION),
        ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
        instructions = McpToolTexts.INSTRUCTIONS
    )
    tools.register(server)
    return server
}
