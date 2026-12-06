//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectSnapshot
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.extract.*
import com.felipebz.zpa.atlas.model.FileFacts
import com.felipebz.zpa.project.ProjectAnalysisContext
import com.felipebz.zpa.squid.AstScanner
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

/** What an incremental run did: the files it walked and why, or why it walked them all. */
data class IncrementalReport(
    val total: Int,
    val walked: Int,
    val changed: Int,
    val new: Int,
    val affected: Int,
    val removed: Int,
    /** Why the run is a full one; null for an incremental run. */
    val fullReason: String?,
    /** Why an incremental run walked every file, when a project-wide input changed. */
    val everything: String? = null,
    val touched: List<String> = emptyList(),
    /** The Forms modules walked again because the reader of their file is not the one that read them for the cache. */
    val reread: Int = 0,
    /** Whether the cache the run read is what it would write: it is then not written again. */
    val cacheKept: Boolean = false
) {
    fun line(): String = if (fullReason != null) "Full run: $fullReason; the facts cache is written for the next run" else buildString {
        append("Incremental run: walked $walked of $total files ($changed changed, $new new, $affected affected")
        if (reread > 0) append(", $reread read by another build of their module reader")
        append("), $removed removed")
        if (everything != null) append("; every file is affected: $everything")
        else if (touched.isNotEmpty()) append("; affected through ${touched.joinToString(", ")}")
        if (cacheKept) append("; the facts cache is kept as it was")
    }
}

/**
 * The facts cache of an index, being read on its own thread: started by [Indexer.readFactsCache] before the dictionary
 * is loaded, so that reading it overlaps that load.
 */
class PendingFactsCache internal constructor(internal val result: CompletableFuture<IncrementalRun.CacheRead>)

/**
 * An `index --incremental` run: it reads the facts cache beside the index, plans which files to walk with
 * [IncrementalRule], gives the cached facts of the others, and writes the cache for the next run when it would differ
 * from the one it read.
 */
internal class IncrementalRun private constructor(
    private val cachePath: Path,
    val snapshot: ProjectSnapshot,
    val catalog: DeclarationCatalog,
    private val inputs: Map<String, String>,
    private val global: CacheGlobal,
    private val current: List<IncrementalRule.Current>,
    private val declarations: Map<String, List<CachedDeclaration>>,
    private val digests: Map<String, String>,
    private val cached: Map<String, FileFacts>,
    val walk: Set<String>,
    val report: IncrementalReport
) {
    fun cachedFacts(path: String): FileFacts = cached.getValue(path)

    /**
     * Starts writing the cache of this run on another thread, [facts] being every file's, walked or not; null when the
     * cache the run read is the one it would write ([IncrementalReport.cacheKept]).
     */
    fun save(facts: FactsSource): CompletableFuture<Void>? = if (report.cacheKept) null else CompletableFuture.runAsync {
        val ordered = current.sortedBy { it.path }
        // One file's facts at a time: the cache is written while the writer reads the same store.
        val files = object : AbstractList<CachedFile>() {
            override val size: Int get() = ordered.size

            override fun get(index: Int): CachedFile {
                val source = ordered[index]
                return CachedFile(
                    source.path, source.sha256, declarations[source.path].orEmpty(), digests.getValue(source.path), source.reader,
                    facts.get(source.path), emptyList()
                )
            }
        }
        FactsCache.write(cachePath, CacheContents(inputs, global, files))
    }

    /** The cache as read, or why it cannot be used; and how long the reading took. */
    class CacheRead(val contents: CacheContents?, val reason: String?, val millis: Long)

    companion object {
        /** Starts reading the facts cache beside [index] on its own thread; [progress] is told when it starts and ends. */
        fun readCache(index: Path, progress: RunProgress? = null): PendingFactsCache {
            val step = progress?.beside("facts cache", "reading the facts cache of the last run, beside the next steps")
            return PendingFactsCache(onItsOwnThread("facts cache") { readCache(index) }.whenComplete { read, _ ->
                step?.end(if (read?.contents != null) "read" else "not used: ${read?.reason ?: "it cannot be read"}")
            })
        }

        private fun readCache(index: Path): CacheRead {
            val started = System.nanoTime()
            val cachePath = FactsCache.pathFor(index.toAbsolutePath())
            val (contents, reason) = when {
                !Files.exists(cachePath) -> null to "no facts cache yet (${cachePath.fileName})"
                else -> try {
                    FactsCache.read(cachePath) to null
                } catch (e: DamagedCacheException) {
                    null to "the facts cache cannot be used: ${e.message}"
                }
            }
            return CacheRead(contents, reason, (System.nanoTime() - started) / 1_000_000)
        }

        /** Starts computing what the facts depend on besides the sources, on its own thread: the dictionary's share is large. */
        fun inputs(options: IndexOptions, phases: PhaseTimes?): CompletableFuture<Map<String, String>> = onItsOwnThread("facts cache inputs") {
            val started = System.nanoTime()
            inputsOf(options).also { phases?.notes?.add("Facts cache inputs (versions, options, dictionary) computed on their own thread in ${(System.nanoTime() - started) / 1_000_000} ms") }
        }

        private fun <T> onItsOwnThread(name: String, task: () -> T): CompletableFuture<T> {
            val executor = Executors.newSingleThreadExecutor { Thread(it, name).apply { isDaemon = true } }
            return CompletableFuture.supplyAsync(task, executor).whenComplete { _, _ -> executor.shutdown() }
        }

        /** The run's own snapshot and catalog, and what the catalog gives each file. */
        class Catalog(val snapshot: ProjectSnapshot, val catalog: DeclarationCatalog, val digests: Map<String, String>)

        /**
         * Starts building the plan's snapshot and catalog of [context], and the catalog digests of [paths], on its own
         * thread: they need only the prepared declarations, so they overlap the object type members pass.
         */
        fun catalog(options: IndexOptions, context: ProjectAnalysisContext, paths: List<String>, phases: PhaseTimes?): CompletableFuture<Catalog> =
            onItsOwnThread("incremental catalog") {
                val started = System.nanoTime()
                val snapshot = context.createSnapshot()
                val catalog = DeclarationCatalog(snapshot, options.fileSchemas)
                val built = System.nanoTime()
                val digests = catalog.digests(paths)
                phases?.notes?.add("Plan snapshot and catalog built on their own thread in ${(built - started) / 1_000_000} ms, " +
                    "catalog digests in ${(System.nanoTime() - built) / 1_000_000} ms")
                Catalog(snapshot, catalog, digests)
            }

        /** The plan of a run whose cache [read] gives, the inputs being [inputs]'s and the catalog [catalog]'s. */
        fun plan(
            options: IndexOptions, typeMembers: ObjectTypeMembers, current: List<IncrementalRule.Current>, read: PendingFactsCache,
            inputs: CompletableFuture<Map<String, String>>, catalog: CompletableFuture<Catalog>, phases: PhaseTimes? = null
        ): IncrementalRun {
            val cachePath = FactsCache.pathFor(options.output.toAbsolutePath())
            phases?.start(PhaseTimes.PLAN_CATALOG)
            val (snapshot, runCatalog, digests) = catalog.join().let { Triple(it.snapshot, it.catalog, it.digests) }
            phases?.start(PhaseTimes.PLAN_GLOBAL)
            val global = IncrementalRule.global(snapshot, runCatalog, typeMembers)
            phases?.start(PhaseTimes.PLAN_INPUTS)
            val runInputs = inputs.join()
            phases?.start(PhaseTimes.PLAN_WAIT)
            val read = read.result.join()
            phases?.notes?.add("Facts cache read on its own thread in ${read.millis} ms")

            fun full(reason: String): IncrementalRun {
                phases?.start(PhaseTimes.PLAN_DECLARATIONS)
                return IncrementalRun(
                    cachePath, snapshot, runCatalog, runInputs, global, current, IncrementalRule.declarations(snapshot, current.map { it.path }), digests,
                    emptyMap(), current.mapTo(HashSet()) { it.path }, IncrementalReport(current.size, current.size, 0, 0, 0, 0, reason)
                )
            }

            val contents = read.contents ?: return full(read.reason!!)
            val stored = contents.inputs
            (runInputs.keys.firstOrNull { stored[it] != runInputs[it] } ?: stored.keys.firstOrNull { it !in runInputs })?.let {
                return full("the facts cache was written with another $it")
            }
            val byKey = options.dictionary.relations.associate { RelationResolver.dictionaryKey(it.relation) to it.relation }
            val withRelations = contents.files.associate { it.path to FactsCache.withRelations(it, snapshot, options.dictionary, byKey) }
            val cached = withRelations.mapValues { it.value.first }
            phases?.start(PhaseTimes.PLAN_DECLARATIONS)
            val cachedFiles = contents.files.associateBy { it.path }
            val changed = current.filter { cachedFiles[it.path]?.sha256 != it.sha256 }.map { it.path }
            val rendered = IncrementalRule.declarations(snapshot, changed)
            val declarations = current.associate { it.path to (cachedFiles[it.path]?.takeIf { old -> old.sha256 == it.sha256 }?.declarations ?: rendered[it.path].orEmpty()) }
            phases?.start(PhaseTimes.PLAN_RULE)
            // The synonyms of the sources close the rule as the dictionary's do: only their names are read.
            val sourceSynonyms = snapshot.sourceSynonyms.map { DictionarySynonym(it.owner.exact(), it.name.exact(), it.targetOwner.map { o -> o.exact() }.orElse(""), it.targetName.exact(), "") }
            val plan = IncrementalRule.plan(contents, current, declarations, digests, global, options.dictionary.synonyms + sourceSynonyms)
            val present = current.mapTo(HashSet()) { it.path }
            val kept = plan.walk.isEmpty() && contents.inputs.toList() == runInputs.toList() && contents.global == global &&
                keeps(contents.files, current, declarations, digests, withRelations)
            // A relation that is gone is touched by the rule, so the files that resolved it are walked again; one kept
            // would be a damaged cache.
            withRelations.entries.firstOrNull { (path, value) -> value.second.isNotEmpty() && path in present && path !in plan.walk }?.let { (_, value) ->
                return full("the facts cache cannot be used: neither the dictionary nor the sources have the relation ${value.second.first()}")
            }
            return IncrementalRun(
                cachePath, snapshot, runCatalog, runInputs, global, current, declarations, digests, cached, plan.walk,
                IncrementalReport(current.size, plan.walk.size, plan.changed, plan.new, plan.affected, plan.removed, null, plan.everything, plan.touched,
                    plan.reread, kept)
            )
        }

        /**
         * Whether a run that walks no file would write [files] again as read: the same files in the same order, each with
         * the same checksum, reader, declarations and catalog digest, and its dictionary relations found again as written.
         */
        private fun keeps(
            files: List<CachedFile>, current: List<IncrementalRule.Current>, declarations: Map<String, List<CachedDeclaration>>, digests: Map<String, String>,
            withRelations: Map<String, Pair<FileFacts, List<String>>>
        ): Boolean {
            val sorted = current.sortedBy { it.path }
            return files.size == sorted.size && files.indices.all { i ->
                val file = files[i]
                val now = sorted[i]
                val relations = withRelations.getValue(file.path).first.dictionaryRelations
                file.path == now.path && file.sha256 == now.sha256 && file.reader == now.reader && file.catalogDigest == digests[now.path] &&
                    file.declarations === declarations[now.path] && relations.size == file.relations.size &&
                    relations.indices.all { r ->
                        val reference = file.relations[r]
                        relations[r].schema.originalSpelling == reference.schema && relations[r].name.originalSpelling == reference.name &&
                            RelationResolver.dictionaryKey(relations[r]) == reference.key
                    }
            }
        }

        /** What the facts depend on besides the sources, by the name a full run's reason gives it. */
        private fun inputsOf(options: IndexOptions): Map<String, String> = linkedMapOf(
            "atlas version" to Indexer.version("atlas"),
            "ZPA version" to Indexer.version("zpa"),
            "ZPA build" to ZPA_BUILD,
            "--compilation-schema" to options.compilationSchema.orEmpty(),
            "--schema-paths" to options.fileSchemas.paths.orEmpty(),
            "--encoding" to options.encoding,
            "--extensions" to options.extensions.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.sorted().joinToString(","),
            "conditional compilation (--database-version, --ccflags)" to Rendering().render(options.conditionalCompilation),
            "dictionary (the Oracle options or what they read)" to try {
                fingerprint(options.dictionary)
            } catch (_: Exception) {
                // The metadata's fields could not be read: the whole dictionary, rendered, is slower but complete.
                sha256(Rendering().render(options.dictionary).replace(ACQUIRED_AT, ""))
            }
        )

        /**
         * A checksum of everything [dictionary] holds, its acquisition time aside: what it was built from (the metadata,
         * its relations, synonyms, schemas, object names, keys, `NOT NULL` columns and units' length semantics), not the maps it derives from them. Each part is rendered on
         * its own and fed to the checksum, so no text of the whole dictionary is ever built.
         */
        internal fun fingerprint(dictionary: AtlasDictionary): String {
            if (dictionary === AtlasDictionary.NONE) return "none"
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(text: String) {
                digest.update(text.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            val metadata = dictionary.metadata
            add(metadata.origin.orElse("").replace(ACQUIRED_AT, ""))
            // ZPA keeps the metadata's complete schemas and relations private; it has no other way to list them.
            add(Rendering().render(Rendering.field(metadata, "completeSchemas")))
            val relations = Rendering.field(metadata, "relations") as Map<*, *>
            add("relations ${relations.size}")
            relations.values.map { it as com.felipebz.zpa.api.project.ProjectExternalRelation }.sortedBy { RelationResolver.dictionaryKey(it) + "\u0000" + it.schema.originalSpelling + "." + it.name.originalSpelling }
                .forEach { relation ->
                    add("${relation.schema.originalSpelling}.${relation.name.originalSpelling} complete=${relation.isColumnsComplete} view=${relation.isView}")
                    add(Rendering().render(relation.rowObjectType))
                    relation.columns.forEach { add(Rendering().render(it)) }
                }
            // The objects and synonyms zpa reads names through, also private.
            for (field in listOf("objects", "synonyms")) {
                val entries = Rendering.field(metadata, field) as Map<*, *>
                add("$field ${entries.size}")
                entries.values.map { it.toString() }.sorted().forEach(::add)
            }
            add("public synonyms complete ${metadata.isPublicSynonymsComplete}")
            // The object types, with what each declares; a dictionary without them keeps the checksum it had.
            val objectTypes = Rendering.field(metadata, "objectTypes") as Map<*, *>
            if (objectTypes.isNotEmpty()) {
                add("object types ${objectTypes.size}")
                objectTypes.values.map { Rendering().render(it) }.sorted().forEach(::add)
            }
            // The subprograms, every overload; a dictionary without them keeps the checksum it had.
            val subprograms = Rendering.field(metadata, "subprograms") as Map<*, *>
            if (subprograms.isNotEmpty()) {
                add("subprograms ${subprograms.size}")
                subprograms.values.flatMap { it as List<*> }.map { Rendering().render(it) }.sorted().forEach(::add)
            }
            add("enumerable ${dictionary.enumerable}")
            dictionary.relations.map { RelationResolver.dictionaryKey(it.relation) + " " + it.kind }.sorted().forEach(::add)
            add("schemas ${dictionary.schemas.sorted()}")
            add("synonyms ${dictionary.synonyms.size}")
            dictionary.synonyms.map { it.toString() }.sorted().forEach(::add)
            for ((schema, objects) in dictionary.objects.toSortedMap()) {
                add("objects of $schema ${objects.size}")
                objects.entries.map { "${it.key} ${it.value}" }.sorted().forEach(::add)
            }
            add("keys ${dictionary.keys.size}")
            dictionary.keys.map { it.toString() }.sorted().forEach(::add)
            add("not null ${dictionary.notNull.size}")
            dictionary.notNull.entries.map { "${it.key.first}.${it.key.second} ${it.value.sorted()}" }.sorted().forEach(::add)
            add("sees every table ${dictionary.seesEveryTable}")
            add("length semantics ${dictionary.lengthSemantics.size}")
            dictionary.lengthSemantics.entries.map { "${it.key.owner}.${it.key.name} ${it.key.type} ${it.value}" }.sorted().forEach(::add)
            return HexFormat.of().formatHex(digest.digest())
        }

        /** The acquisition time in the dictionary's origin: it differs on every load of the same metadata. */
        private val ACQUIRED_AT = Regex(" at \\d{4}-\\d{2}-\\d{2}T[^ \"]*")

        /**
         * The checksum of the ZPA jar; a build run from class folders (the tests) relies on the version. The atlas's own
         * build is told by the cache's format ([FactsCache.FORMAT]).
         */
        private val ZPA_BUILD: String by lazy {
            val location = Path.of(AstScanner::class.java.protectionDomain.codeSource.location.toURI())
            if (Files.isRegularFile(location)) sha256(Files.readAllBytes(location)) else "classes"
        }
    }
}
