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
import io.ktor.server.plugins.compression.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Base64

@Serializable
data class ApiError(val error: String)

/** A request past the time limit, told apart from other refusals by [timeout]. */
@Serializable
data class ApiTimeout(val error: String, val timeout: Boolean = true)

/**
 * An impact graph over the node limit: the [nodes] it had reached when refused, at least, and the [limit], told
 * apart by [tooLarge].
 */
@Serializable
data class ApiTooLarge(val error: String, val nodes: Int, val limit: Int, val tooLarge: Boolean = true)

const val COMPRESSION_MINIMUM_BYTES = 1024L

/** The JSON of `/api`: every field written, a null one as `null`. */
internal val ApiJson = Json { explicitNulls = true; encodeDefaults = true }

/**
 * Answers [value] as `/api` JSON. `/api` writes its JSON itself rather than through `ContentNegotiation`, which the
 * MCP endpoint installs for the whole application with its own settings (nulls left out).
 */
internal suspend inline fun <reified T> ApplicationCall.respondJson(value: T, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(ApiJson.encodeToString(value), ContentType.Application.Json, status)

/** The widths a tab may be shown with, in spaces; [DEFAULT_TAB_WIDTH] when the project or `serve` gives none. */
val TAB_WIDTHS = listOf(2, 4, 8)
const val DEFAULT_TAB_WIDTH = 8

/** The error of `/api/source`, `/api/forms-file` and `/api/file` when the server cannot read the file. */
private const val SOURCE_NOT_AVAILABLE = "Source not available"

/**
 * `/api/run`: the run and its counts, as [AtlasIndex.run] answers them, and [tabWidth], the width the page shows a tab
 * with unless the reader picks another. It is the server's setting, not the index's.
 */
@Serializable
internal class RunAnswer(val run: RunStamp, val result: RunSummary, val tabWidth: Int)

/** Answers [answer] about one entity, or 404 when the key names none. */
private suspend inline fun <reified T> ApplicationCall.respondEntityAnswer(answer: Answer<T?>) =
    if (answer.result == null) respondJson(ApiError("Unknown entity"), HttpStatusCode.NotFound) else respondJson(answer)

/**
 * The HTTP API (`/api/…`, JSON, GET only), the static web and the MCP endpoint (`/mcp`). Routes only parse
 * parameters, call one [AtlasIndex] method and serialize its answer.
 *
 * @param mcp the stream and size settings of `/mcp`
 * @param auth when given, `/mcp` and `/api` answer only requests with an access token of that issuer, and the
 *     protected resource metadata is served; the static page stays open. Without it, nothing is checked
 * @param basePath the path everything is served under; outside it, nothing is answered. [auth]'s must be the same
 * @param tabWidth the width the page shows a tab with by default, one of [TAB_WIDTHS]
 * @param allowedHosts the host names the server accepts besides `localhost`, `127.0.0.1`, `[::1]` and the host of
 *     [auth]'s public URL; a request addressed to any other name is refused, except the health probe
 * @throws AuthDiscoveryException when [auth] is given and its issuer's discovery document cannot be read
 */
fun Application.atlasModule(
    index: AtlasIndex, mcp: McpSettings = McpSettings(), auth: AuthSettings? = null, basePath: BasePath = BasePath.ROOT, tabWidth: Int = DEFAULT_TAB_WIDTH,
    allowedHosts: List<String> = emptyList()
) =
    atlasModule(index, mcp, auth, { oidcIdentity(it) }, basePath, tabWidth, allowedHosts) {
        HttpClient(io.ktor.client.engine.cio.CIO).also { client -> monitor.subscribe(ApplicationStopped) { client.close() } }
    }

internal fun Application.atlasModule(
    index: AtlasIndex,
    mcp: McpSettings,
    auth: AuthSettings?,
    identity: IdentityInstaller,
    basePath: BasePath = BasePath.ROOT,
    tabWidth: Int = DEFAULT_TAB_WIDTH,
    allowedHosts: List<String> = emptyList(),
    providerClient: () -> HttpClient
) {
    val hosts = atlasCommon(auth, identity, basePath, allowedHosts, providerClient)
    routing {
        route(basePath.of("/api")) { indexApi(index, tabWidth) }
        // Outside the gate: a probe has no token. It answers whether the index opens, nothing of what is in it.
        route(basePath.of("/health")) {
            get { call.health(index, head = false) }
            head { call.health(index, head = true) }
        }
        // A page answers by its name alone (`entity?key=…`), the name the pages link with; its file name redirects there.
        for (name in PAGE_NAMES) get(basePath.of("/$name.html")) { call.redirectToPage(name) }
        staticResources(basePath.of("/"), "web", index = "index.html") { extensions("html") }
    }
    atlasMcp(index, mcp, hosts, basePath)
}

/**
 * What every way of serving installs: the `Host` check, the redirect of the bare base path, compression, the error
 * answers of the API and, with [auth], the gate, the sign-in and the protected resource metadata. Returns the host
 * names the server accepts.
 */
internal fun Application.atlasCommon(
    auth: AuthSettings?,
    identity: IdentityInstaller,
    basePath: BasePath,
    allowedHosts: List<String>,
    providerClient: () -> HttpClient,
    notFound: (suspend (ApplicationCall) -> Unit)? = null
): List<String> {
    require(auth == null || auth.basePath == basePath) { "The authentication settings are for base path ${auth?.basePath}, not $basePath" }
    install(SecurityHeaders)
    val hosts = acceptedHosts(allowedHosts, auth)
    allowedHosts(hosts, basePath)
    if (basePath != BasePath.ROOT) install(BareBasePathRedirect) { path = basePath.path }
    install(Compression) {
        gzip { priority = 1.0; minimumSize(COMPRESSION_MINIMUM_BYTES) }
        deflate { priority = 0.9; minimumSize(COMPRESSION_MINIMUM_BYTES) }
        // An event stream is never compressed: an encoder would hold the events back until its buffer fills.
        excludeContentType(ContentType.Text.EventStream)
    }
    install(StatusPages) {
        exception<InvalidQueryException> { call, e -> call.respondJson(ApiError(e.message ?: "Bad request"), HttpStatusCode.BadRequest) }
        exception<QueryTimeoutException> { call, e -> call.respondJson(ApiError(e.message ?: "The query took too long"), HttpStatusCode.BadRequest) }
        exception<SchemaMismatchException> { call, e -> call.respondJson(ApiError(e.message ?: "Schema mismatch"), HttpStatusCode.ServiceUnavailable) }
        exception<IndexBusyException> { call, e ->
            call.response.header(HttpHeaders.RetryAfter, IndexAnswers.RETRY_AFTER_SECONDS.toString())
            call.respondJson(ApiError(e.message!!), HttpStatusCode.ServiceUnavailable)
        }
        notFound?.let { answer -> status(HttpStatusCode.NotFound) { call, _ -> answer(call) } }
    }
    auth?.let { atlasAuth(it, identity, providerClient) }
    // An API answer reads an index on the threads of [IndexAnswers]; the page, `/health` and the rest keep the others.
    // Registered before the routing, so the routing of an API call runs inside it.
    val answers = IndexAnswers.of(this)
    val api = basePath.of("/api/")
    val projects = basePath.of("/$PROJECTS_SEGMENT/")
    intercept(ApplicationCallPipeline.Call) {
        val path = call.request.path()
        val projectApi = path.startsWith(projects) && path.indexOf('/', projects.length).let { it > 0 && path.startsWith("/api/", it) }
        if (path.startsWith(api) || projectApi) answers.run { proceed() } else proceed()
    }
    return hosts
}

/** The HTTP API of one index, under the current route: what `/api` answers, and each project's `/p/<name>/api`. */
internal fun Route.indexApi(index: AtlasIndex, tabWidth: Int) {
    require(tabWidth in TAB_WIDTHS) { "A tab width is one of $TAB_WIDTHS: $tabWidth" }
    get("/run") { call.respondJson(index.run().let { RunAnswer(it.run, it.result, tabWidth) }) }
    get("/top-packages") { call.respondJson(index.topPackages()) }
    get("/files") { call.respondJson(index.files(call.required("text"), (call.int("limit") ?: FILES_SHOWN).coerceIn(1, MAX_FILES))) }
    // What the index does not cover: for the whole index, a kind of its notes, and what may be a use of one entity.
    get("/coverage") { call.respondJson(index.coverage()) }
    get("/coverage/notes") { call.respondJson(index.coverageNotes(call.required("kind"), call.int("offset") ?: 0, call.int("limit") ?: 50)) }
    get("/entity-coverage") { call.respondEntityAnswer(index.entityCoverage(call.required("key"))) }
    // The code lists read no index: this answers without one, so it has no run stamp.
    get("/codes") { call.respondJson(indexCodes()) }
    get("/entities") {
        val q = call.required("q")
        call.respondJson(index.searchEntities(q, call.optional("kind"), call.optional("external")?.toBooleanStrictOrNull() ?: true,
            call.int("limit") ?: 50, call.int("offset") ?: 0, call.optional("exact")?.toBooleanStrictOrNull() ?: false))
    }
    get("/entity") {
        val answer = index.entity(call.required("key"))
        call.respondEntityAnswer(answer)
    }
    get("/occurrences") {
        val answer = index.occurrences(
            key = call.required("key"),
            filter = call.usageFilter(),
            after = call.long("after"),
            limit = call.int("limit") ?: 100,
            side = call.usageSide(),
            // The pages group a package's uses by calling program and count both sides; the MCP tools do not ask.
            sides = true,
            // The rows of one group of /occurrences/groups by CONTAINER: "none" for those in no container.
            container = call.optional("container")?.let { UsageContainer(it.takeUnless { value -> value == NO_CONTAINER }) }
        )
        call.respondEntityAnswer(answer)
    }
    // "Who uses" grouped: the same rows as /occurrences, counted by the dimensions of groupBy.
    get("/occurrences/groups") {
        val dimensions = (call.list("groupBy") ?: throw InvalidQueryException("Missing parameter: groupBy")).map { value ->
            GroupDimension.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown groupBy dimension: $value")
        }
        val answer = index.groupUsages(
            key = call.required("key"),
            dimensions = dimensions,
            filter = call.usageFilter(),
            limit = call.int("limit") ?: 100,
            offset = call.int("offset") ?: 0,
            side = call.usageSide()
        )
        call.respondEntityAnswer(answer)
    }
    get("/impact") {
        val scope = call.list("scope")?.map { value ->
            Scope.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown scope: $value")
        }?.filter { it != Scope.SELF }
        val stop = call.optional("stop")?.let { value ->
            ImpactStop.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown stop: $value")
        }
        val answer = index.impact(
            key = call.required("key"),
            options = ImpactOptions(
                roles = call.list("roles")?.toSet(),
                statuses = call.list("status")?.toSet(),
                include = scope,
                maxDepth = call.int("maxDepth") ?: 10,
                followTriggers = call.boolean("triggers") ?: true
            ),
            stop = stop,
            offset = call.int("offset") ?: 0,
            limit = call.int("limit") ?: 100
        )
        call.respondEntityAnswer(answer)
    }
    // The whole graph at once, for the impact page; a graph past the time limit or over the node limit says
    // so, so the page can suggest a smaller depth.
    get("/impact/graph") {
        val scope = call.list("scope")?.map { value ->
            Scope.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown scope: $value")
        }?.filter { it != Scope.SELF }
        val key = call.required("key")
        val maxDepth = call.int("maxDepth") ?: 10
        val triggers = call.boolean("triggers") ?: true
        val answer = try {
            index.impactView(key, scope, maxDepth, triggers)
        } catch (e: QueryTimeoutException) {
            call.respondJson(ApiTimeout(e.message ?: "The query took too long"), HttpStatusCode.BadRequest)
            return@get
        } catch (e: GraphTooLargeException) {
            call.respondJson(ApiTooLarge(e.message!!, e.nodes, e.limit), HttpStatusCode.BadRequest)
            return@get
        }
        call.respondEntityAnswer(answer)
    }
    get("/query") {
        call.respondJson(index.queryOccurrences(call.occurrenceQuery(), call.long("after"), call.int("limit") ?: 100, call.boolean("summary") ?: true))
    }
    get("/query/summary") { call.respondJson(index.querySummary(call.occurrenceQuery())) }
    get("/query/groups") {
        val dimensions = (call.list("groupBy") ?: throw InvalidQueryException("Missing parameter: groupBy")).map { value ->
            GroupDimension.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown groupBy dimension: $value")
        }
        call.respondJson(index.groupOccurrences(call.occurrenceQuery(), dimensions, call.int("limit") ?: 100, call.int("offset") ?: 0))
    }
    get("/values") {
        val answer = index.values(call.required("key"))
        call.respondEntityAnswer(answer)
    }
    get("/value-sites") {
        val answer = index.valueSites(call.required("key"), call.required("kind"), call.request.queryParameters["value"],
            call.long("after"), call.int("limit") ?: 100,
            NameGroup(call.optional("entity"), call.optional("field"), call.optional("column"), call.optional("columnReason")))
        call.respondEntityAnswer(answer)
    }
    get("/places") {
        val filter = PlaceFilter(call.int("size"), call.list("verdicts")?.let(PlaceFilter::verdicts), call.optional("text"), call.optional("source"),
            call.boolean("concatenated") ?: false, call.list("growing")?.toSet().orEmpty())
        val answer = index.columnPlaceGroups(call.required("key"), filter, call.int("offset") ?: 0, call.int("limit") ?: 15)
        call.respondEntityAnswer(answer)
    }
    get("/key-lookups") {
        val filter = KeyLookupFilter(
            call.list("coverage")?.map { enumArgument<LookupCoverage>(it, "coverage") }?.toSet()?.ifEmpty { null } ?: setOf(LookupCoverage.FULL),
            call.list("verdicts")?.map { enumArgument<LookupVerdict>(it, "verdicts") }?.toSet()?.ifEmpty { null }
        )
        val answer = index.keyLookups(call.required("key"), call.list("columns").orEmpty(), filter, call.int("offset") ?: 0, call.int("limit") ?: 100)
        call.respondEntityAnswer(answer)
    }
    get("/dependencies") {
        val filter = DependencyFilter(call.list("roles").orEmpty().toSet(), call.list("kinds").orEmpty().toSet())
        call.respondEntityAnswer(index.dependencies(call.required("key"), filter, call.int("offset") ?: 0, call.int("limit") ?: 100))
    }
    get("/written-columns") {
        val answer = index.writtenColumns(call.required("key"), call.int("size"), call.int("hops") ?: 1, call.int("offset") ?: 0, call.int("limit") ?: 100,
            call.list("growing")?.toSet().orEmpty())
        call.respondEntityAnswer(answer)
    }
    get("/source") {
        val answer = index.source(call.required("path"), call.int("line") ?: throw InvalidQueryException("Missing parameter: line"),
            call.int("context") ?: 3, colors = call.optional("colors")?.toBooleanStrictOrNull() ?: false, endLine = call.int("endLine"))
        if (answer.result == null) call.respondJson(ApiError(SOURCE_NOT_AVAILABLE), HttpStatusCode.NotFound) else call.respondJson(answer)
    }
    // The lines of a page of uses, with their colors: one request per page, not per row.
    get("/occurrence-lines") {
        val ids = (call.list("ids") ?: throw InvalidQueryException("Missing parameter: ids")).map {
            it.toLongOrNull() ?: throw InvalidQueryException("Not an occurrence id: $it")
        }
        call.respondJson(index.occurrenceLines(ids, colors = call.optional("colors")?.toBooleanStrictOrNull() ?: false))
    }
    get("/text") {
        call.respondJson(index.searchText(call.required("text"), PathFilter(path = call.optional("path")), call.optional("container"),
            call.optional("containerName"), call.long("after"), call.int("limit") ?: 100,
            colors = call.optional("colors")?.toBooleanStrictOrNull() ?: false))
    }
    // A Forms module's, block's or item's objects, as the module page shows them.
    get("/forms-tree") {
        call.respondEntityAnswer(index.formsTree(call.required("key")))
    }
    // The code page of a Forms module: its tree and one piece of its code, numbered from 1.
    get("/forms-file") {
        val answer = index.formsFile(call.required("path"), call.optional("key"), call.optional("unitKind"),
            colors = call.optional("colors")?.toBooleanStrictOrNull() ?: false)
        if (answer.result == null) call.respondJson(ApiError(SOURCE_NOT_AVAILABLE), HttpStatusCode.NotFound) else call.respondJson(answer)
    }
    get("/file") {
        // The page asks for the colors; other readers of the answer do not pay for them.
        val answer = index.file(call.required("path"), colors = call.optional("colors")?.toBooleanStrictOrNull() ?: false)
        if (answer.result == null) call.respondJson(ApiError(SOURCE_NOT_AVAILABLE), HttpStatusCode.NotFound) else call.respondJson(answer)
    }
}

/** The pages of the bundle by name: `entity` serves `entity.html`, and `entity.html` redirects to `entity`. */
internal val PAGE_NAMES = listOf("index", "entity", "file", "query", "impact", "text", "coverage")

/**
 * A permanent redirect from a page's file name to its name, [name] (the home page's to its folder), the query kept: a
 * relative one, which the browser resolves against the page's own address under any base path.
 */
internal suspend fun ApplicationCall.redirectToPage(name: String) {
    val query = request.queryString()
    respondRedirect((if (name == "index") "./" else name) + if (query.isEmpty()) "" else "?$query", permanent = true)
}

private class BareBasePathConfig {
    var path = ""
}

/**
 * The bare base path (`/atlas`) answers with a redirect to `/atlas/`, its query string kept: the pages link and ask
 * relatively, and against `/atlas` they would resolve against the host's root.
 */
private val BareBasePathRedirect = createApplicationPlugin("BareBasePathRedirect", ::BareBasePathConfig) {
    val path = pluginConfig.path
    onCall { call ->
        if (call.request.path() != path) return@onCall
        val query = call.request.queryString()
        call.respondRedirect(path + "/" + if (query.isEmpty()) "" else "?$query")
    }
}

internal suspend fun ApplicationCall.health(index: AtlasIndex, head: Boolean) {
    val ready = try {
        index.stamp()
        true
    } catch (e: Exception) {
        application.log.debug("Health check: the index is unavailable: {}", e.message)
        false
    }
    val status = if (ready) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
    response.header(HttpHeaders.CacheControl, "no-store")
    if (head) respond(status) else respondText(if (ready) "ok\n" else "unavailable\n", ContentType.Text.Plain, status)
}

private fun ApplicationCall.optional(name: String): String? = request.queryParameters[name]?.takeIf { it.isNotEmpty() }

private fun ApplicationCall.required(name: String): String = optional(name) ?: throw InvalidQueryException("Missing parameter: $name")

private fun ApplicationCall.list(name: String): List<String>? = optional(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }

private fun ApplicationCall.boolean(name: String): Boolean? =
    optional(name)?.let { it.toBooleanStrictOrNull() ?: throw InvalidQueryException("$name must be true or false") }

/** The filters of `/api/query…`; every parameter is optional, lists are comma-separated. */
/** The value of `container` that asks for the uses in no container. */
private const val NO_CONTAINER = "none"

/** The files `/files` lists by default, and the most it lists. */
private const val FILES_SHOWN = 20
private const val MAX_FILES = 200

/** The filter of "who uses" from the parameters `roles`, `status`, `scope` (default the entity alone) and `candidates`. */
private fun ApplicationCall.usageFilter() = UsageFilter(
    roles = list("roles")?.toSet(),
    statuses = list("status")?.toSet(),
    scope = list("scope")?.map { value -> Scope.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown scope: $value") }?.toSet()
        ?: setOf(Scope.SELF),
    includeCandidates = optional("candidates")?.toBooleanStrictOrNull() ?: true
)

private fun ApplicationCall.usageSide() = optional("side")?.let { value ->
    UsageSide.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown side: $value")
}

private fun ApplicationCall.occurrenceQuery() = OccurrenceQuery(
    entity = optional("entity"),
    inside = boolean("inside") ?: false,
    entityKinds = list("entityKinds").orEmpty().toSet(),
    name = optional("name"),
    schema = optional("schema"),
    external = boolean("external"),
    container = optional("container"),
    containerName = optional("containerName"),
    containerInside = boolean("containerInside") ?: true,
    unitKinds = list("unitKinds").orEmpty().toSet(),
    path = optional("path"),
    roles = list("roles").orEmpty().toSet(),
    statuses = list("statuses").orEmpty().toSet(),
    reasons = list("reasons").orEmpty().toSet(),
    origins = list("origins").orEmpty().toSet(),
    statementKinds = list("statementKinds").orEmpty().toSet(),
    valueKind = optional("valueKind"),
    value = optional("value"),
    candidates = boolean("candidates") ?: true
)

private fun ApplicationCall.int(name: String): Int? =
    optional(name)?.let { it.toIntOrNull() ?: throw InvalidQueryException("$name must be an integer") }

private fun ApplicationCall.long(name: String): Long? =
    optional(name)?.let { it.toLongOrNull() ?: throw InvalidQueryException("$name must be an integer") }

/**
 * Starts the server and blocks; with [Listeners.metrics], also the listener of `/metrics`.
 *
 * @throws AuthDiscoveryException when [auth] is given and its issuer's discovery document cannot be read: the server
 *     does not start
 */
fun serve(
    index: AtlasIndex, listeners: Listeners, mcp: McpSettings = McpSettings(), auth: AuthSettings? = null, basePath: BasePath = BasePath.ROOT,
    tabWidth: Int = DEFAULT_TAB_WIDTH, allowedHosts: List<String> = emptyList()
) {
    runServers(atlasServers(listeners) { atlasModule(index, mcp, auth, basePath, tabWidth, allowedHosts) })
}

private inline fun <reified E : Enum<E>> enumArgument(value: String, name: String): E =
    enumValues<E>().firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown $name value: $value")

/**
 * Headers on every answer: a browser takes each as the type it is sent with, tells other sites nothing of the page a
 * link was followed from, and runs only what [CONTENT_SECURITY_POLICY] allows.
 */
private val SecurityHeaders = createApplicationPlugin("SecurityHeaders") {
    onCall { call ->
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Referrer-Policy", "same-origin")
        call.response.header("Content-Security-Policy", CONTENT_SECURITY_POLICY)
    }
}

/**
 * What the pages may load: scripts, styles and requests of this server only, plus the inline scripts of the bundle's
 * pages by their hash; no plugin, no other `<base>`, and no frame of another site around a page. There is no
 * `form-action`: signing out posts a form that redirects to the identity provider.
 */
internal val CONTENT_SECURITY_POLICY: String by lazy {
    val hashes = inlineScripts().map { "'sha256-${Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()))}'" }
    listOf(
        "default-src 'self'",
        (listOf("script-src 'self'") + hashes).joinToString(" "),
        "style-src 'self'",
        "object-src 'none'",
        "base-uri 'self'",
        "frame-ancestors 'none'"
    ).joinToString("; ")
}

/** The text of each distinct inline script of the bundle's pages. */
internal fun inlineScripts(): Set<String> = (PAGE_NAMES + PROJECTS_PAGE).flatMapTo(LinkedHashSet()) { name ->
    val page = ServedProject::class.java.classLoader.getResource("web/$name.html")?.readText().orEmpty()
    INLINE_SCRIPT.findAll(page).map { it.groupValues[1] }
}

private val INLINE_SCRIPT = Regex("<script>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
