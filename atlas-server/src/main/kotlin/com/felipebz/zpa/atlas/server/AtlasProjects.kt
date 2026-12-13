//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.*
import io.ktor.client.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path

/** The path segment the projects are under: `<base path>/p/<name>/`. */
internal const val PROJECTS_SEGMENT = "p"

/**
 * A project the server serves: [name] is a segment of its URLs, [indexFile] the index `index --project` writes, and
 * [sources] its sources folder, null when it is not on this machine. The index file may not exist yet: the project is
 * then not indexed, and is served as soon as the file appears. [title] and [description] tell people and agents which
 * codebase it is. [colorer] colors its files' text on the file page, [moduleTexts] rebuilds its Forms modules' text;
 * [tabWidth] is how wide its pages show a tab; [observer] is told of every open of its index (its metrics).
 */
class ServedProject(
    val name: String,
    val indexFile: Path,
    val sources: Path?,
    val title: String? = null,
    val description: String? = null,
    colorer: CodeColorer? = null,
    /** The width the project's pages show a tab with by default, one of [TAB_WIDTHS]. */
    val tabWidth: Int = DEFAULT_TAB_WIDTH,
    moduleTexts: ModuleTexts? = null,
    observer: IndexObserver? = null
) {
    init {
        require(NAME.matches(name)) { "A project name is lower-case letters, digits, '-' and '_', starting with a letter or a digit: $name" }
    }

    val index = AtlasIndex(indexFile, sources, colorer = colorer, moduleTexts = moduleTexts, observer = observer)

    /** Whether the index file exists: the project has been indexed. */
    val indexed: Boolean get() = Files.isRegularFile(indexFile)

    /**
     * The project as the list of projects shows it, read now. An index that cannot be read says why only [withReason]
     * (the operator's own output): the reason may name files of the server, and readers are told only that it failed.
     */
    fun summary(withReason: Boolean = false): ProjectSummary {
        val path = "$PROJECTS_SEGMENT/$name/"
        if (!indexed) return ProjectSummary(name, path, ProjectState.NOT_INDEXED, null, null, null, title, description)
        return try {
            val answer = index.run()
            val result = answer.result
            ProjectSummary(name, path, ProjectState.READY, answer.run.finishedAt, result.filesByParseStatus.sumOf { it.count }, null, title, description,
                result.occurrencesByStatus, result.parseProblemTotal, answer.run.metadataOrigin != null, answer.run.compilationSchema)
        } catch (e: SchemaMismatchException) {
            ProjectSummary(name, path, ProjectState.UNAVAILABLE, null, null, e.message, title, description)
        } catch (e: Exception) {
            ProjectSummary(name, path, ProjectState.UNAVAILABLE, null, null, if (withReason) e.message ?: e.javaClass.simpleName else UNREADABLE, title, description)
        }
    }

    private companion object {
        val NAME = Regex("[a-z0-9][a-z0-9_-]*")
        const val UNREADABLE = "The index cannot be read."
    }
}

enum class ProjectState { READY, NOT_INDEXED, UNAVAILABLE }

/**
 * A project in `/api/projects`: [path] is its pages' folder below the base path; [finishedAt] (when its index was
 * written) and [files] only when it is [ProjectState.READY], [error] only when it is [ProjectState.UNAVAILABLE]. A ready
 * one also tells, from its run summary: its uses by status ([occurrencesByStatus]), how many files failed or were
 * recovered ([parseProblems]), whether names were checked against the Oracle [dictionary], and its [compilationSchema].
 */
@Serializable
data class ProjectSummary(
    val name: String,
    val path: String,
    val state: ProjectState,
    val finishedAt: String?,
    val files: Long?,
    val error: String?,
    val title: String? = null,
    val description: String? = null,
    val occurrencesByStatus: List<Count>? = null,
    val parseProblems: Long? = null,
    val dictionary: Boolean? = null,
    val compilationSchema: String? = null
)

/**
 * The JSON of `/api/projects`: the fields of [ProjectSummary], but `title` and `description` only when the project has
 * them, those of a ready project only on one, and `"default": true` only on the [defaultProject].
 */
private fun projectsJson(summaries: List<ProjectSummary>, defaultProject: String?): String = buildJsonObject {
    putJsonArray("projects") {
        for (summary in summaries) {
            val fields = ApiJson.encodeToJsonElement(ProjectSummary.serializer(), summary).jsonObject
            add(JsonObject(fields.filter { (key, value) -> key !in OMITTED_WHEN_NULL || value != JsonNull } +
                if (summary.name == defaultProject) mapOf("default" to JsonPrimitive(true)) else emptyMap()))
        }
    }
}.toString()

private val OMITTED_WHEN_NULL = setOf("title", "description", "occurrencesByStatus", "parseProblems", "dictionary", "compilationSchema")

internal const val PROJECTS_PAGE = "projects"

/**
 * Several [projects], each under `<base path>/p/<name>/`: its pages, and its API at `p/<name>/api/…`, the API of `/api`
 * over its own index. The list of projects is the page at the base path and `/api/projects`, and `/mcp` serves every
 * project, picked by the tools' `project` argument. With [auth], one gate covers every project's API, the list and
 * `/mcp`, and the sign-in stays at the base path.
 *
 * @param allowedHosts the host names the server accepts besides `localhost`, `127.0.0.1`, `[::1]` and the host of
 *     [auth]'s public URL; a request addressed to any other name is refused, except the health probe
 * @throws AuthDiscoveryException when [auth] is given and its issuer's discovery document cannot be read
 */
fun Application.atlasProjectsModule(
    projects: List<ServedProject>,
    mcp: McpSettings = McpSettings(),
    auth: AuthSettings? = null,
    basePath: BasePath = BasePath.ROOT,
    defaultProject: String? = null,
    allowedHosts: List<String> = emptyList()
) =
    atlasProjectsModule(projects, mcp, auth, { oidcIdentity(it) }, basePath, defaultProject, allowedHosts) {
        HttpClient(io.ktor.client.engine.cio.CIO).also { client -> monitor.subscribe(ApplicationStopped) { client.close() } }
    }

internal fun Application.atlasProjectsModule(
    projects: List<ServedProject>,
    mcp: McpSettings,
    auth: AuthSettings?,
    identity: IdentityInstaller,
    basePath: BasePath = BasePath.ROOT,
    defaultProject: String? = null,
    allowedHosts: List<String> = emptyList(),
    providerClient: () -> HttpClient
) {
    require(projects.isNotEmpty()) { "No project to serve" }
    require(defaultProject == null || projects.any { it.name == defaultProject }) { "The default project $defaultProject is not one of the projects" }
    require(projects.map { it.name }.toSet().size == projects.size) { "Two projects have the same name" }
    val sorted = projects.sortedBy { it.name }
    val names = sorted.map { it.name }.toSet()
    // Any other project name is not served: its 404 says so. (A route for it would also take the served projects' assets.)
    val hosts = atlasCommon(auth, identity, basePath, allowedHosts, providerClient) { call ->
        val (segment, name) = basePath.below(call.request.path(), 2) ?: return@atlasCommon
        if (segment == PROJECTS_SEGMENT && name !in names) call.respondJson(ApiError("Unknown project: $name"), HttpStatusCode.NotFound)
    }
    routing {
        route(basePath.of("/api")) {
            get("/projects") {
                call.respondText(projectsJson(sorted.map { it.summary() }, defaultProject), ContentType.Application.Json)
            }
        }
        for (project in sorted) {
            val root = basePath.of("/$PROJECTS_SEGMENT/${project.name}")
            // The pages link and ask relatively: the bare folder resolves against its parent, as the bare base path does.
            get(root) {
                val query = call.request.queryString()
                call.respondRedirect("$root/" + if (query.isEmpty()) "" else "?$query")
            }
            route("$root/api") {
                install(ProjectIndexed) { this.project = project }
                indexApi(project.index, project.tabWidth)
            }
            // A project's pages carry its name in a `<meta name="atlas-project">`: a page knows its project only from it. A
            // page answers by its name alone (`entity?key=…`), the name the pages link with; its file name redirects there.
            get("$root/") { call.projectPage(project, "index.html") }
            for (name in PAGE_NAMES) {
                get("$root/$name") { call.projectPage(project, "$name.html") }
                get("$root/$name.html") { call.redirectToPage(name) }
            }
            staticResources("$root/assets", "web/assets", index = null)
        }
        route(basePath.of("/health")) {
            get { call.projectsHealth(sorted, head = false) }
            head { call.projectsHealth(sorted, head = true) }
        }
        for (path in listOf("/", "/$PROJECTS_PAGE")) get(basePath.of(path)) { call.page("$PROJECTS_PAGE.html", null) }
        get(basePath.of("/$PROJECTS_PAGE.html")) { call.redirectToPage(PROJECTS_PAGE) }
        staticResources(basePath.of("/assets"), "web/assets", index = null)
    }
    val servers = projectsMcpServers(sorted, IndexAnswers.of(this), defaultProject, mcp.maxAnswerChars, atlasMetricsOrNull())
    mountMcp(mcp, hosts, basePath, servers)
}

private class ProjectIndexedConfig {
    lateinit var project: ServedProject
}

/** A project's API answers 503 while its index file does not exist; it answers once `index` has written it. */
private val ProjectIndexed = createRouteScopedPlugin("ProjectIndexed", ::ProjectIndexedConfig) {
    val project = pluginConfig.project
    onCall { call ->
        if (!project.indexed) {
            call.respondJson(ApiError(notIndexed(project)), HttpStatusCode.ServiceUnavailable)
        }
    }
}

private val pageTexts = java.util.concurrent.ConcurrentHashMap<String, String>()

/**
 * The page [name] of the bundle, with [project]'s name in a meta tag right after `<head>` when there is one, and its
 * [title] in another when it has one.
 */
private suspend fun ApplicationCall.page(name: String, project: String?, title: String? = null) {
    val text = pageTexts.computeIfAbsent(name) {
        val resource = ServedProject::class.java.classLoader.getResource("web/$it") ?: error("The page $it is not in the bundle")
        resource.readText()
    }
    val titled = title?.let { "<meta name=\"atlas-project-title\" content=\"${attribute(it)}\">" }.orEmpty()
    val served = if (project == null) text else text.replaceFirst("<head>", "<head><meta name=\"atlas-project\" content=\"${attribute(project)}\">$titled")
    respondText(served, ContentType.Text.Html.withParameter("charset", "utf-8"))
}

private suspend fun ApplicationCall.projectPage(project: ServedProject, name: String) = page(name, project.name, project.title)

/** [text] as the value of a double-quoted HTML attribute. */
private fun attribute(text: String) = text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * 200 when the index of every project that has one opens; a project not indexed yet does not fail it, so that a
 * container waiting for its first index is not restarted. The body has one line per project.
 */
private suspend fun ApplicationCall.projectsHealth(projects: List<ServedProject>, head: Boolean) {
    val states = projects.map { project ->
        val state = when {
            !project.indexed -> "not indexed"
            else -> try {
                project.index.stamp()
                "ok"
            } catch (e: Exception) {
                application.log.debug("Health check: the index of {} is unavailable: {}", project.name, e.message)
                "unavailable"
            }
        }
        project.name to state
    }
    val status = if (states.any { it.second == "unavailable" }) HttpStatusCode.ServiceUnavailable else HttpStatusCode.OK
    response.header(HttpHeaders.CacheControl, "no-store")
    if (head) respond(status) else respondText(states.joinToString("") { (name, state) -> "$name: $state\n" }, ContentType.Text.Plain, status)
}

/**
 * Starts the server over [projects] and blocks; with [Listeners.metrics], also the listener of `/metrics`.
 *
 * @throws AuthDiscoveryException when [auth] is given and its issuer's discovery document cannot be read: the server
 *     does not start
 */
fun serveProjects(
    projects: List<ServedProject>,
    listeners: Listeners,
    mcp: McpSettings = McpSettings(),
    auth: AuthSettings? = null,
    basePath: BasePath = BasePath.ROOT,
    defaultProject: String? = null,
    allowedHosts: List<String> = emptyList()
) {
    runServers(atlasServers(listeners) { atlasProjectsModule(projects, mcp, auth, basePath, defaultProject, allowedHosts) })
}
