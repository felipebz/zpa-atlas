//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectSnapshot
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.extract.*
import com.felipebz.zpa.project.ProjectAnalysisContext
import com.felipebz.zpa.squid.AstScanner
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.SQLException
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
    val cacheKept: Boolean = false,
    /** Why the cache could not be updated. */
    val cacheFailure: String? = null
) {
    fun line(): String = if (fullReason != null) "Full run: $fullReason; the facts cache is written for the next run" else buildString {
        append("Incremental run: walked $walked of $total files ($changed changed, $new new, $affected affected")
        if (reread > 0) append(", $reread read by another build of their module reader")
        append("), $removed removed")
        if (everything != null) append("; every file is affected: $everything")
        else if (touched.isNotEmpty()) append("; affected through ${touched.joinToString(", ")}")
        if (cacheKept) append("; the facts cache is kept as it was")
        if (cacheFailure != null) append("; the facts cache could not be updated: $cacheFailure")
    }
}

/** What a full run says when there is a cache it cannot read. */
internal const val FACTS_CACHE_UNUSABLE = "the facts cache cannot be used"

/**
 * An `index --incremental` run: it reads the facts cache beside the index, plans which files to walk with
 * [IncrementalRule], gives the cached facts of the others, and writes in the cache what differs for the next run. It has
 * the cache open until it is closed.
 */
internal class IncrementalRun private constructor(
    private val cachePath: Path,
    /** The cache the run takes the facts of the other files from; null for a full run. */
    private val cache: FactsCache?,
    val snapshot: ProjectSnapshot,
    val catalog: DeclarationCatalog,
    private val header: CacheHeader,
    private val current: Map<String, IncrementalRule.Current>,
    /** The declarations of the files to walk. */
    private val declarations: Map<String, List<CachedDeclaration>>,
    private val digests: Map<String, String>,
    val walk: Set<String>,
    /** The files of the cache the sources no longer have. */
    private val removed: List<String>,
    /** How many of the files taken from the cache failed extraction (their coverage says so). */
    val cachedFailures: Int,
    report: IncrementalReport
) : AutoCloseable {
    var report = report
        private set

    /**
     * Starts writing a whole cache on another thread, [facts] being every file's; null when the one the run read is
     * updated instead, once the index is written ([update]).
     */
    fun save(facts: StoredFacts): CompletableFuture<Void>? {
        if (cache != null) return null
        return CompletableFuture.runAsync { FactsCache.write(cachePath, header, facts.written.asSequence().map { entry(facts, it) }) }
    }

    /** Writes what [facts] has other than the cache the run read, which stays as it is without any. */
    fun update(facts: StoredFacts) {
        val before = cache?.header ?: return
        val written = facts.written
        val sameHeader = before.inputs.toList() == header.inputs.toList() && before.global == header.global &&
            before.outlinedBy == header.outlinedBy && before.placedBy == header.placedBy
        if (written.isEmpty() && removed.isEmpty() && sameHeader) {
            report = report.copy(cacheKept = true)
            return
        }
        try {
            cache.update(header, removed, written.asSequence().map { entry(facts, it) })
        } catch (e: SQLException) {
            // The transaction left the cache as it was, sound unless it is damaged: that would fail every run after this one.
            cache.close()
            if (e is SQLiteException && e.resultCode.code and PRIMARY_CODE == SQLiteErrorCode.SQLITE_CORRUPT.code) FactsCache.delete(cachePath)
            report = report.copy(cacheFailure = e.message)
        }
    }

    private fun entry(facts: StoredFacts, path: String): CacheEntry = facts.entry(path) { file ->
        val source = current.getValue(path)
        FilePlan(
            path, source.sha256, declarations[path].orEmpty(), digests.getValue(path), source.reader, file.relations.map(RelationReference::of), file.synonyms,
            file.checksum, file.failed
        )
    }

    override fun close() {
        cache?.close()
    }

    companion object {
        /** The part of an SQLite error code that tells the kind of error. */
        private const val PRIMARY_CODE = 0xFF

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

        /** What the plan needs that is computed beside the steps before it. */
        class Started(val inputs: CompletableFuture<Map<String, String>>, val catalog: CompletableFuture<Catalog>)

        /**
         * The plan of a run whose facts cache is beside the index: [store] has the facts of the files it does not walk come
         * from there. With [refused], the cache cannot be used, and that is why.
         */
        fun plan(
            options: IndexOptions, typeMembers: ObjectTypeMembers, current: List<IncrementalRule.Current>, store: StoredFacts,
            started: Started, refused: String?, phases: PhaseTimes? = null
        ): IncrementalRun {
            val cachePath = FactsCache.pathFor(options.output.toAbsolutePath())
            phases?.start(PhaseTimes.PLAN_CATALOG)
            val (snapshot, runCatalog, digests) = started.catalog.join().let { Triple(it.snapshot, it.catalog, it.digests) }
            phases?.start(PhaseTimes.PLAN_GLOBAL)
            val global = IncrementalRule.global(snapshot, runCatalog, typeMembers)
            phases?.start(PhaseTimes.PLAN_INPUTS)
            val build = KeptIndex.BUILD ?: "not known, run at ${System.nanoTime()}"
            val header = CacheHeader(started.inputs.join(), global, build, "$build ${options.nlsLengthSemantics}")
            val byPath = current.associateBy { it.path }

            fun full(reason: String): IncrementalRun {
                phases?.start(PhaseTimes.PLAN_DECLARATIONS)
                return IncrementalRun(
                    cachePath, null, snapshot, runCatalog, header, byPath, IncrementalRule.declarations(snapshot, byPath.keys), digests, byPath.keys,
                    emptyList(), 0, IncrementalReport(current.size, current.size, 0, 0, 0, 0, reason)
                )
            }

            if (refused != null) return full(refused)
            if (!Files.exists(cachePath)) return full("no facts cache yet (${cachePath.fileName})")
            phases?.start(PhaseTimes.PLAN_CACHE)
            var cache: FactsCache? = null
            var refusal: String
            try {
                cache = FactsCache.open(cachePath)
                refusal = refusal(cache.header, header) ?: run {
                    val files = cache.plans()
                    val before = files.associateBy { it.path }
                    phases?.start(PhaseTimes.PLAN_DECLARATIONS)
                    val rendered = IncrementalRule.declarations(snapshot, current.filter { before[it.path]?.sha256 != it.sha256 }.map { it.path })
                    val declarations = byPath.mapValues { (path, now) -> before[path]?.takeIf { it.sha256 == now.sha256 }?.declarations ?: rendered[path].orEmpty() }
                    phases?.start(PhaseTimes.PLAN_RULE)
                    val sourceSynonyms = snapshot.sourceSynonyms.map { DictionarySynonym(it.owner.exact(), it.name.exact(), it.targetOwner.map { o -> o.exact() }.orElse(""), it.targetName.exact(), "") }
                    val plan = IncrementalRule.plan(cache.header.global, files, current, declarations, digests, global, options.dictionary.synonyms + sourceSynonyms)
                    val taken = files.filter { it.path in byPath && it.path !in plan.walk }
                    take(taken, files, cache, header, store, snapshot, options)?.let { missing ->
                        return@run "$FACTS_CACHE_UNUSABLE: neither the dictionary nor the sources have the relation $missing"
                    }
                    return IncrementalRun(
                        cachePath, cache, snapshot, runCatalog, header, byPath, declarations.filterKeys { it in plan.walk }, digests, plan.walk,
                        files.map { it.path }.filter { it !in byPath }, taken.count { it.failed },
                        IncrementalReport(
                            current.size, plan.walk.size, plan.changed, plan.new, plan.affected, plan.removed, null, plan.everything, plan.touched, plan.reread
                        )
                    )
                }
            } catch (e: DamagedCacheException) {
                refusal = "$FACTS_CACHE_UNUSABLE: ${e.message}"
            } catch (e: Throwable) {
                cache?.close()
                throw e
            }
            cache?.close()
            return full(refusal)
        }

        /** Why the cache of [cached] cannot be used by a run of [now]; null when it can. */
        private fun refusal(cached: CacheHeader, now: CacheHeader): String? {
            val different = now.inputs.keys.firstOrNull { cached.inputs[it] != now.inputs[it] } ?: cached.inputs.keys.firstOrNull { it !in now.inputs }
            return when {
                different != null -> "the facts cache was written with another $different"
                cached.global.preparation != now.global.preparation -> "the preparation state or its failed files changed"
                cached.global.schemas != now.global.schemas -> "the schemas of the declared entities changed"
                else -> null
            }
        }

        /** Has [store] take [files] from [cache], whose files are those of [plans]; gives the first relation one of them resolved and nothing has any more, and then takes none. */
        private fun take(
            files: List<FilePlan>, plans: List<FilePlan>, cache: FactsCache, header: CacheHeader, store: StoredFacts, snapshot: ProjectSnapshot, options: IndexOptions
        ): String? {
            val byKey = options.dictionary.relations.associate { RelationResolver.dictionaryKey(it.relation) to it.relation }
            val relations = files.map { file ->
                val (found, missing) = FactsCache.relations(file, snapshot, options.dictionary, byKey)
                missing.firstOrNull()?.let { return it }
                found
            }
            store.takeFrom(cache, plans, cache.header.outlinedBy == header.outlinedBy, cache.header.placedBy == header.placedBy)
            files.forEachIndexed { index, file -> store.taken(file, relations[index]) }
            return null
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
