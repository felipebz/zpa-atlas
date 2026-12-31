//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.writer.SourceTextIndex
import com.felipebz.zpa.squid.AstScanner
import org.sqlite.SQLiteConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Lets an `index --incremental` run end when it would write the index that is already there. A run that wrote its index
 * [records][record] beside it (`<index>.kept`) what it was written from: the options, the builds of Atlas and of what
 * parses the sources, every file with the checksum of the bytes read, and the dictionary. The next run [compares][difference]
 * itself with that record before it reads the sources.
 *
 * The record is tied to the index and to the files kept with it by their sizes and modification times, and to the
 * index also by the start and the end of the run its `run` row gives, which the record takes from the run itself, not
 * from the file: when another run replaced the index in between, the two do not match. It is written last, whole, and
 * moved into place, so a run killed midway leaves a record that does not match its index.
 *
 * @param options the options as given: without the dictionary, nor the database version it may bring
 */
class KeptIndex(private val options: IndexOptions) {
    private val index = options.output.toAbsolutePath().normalize()
    private val record = index.resolveSibling(index.fileName.toString() + ".kept")

    /** How many sources the kept index holds; known once [difference] gave null. */
    var files = 0
        private set

    /**
     * Why the run cannot end here, or null when the index is the one it would write. [dictionary] says the same of the
     * dictionary with the identity it is given ([record]); null for a run without one. It is asked last, when all the
     * rest is the same. Anything that cannot be read or compared is a reason.
     */
    fun difference(dictionary: ((identity: String) -> String?)?): String? = try {
        compare(dictionary)
    } catch (e: Exception) {
        "the comparison failed: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun compare(dictionary: ((String) -> String?)?): String? {
        if (!Files.isRegularFile(record)) return "no record of what the index was written from"
        val before = read()
        beside().firstOrNull { stamp(it) != before.stamps[it.fileName.toString()] }?.let { return "${it.fileName} is not the one that run left" }
        if (runOf(index) != before.run) return "the index was written by another run"
        val inputs = inputs() ?: return NOT_TOLD_APART
        (inputs.keys + before.inputs.keys).firstOrNull { inputs[it] != before.inputs[it] }?.let { return "another $it" }
        if ((dictionary == null) != (before.dictionary == NO_DICTIONARY)) return "the Oracle options changed"
        SourceDiscovery.difference(options.sources.toAbsolutePath().normalize(), options.extensions, options.readers, options.threads, before.files)
            ?.let { return it }
        files = before.sources
        return dictionary?.invoke(before.dictionary)
    }

    /**
     * Records what the index [summary] tells of was written from, once it and the files kept with it are in place:
     * [read], and the dictionary of [dictionary]'s identity, [NO_DICTIONARY] without one. Nothing with a null one: a
     * dictionary that was not kept cannot be compared.
     */
    fun record(read: Indexer.ReadSources, summary: IndexSummary, dictionary: String?) {
        val inputs = inputs()
        if (dictionary == null || inputs == null) return
        val stamps = beside().associate { it.fileName.toString() to (stamp(it) ?: return) }
        write(Record(stamps, summary.startedAt to summary.finishedAt, inputs, dictionary, summary.files, read.files))
    }

    private fun beside(): List<Path> = SourceTextIndex.keptFor(index).let { listOf(index, FactsCache.pathFor(index), it, SourceTextIndex.manifestFor(it)) }

    private fun stamp(file: Path): String? = if (Files.isRegularFile(file)) "${Files.size(file)} ${Files.getLastModifiedTime(file)}" else null

    private fun runOf(index: Path): Pair<String, String>? =
        SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:$index").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT started_at, finished_at FROM run").use { rows -> if (rows.next()) rows.getString(1) to rows.getString(2) else null }
            }
        }

    /**
     * What the index depends on besides the sources and the dictionary: what the facts cache compares, and what only
     * the writing of the index reads. The facts cache tells the Atlas by its format; here any other build is another
     * one, as it may write the index otherwise. Null when something cannot be told apart.
     */
    private fun inputs(): Map<String, String>? {
        val readers = options.readers.fingerprint ?: return null
        val builds = listOf(Indexer::class.java, AstScanner::class.java, AstNode::class.java).map { buildOf(it) ?: return null }
        return IncrementalRun.optionInputs(options) + linkedMapOf(
            "--sources" to options.sources.toAbsolutePath().normalize().invariantSeparatorsPathString,
            "--nls-length-semantics" to options.nlsLengthSemantics,
            "build of Atlas, ZPA or FLR" to builds.joinToString(" "),
            "reader of Forms modules" to readers
        )
    }

    private class Record(
        val stamps: Map<String, String>, val run: Pair<String, String>, val inputs: Map<String, String>, val dictionary: String, val sources: Int,
        val files: List<SourceFile>
    )

    private fun write(contents: Record) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun text(value: String) = value.toByteArray(Charsets.UTF_8).let { out.writeInt(it.size); out.write(it) }
            fun map(values: Map<String, String>) {
                out.writeInt(values.size)
                values.forEach { (key, value) -> text(key); text(value) }
            }
            text(HEADER)
            map(contents.stamps)
            text(contents.run.first)
            text(contents.run.second)
            map(contents.inputs)
            text(contents.dictionary)
            out.writeInt(contents.sources)
            out.writeInt(contents.files.size)
            for (file in contents.files) {
                text(file.path)
                out.writeBoolean(file.outside)
                out.writeLong(file.size)
                text(file.sha256.orEmpty())
            }
        }
        val temporary = Files.createTempFile(record.parent, record.fileName.toString(), ".tmp")
        try {
            Files.write(temporary, digest(bytes.toByteArray()) + bytes.toByteArray())
            FileChannel.open(temporary, StandardOpenOption.WRITE).use { it.force(true) }
            Files.move(temporary, record, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun read(): Record {
        val all = Files.readAllBytes(record)
        val size = digest(ByteArray(0)).size
        if (all.size < size || !digest(all.copyOfRange(size, all.size)).contentEquals(all.copyOf(size))) throw IOException("${record.fileName} is cut short or altered")
        val input = DataInputStream(ByteArrayInputStream(all, size, all.size - size))
        fun text() = String(input.readNBytes(input.readInt()), Charsets.UTF_8)
        fun map() = List(input.readInt()) { text() to text() }.toMap()
        if (text() != HEADER) throw IOException("${record.fileName} is of another format")
        return Record(map(), text() to text(), map(), text(), input.readInt(), List(input.readInt()) {
            SourceFile(text(), input.readBoolean(), input.readLong(), text().ifEmpty { null })
        })
    }

    private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    companion object {
        /** The identity of the dictionary of a run without one. */
        const val NO_DICTIONARY = "none"

        /** Its number is raised when what the record holds, or how it is written, changes. */
        private const val HEADER = "zpa-atlas kept index 1"
        private const val NOT_TOLD_APART = "the build of Atlas or of a reader of Forms modules cannot be told apart from another"

        /** The build of the atlas; null when it cannot be told. */
        internal val BUILD: String? by lazy { buildOf(Indexer::class.java) }

        /** The checksum of the JAR or the folder [type] is in; null when it cannot be told. */
        internal fun buildOf(type: Class<*>): String? {
            val location = Path.of((type.protectionDomain?.codeSource?.location ?: return null).toURI())
            if (Files.isRegularFile(location)) return sha256(Files.readAllBytes(location))
            val classes: List<Path> = Files.walk(location).use { paths -> paths.filter { Files.isRegularFile(it) }.sorted().toList() }
            val digest = MessageDigest.getInstance("SHA-256")
            for (file in classes) digest.update("${location.relativize(file)} ${sha256(Files.readAllBytes(file))}\n".toByteArray(Charsets.UTF_8))
            return digest.digest().toHexString()
        }
    }
}
