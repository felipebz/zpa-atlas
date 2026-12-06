//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.model.FileFacts
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * The facts of the run's files in a temporary file beside the index, one bundle per file: each is written as its walk
 * ends and read back when a phase needs it, so that the heap holds the files being walked instead of every file's facts.
 * The codec is the facts cache's ([FactsCache.encodeFile]); only each bundle's offset and length stay in memory.
 */
internal class StoredFacts private constructor(private val file: Path, private val channel: FileChannel) : FactsSource, AutoCloseable {
    private class Where(val at: Long, val length: Int)

    private val where = LinkedHashMap<String, Where>()
    private val lock = Any()
    private val relationsByPath = HashMap<String, List<com.felipebz.zpa.api.project.ProjectExternalRelation>>()
    private val relations = ArrayList<com.felipebz.zpa.api.project.ProjectExternalRelation>()
    private val synonyms = ArrayList<com.felipebz.zpa.atlas.dictionary.DictionarySynonym>()


    /** Keeps the facts of a file, in the order the run gives them. */
    fun put(facts: FileFacts) {
        synchronized(lock) {
            relations += facts.dictionaryRelations
            synonyms += facts.dictionarySynonyms
        }
        val bytes = FactsCache.encodeFile(facts)
        synchronized(lock) {
            val at = channel.size()
            val buffer = ByteBuffer.wrap(bytes)
            var written = 0L
            while (buffer.hasRemaining()) written += channel.write(buffer, at + written)
            where[facts.path] = Where(at, bytes.size)
            relationsByPath[facts.path] = facts.dictionaryRelations
        }
    }

    override val size: Int get() = synchronized(lock) { where.size }

    override val paths: List<String> get() = synchronized(lock) { where.keys.toList() }

    override fun get(path: String): FileFacts {
        val place = synchronized(lock) { where[path] } ?: throw IllegalStateException("No facts were kept for $path")
        val bytes = ByteArray(place.length)
        val buffer = ByteBuffer.wrap(bytes)
        var read = 0L
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, place.at + read)
            check(count >= 0) { "The facts kept for $path end early" }
            read += count
        }
        val relations = synchronized(lock) { relationsByPath[path].orEmpty() }
        return FactsCache.decodeFile(bytes).withDictionaryRelations(relations)
    }

    override fun forEach(action: (FileFacts) -> Unit) {
        for (path in paths) action(get(path))
    }

    override val dictionaryRelations: List<com.felipebz.zpa.api.project.ProjectExternalRelation> get() = synchronized(lock) { relations.toList() }

    override val dictionarySynonyms: List<com.felipebz.zpa.atlas.dictionary.DictionarySynonym> get() = synchronized(lock) { synonyms.toList() }


    override fun close() {
        runCatching { channel.close() }
        Files.deleteIfExists(file)
    }

    companion object {
        /** A store in a temporary file beside [beside], which the run deletes when it closes. */
        fun create(beside: Path): StoredFacts {
            val absolute = beside.toAbsolutePath()
            Files.createDirectories(absolute.parent)
            val file = Files.createTempFile(absolute.parent, absolute.fileName.toString(), ".facts.tmp")
            return StoredFacts(file, FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE))
        }
    }
}
