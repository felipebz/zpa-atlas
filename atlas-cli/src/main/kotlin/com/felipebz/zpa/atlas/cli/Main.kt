//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli

import com.beust.jcommander.IDefaultProvider
import com.beust.jcommander.JCommander
import com.beust.jcommander.ParameterException
import com.felipebz.zpa.api.project.ProjectSchemaPaths
import com.felipebz.zpa.atlas.cli.oracle.*
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.index.*
import com.felipebz.zpa.atlas.query.AtlasIndex
import com.felipebz.zpa.atlas.query.ModuleTexts
import com.felipebz.zpa.atlas.server.*
import com.felipebz.zpa.atlas.stats.Stats
import com.felipebz.zpa.squid.CcValue
import com.felipebz.zpa.squid.ConditionalCompilationSettings
import com.felipebz.zpa.squid.DatabaseVersion
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name

private fun index(args: IndexArguments, environment: (String) -> String?, given: Set<String>): Int {
    val phases = if (args.phaseTimes) PhaseTimes() else null
    val project = args.project.takeIf { it.isNotBlank() }?.let { ProjectFile.read(Path.of(it.trim())) }
    val taken = project?.let { args.take(it, given) }.orEmpty()
    // A message about a value of the file names the file and the key, not the option.
    fun about(option: String, message: String) = if (option in taken) "$option: $message" else message
    val checked = try {
        requireOptions(args)
        if (Files.isDirectory(Path.of(args.out))) throw CliValidationException("--out names a folder: ${args.out}; give the path of the index file to create")
        val sources = Path.of(args.sources)
        if (!Files.isDirectory(sources)) throw CliValidationException(about("--sources", "Sources folder does not exist or is not a directory: ${args.sources}"))
        if (args.threads < 1) throw CliValidationException("--threads must be at least 1")
        val encoding = try {
            SourceDecoding.validate(args.encoding.trim())
        } catch (e: IllegalArgumentException) {
            throw CliValidationException(about("--encoding", e.message ?: "Unknown encoding"))
        }
        val explicitVersion = args.databaseVersion.takeIf { it.isNotBlank() }?.let {
            validated("--database-version") { ConditionalCompilationSettings.parseVersion(it) }
        }
        val flags = validated("--ccflags") { ConditionalCompilationSettings.parseFlags(args.ccflags) }
        val settings = OracleSettings.from(args.oracle, ::about, passwordRequired = !args.oracleOffline, environment = environment)
        if (args.oracleOffline && settings == null) {
            throw CliValidationException("--oracle-offline requires the Oracle options the dictionary was kept with: --oracle-url, --oracle-user and --oracle-schemas or --oracle-relations")
        }
        val compilationSchema = OracleSettings.compilationSchema(args)
        val schemaPaths = args.schemaPaths.trim().also { validated("--schema-paths") { ProjectSchemaPaths.parse(sources, it) } }
        val lengthSemantics = args.nlsLengthSemantics.trim().uppercase().takeIf { it in LENGTH_SEMANTICS }
            ?: throw CliValidationException(about("--nls-length-semantics", "--nls-length-semantics must be BYTE or CHAR: ${args.nlsLengthSemantics}"))
        CheckedIndex(sources, encoding, explicitVersion, flags, settings, compilationSchema, schemaPaths, lengthSemantics)
    } catch (e: CliValidationException) {
        throw CliValidationException(project?.let { inFile(it, taken, e.message.orEmpty()) } ?: e.message.orEmpty())
    }
    val (sources, encoding) = checked
    // The readers' JARs stay open for the whole run, and are closed when it ends.
    RunProgress(System.err).use { progress ->
        moduleReaders().use { readers ->
            // Before the sources are read: what is wrong with the database fails the run at once. Offline, there is none.
            val database = checked.settings?.takeUnless { args.oracleOffline }?.let { settings ->
                val step = progress.start("dictionary", "connecting to the database at ${settings.endpoint} as ${settings.user}, " +
                    "with the password of ${settings.passwordVariable}")
                OracleMetadataLoader.connect(settings, applicationHome().resolve("drivers"), args.incremental).also { step.end("connected") }
            }
            // The kept file stands for the database: what is wrong with it fails the run at once too. The replay waits for the sources.
            val offline = checked.settings?.takeIf { args.oracleOffline }?.let { settings ->
                val step = progress.start("dictionary", "checking the kept dictionary")
                KeptDictionary.offline(settings, checked.compilationSchema, Path.of(args.out)).also { step.end("kept with these options") }
            }
            val options = IndexOptions(
                sources = sources,
                output = Path.of(args.out),
                extensions = args.extensions.split(',').map { it.trim() },
                compilationSchema = checked.compilationSchema,
                schemaPaths = checked.schemaPaths,
                threads = args.threads,
                encoding = encoding,
                conditionalCompilation = ConditionalCompilationSettings(checked.flags, checked.explicitVersion),
                nlsLengthSemantics = checked.lengthSemantics,
                readers = readers
            )
            val kept = KeptIndex(options).takeIf { args.incremental }
            if (endsUnchanged(kept, args, phases, progress, checked, database, offline)) return 0
            val indexer = Indexer(progress = progress)
            // The sources first, so that the build of their text index overlaps the dictionary load too.
            phases?.start(PhaseTimes.READING)
            indexer.readSources(sources, options.extensions, encoding, options.output, readers, keepText = args.incremental, threads = args.threads).use { read ->
                return index(Run(args, project, phases, progress, indexer, read, options, kept), checked, database, offline)
            }
        }
    }
}

/**
 * Whether the run can end before it reads the sources, as it would write the index that is already there ([KeptIndex]):
 * then it says so. When it cannot, its progress line says why. Without [kept], the run is not incremental.
 */
private fun endsUnchanged(
    kept: KeptIndex?, args: IndexArguments, phases: PhaseTimes?, progress: RunProgress, checked: CheckedIndex, database: OracleMetadataLoader.ConnectedDatabase?,
    offline: KeptDictionary.Offline?
): Boolean {
    if (kept == null) return false
    phases?.start(PhaseTimes.UNCHANGED)
    val step = progress.start("unchanged", "checking whether anything changed since the run that wrote ${args.out}")
    val dictionary: ((String) -> String?)? = when {
        offline != null -> { identity -> KeptDictionary.difference(identity, offline) }
        database != null -> { identity ->
            KeptDictionary.difference(identity, checked.settings!!, checked.compilationSchema, database, Path.of(args.out)) {
                phases?.notes?.add("Oracle dictionary: the database checked in $it ms")
            }
        }
        else -> null
    }
    val difference = kept.difference(dictionary)
    phases?.stop()
    if (difference != null) {
        step.end("the index is written again: $difference; checked")
        return false
    }
    step.end("nothing changed; checked")
    val same = when {
        offline != null -> ", the options and the kept dictionary are"
        database != null -> ", the options and the database are"
        else -> " and the options are"
    }
    System.err.println("Incremental run: the index is kept as it was: the ${kept.files} files$same the same as in the run that wrote it")
    phases?.let { System.err.print(it.report()) }
    return true
}

/** What [index] runs with, once the sources are read. */
private data class Run(
    val args: IndexArguments, val project: ProjectFile?, val phases: PhaseTimes?, val progress: RunProgress, val indexer: Indexer,
    val read: Indexer.ReadSources,
    /** The options as given, without what the dictionary brings. */
    val options: IndexOptions, val kept: KeptIndex?
)

private fun index(run: Run, checked: CheckedIndex, database: OracleMetadataLoader.ConnectedDatabase?, offline: KeptDictionary.Offline?): Int {
    val (args, project, phases, progress, indexer, read, options, kept) = run
    val (_, _, explicitVersion, flags, settings, compilationSchema) = checked
    var dictionaryIdentity: String? = if (settings == null) KeptIndex.NO_DICTIONARY else null
    val oracle = settings?.let {
        phases?.start(PhaseTimes.DICTIONARY_NAMES)
        val names = progress.start("dictionary", "finding the names the sources write")
        val writtenNames = SourceIdentifiers.scan(read, args.threads)
        names.end("${writtenNames.size} names found")
        phases?.start(PhaseTimes.DICTIONARY_METADATA)
        val schemas = (it.schemas + it.relations.map { relation -> relation.first }).distinct()
        val step = progress.start("dictionary", when {
            args.oracleOffline -> "loading the kept dictionary of ${schemas.joinToString()}, without the database"
            args.incremental -> "loading the dictionary of ${schemas.joinToString()} as ${it.user}, or the kept one when the database did not change"
            else -> "loading the dictionary of ${schemas.joinToString()} as ${it.user}"
        })
        var loadedNote = "loaded"
        val loaded = DictionaryLog.lines(step).use { _ ->
            if (args.oracleOffline) {
                KeptDictionary.loadOffline(offline!!, writtenNames).also { outcome ->
                    phases?.notes?.add(outcome.note)
                    loadedNote = outcome.note
                    dictionaryIdentity = outcome.identity
                }.loaded
            } else if (args.incremental) {
                KeptDictionary.load(it, compilationSchema, database!!, writtenNames, Path.of(args.out)).also { outcome ->
                    phases?.notes?.add(outcome.note)
                    dictionaryIdentity = outcome.identity
                }.loaded
            } else {
                OracleMetadataLoader.load(it, compilationSchema, database!!, writtenNames)
            }
        }
        step.end(loadedNote)
        it to loaded
    }
    val dictionary = oracle?.let { (oracleSettings, loaded) ->
        val schemas = oracleSettings.schemas.toSet() + oracleSettings.relations.map { relation -> relation.first }
        AtlasDictionary.lookupOnly(loaded.result.metadata, schemas, loaded.synonyms, loaded.objects, loaded.keys, loaded.notNull, loaded.seesEveryTable,
            loaded.lengthSemantics)
    }
        ?: AtlasDictionary.NONE
    phases?.stop()
    progress.finish()
    val (conditionalCompilation, databaseVersionOrigin) = conditionalCompilation(explicitVersion, flags, oracle)
    if (conditionalCompilation.isActive) System.err.println(ConditionalCompilationText.describe(conditionalCompilation, databaseVersionOrigin))
    val summary = indexer.index(
        options.copy(dictionary = dictionary, conditionalCompilation = conditionalCompilation, databaseVersionOrigin = databaseVersionOrigin),
        phases,
        args.incremental,
        read
    )
    kept?.let {
        phases?.start(PhaseTimes.RECORDING)
        it.record(read, summary, dictionaryIdentity)
        phases?.stop()
    }
    val indexed = if (project == null) "Indexed" else "Indexed project ${project.name}:"
    System.err.println("$indexed ${summary.files} files into ${args.out}: scan ${summary.parseMillis} ms, write ${summary.writeMillis} ms, total ${summary.totalMillis} ms")
    if (summary.failedFiles > 0) System.err.println("${summary.failedFiles} file(s) failed extraction and were indexed as FAILED (see stats)")
    if (summary.outsideRoot.isNotEmpty()) {
        val shown = summary.outsideRoot.take(OUTSIDE_SHOWN).joinToString(", ") + if (summary.outsideRoot.size > OUTSIDE_SHOWN) ", …" else ""
        System.err.println("Warning: ${summary.outsideRoot.size} file(s) left out: symbolic links that lead outside the sources folder ($shown)")
    }
    summary.incremental?.let { System.err.println(it.line()) }
    phases?.let { System.err.print(it.report()) }
    return 0
}

/** How many of the files left out the warning names. */
private const val OUTSIDE_SHOWN = 10

private data class CheckedIndex(
    val sources: Path,
    val encoding: String,
    val explicitVersion: DatabaseVersion?,
    val flags: Map<String, CcValue>,
    val settings: OracleSettings?,
    val compilationSchema: String?,
    val schemaPaths: String,
    val lengthSemantics: String
)

/** The values of `--nls-length-semantics`. */
private val LENGTH_SEMANTICS = setOf("BYTE", "CHAR")

/**
 * Sets the options [project] gives a key for, but those [given] on the command line, which win: the options taken
 * from the file, each with its key.
 */
private fun IndexArguments.take(project: ProjectFile, given: Set<String>): Map<String, String> {
    val taken = LinkedHashMap<String, String>()
    for ((key, option) in ProjectFile.KEYS) {
        val value = project[key] ?: continue
        if (option in given) continue
        when (option) {
            "--sources" -> sources = value
            "--out" -> out = value
            "--extensions" -> extensions = value
            "--encoding" -> encoding = value
            "--compilation-schema" -> compilationSchema = value
            "--schema-paths" -> schemaPaths = value
            "--database-version" -> databaseVersion = value
            "--ccflags" -> ccflags = value
            "--nls-length-semantics" -> nlsLengthSemantics = value
            "--oracle-url" -> oracle.oracleUrl = value
            "--oracle-user" -> oracle.oracleUser = value
            "--oracle-password-env" -> oracle.oraclePasswordEnv = value
            "--oracle-schemas" -> oracle.oracleSchemas = value
            "--oracle-relations" -> oracle.oracleRelations = value
            else -> error("No option field for $option")
        }
        taken[option] = key
    }
    return taken
}

private val OPTION_NAME = Regex("--[a-z][a-z-]*")

private val KEY_OF_OPTION = ProjectFile.KEYS.entries.associate { (key, option) -> option to key }

/**
 * [message] after the file, with every option named as its key, when it names an option [taken] from [project];
 * unchanged otherwise, as it is about an option of the command line.
 */
private fun inFile(project: ProjectFile, taken: Map<String, String>, message: String): String {
    if (OPTION_NAME.findAll(message).none { it.value in taken }) return message
    return "${project.file}: " + OPTION_NAME.replace(message) { match -> KEY_OF_OPTION[match.value] ?: match.value }
}

/** The result of [parse], or a [CliValidationException] naming [option] with the parser's message. */
private fun <T> validated(option: String, parse: () -> T): T = try {
    parse()
} catch (e: IllegalArgumentException) {
    throw CliValidationException("$option: ${e.message}")
}

/**
 * The conditional compilation settings of a run and the origin of their database version. An explicit
 * `--database-version` wins over the version of the [oracle] database, with a warning when they differ; without one,
 * the database's version is used, with a warning when it only comes from the JDBC driver. Neither gives no version.
 */
private fun conditionalCompilation(
    explicitVersion: DatabaseVersion?,
    flags: Map<String, CcValue>,
    oracle: Pair<OracleSettings, LoadedMetadata>?
): Pair<ConditionalCompilationSettings, DatabaseVersionOrigin?> {
    val origin = explicitVersion?.let { DatabaseVersionOrigin.OPTION }
    val (settings, loaded) = oracle ?: return ConditionalCompilationSettings(flags, explicitVersion) to origin
    val detected = loaded.databaseVersion
    val detectedText = ConditionalCompilationText.version(detected.version)
    if (explicitVersion != null) {
        if (detected.version != explicitVersion) {
            val explicitText = ConditionalCompilationText.version(explicitVersion)
            val source = if (detected.origin == DatabaseVersionOrigin.JDBC) "the JDBC driver" else "DBMS_DB_VERSION"
            System.err.println("Warning: --database-version $explicitText differs from the version of the database, $detectedText (from $source); using $explicitText")
        }
        return ConditionalCompilationSettings(flags, explicitVersion) to origin
    }
    detected.failure?.let { failure ->
        System.err.println("Warning: DBMS_DB_VERSION could not be read (${OracleMetadataLoader.redact(failure.message, settings)}); using the JDBC " +
            "driver's database version $detectedText. The JDBC minor version can differ from DBMS_DB_VERSION.RELEASE (on 23ai and later " +
            "it is the release update, e.g. 23.26 against 23.0): set --database-version if it does")
    }
    return ConditionalCompilationSettings(flags, detected.version) to detected.origin
}

/** What `serve` starts, once its options are checked. */
internal class ServeLaunch(
    /** The index of `--db`; null with `--projects`. */
    val database: Path?,
    val sources: Path?,
    val host: String,
    val port: Int,
    val mcp: McpSettings,
    val auth: AuthSettings?,
    val basePath: BasePath,
    /** The projects of `--projects`; empty with `--db`. */
    val projects: List<ServedProject> = emptyList(),
    /** The project an MCP call without `project` reads; null without `--default-project`. */
    val defaultProject: String? = null,
    /** How wide the page of `--db` shows a tab; each project has its own. */
    val tabWidth: Int = DEFAULT_TAB_WIDTH,
    /** What rebuilds the text of a Forms module of `--db`; each project has its own. */
    val moduleTexts: ModuleTexts? = null,
    /** The metrics and the port of their listener; null without `--metrics-port`. */
    val metrics: MetricsEndpoint? = null,
    /** The host names of `--allowed-host`, accepted besides the local ones and the public URL's. */
    val allowedHosts: List<String> = emptyList()
)

private fun launch(serve: ServeLaunch) {
    if (serve.projects.isNotEmpty()) {
        serveProjects(serve.projects, Listeners(serve.host, serve.port, serve.metrics), serve.mcp, serve.auth, serve.basePath, serve.defaultProject, serve.allowedHosts)
    } else {
        val observer = serve.metrics?.metrics?.index(AtlasMetrics.DEFAULT_PROJECT)
        val index = AtlasIndex(serve.database!!, serve.sources, colorer = ZpaCodeColorer, moduleTexts = serve.moduleTexts, observer = observer)
        com.felipebz.zpa.atlas.server.serve(index, Listeners(serve.host, serve.port, serve.metrics), serve.mcp, serve.auth, serve.basePath, serve.tabWidth, serve.allowedHosts)
    }
}

private fun serve(args: ServeArguments, environment: (String) -> String?, launch: (ServeLaunch) -> Unit, given: Set<String>): Int {
    if (args.projects.isNotBlank()) return serveProjects(args, environment, launch, given)
    if ("--default-project" in given) throw CliValidationException("--default-project needs --projects: with --db there is one index")
    if (args.defaultProject.isNotBlank()) System.err.println("Ignoring ${environmentName("--default-project")}: it applies only with --projects")
    if (args.db.isBlank()) throw CliValidationException("The option is required: --db (or ${environmentName("--db")})")
    val database = Path.of(args.db)
    if (!Files.isRegularFile(database)) throw CliValidationException("Index file does not exist: ${args.db}")
    if (args.port !in 1..65535) throw CliValidationException("--port must be between 1 and 65535")
    val metrics = metricsEndpoint(args)
    val tabWidth = tabWidth(args)
    val sources = servedSources(args)
    val allowedHosts = allowedHosts(args)
    val basePath = basePath(args)
    val auth = authSettings(args, environment, basePath)
    val address = "http://${args.host}:${args.port}"
    System.err.println("Serving ${args.db} on $address${basePath.of("/")} (sources: ${sources ?: "not available"})")
    System.err.println("MCP at $address${basePath.of("/mcp")}")
    printHosts(args, allowedHosts, auth)
    if (auth != null) printAuthentication(auth, "/mcp and /api")
    metrics?.let { printMetrics(args, it) }
    if (sources == null) printSourcesHint(database)
    // The server rebuilds module texts for as long as it runs: launch returns when it stops.
    moduleReaders().use { readers ->
        launch(ServeLaunch(database, sources, args.host, args.port, McpSettings(), auth, basePath, tabWidth = tabWidth,
            moduleTexts = ReaderModuleTexts(readers), metrics = metrics, allowedHosts = allowedHosts))
    }
    return 0
}

/**
 * `serve --projects`: every project file of the folder, each served with its index and sources. `--db` and `--sources`
 * beside it on the command line are refused; from the environment (the container image sets them) they are ignored.
 */
private fun serveProjects(args: ServeArguments, environment: (String) -> String?, launch: (ServeLaunch) -> Unit, given: Set<String>): Int {
    for (option in listOf("--db", "--sources")) {
        if (option in given) throw CliValidationException("$option and --projects both say what to serve: give --projects alone, as each project file names its index and sources")
    }
    if (args.port !in 1..65535) throw CliValidationException("--port must be between 1 and 65535")
    val metrics = metricsEndpoint(args)
    val tabWidth = tabWidth(args)
    val allowedHosts = allowedHosts(args)
    val basePath = basePath(args)
    val auth = authSettings(args, environment, basePath)
    val folder = ProjectFolder.read(Path.of(args.projects.trim()))
    // The servers rebuild module texts for as long as they run: launch returns when they stop.
    moduleReaders().use { readers ->
        val moduleTexts = ReaderModuleTexts(readers)
        val projects = folder.projects.map { project ->
            val sources = Path.of(project["sources"]!!)
            ServedProject(
                project.name, Path.of(project["index"]!!), sources.takeIf { Files.isDirectory(it) }, project.title, project.description, ZpaCodeColorer,
                project.tabWidth ?: tabWidth, moduleTexts, metrics?.metrics?.index(project.name)
            )
        }
        val defaultProject = defaultProject(args, projects)
        val ignored = listOf("--db", "--sources").map(::environmentName).filter { !environment(it).isNullOrBlank() }
        if (ignored.isNotEmpty()) System.err.println("Ignoring ${ignored.joinToString(" and ")}: --projects says what to serve")
        val address = "http://${args.host}:${args.port}"
        System.err.println("Serving ${projects.size} project${if (projects.size == 1) "" else "s"} of ${folder.folder} on $address${basePath.of("/")}")
        val warnings = folder.warnings + printProjects(projects, folder, address, basePath)
        System.err.println("MCP at $address${basePath.of("/mcp")}: " +
            "every project, picked by the tools' project argument" + when {
                defaultProject != null -> "; without it, the default project $defaultProject"
                projects.size == 1 -> " (optional with one project)"
                else -> ""
            })
        printHosts(args, allowedHosts, auth)
        if (auth != null) printAuthentication(auth, "/mcp, /api and every project's API")
        metrics?.let { printMetrics(args, it) }
        warnings.forEach { System.err.println(if (it.startsWith("Warning: ")) it else "Warning: $it") }
        launch(ServeLaunch(null, null, args.host, args.port, McpSettings(), auth, basePath, projects, defaultProject, metrics = metrics,
            allowedHosts = allowedHosts))
    }
    return 0
}

/** The metrics of `--metrics-port`, or null without it; a port out of range, or the server's own, is an error. */
private fun metricsEndpoint(args: ServeArguments): MetricsEndpoint? {
    val port = args.metricsPort ?: return null
    if (port !in 1..65535) throw CliValidationException("--metrics-port must be between 1 and 65535")
    if (port == args.port) throw CliValidationException("--metrics-port must differ from --port: the metrics have a listener of their own")
    return MetricsEndpoint(AtlasMetrics(), port)
}

private fun printMetrics(args: ServeArguments, metrics: MetricsEndpoint) =
    System.err.println("Metrics at http://${args.host}:${metrics.port}/metrics, without authentication: do not publish that port")

/** `--default-project`, or null without it; a name that is not one of [projects] is an error. */
private fun defaultProject(args: ServeArguments, projects: List<ServedProject>): String? {
    val defaultProject = args.defaultProject.trim().ifEmpty { null }
    if (defaultProject != null && projects.none { it.name == defaultProject }) {
        throw CliValidationException("The default project $defaultProject is not one of the projects: ${projects.joinToString(", ") { it.name }}")
    }
    return defaultProject
}

/**
 * Prints the line of each of [projects], served from the files of [folder] at [address], and returns their warnings:
 * a project not indexed yet, a project whose sources folder does not exist here.
 */
private fun printProjects(projects: List<ServedProject>, folder: ProjectFolder, address: String, basePath: BasePath): List<String> {
    val warnings = ArrayList<String>()
    for ((served, file) in projects.zip(folder.projects)) {
        val summary = served.summary(withReason = true)
        val state = when (summary.state) {
            ProjectState.READY -> "indexed ${summary.finishedAt}, ${summary.files} files"
            ProjectState.NOT_INDEXED -> "not indexed yet"
            ProjectState.UNAVAILABLE -> "unavailable: ${summary.error}"
        }
        System.err.println("Project ${served.name} at $address${basePath.of("/p/${served.name}/")}: index ${served.indexFile}, sources ${served.sources ?: "not available"}; $state")
        if (summary.state == ProjectState.NOT_INDEXED) {
            warnings += "Warning: project ${served.name} is not indexed yet: its index ${served.indexFile} does not exist; its API answers 503 until " +
                "`zpa-atlas index --project ${file.file}` writes it"
        }
        if (served.sources == null) warnings += "Warning: project ${served.name}: sources folder ${file["sources"]} does not exist here; it is served without sources"
    }
    return warnings
}

/**
 * `--sources`, which must exist, or null without it. The folder recorded in the index is not taken: whoever wrote the
 * index would choose which files the server reads.
 */
private fun servedSources(args: ServeArguments): Path? = args.sources.takeIf { it.isNotBlank() }?.let { sources ->
    Path.of(sources).also { if (!Files.isDirectory(it)) throw CliValidationException("Sources folder does not exist: $sources") }
}

/** Says that the page shows no code without `--sources`, naming the folder [database] was indexed from when it opens. */
private fun printSourcesHint(database: Path) {
    val recorded = runCatching { AtlasIndex(database, null).run().result.sourcesRoot }.getOrNull()
    System.err.println("Served without sources: the page shows no code. Pass --sources with the folder the index was made from" +
        (recorded?.let { " (it was made from $it)" } ?: ""))
}

/** `--allowed-host`, trimmed and without repeats; a value with a scheme or port is an error. */
private fun allowedHosts(args: ServeArguments): List<String> {
    val hosts = args.allowedHosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (hosts.any { it.any { c -> c in "/@?#:" && !(it.startsWith("[") && it.endsWith("]")) } }) {
        throw CliValidationException("--allowed-host takes host names or addresses, without scheme or port")
    }
    return hosts
}

/** `--base-path`, the prefix of every path of the server. */
private fun basePath(args: ServeArguments): BasePath = try {
    BasePath.parse(args.basePath.trim())
} catch (e: IllegalArgumentException) {
    throw CliValidationException(e.message ?: "Invalid base path")
}

/**
 * Prints the `Host` names the server accepts, with a warning when it listens beyond this machine and accepts only the
 * local names.
 */
private fun printHosts(args: ServeArguments, allowedHosts: List<String>, auth: AuthSettings?) {
    System.err.println("Accepting Host ${acceptedHosts(allowedHosts, auth).joinToString(", ")}")
    if (args.host !in LOCAL_HOSTS && allowedHosts.isEmpty() && auth == null) {
        System.err.println("Warning: the server accepts only local host names; clients on other machines need --allowed-host with the name they use")
    }
}

/** Prints the startup lines of [auth]: what needs a token (the [paths]), the metadata and the page's sign-in client. */
private fun printAuthentication(auth: AuthSettings, paths: String) {
    System.err.println("Authentication: $paths need an access token of ${auth.issuer}, for audience ${auth.expectedAudience}" +
        (auth.scope?.let { " and scope $it" } ?: ""))
    System.err.println("Protected resource metadata: ${auth.metadataUrl}")
    auth.page?.let {
        System.err.println("Page sign-in: client ${it.clientId} (${if (it.clientSecret == null) "public" else "confidential"}), redirect URI ${auth.base}/auth/callback")
    }
}

/** The authentication [args] ask for, or null without `--oidc-issuer`; the other options without it are an error. */
private fun authSettings(args: ServeArguments, environment: (String) -> String?, basePath: BasePath): AuthSettings? {
    if (args.oidcIssuer.isBlank()) {
        val orphan = listOf(
            "--public-url" to args.publicUrl, "--oidc-audience" to args.oidcAudience, "--oidc-scope" to args.oidcScope,
            "--oidc-client-id" to args.oidcClientId, "--oidc-client-secret-env" to args.oidcClientSecretEnv
        ).firstOrNull { it.second.isNotBlank() }
        if (orphan != null) throw CliValidationException("${orphan.first} needs --oidc-issuer")
        return null
    }
    if (args.publicUrl.isBlank()) throw CliValidationException("--oidc-issuer needs --public-url, the server's address as clients reach it")
    val secretEnv = args.oidcClientSecretEnv.trim()
    if (secretEnv.isNotEmpty() && args.oidcClientId.isBlank()) throw CliValidationException("--oidc-client-secret-env needs --oidc-client-id")
    // A variable named on purpose must be set; the default one is optional, and without it the client is public.
    val secret = if (secretEnv.isNotEmpty()) {
        environment(secretEnv)?.takeIf(String::isNotEmpty) ?: throw CliValidationException("The environment variable $secretEnv, named by --oidc-client-secret-env, is not set")
    } else {
        environment(DEFAULT_CLIENT_SECRET_ENV)?.takeIf { it.isNotEmpty() && args.oidcClientId.isNotBlank() }
    }
    return try {
        val page = args.oidcClientId.trim().takeIf { it.isNotEmpty() }?.let { PageClient(it, secret) }
        AuthSettings(args.oidcIssuer.trim(), args.publicUrl.trim(), args.oidcAudience.trim().ifEmpty { null }, args.oidcScope.trim().ifEmpty { null }, page, basePath)
    } catch (e: IllegalArgumentException) {
        throw CliValidationException(e.message ?: "Invalid authentication options")
    }
}

private fun stats(args: StatsArguments): Int {
    if (args.database.size != 1) throw CliValidationException("stats takes exactly one index file")
    val database = Path.of(args.database.single())
    if (!Files.isRegularFile(database)) throw CliValidationException("Index file does not exist: $database")
    AtlasIndex(database, null).run() // refuses an index of another schema version
    print(Stats.report(database))
    return 0
}

fun applicationHome(): Path {
    val codePath = Path.of(Indexer::class.java.protectionDomain.codeSource.location.toURI())
    return if (codePath.extension == "jar" && codePath.parent.name == "lib") codePath.parent.parent.toAbsolutePath() else Path.of(".")
}

/** The variable `serve` reads the page client's secret from when `--oidc-client-secret-env` names none. */
internal const val DEFAULT_CLIENT_SECRET_ENV = "ZPA_ATLAS_OIDC_CLIENT_SECRET"

/** `--tab-width`: 2, 4 or 8, and 8 when it is not given. */
private fun tabWidth(args: ServeArguments): Int {
    val text = args.tabWidth.trim()
    if (text.isEmpty()) return DEFAULT_TAB_WIDTH
    return text.toIntOrNull()?.takeIf { it in TAB_WIDTHS }
        ?: throw CliValidationException("--tab-width is 2, 4 or 8, the spaces a tab shows as; it is '$text'")
}

/** The environment variable an option of `serve` can come from: `--oidc-issuer` is `ZPA_ATLAS_OIDC_ISSUER`. */
internal fun environmentName(option: String) = "ZPA_ATLAS_" + option.removePrefix("--").uppercase().replace('-', '_')

/** The names of the options of `serve`, the only ones the environment gives. */
internal val SERVE_OPTIONS: Set<String> = ServeArguments::class.java.declaredFields
    .mapNotNull { it.getAnnotation(com.beust.jcommander.Parameter::class.java) }.flatMap { it.names.toList() }.toSet()

/** The values [environment] gives the options of `serve`: none for other options, and none for a blank variable. */
private fun serveEnvironment(environment: (String) -> String?) = IDefaultProvider { option ->
    if (option in SERVE_OPTIONS) environment(environmentName(option))?.takeIf { it.isNotBlank() } else null
}

fun execute(args: Array<String>, environment: (String) -> String? = System::getenv): Int = execute(args, environment, ::launch)

internal fun execute(args: Array<String>, environment: (String) -> String?, launch: (ServeLaunch) -> Unit): Int {
    val main = MainArguments()
    val indexArguments = IndexArguments()
    val statsArguments = StatsArguments()
    val serveArguments = ServeArguments()
    val commander = JCommander.newBuilder()
        .addObject(main)
        .addCommand(indexArguments)
        .addCommand(statsArguments)
        .addCommand(serveArguments)
        .programName("zpa-atlas")
        .apply {
            // JCommander does not tell the provider which command it parses, and with a provider it no longer enforces
            // `required` on options that have an initial value: only `serve` gets one, so the variables of a server
            // never change what `index` indexes.
            if (args.firstOrNull { !it.startsWith("-") } == "serve") defaultProvider(serveEnvironment(environment))
        }
        .build()
    return try {
        commander.parse(*args)
        if (main.help || commander.parsedCommand == null) {
            val usage = StringBuilder()
            commander.usage(usage)
            println(usage)
            return if (main.help) 0 else 2
        }
        when (commander.parsedCommand) {
            "index" -> index(indexArguments, environment, commander.commands.getValue("index").parameters.filter { it.isAssigned }.map { it.longestName }.toSet())
            "serve" -> serve(serveArguments, environment, launch, commander.commands.getValue("serve").parameters.filter { it.isAssigned }.map { it.longestName }.toSet())
            else -> stats(statsArguments)
        }
    } catch (exception: ParameterException) {
        System.err.println(exception.message)
        val usage = StringBuilder()
        commander.usage(usage)
        System.err.println(usage)
        2
    } catch (exception: com.felipebz.zpa.atlas.query.SchemaMismatchException) {
        System.err.println(exception.message)
        2
    } catch (exception: CliValidationException) {
        System.err.println(exception.message)
        2
    } catch (exception: AuthDiscoveryException) {
        System.err.println(exception.message)
        3
    } catch (exception: CliExecutionException) {
        System.err.println(exception.message)
        3
    } catch (exception: Exception) {
        System.err.println("Execution failed: ${exception.message}")
        exception.printStackTrace(System.err)
        3
    }
}

fun main(args: Array<String>) {
    val exitCode = execute(args)
    if (exitCode != 0) {
        kotlin.system.exitProcess(exitCode)
    }
}
