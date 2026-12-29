//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.api.project.ProjectSnapshot
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.extract.*
import com.felipebz.zpa.atlas.model.FileFacts
import com.felipebz.zpa.atlas.model.ParseStatus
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


private const val FACTS_CACHE_UNUSABLE = "the facts cache cannot be used"

/** The facts of a file whose place in the cache is all the plan reads: it never looks at them. */
private val EMPTY_FACTS = FileFacts("", "", 0, "", ParseStatus.OK, 0, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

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
    val walk: Set<String>,
    /** How many of the files taken from the cache failed extraction (their coverage says so). */
    val cachedFailures: Int,
    val report: IncrementalReport
) {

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

    companion object {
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

        /** The plan of a run whose facts cache is beside the index, each file going to [store] as it is read. */
        fun plan(
            options: IndexOptions, typeMembers: ObjectTypeMembers, current: List<IncrementalRule.Current>, store: StoredFacts,
            inputs: CompletableFuture<Map<String, String>>, catalog: CompletableFuture<Catalog>, phases: PhaseTimes? = null
        ): IncrementalRun {
            val cachePath = FactsCache.pathFor(options.output.toAbsolutePath())
            phases?.start(PhaseTimes.PLAN_CATALOG)
            val (snapshot, runCatalog, digests) = catalog.join().let { Triple(it.snapshot, it.catalog, it.digests) }
            phases?.start(PhaseTimes.PLAN_GLOBAL)
            val global = IncrementalRule.global(snapshot, runCatalog, typeMembers)
            phases?.start(PhaseTimes.PLAN_INPUTS)
            val runInputs = inputs.join()

            fun full(reason: String): IncrementalRun {
                phases?.start(PhaseTimes.PLAN_DECLARATIONS)
                return IncrementalRun(
                    cachePath, snapshot, runCatalog, runInputs, global, current, IncrementalRule.declarations(snapshot, current.map { it.path }), digests,
                    current.mapTo(HashSet()) { it.path }, 0,
                    IncrementalReport(current.size, current.size, 0, 0, 0, 0, reason)
                )
            }

            if (!Files.exists(cachePath)) return full("no facts cache yet (${cachePath.fileName})")
            val reading = Reading(cachePath, options, snapshot, options.dictionary.relations.associate { RelationResolver.dictionaryKey(it.relation) to it.relation })
            val present = current.mapTo(HashSet()) { it.path }
            val sortedNow = current.sortedBy { it.path }
            phases?.start(PhaseTimes.PLAN_WAIT)
            val scanned = scan(reading, store, present, runInputs, global)
            phases?.notes?.add("Facts cache read in ${scanned.millis} ms")
            scanned.refusal?.let { return full(it) }
            if (!scanned.filesRead) return full(FACTS_CACHE_UNUSABLE)
            val cacheInputs = scanned.inputs ?: return full(FACTS_CACHE_UNUSABLE)
            val cacheGlobal = scanned.global ?: return full(FACTS_CACHE_UNUSABLE)
            val light = scanned.light
            val missing = scanned.missing
            val cachedFailures = scanned.cachedFailures
            val byPath = light.associateBy { it.path }
            val changed = current.filter { byPath[it.path]?.sha256 != it.sha256 }.map { it.path }
            phases?.start(PhaseTimes.PLAN_DECLARATIONS)
            val rendered = IncrementalRule.declarations(snapshot, changed)
            val declarations = current.associate { it.path to (byPath[it.path]?.takeIf { old -> old.sha256 == it.sha256 }?.declarations ?: rendered[it.path].orEmpty()) }
            phases?.start(PhaseTimes.PLAN_RULE)
            val sourceSynonyms = snapshot.sourceSynonyms.map { DictionarySynonym(it.owner.exact(), it.name.exact(), it.targetOwner.map { o -> o.exact() }.orElse(""), it.targetName.exact(), "") }
            val cachedFiles = light.map { CachedFile(it.path, it.sha256, it.declarations, it.catalogDigest, it.reader, EMPTY_FACTS, it.relations) }
            val plan = IncrementalRule.plan(CacheContents(cacheInputs, cacheGlobal, cachedFiles), current, declarations, digests, global, options.dictionary.synonyms + sourceSynonyms)
            val kept = plan.walk.isEmpty() && cacheInputs.toList() == runInputs.toList() && cacheGlobal == global &&
                keeps(light, sortedNow, declarations, digests) && missing.isEmpty() && light.size == sortedNow.size
            missing.entries.firstOrNull { (path, keys) -> keys.isNotEmpty() && path in present && path !in plan.walk }?.let { (_, keys) ->
                return full("$FACTS_CACHE_UNUSABLE: neither the dictionary nor the sources have the relation ${keys.first()}")
            }
            return IncrementalRun(
                cachePath, snapshot, runCatalog, runInputs, global, current, declarations, digests, plan.walk, cachedFailures,
                IncrementalReport(current.size, plan.walk.size, plan.changed, plan.new, plan.affected, plan.removed, null, plan.everything, plan.touched,
                    plan.reread, kept)
            )
        }

        private class Scanned(
            val inputs: Map<String, String>?, val global: CacheGlobal?, val filesRead: Boolean, val millis: Long, val refusal: String?,
            val light: List<LightFile>, val missing: Map<String, List<String>>, val cachedFailures: Int
        )

        private class Reading(
            val cachePath: Path, val options: IndexOptions, val snapshot: ProjectSnapshot, val byKey: Map<String, ProjectExternalRelation>
        )

        /** Reads the cache's header and each file into [store], the files the sources no longer have aside. */
        private fun scan(
            reading: Reading, store: StoredFacts, present: Set<String>, runInputs: Map<String, String>, global: CacheGlobal
        ): Scanned {
            var refusal: String? = null
            var inputs: Map<String, String>? = null
            var cachedGlobal: CacheGlobal? = null
            val light = ArrayList<LightFile>()
            val missing = HashMap<String, List<String>>()
            var cachedFailures = 0
            val streamed = try {
                FactsCache.readStreaming(reading.cachePath, { cacheInputs, cacheGlobal ->
                    inputs = cacheInputs
                    cachedGlobal = cacheGlobal
                    val different = runInputs.keys.firstOrNull { cacheInputs[it] != runInputs[it] } ?: cacheInputs.keys.firstOrNull { it !in runInputs }
                    refusal = when {
                        different != null -> "the facts cache was written with another $different"
                        cacheGlobal.preparation != global.preparation -> "the preparation state or its failed files changed"
                        cacheGlobal.schemas != global.schemas -> "the schemas of the declared entities changed"
                        else -> null
                    }
                    refusal == null
                }) { file ->
                    val (facts, absent) = FactsCache.withRelations(file, reading.snapshot, reading.options.dictionary, reading.byKey)
                    // A file the sources no longer have is not part of the index run: only the rule needs to see it.
                    if (file.path in present) {
                        store.put(facts)
                        if (facts.coverage.any { it.kind == "EXTRACTION_FAILED" }) cachedFailures++
                        if (absent.isNotEmpty()) missing[file.path] = absent
                    }
                    light += LightFile(file.path, file.sha256, file.reader, file.catalogDigest, file.declarations, file.relations)
                }
            } catch (e: DamagedCacheException) {
                return Scanned(null, null, false, 0, "$FACTS_CACHE_UNUSABLE: ${e.message}", emptyList(), emptyMap(), 0)
            }
            return Scanned(inputs, cachedGlobal, streamed.filesRead, streamed.millis, refusal, light, missing, cachedFailures)
        }

        private class LightFile(
            val path: String, val sha256: String, val reader: String?, val catalogDigest: String,
            val declarations: List<CachedDeclaration>, val relations: List<RelationReference>
        )

        /**
         * Whether a run that walks no file would write [files] again as read: the same files in the same order, each with
         * the same checksum, reader, declarations and catalog digest, and its dictionary relations found again as written.
         */
        private fun keeps(
            files: List<LightFile>, sorted: List<IncrementalRule.Current>, declarations: Map<String, List<CachedDeclaration>>, digests: Map<String, String>
        ): Boolean = files.size == sorted.size && files.indices.all { i ->
            val file = files[i]
            val now = sorted[i]
            file.path == now.path && file.sha256 == now.sha256 && file.reader == now.reader &&
                file.catalogDigest == digests[now.path] && file.declarations === declarations[now.path]
        }

        /** What the facts depend on besides the sources, by the name a full run's reason gives it. */
        private fun inputsOf(options: IndexOptions): Map<String, String> = optionInputs(options) + (
            "dictionary (the Oracle options or what they read)" to try {
                fingerprint(options.dictionary)
            } catch (_: Exception) {
                // The metadata's fields could not be read: the whole dictionary, rendered, is slower but complete.
                sha256(Rendering().render(options.dictionary).replace(ACQUIRED_AT, ""))
            }
        )

        /** The [inputsOf] a run knows before its dictionary is loaded: the versions and the options. */
        internal fun optionInputs(options: IndexOptions): Map<String, String> = linkedMapOf(
            "atlas version" to Indexer.version("atlas"),
            "ZPA version" to Indexer.version("zpa"),
            "ZPA build" to ZPA_BUILD,
            "--compilation-schema" to options.compilationSchema.orEmpty(),
            "--schema-paths" to options.fileSchemas.paths.orEmpty(),
            "--encoding" to options.encoding,
            "--extensions" to options.extensions.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.sorted().joinToString(","),
            "conditional compilation (--database-version, --ccflags)" to Rendering().render(options.conditionalCompilation)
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
            // The routine names of STANDARD and DBMS_STANDARD the database gave; a dictionary without them keeps the checksum it had.
            (Rendering.field(metadata, "standardRoutines") as Set<*>?)?.let { names -> add("standard routines ${names.map { it.toString() }.sorted()}") }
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
