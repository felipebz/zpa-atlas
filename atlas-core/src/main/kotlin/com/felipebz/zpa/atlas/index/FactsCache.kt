//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.api.project.ProjectIdentifier
import com.felipebz.zpa.api.project.ProjectSnapshot
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.extract.RelationResolver
import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.model.FileFacts
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.SQLException
import java.util.*
import java.util.zip.CRC32C
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One declaration of a file as other files' walks can see it, without its position. */
internal class CachedDeclaration(
    /** SHA-256 of the declaration's [Rendering], positions left out. */
    val rendering: String,
    /** The declared name (the last segment of its qualified name), upper-cased. */
    val name: String,
    /** The names the declaration refers to (its types, its owner, its own name), upper-cased. */
    val references: Set<String>
)

/** What the plan of a run reads of a file it may not walk: the text it was walked from, and what it shows other files. */
internal class FilePlan(
    val path: String,
    val sha256: String,
    val declarations: List<CachedDeclaration>,
    /** What the run's declaration catalog gives this file (keys, roles, implemented specifications), positions left out. */
    val catalogDigest: String,
    /** The reader that read the Forms module the file is ([com.felipebz.zpa.atlas.forms.FormsModuleReaders.fingerprint]); null for another file. */
    val reader: String?,
    /** The dictionary relations the file resolved: they come back from the run's dictionary ([FactsCache.relations]). */
    val relations: List<RelationReference>,
    val synonyms: List<DictionarySynonym>,
    /** The checksum of its bundle ([EncodedFacts.checksum]). */
    val factsChecksum: String,
    /** Whether its walk failed. */
    val failed: Boolean
)

/** A dictionary relation a file resolved, as written in the cache: the spellings to look it up by, and its key. */
internal class RelationReference(val schema: String, val name: String, val key: String) {
    companion object {
        fun of(relation: ProjectExternalRelation) =
            RelationReference(relation.schema.originalSpelling, relation.name.originalSpelling, RelationResolver.dictionaryKey(relation))
    }
}

/** An object type spec as the walks read it: its members and its supertype. */
internal data class TypeSummary(val members: String, val supertype: String?)

/** What every walk reads besides the declarations: changing any of it can change any file. */
internal data class CacheGlobal(
    /** The preparation state and the files whose preparation failed. */
    val preparation: String,
    /** The schemas of the declared entities. */
    val schemas: Set<String>,
    /** The standalone callables whose headings produced no declaration, by qualified name. */
    val omitted: Set<String>,
    val typeMembers: Map<String, TypeSummary>,
    /** The tables created in the sources, by `SCHEMA.NAME`: the digest of their columns as zpa reads them. */
    val sourceRelations: Map<String, String> = emptyMap(),
    /** The synonyms created in the sources, by `OWNER.NAME`: their target as zpa reads it. */
    val sourceSynonyms: Map<String, String> = emptyMap()
)

/** What the cache was written from, and by. */
internal class CacheHeader(
    /** What the facts depend on besides the sources: versions, options, dictionary. Ordered: the first difference is reported. */
    val inputs: Map<String, String>,
    val global: CacheGlobal,
    /** The build of the atlas that made the outlines from the facts. */
    val outlinedBy: String,
    /** The build of the atlas and the options that made the places. */
    val placedBy: String
)

/** What a run writes of a file, each part as [encoded]: null for one the cache keeps as it is. */
internal class CacheEntry(val path: String, val plan: ByteArray?, val bundle: ByteArray?, val outline: ByteArray?, val places: ByteArray?)

/** All the cache keeps of a file's walk. */
internal class CachedFile(
    val path: String,
    val sha256: String,
    val declarations: List<CachedDeclaration>,
    val catalogDigest: String,
    val reader: String?,
    /** The file's facts, without their dictionary relations. */
    val facts: FileFacts,
    val relations: List<RelationReference>
)

internal class CacheContents(val inputs: Map<String, String>, val global: CacheGlobal, val files: List<CachedFile>)

internal class DamagedCacheException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * The facts cache of `index --incremental`, beside the index file: a database with a header and, for each file, its facts
 * in one bundle, and apart from them what every run reads of every file: its plan ([FilePlan]), its outline
 * ([FileOutline]) and its direct places ([FilePlaces]). So a run reads the bundles it needs, and writes those that changed.
 *
 * A run has the cache open in one transaction, from its first read to its update, and a whole cache is written to a temporary file moved over the old one: a run killed
 * midway leaves the old cache, one the next run rolls back when it opens it, or none. Every part has a checksum, checked
 * when it is read: what is damaged is refused ([DamagedCacheException]), never used.
 *
 * The atlas's own build is not one of its inputs: [FORMAT] is raised whenever the facts would come out otherwise, or
 * anything is written otherwise, and [FORMAT_DIGEST] records the [digest] of the test fixtures' cache at that format,
 * built with the published zpa the build declares, which a test compares. What is made from the facts (the outlines and
 * the places) is made again by another build ([CacheHeader]).
 */
internal class FactsCache private constructor(private val connection: Connection, val header: CacheHeader) : AutoCloseable by connection {
    /** The plan of every file. */
    @Synchronized
    fun plans(): List<FilePlan> = reading {
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT plan FROM file ORDER BY path").use { rows -> buildList { while (rows.next()) add(rows.getBytes(1)) } }
        }
    }.parallelStream().map { decoded(unpacked(it)) { plan() } }.toList()

    fun outline(path: String): FileOutline = decoded(part("file", "outline", path)) { outline() }

    /** The places of [path], as [encoded]. */
    fun places(path: String): ByteArray = part("place", "data", path)

    /** The facts of [path], as [encoded]. */
    fun bundle(path: String): ByteArray = part("bundle", "data", path)

    private fun part(table: String, column: String, path: String): ByteArray = unpacked(packed(table, column, path))

    @Synchronized
    private fun packed(table: String, column: String, path: String): ByteArray = reading {
        connection.prepareStatement("SELECT $column FROM $table WHERE path = ?").use { select ->
            select.setString(1, path)
            select.executeQuery().use { rows -> if (rows.next()) rows.getBytes(1) else throw DamagedCacheException("it has no $table of a file") }
        }
    }

    /**
     * Writes [entries], deletes the files [removed] and replaces the header, all or nothing. It fails, and leaves the cache
     * as it is, while another run has it open: what that run read would no longer be what it updates.
     */
    @Synchronized
    fun update(header: CacheHeader, removed: Collection<String>, entries: Sequence<CacheEntry>) {
        try {
            for (table in listOf("file", "bundle", "place")) connection.prepareStatement("DELETE FROM $table WHERE path = ?").use { delete ->
                for (path in removed) {
                    delete.setString(1, path)
                    delete.executeUpdate()
                }
            }
            fill(connection, header, entries)
            connection.commit()
        } catch (e: Throwable) {
            runCatching { connection.rollback() }
            throw e
        }
    }

    companion object {
        internal const val FORMAT = 61
        internal const val FORMAT_DIGEST = "9fc81da36b5eed5090001735a78e8297fe422aa97a0a74b7211d53d49671ddbc"

        /** The start of every SQLite file. */
        private val SQLITE = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /** Tells a facts cache from another SQLite file: `ZPAF`. */
        private const val APPLICATION_ID = 0x5A504146

        /** How many files are packed at once, on every thread. */
        private const val CHUNK = 64
        private const val PACKED_HEADER = 2 * Int.SIZE_BYTES

        private val DDL = listOf(
            "CREATE TABLE header (data BLOB NOT NULL)",
            "CREATE TABLE file (path TEXT PRIMARY KEY, plan BLOB NOT NULL, outline BLOB NOT NULL)",
            "CREATE TABLE place (path TEXT PRIMARY KEY, data BLOB NOT NULL)",
            "CREATE TABLE bundle (path TEXT PRIMARY KEY, data BLOB NOT NULL)"
        )

        fun pathFor(index: Path): Path = index.resolveSibling(index.fileName.toString() + ".facts")

        /** The journal SQLite keeps beside [cache] while it is updated. */
        private fun journalOf(cache: Path): Path = cache.resolveSibling(cache.fileName.toString() + "-journal")

        /**
         * The cache at [source], for the caller to close.
         *
         * @throws DamagedCacheException when it is not a cache of this format
         */
        fun open(source: Path): FactsCache = reading {
            val start = Files.newInputStream(source).use { it.readNBytes(SQLITE.size) }
            if (!start.contentEquals(SQLITE)) throw DamagedCacheException("it is not a facts cache, or one of an earlier format")
            val connection = DriverManager.getConnection("jdbc:sqlite:$source")
            try {
                // One transaction from the first read to the update or the end: no other run changes the cache meanwhile.
                connection.autoCommit = false
                if (pragma(connection, "application_id") != APPLICATION_ID) throw DamagedCacheException("it is not a facts cache")
                val format = pragma(connection, "user_version")
                if (format != FORMAT) throw DamagedCacheException("its format is $format, not $FORMAT")
                val header = connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT data FROM header").use { rows -> if (rows.next()) rows.getBytes(1) else throw DamagedCacheException("it has no header") }
                }
                FactsCache(connection, decoded(unpacked(header)) { CacheHeader(map(), global(), string(), string()) })
            } catch (e: Throwable) {
                connection.close()
                throw e
            }
        }

        private fun pragma(connection: Connection, name: String): Int =
            connection.createStatement().use { statement -> statement.executeQuery("PRAGMA $name").use { it.getInt(1) } }

        /** Writes a cache of [header] and [entries], each with all its parts, over the one at [target]. */
        fun write(target: Path, header: CacheHeader, entries: Sequence<CacheEntry>) {
            val temporary = Files.createTempFile(target.toAbsolutePath().parent, target.fileName.toString(), TEMPORARY)
            try {
                DriverManager.getConnection("jdbc:sqlite:$temporary").use { connection ->
                    connection.createStatement().use { statement ->
                        // Nobody reads the file before it is whole, and it is synced once, at the end.
                        for (setting in listOf("page_size = 16384", "journal_mode = OFF", "synchronous = OFF", "application_id = $APPLICATION_ID", "user_version = $FORMAT")) {
                            statement.execute("PRAGMA $setting")
                        }
                        DDL.forEach(statement::execute)
                    }
                    connection.autoCommit = false
                    fill(connection, header, entries)
                    connection.commit()
                }
                FileChannel.open(temporary, StandardOpenOption.WRITE).use { it.force(true) }
                // The journal of an update killed midway is of the old cache: SQLite would roll the new one back by it.
                if (Files.exists(journalOf(target))) delete(target)
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(temporary)
            }
        }

        /** Deletes the cache at [target], then its journal: without it, what an update left half written would pass for a cache. */
        fun delete(target: Path) {
            Files.deleteIfExists(target)
            Files.deleteIfExists(journalOf(target))
        }

        private fun fill(connection: Connection, header: CacheHeader, entries: Sequence<CacheEntry>) {
            connection.createStatement().use { it.executeUpdate("DELETE FROM header") }
            connection.prepareStatement("INSERT INTO header(data) VALUES (?)").use {
                it.setBytes(1, packed(encoded { map(header.inputs); global(header.global); string(header.outlinedBy); string(header.placedBy) }))
                it.executeUpdate()
            }
            val statements = listOf(
                "INSERT INTO file(path, plan, outline) VALUES (?,?,?) ON CONFLICT(path) DO UPDATE SET plan = excluded.plan, outline = excluded.outline",
                "UPDATE file SET plan = coalesce(?2, plan), outline = coalesce(?3, outline) WHERE path = ?1",
                "INSERT INTO bundle(path, data) VALUES (?,?) ON CONFLICT(path) DO UPDATE SET data = excluded.data",
                "INSERT INTO place(path, data) VALUES (?,?) ON CONFLICT(path) DO UPDATE SET data = excluded.data"
            ).map(connection::prepareStatement)
            try {
                val (file, part, bundle, place) = statements
                for (chunk in entries.chunked(CHUNK)) for (entry in packedAll(chunk)) {
                    if (entry.plan != null && entry.outline != null) execute(file, entry.path, entry.plan, entry.outline)
                    else if (entry.plan != null || entry.outline != null) execute(part, entry.path, entry.plan, entry.outline)
                    entry.bundle?.let { execute(bundle, entry.path, it) }
                    entry.places?.let { execute(place, entry.path, it) }
                }
            } finally {
                statements.forEach { it.close() }
            }
        }

        private fun execute(statement: PreparedStatement, path: String, vararg parts: ByteArray?) {
            statement.setString(1, path)
            parts.forEachIndexed { index, part -> statement.setBytes(index + 2, part) }
            statement.executeUpdate()
        }

        private fun packedAll(entries: List<CacheEntry>): List<CacheEntry> = entries.parallelStream().map {
            CacheEntry(it.path, it.plan?.let(::packed), it.bundle?.let(::packed), it.outline?.let(::packed), it.places?.let(::packed))
        }.toList()

        /** [bytes] deflated, after their length and the checksum of both. */
        private fun packed(bytes: ByteArray): ByteArray {
            // The fastest level: the strings are already written once each.
            val deflater = Deflater(Deflater.BEST_SPEED)
            try {
                deflater.setInput(bytes)
                deflater.finish()
                val out = ByteArrayOutputStream(bytes.size / 2 + PACKED_HEADER)
                out.write(ByteArray(PACKED_HEADER))
                val buffer = ByteArray(1 shl 13)
                while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
                return out.toByteArray().also {
                    val header = ByteBuffer.wrap(it).putInt(Int.SIZE_BYTES, bytes.size)
                    header.putInt(0, checksum(it))
                }
            } finally {
                deflater.end()
            }
        }

        private fun unpacked(packed: ByteArray): ByteArray {
            if (packed.size < PACKED_HEADER || ByteBuffer.wrap(packed).getInt(0) != checksum(packed)) throw DamagedCacheException("a part of it is altered")
            val bytes = ByteArray(ByteBuffer.wrap(packed).getInt(Int.SIZE_BYTES))
            val inflater = Inflater()
            try {
                inflater.setInput(packed, PACKED_HEADER, packed.size - PACKED_HEADER)
                var done = 0
                while (done < bytes.size) {
                    val count = inflater.inflate(bytes, done, bytes.size - done)
                    if (count == 0) throw DamagedCacheException("a part of it ends early")
                    done += count
                }
                return bytes
            } catch (e: DataFormatException) {
                throw DamagedCacheException("a part of it is altered", e)
            } finally {
                inflater.end()
            }
        }

        /** The checksum of [packed] after the checksum itself. */
        private fun checksum(packed: ByteArray): Int = CRC32C().apply { update(packed, Int.SIZE_BYTES, packed.size - Int.SIZE_BYTES) }.value.toInt()

        private fun <T> reading(body: () -> T): T = try {
            body()
        } catch (e: SQLException) {
            throw DamagedCacheException(e.message ?: e.javaClass.simpleName, e)
        } catch (e: IOException) {
            throw DamagedCacheException(e.message ?: e.javaClass.simpleName, e)
        }

        /** All that the cache at [source] keeps of the walks. */
        fun read(source: Path): CacheContents = open(source).use { cache ->
            CacheContents(cache.header.inputs, cache.header.global, cache.plans().map {
                CachedFile(it.path, it.sha256, it.declarations, it.catalogDigest, it.reader, decoded(cache.bundle(it.path)) { facts().first }, it.relations)
            })
        }

        /**
         * A checksum of what [contents] keeps, its inputs aside: every value of every file, by [Rendering]. The lists of a
         * file and of its facts count as sets: a walk adds some facts in an order that may differ between two runs, which
         * the writer sorts.
         */
        fun digest(contents: CacheContents): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(text: String) {
                digest.update(text.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            fun addFields(value: Any) {
                for (field in Rendering.fieldsOf(value.javaClass)) {
                    val fieldValue = field.get(value)
                    add(field.name)
                    when (fieldValue) {
                        is FileFacts -> addFields(fieldValue)
                        is List<*> -> fieldValue.map { Rendering().render(it) }.sorted().forEach(::add)
                        else -> add(Rendering().render(fieldValue))
                    }
                }
            }
            add(Rendering().render(contents.global))
            for (file in contents.files.sortedBy { it.path }) addFields(file)
            return HexFormat.of().formatHex(digest.digest())
        }

        /**
         * The relations [file] resolved as [snapshot] finds them in [dictionary], the one the cache was written with, or in
         * the tables created in the sources, and the keys of those neither has any more (a table whose `CREATE TABLE` left
         * the sources): such a file must be walked again.
         */
        fun relations(
            file: FilePlan, snapshot: ProjectSnapshot, dictionary: AtlasDictionary, byKey: Map<String, ProjectExternalRelation>
        ): Pair<List<ProjectExternalRelation>, List<String>> {
            val missing = ArrayList<String>()
            val relations = file.relations.mapNotNull { reference ->
                byKey[reference.key] ?: snapshot.findRelation(ProjectIdentifier.fromSource(reference.schema), ProjectIdentifier.fromSource(reference.name), dictionary.metadata)
                    .relation.orElse(null)?.takeIf { RelationResolver.dictionaryKey(it) == reference.key }
                ?: run { missing += reference.key; null }
            }
            return relations to missing
        }

        /** The end of the name of the file a cache is written to: a run killed leaves it, and a later one removes it. */
        internal const val TEMPORARY = ".facts.tmp"
    }
}
