//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.index.LongSet
import com.felipebz.zpa.atlas.index.PhaseTimes
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/**
 * The only owner of the SQLite connection, the DDL and every INSERT, which a [RowWriter] executes on a thread of its
 * own while the next rows are built. The database is written to a temporary file next to the target and moved over it
 * at the end, so a reader never sees a partial index, and a run killed midway leaves the one before. There are no
 * migrations: a schema change means re-indexing.
 *
 * An incremental run writes to a copy of the index it replaces what differs from it. It builds the rows of every file made
 * from something else than those the index has, and compares their checksums ([FileChecksums]), so a row that differs is
 * found whatever made it differ: its own file, another one, or the dictionary. The index is written whole when there is none to update, or when
 * too much of it changes ([IndexChanges.tooMany]).
 *
 * The ids of a file's rows are by its slot ([FileSlots]), in source order, and the entities' follow their keys, never the
 * order threads end in: two full runs over the same input produce identical rows. A run that replaces an index keeps the
 * ids it finds there ([ReplacedIndex]): an entity's id then tells nothing of its order, which is its key's.
 */
object AtlasWriter {
    const val SCHEMA_VERSION = 42

    /**
     * Writes the index of [input] to a temporary file beside [target] and moves it over [target] when everything succeeded.
     * [textIndex], started earlier for the same files, gives the text index of `source_line`, which is not built here.
     */
    internal fun write(target: Path, input: IndexInput, textIndex: SourceTextIndex, steps: WritingSteps = WritingSteps()) =
        create(target.checked(), textIndex, steps, null, null) { RunRows(input, null).let { it to textIndex.fit(it.most, input.coverage.size) } }

    /**
     * As [write], for an incremental run: it updates [replaced], the index at [target], when it can, and closes it. The files
     * and entities of [replaced] keep their ids, and the index has the checksums of its files, for the next run to update it.
     */
    internal fun writeChanges(target: Path, input: IndexInput, textIndex: SourceTextIndex, replaced: ReplacedIndex?, steps: WritingSteps = WritingSteps()) {
        val absolute = target.checked()
        steps.phase(PhaseTimes.WRITING_COMPARISON)
        val step = steps.progress?.start("write: compare", "building the rows of ${input.files.size} files, to write those that differ from the index", "files", input.files.size)
        val run = RunRows(input, replaced, compared = true)
        val slots = textIndex.fit(run.most, input.coverage.size)
        val texts = textIndex.texts()
        val before = replaced?.files(textIndex.slots)
        val checksums = FileChecksums.of(run, slots, texts, textIndex.slots, before.orEmpty()) { step?.advance() }
        val changes = before?.let { IndexChanges.of(run, slots, checksums, it) }
        val whole = if (changes == null) "there is none it can update" else changes.tooMany() ?: try {
            if (update(absolute, Update(run, slots, checksums, changes, textIndex), replaced, steps)) null else "another run replaced it"
        } catch (e: SQLException) {
            "it could not be updated: ${e.message}"
        }
        if (whole != null) {
            steps.note("Index: written whole, as $whole")
            create(absolute, textIndex, steps, checksums, replaced) { run to slots }
        }
    }

    /** The absolute path of the index file, in a folder that exists. */
    private fun Path.checked(): Path = toAbsolutePath().also {
        require(!Files.isDirectory(it)) { "Cannot write the index to $it: it is a folder" }
        Files.createDirectories(it.parent)
    }

    /** Writes a new index of [rows] (the run's and the slots of its files), with the [checksums] of its files, if any. */
    private fun create(
        target: Path, textIndex: SourceTextIndex, steps: WritingSteps, checksums: List<FileChecksums>?, replaced: ReplacedIndex?, rows: () -> Pair<RunRows, LongArray>
    ) = replacing(target, replaced) { temporary ->
        steps.phase(PhaseTimes.WRITING_TABLES)
        steps.progress?.start("write: tables", "creating the tables of the index")
        Files.delete(temporary)
        // One transaction: the tables, the rows, then the secondary indexes (cheaper on loaded tables). With a
        // text index built apart, two: see SourceLines.
        connect(temporary) { connection ->
            execute(connection, tableDdl())
            if (checksums != null) execute(connection, listOf(FILE_CHECKSUM_DDL))
            // The rows are built on this thread and written on the writer's, which has the connection until it finishes. A
            // step ends once its rows are written, so that each phase counts its own.
            RowWriter(connection, "atlas-index rows").use { writer ->
                val waits = Waits(writer)
                steps.phase(PhaseTimes.WRITING_ENTITIES)
                val (run, slots) = rows()
                steps.progress?.start("write: entities", "writing ${run.entities.size} entities and ${run.relations.size} relations")
                GlobalRows(writer).write(run)
                waits.end("entities and relations")
                steps.phase(PhaseTimes.WRITING_FILES)
                val paths = run.paths
                val step = steps.progress?.start("write: rows", "writing the rows of ${paths.size} files, with their source lines", "files", paths.size)
                val fileRows = FileRows(writer, textIndex.slots)
                val sourceLines = SourceLines(writer, run, slots, textIndex.slots)
                fileRows.start(run.ids, run.input.coverage)
                sourceLines.copyIndex(textIndex)
                // One read of each file's facts for both its rows and its lines.
                for ((index, path) in paths.withIndex()) {
                    val facts = run.input.files.get(path)
                    fileRows.writeFile(slots[index], run.input.resolve(facts), run.input.places)
                    sourceLines.write(index, facts)
                    step?.advance()
                }
                fileRows.finish()
                sourceLines.finish()
                if (checksums != null) insertChecksums(writer, slots, checksums, paths.indices)
                writer.finish()
                waits.end("file rows and source lines")
                steps.note("Index rows built on this thread while SQLite writes the earlier ones on its own: $waits")
            }
            steps.phase(PhaseTimes.WRITING_INDEXES)
            val indexes = indexDdl()
            val step = steps.progress?.start("write: indexes", "creating ${indexes.size} indexes", "indexes", indexes.size)
            for (index in indexes) {
                execute(connection, listOf(index))
                step?.advance()
            }
            commit(connection, steps)
        }
        true
    }

    /** What an update writes: the rows of [run] and of the files at [slots], with their [checksums], where they are other than before ([changes]). */
    private class Update(
        val run: RunRows, val slots: LongArray, val checksums: List<FileChecksums>, val changes: IndexChanges, val textIndex: SourceTextIndex
    )

    /** Writes [update] to a copy of [replaced], which then replaces it; false, with nothing done, when [target] is another index by now. */
    private fun update(target: Path, update: Update, replaced: ReplacedIndex, steps: WritingSteps): Boolean = replacing(target, replaced) { temporary ->
        steps.phase(PhaseTimes.WRITING_COPY)
        steps.progress?.start("write: copy", "copying the index, to update the copy")
        Files.copy(target, temporary, StandardCopyOption.REPLACE_EXISTING)
        connect(temporary) { connection ->
            if (ReplacedIndex.runOf(connection) != replaced.run) return@connect false
            val run = update.run
            val changes = update.changes
            RowWriter(connection, "atlas-index rows").use { writer ->
                steps.phase(PhaseTimes.WRITING_ENTITIES)
                steps.progress?.start("write: entities", "writing what changed in ${run.entities.size} entities and ${run.relations.size} relations")
                GlobalRows(writer, replaced).write(run)
                steps.phase(PhaseTimes.WRITING_FILES)
                updateFiles(writer, update, steps)
                writer.finish()
            }
            commit(connection, steps)
            steps.note("Index: updated, with ${changes.files.size} of ${run.paths.size} files written again and ${changes.removed} removed, " +
                "${run.ids.added} entities added and ${run.ids.dropped} removed")
            true
        }
    }

    /** Writes the rows of the files of [update] that changed in place of those they had, and the notes of the whole run. */
    private fun updateFiles(writer: RowWriter, update: Update, steps: WritingSteps) {
        val run = update.run
        val changes = update.changes
        val files = changes.files
        val step = steps.progress?.start("write: rows", "writing the rows of the ${files.size} files that changed", "files", files.size)
        writer.execute {
            it.createStatement().use { statement -> statement.executeUpdate("DELETE FROM coverage_note WHERE file_id IS NULL") }
            FileRows.delete(it, changes.oldRows)
            SourceLines.delete(it, changes.oldLines)
            deleteChecksums(it, changes.oldRows.map { file -> file.slot } + changes.checksums.map { index -> update.slots[index] })
        }
        val fileRows = FileRows(writer, update.textIndex.slots)
        val sourceLines = SourceLines(writer, run, update.slots, update.textIndex.slots)
        fileRows.start(run.ids, run.input.coverage)
        sourceLines.addToIndex()
        val rows = changes.rows.toHashSet()
        val lines = changes.lines.toHashSet()
        val containers = changes.containers.toHashSet()
        for (index in files) {
            val facts = run.input.files.get(run.paths[index])
            if (index in rows) fileRows.writeFile(update.slots[index], run.input.resolve(facts), run.input.places)
            if (index in lines) sourceLines.write(index, facts)
            if (index in containers) sourceLines.writeContainers(index, facts, update.checksums[index].lineCount)
            step?.advance()
        }
        fileRows.finish()
        sourceLines.finish()
        insertChecksums(writer, update.slots, update.checksums, changes.checksums)
    }

    private fun commit(connection: Connection, steps: WritingSteps) {
        steps.phase(PhaseTimes.WRITING_COMMIT)
        steps.progress?.start("write: commit", "committing, then moving the index into place")
        connection.commit()
    }

    private fun insertChecksums(writer: RowWriter, slots: LongArray, checksums: List<FileChecksums>, files: Iterable<Int>) =
        writer.insert("INSERT INTO file_checksum(file_id, rows, text, containers, row_count, line_count, source, keys) VALUES (?,?,?,?,?,?,?,?)").use { insert ->
            for (index in files) {
                insert.setLong(1, slots[index])
                insert.setString(2, checksums[index].rows)
                insert.setString(3, checksums[index].text)
                insert.setString(4, checksums[index].containers)
                insert.setInt(5, checksums[index].rowCount)
                insert.setInt(6, checksums[index].lineCount)
                insert.setString(7, checksums[index].source)
                insert.setBytes(8, LongSet.bytes(checksums[index].keys))
                insert.add()
            }
        }

    private fun deleteChecksums(connection: Connection, slots: List<Long>) = connection.prepareStatement("DELETE FROM file_checksum WHERE file_id = ?").use { delete ->
        for (slot in slots) {
            delete.setLong(1, slot)
            delete.executeUpdate()
        }
    }

    /** Runs [body] on a connection to [file] with the settings of the writing, in a transaction it commits. */
    private fun <T> connect(file: Path, body: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
        // The CHECKs of the schema are made from the enums the rows are written from, so every row meets them;
        // evaluated on each insert, they were most of SQLite's time on the file rows. Readers still see them.
        connection.createStatement().use { it.execute("PRAGMA ignore_check_constraints = ON") }
        writingSettings(connection)
        connection.autoCommit = false
        body(connection)
    }

    /** Has [body] write a temporary file, which then replaces [target], unless it gives false; [replaced] is closed before. */
    private fun replacing(target: Path, replaced: ReplacedIndex?, body: (Path) -> Boolean): Boolean {
        val temporary = Files.createTempFile(target.parent, target.fileName.toString(), TEMPORARY)
        try {
            if (!body(temporary)) return false
            // The writes were not synced: the whole file is, once, before it replaces the index.
            FileChannel.open(temporary, StandardOpenOption.WRITE).use { it.force(true) }
            replaced?.close()
            replace(temporary, target)
            return true
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** How long [writer] and the rows it writes waited for each other, step by step. */
    private class Waits(private val writer: RowWriter) {
        private val waits = ArrayList<String>()
        private var idle = 0L
        private var waited = 0L

        fun end(step: String) {
            waits += "$step: SQLite waited ${writer.idleMillis - idle} ms for rows, the rows ${writer.waitedMillis - waited} ms for SQLite"
            idle = writer.idleMillis
            waited = writer.waitedMillis
        }

        override fun toString() = waits.joinToString("; ")
    }

    /**
     * Moves [temporary] over [target]. On Windows the move fails while another process (the server between two
     * requests is the usual one) has the target open, so it is retried for about [REPLACE_WAIT_MILLIS]; then the
     * error says what the file system answered, and that another process may hold the file.
     */
    private fun replace(temporary: Path, target: Path) {
        val deadline = System.nanoTime() + REPLACE_WAIT_MILLIS * 1_000_000
        while (true) {
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                return
            } catch (e: java.nio.file.FileSystemException) {
                // AccessDeniedException is a FileSystemException.
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException("Cannot replace $target: ${e.javaClass.simpleName}${e.reason?.let { " ($it)" } ?: ""}; another process may have it open", e)
                }
                Thread.sleep(100)
            }
        }
    }

    private const val REPLACE_WAIT_MILLIS = 5_000L

    /** The end of the name of the file an index is written to: a run killed leaves it, and a later one removes it. */
    internal const val TEMPORARY = ".index.tmp"

    /** Creates the empty schema: the tables, then the secondary indexes. */
    fun createSchema(connection: Connection) = com.felipebz.zpa.atlas.writer.createSchema(connection)

    /** The tables, with their inline constraints (`PRIMARY KEY`, `UNIQUE`), in creation order. */
    fun tableDdl(): List<String> = com.felipebz.zpa.atlas.writer.tableDdl()

    /** The secondary indexes, created after the rows are loaded. Readers do not depend on their creation order. */
    fun indexDdl(): List<String> = com.felipebz.zpa.atlas.writer.indexDdl()
}
