//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.model.FileFacts
import com.felipebz.zpa.atlas.model.ValueAt
import com.felipebz.zpa.atlas.model.ValueField
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * The facts of the run's files on disk, read back when a phase needs them, so that the heap holds the files being walked
 * instead of every file's facts: those walked in a temporary file beside the index, each written as its walk ends, and the
 * others in the facts cache ([takeFrom]). Any thread may use it.
 */
internal class StoredFacts private constructor(private val file: Path, private val channel: FileChannel) : FactsSource, AutoCloseable {
    private class Where(val at: Long, val length: Int)

    /** What stays in memory of a file. */
    class File(val relations: List<ProjectExternalRelation>, val synonyms: List<DictionarySynonym>, val checksum: String, val failed: Boolean)

    private val files = ConcurrentHashMap<String, File>()

    // What this run wrote, by path: a part that is not here is in the cache.
    private val facts = ConcurrentHashMap<String, Where>()
    private val outlines = ConcurrentHashMap<String, Where>()
    private val places = ConcurrentHashMap<String, Where>()
    private val bundlesRead = ConcurrentHashMap.newKeySet<String>()
    private var end = 0L

    private var cache: FactsCache? = null
    private var cacheHasOutlines = false
    private var cacheHasPlaces = false

    /** The checksum of the facts the cache has of each file, and the files walked again to the same facts. */
    private var cached: Map<String, String> = emptyMap()
    private val same = ConcurrentHashMap.newKeySet<String>()

    /** The files this run has something to write of in the cache, in order. */
    val written: List<String> get() = (facts.keys + same + outlines.keys + places.keys).sorted()

    /** Of how many files this run has other facts than the cache, and of how many it decided the places. */
    val changed: Int get() = facts.size
    val placed: Int get() = places.size

    /** How many files' facts were read from the cache. */
    val bundlesTaken: Int get() = bundlesRead.size

    /**
     * Has the facts of the files it is not given ([put]) come from [cache], each once [taken], and those of a file given
     * with the facts of its [plans]: with their outlines and their places when they were made as this run makes them.
     */
    fun takeFrom(cache: FactsCache, plans: List<FilePlan>, outlines: Boolean, places: Boolean) {
        this.cache = cache
        cached = plans.associate { it.path to it.factsChecksum }
        cacheHasOutlines = outlines
        cacheHasPlaces = places
    }

    /** Takes the file of [plan] from the cache, its dictionary relations being [relations]. */
    fun taken(plan: FilePlan, relations: List<ProjectExternalRelation>) {
        files[plan.path] = File(relations, plan.synonyms, plan.factsChecksum, plan.failed)
    }

    /** Keeps the facts of a file: one written again replaces what it gave before, or the cache did. */
    fun put(encoded: EncodedFacts) {
        if (cached[encoded.path] == encoded.checksum) same += encoded.path
        else {
            facts[encoded.path] = append(encoded.facts)
            outlines[encoded.path] = append(encoded.outline)
        }
        files[encoded.path] = File(encoded.relations, encoded.synonyms, encoded.checksum, encoded.failed)
    }

    /** Keeps the places of [path], as [FilePlaces.encode] gives them. */
    fun putPlaces(path: String, encoded: ByteArray) {
        places[path] = append(encoded)
    }

    override val size: Int get() = files.size

    override val paths: List<String> get() = files.keys.sorted()

    override fun get(path: String): FileFacts {
        val file = file(path)
        return decoded(factsOf(path)) { facts().first }.withDictionaryRelations(file.relations)
    }

    override fun checksum(path: String): String = file(path).checksum

    override fun outline(path: String): FileOutline {
        outlines[path]?.let { return decoded(read(it)) { outline() } }
        if (cacheHasOutlines) return fromCache(path).outline(path)
        return FileOutline.of(get(path)).also { outlines[path] = append(encoded { outline(it) }) }
    }

    /** The places of [path] as an earlier run decided them; null when its facts are not those they were decided from. */
    fun placesBefore(path: String): FilePlaces? = if (cacheHasPlaces && !facts.containsKey(path)) FilePlaces.decode(fromCache(path).places(path)) else null

    fun valueFields(path: String): Map<ValueAt, ValueField> = FilePlaces.decodeValueFields(places[path]?.let(::read) ?: fromCache(path).places(path))

    /** What this run has to write of [path] in the cache, with its [plan] when it walked it. */
    fun entry(path: String, plan: (File) -> FilePlan): CacheEntry {
        val walked = facts.containsKey(path) || path in same
        return CacheEntry(
            path, if (walked) encoded { plan(plan(file(path))) } else null, facts[path]?.let(::read), outlines[path]?.let(::read), places[path]?.let(::read)
        )
    }

    override val dictionaryRelations: List<ProjectExternalRelation>
        get() = paths.flatMap { files.getValue(it).relations }

    override val dictionarySynonyms: List<DictionarySynonym>
        get() = paths.flatMap { files.getValue(it).synonyms }

    private fun file(path: String): File = files[path] ?: throw IllegalStateException("No facts were kept for $path")

    private fun factsOf(path: String): ByteArray {
        facts[path]?.let { return read(it) }
        bundlesRead += path
        return fromCache(path).bundle(path).also { if (sha256(it) != file(path).checksum) throw DamagedCacheException("the facts of a file are not those of its plan") }
    }

    private fun fromCache(path: String): FactsCache = cache ?: throw IllegalStateException("No facts were kept for $path")

    private fun append(bytes: ByteArray): Where {
        val at = synchronized(this) { end.also { end += bytes.size } }
        val buffer = ByteBuffer.wrap(bytes)
        var written = at
        while (buffer.hasRemaining()) written += channel.write(buffer, written)
        return Where(at, bytes.size)
    }

    private fun read(place: Where): ByteArray {
        val bytes = ByteArray(place.length)
        val buffer = ByteBuffer.wrap(bytes)
        var read = 0L
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, place.at + read)
            check(count >= 0) { "The facts kept of a file end early" }
            read += count
        }
        return bytes
    }

    /** Deletes the temporary file; the cache is its opener's. */
    override fun close() {
        runCatching { channel.close() }
        Files.deleteIfExists(file)
    }

    companion object {
        /** A store in a temporary file beside [beside], which the run deletes when it closes. */
        fun create(beside: Path): StoredFacts {
            val absolute = beside.toAbsolutePath()
            Files.createDirectories(absolute.parent)
            val file = Files.createTempFile(absolute.parent, absolute.fileName.toString(), FactsCache.TEMPORARY)
            return StoredFacts(file, FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE))
        }
    }
}
