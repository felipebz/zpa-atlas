//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.index.RunProgress
import org.sqlite.SQLiteConfig
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.zip.CRC32C

/**
 * The text index of `source_line` (its FTS5 shadow tables but the content), built on a thread and in a file of its
 * own from the moment the sources are read, before the dictionary loads. The trigram index of every line was most of
 * the writing, and depends on nothing a walk finds: only on the texts and their rowids ([TextSlots]).
 *
 * The writer attaches the file, which it can do only between two transactions and once the build is done: it commits
 * the rows it wrote before the lines, waits for the build, attaches, copies the shadow tables over its own and writes
 * the content rows, whose `entity_id` needs the entities.
 *
 * The rows of a built one are those of inserting into one `source_line`, with [SOURCE_LINE_SETTINGS], the lines
 * [SourceLines] inserts, in the same order, in batches of the same size, in one transaction: FTS5 lays out its index by
 * what it is given, its settings and when it flushes, never by the table it is in.
 *
 * Kept ([start] with `keep`), the file stays beside the index once the index is written ([keep]), with the files it
 * holds in a table of its own, and a manifest that names how it was built and the checksum of its bytes. The next run
 * that keeps it uses it as is when every text is the same; else it updates a copy of it, deleting the lines of the
 * changed and removed files and adding the new ones, and moving a few files where the new ones do not fit. It builds it again when the manifest does not match or
 * [TextSlots.plan] says so. An updated one may have other rowids than a built one, never another order or other lines.
 *
 * The kept file is never written: the copy and then its manifest are each moved into place whole, so a run killed
 * midway leaves the previous pair, or a file its manifest does not match, which is built again.
 *
 * @property paths the files of the texts, in file id order: the writer checks that they are its files
 */
class SourceTextIndex private constructor(val paths: List<String>, private val build: CompletableFuture<Built>, private val kept: Path?) : AutoCloseable {

    /** Where the text index of a run comes from. */
    internal enum class Origin { BUILT, UPDATED, KEPT }

    /** The file made or found: [how] says it for the timings, [slots] are its files', in file id order. */
    private class Built(val file: Path, val origin: Origin, val how: String, val slots: LongArray) {
        var millis = 0L
    }

    /** The file the writer attaches; known once the build is done ([await]). */
    internal val file: Path get() = build.join().file

    /** Whether the text index was built, or the kept one updated or used as it was; null while the build runs. */
    internal val origin: Origin? get() = build.getNow(null)?.origin

    /** How long the writer waited for the build, in ms. */
    @Volatile
    private var waitedMillis = 0L

    /** The rowid of the first line of the file at [index]; known once the build is done ([await]). */
    internal fun firstRow(index: Int): Long = TextSlots.firstRow(build.join().slots[index])

    /** What was done, and how long it and the wait for it took. */
    internal fun timing(): String =
        build.join().let { "Text index: ${it.how} on its own thread in ${it.millis} ms, from the end of the reading; the writer waited $waitedMillis ms for it" }

    /** Waits for the build; throws what it failed with. */
    internal fun await() {
        val waiting = System.nanoTime()
        try {
            build.join()
            waitedMillis = (System.nanoTime() - waiting) / 1_000_000
        } catch (e: CompletionException) {
            throw e.cause ?: e
        }
    }

    /** Once the index is written: the file made becomes the kept one, with its manifest. Nothing when not kept, or used as it was. */
    fun keep() {
        val target = kept ?: return
        val built = build.join()
        if (built.origin == Origin.KEPT) return
        val bytes = sealed(built.file)
        Files.move(built.file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        val manifest = manifestFor(target)
        val temporary = Files.createTempFile(target.toAbsolutePath().parent, manifest.fileName.toString(), ".tmp")
        try {
            Files.writeString(temporary, manifestText(format(), bytes))
            FileChannel.open(temporary, StandardOpenOption.WRITE).use { it.force(true) }
            Files.move(temporary, manifest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Waits for the build, whatever it gave, and deletes its file unless it is the kept one. */
    override fun close() {
        val built = runCatching { build.join() }.getOrNull() ?: return
        if (built.file != kept) Files.deleteIfExists(built.file)
    }

    /** Makes the text index of [paths] beside [target], on the build's thread. */
    private class Maker(
        private val target: Path, private val paths: List<String>, private val text: (String) -> String, private val kept: Path?,
        private val fileDone: () -> Unit
    ) {
        fun make(): Built {
            val kept = kept ?: return build(null, "built")
            val hashes = paths.map { sha256(text(it)) }
            // Read before the file: another run may replace both, and the file is then not the one the manifest names.
            val manifest = runCatching { Files.readString(manifestFor(kept)) }.getOrNull()
            val before = if (manifest?.startsWith("$MANIFEST_HEADER\n${format()}\n") == true) runCatching { files(kept) }.getOrNull() else null
            if (before == null) return build(hashes, "built, with none kept to update,")
            return when (val plan = TextSlots.plan(before, paths, hashes) { text(it).lines().size }) {
                is TextPlan.Same -> if (intact(kept, manifest!!)) Built(kept, Origin.KEPT, "the kept one, checked", slots(plan.files)) else damaged(hashes)
                is TextPlan.Update -> update(kept, plan, manifest!!) ?: damaged(hashes)
                is TextPlan.Rebuild -> build(hashes, "built again (${plan.reason})")
            }
        }

        private fun damaged(hashes: List<String>) = build(hashes, "built again (the kept one is damaged)")

        /** Every line in a new file, with even gaps between the files; with [hashes], the files are recorded for the next run. */
        private fun build(hashes: List<String>?, how: String): Built {
            val lines = IntArray(paths.size)
            val slots = LongArray(paths.size, TextSlots::even)
            val file = temporary { file ->
                Files.delete(file)
                write(file) { connection ->
                    connection.createStatement().use { statement ->
                        statement.execute(SOURCE_LINE_DDL)
                        SOURCE_LINE_SETTINGS.forEach(statement::execute)
                        if (hashes != null) statement.execute(FILES_DDL)
                    }
                    insert(connection, paths.indices, slots) { index, count -> lines[index] = count }
                    if (hashes != null) record(connection, paths.indices.map { TextFile(paths[it], slots[it], lines[it], hashes[it]) })
                }
            }
            return Built(file, Origin.BUILT, how, slots)
        }

        /** A copy of [kept] with [plan] applied; null when the copy is not the file [manifest] names. */
        private fun update(kept: Path, plan: TextPlan.Update, manifest: String): Built? {
            var intact = false
            val slots = slots(plan.files)
            val file = temporary { file ->
                Files.copy(kept, file, StandardCopyOption.REPLACE_EXISTING)
                intact = intact(file, manifest)
                if (intact) write(file) { connection ->
                    // Every deletion before the first insertion: FTS5 writes its pending rows out when a rowid goes back.
                    connection.prepareStatement("DELETE FROM source_line WHERE rowid BETWEEN ? AND ?").use { delete ->
                        for (old in plan.deleted) {
                            val first = TextSlots.firstRow(old.slot)
                            delete.setLong(1, first)
                            delete.setLong(2, first + old.lines - 1)
                            delete.executeUpdate()
                        }
                    }
                    insert(connection, plan.written, slots) { _, _ -> }
                    record(connection, plan.files)
                }
            }
            if (!intact) {
                Files.deleteIfExists(file)
                return null
            }
            val moved = if (plan.moved > 0) ", ${plan.moved} moved to make room" else ""
            return Built(file, Origin.UPDATED, "the kept one, updated (${plan.changed} changed, ${plan.added} new, ${plan.removed} removed$moved),", slots)
        }

        private fun slots(files: List<TextFile>) = LongArray(files.size) { files[it].slot }

        private fun insert(connection: Connection, indexes: Iterable<Int>, slots: LongArray, counted: (Int, Int) -> Unit) =
            RowWriter(connection, "atlas-text-index rows").use { writer ->
                SourceLines.insertLines(writer, indexes, { TextSlots.firstRow(slots[it]) }, { text(paths[it]) }) { index, count ->
                    counted(index, count)
                    fileDone()
                }
                writer.finish()
            }

        private fun record(connection: Connection, files: List<TextFile>) {
            connection.createStatement().use { it.execute("DELETE FROM text_file") }
            connection.prepareStatement("INSERT INTO text_file(path, slot, lines, sha256) VALUES (?,?,?,?)").use { insert ->
                for (file in files) {
                    insert.setString(1, file.path)
                    insert.setLong(2, file.slot)
                    insert.setInt(3, file.lines)
                    insert.setString(4, file.sha256)
                    insert.addBatch()
                }
                insert.executeBatch()
            }
        }

        private fun write(file: Path, body: (Connection) -> Unit) = DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
            writingSettings(connection)
            connection.autoCommit = false
            body(connection)
            connection.commit()
        }

        /** A temporary file beside the index, filled by [body]; deleted when it fails. */
        private fun temporary(body: (Path) -> Unit): Path {
            val file = Files.createTempFile(target.parent, target.fileName.toString(), ".text.tmp")
            try {
                body(file)
                return file
            } catch (e: Throwable) {
                Files.deleteIfExists(file)
                throw e
            }
        }
    }

    companion object {
        /** The name the writer attaches the file under. */
        internal const val SCHEMA = "atlas_text"

        /**
         * Raised when the rows built from the same texts would change, or what the kept file holds: how [SourceLines]
         * splits the lines, how [TextSlots] numbers them. [LINES_DIGEST] records the digest of the test fixtures' rows
         * at that format, which a test compares.
         */
        internal const val LINES_FORMAT = 2
        internal const val LINES_DIGEST = "0e07dfe6006bdcfb66631fb29a53d6bed992953474431d01bd5128d26b15ca20"

        private const val MANIFEST_HEADER = "zpa-atlas text index"

        /** The files whose lines a kept text index holds. */
        private const val FILES_DDL = "CREATE TABLE text_file (path TEXT NOT NULL, slot INTEGER PRIMARY KEY, lines INTEGER NOT NULL, sha256 TEXT NOT NULL)"

        /** The kept text index of the index file [index]. */
        fun keptFor(index: Path): Path = index.resolveSibling(index.fileName.toString() + ".text")

        internal fun manifestFor(kept: Path): Path = kept.resolveSibling(kept.fileName.toString() + ".manifest")

        /**
         * Starts making the text index of [paths] (any order), whose decoded texts [text] gives, for the index file
         * [target], in a temporary file beside it. With [keep], from the kept file of [target] when it can be used or
         * updated, and what is made is kept for the next run ([keep]).
         */
        fun start(target: Path, paths: List<String>, text: (String) -> String, keep: Boolean = false, progress: RunProgress? = null): SourceTextIndex {
            val absolute = target.toAbsolutePath()
            Files.createDirectories(absolute.parent)
            val sorted = paths.sorted()
            val kept = if (keep) keptFor(absolute) else null
            val step = progress?.beside("text index", (if (keep) "updating the kept text index, else building it," else "building the text index") +
                " of ${sorted.size} files, beside the next steps", "files", sorted.size)
            val build = CompletableFuture<Built>()
            val thread = Thread({
                val started = System.nanoTime()
                try {
                    val built = Maker(absolute, sorted, text, kept) { step?.advance() }.make()
                    built.millis = (System.nanoTime() - started) / 1_000_000
                    build.complete(built)
                    step?.end(built.how.trimEnd(','))
                } catch (e: Throwable) {
                    step?.end("failed")
                    build.completeExceptionally(e)
                }
            }, "atlas-text-index")
            thread.isDaemon = true
            thread.start()
            return SourceTextIndex(sorted, build, kept)
        }

        /** How a text index is built, whatever its texts: the line rules, SQLite's version, the table and its settings. */
        private fun format(): String =
            sha256((listOf("lines $LINES_FORMAT", sqliteVersion(), SOURCE_LINE_DDL, FILES_DDL) + SOURCE_LINE_SETTINGS).joinToString("\n"))

        private fun sqliteVersion(): String = DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createStatement().use { it.executeQuery("SELECT sqlite_version()").use { rows -> rows.next(); "sqlite " + rows.getString(1) } }
        }

        /** The files of the kept text index [kept], in path order, as their slots are. */
        private fun files(kept: Path): List<TextFile> = SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:$kept").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT path, slot, lines, sha256 FROM text_file ORDER BY slot").use { rows ->
                    buildList { while (rows.next()) add(TextFile(rows.getString(1), rows.getLong(2), rows.getInt(3), rows.getString(4))) }
                }
            }
        }

        /** Whether [file] has the size and checksum [manifest] records. */
        private fun intact(file: Path, manifest: String): Boolean = runCatching { manifestText(format(), checksum(file)) == manifest }.getOrDefault(false)

        private fun manifestText(format: String, bytes: Pair<Long, String>) = "$MANIFEST_HEADER\n$format\n${bytes.first} ${bytes.second}\n"

        /** Syncs [file] and gives its size and checksum. */
        private fun sealed(file: Path): Pair<Long, String> {
            FileChannel.open(file, StandardOpenOption.WRITE).use { it.force(true) }
            return checksum(file)
        }

        private fun checksum(file: Path): Pair<Long, String> = FileChannel.open(file, StandardOpenOption.READ).use { channel ->
            val crc = CRC32C()
            val buffer = ByteBuffer.allocateDirect(1 shl 20)
            var size = 0L
            while (true) {
                buffer.clear()
                val read = channel.read(buffer)
                if (read < 0) break
                size += read
                buffer.flip()
                crc.update(buffer)
            }
            size to java.lang.Long.toHexString(crc.value)
        }
    }
}
