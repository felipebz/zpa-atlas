//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.index.LongSet
import com.felipebz.zpa.atlas.model.EntityKind
import com.felipebz.zpa.atlas.model.FileFacts
import com.felipebz.zpa.atlas.model.Role
import com.felipebz.zpa.atlas.model.SourceSpan
import java.sql.Connection

/**
 * The innermost container of each line of a file: the entity [ids] gives, for the keys that contain lines ([containers])
 * and, of those, the [subprograms].
 *
 * A line's container is taken from what the index holds of the file: the span of each `DEFINITION` occurrence of a
 * package, routine, trigger, view, type or cursor, of each `DECLARATION` occurrence of a procedure or function (a
 * specification's subprogram, or a forward declaration), and of each unit with an entity. A line gets the entity of the
 * narrowest of these spans that covers it, comments and blank lines included.
 *
 * That is the container `find_occurrences` gives the occurrences of the line (`occurrence.container_entity_id`), its
 * parameters and types included, with two exceptions:
 * - a subprogram's first line goes to the subprogram, while the occurrence of the subprogram itself there (its
 *   `DEFINITION` or `DECLARATION`) belongs to the enclosing package;
 * - a line shared by two subprograms, or a cursor declared on one line in a specification, goes to one entity only.
 */
internal class LineContainers(private val ids: EntityIds, private val containers: Set<String>, private val subprograms: Set<String>) {
    /** These containers, each key whose id is asked for told as [EntityIds.telling] does. */
    fun telling(asked: MutableSet<String>) = LineContainers(ids.telling(asked), containers, subprograms)

    private val containerHashes by lazy { LongSet.of(containers) }
    private val subprogramHashes by lazy { LongSet.of(subprograms) }

    /** What the entity whose key has the hash [key] is to the lines of a file that declares it: nothing, a container, or one of the subprograms. */
    fun roleOf(key: Long): Int = if (key !in containerHashes) 0 else if (key in subprogramHashes) 2 else 1

    /** The id of the container of each of the [lineCount] lines of [file] (index 0 is line 1), 0 for a line in none. */
    fun of(file: FileFacts, lineCount: Int): LongArray {
        val spans = file.occurrences.filter { occurrence ->
            occurrence.entityKey in containers &&
                (Role.DEFINITION in occurrence.roles || Role.DECLARATION in occurrence.roles && occurrence.entityKey in subprograms)
        }.map { it.entityKey!! to it.span } +
            file.units.mapNotNull { unit -> unit.entityKey?.let { it to unit.span } }
        val result = arrayOfNulls<String>(lineCount)
        val best = arrayOfNulls<SourceSpan>(lineCount)
        for ((key, span) in spans) {
            for (line in span.startLine.coerceAtLeast(1)..span.endLine.coerceAtMost(lineCount)) {
                val current = best[line - 1]
                if (current == null || narrower(span, key, current, result[line - 1]!!)) {
                    best[line - 1] = span
                    result[line - 1] = key
                }
            }
        }
        return LongArray(lineCount) { line -> result[line]?.let(ids::getValue) ?: 0 }
    }

    /** Fewer lines first, then the later start (the inner of two on one line), then the key, for the same answer every run. */
    private fun narrower(span: SourceSpan, key: String, than: SourceSpan, thanKey: String): Boolean {
        val lines = span.endLine - span.startLine
        val thanLines = than.endLine - than.startLine
        if (lines != thanLines) return lines < thanLines
        if (span.startLine != than.startLine) return span.startLine > than.startLine
        if (span.startCol != than.startCol) return span.startCol > than.startCol
        return key < thanKey
    }

    companion object {
        val KINDS = setOf(
            EntityKind.PACKAGE, EntityKind.PROCEDURE, EntityKind.FUNCTION, EntityKind.TRIGGER, EntityKind.VIEW,
            EntityKind.MATERIALIZED_VIEW, EntityKind.TYPE, EntityKind.CURSOR
        )
    }
}

/**
 * The `source_line` rows of the files of [run] at [slots]: each line of each file as decoded for indexing, split as the
 * query side splits a file (`String.lines()`), with its innermost container ([LineContainers]).
 */
internal class SourceLines(private val writer: RowWriter, private val run: RunRows, private val slots: LongArray, private val layout: FileSlots) {
    private var insert: RowInsert? = null

    /**
     * Prepares the lines of an index with none: waits for [textIndex], built apart from the same texts, copies its shadow
     * tables, and leaves only the content rows, with their containers, for [write].
     */
    fun copyIndex(textIndex: SourceTextIndex) {
        check(textIndex.paths == run.paths) { "The text index was built for other files" }
        // ATTACH cannot be in a transaction, nor read a file another connection is still writing: the rows so far
        // are committed, the build waited for, and the rest goes in a new transaction (the file is moved only at the end).
        // The content rows are built while the index is copied.
        writer.execute { connection ->
            connection.autoCommit = true
            textIndex.await()
            connection.prepareStatement("ATTACH DATABASE ? AS ${SourceTextIndex.SCHEMA}").use {
                it.setString(1, textIndex.file.toString())
                it.execute()
            }
            connection.autoCommit = false
            connection.createStatement().use { statement ->
                for (table in COPIED) {
                    statement.execute("DELETE FROM source_line_$table")
                    statement.execute("INSERT INTO source_line_$table SELECT * FROM ${SourceTextIndex.SCHEMA}.source_line_$table")
                }
            }
        }
        insert = writer.insert(INSERT_CONTENT)
    }

    /** Prepares [write] to index the lines it writes, in an index that has those of the other files. */
    fun addToIndex() {
        insert = writer.insert(INSERT_WHOLE)
    }

    /** Writes the lines of the file at [index], with their containers. */
    fun write(index: Int, file: FileFacts) {
        val content = insert ?: return
        val lines = run.input.texts(run.paths[index])?.lines() ?: return
        val containers = run.containers.of(file, lines.size)
        val first = layout.firstRow(slots[index])
        for ((i, line) in lines.withIndex()) {
            if (!hasRow(line)) continue
            content.setLong(1, first + i)
            content.setString(2, line)
            content.setLong(3, slots[index])
            content.setInt(4, i + 1)
            content.setNullableLong(5, containers[i].takeIf { it != 0L })
            content.add()
            writer.flushIfFull()
        }
    }

    /** Writes the containers of the [lineCount] lines of the file at [index], whose text the index has. */
    fun writeContainers(index: Int, file: FileFacts, lineCount: Int) {
        val first = layout.firstRow(slots[index])
        writer.insert("UPDATE source_line_content SET c3 = ? WHERE id = ?").use { update ->
            for ((i, container) in run.containers.of(file, lineCount).withIndex()) {
                update.setNullableLong(1, container.takeIf { it != 0L })
                update.setLong(2, first + i)
                update.add()
                writer.flushIfFull()
            }
        }
    }

    /** Hands over the pending lines. */
    fun finish() {
        insert?.close()
        insert = null
    }

    companion object {
        /** A line through the FTS5 table, which indexes its text. */
        private const val INSERT = "INSERT INTO source_line(rowid, text) VALUES (?,?)"

        /** Every column of a line, into the table FTS5 keeps them in, for a text index built apart ([SourceTextIndex]). */
        private const val INSERT_CONTENT = "INSERT INTO source_line_content(id, c0, c1, c2, c3) VALUES (?,?,?,?,?)"

        /** The shadow tables of `source_line` that hold its index and its settings: all but the content. */
        private val COPIED = listOf("data", "idx", "config")

        /** Every column of a line through the FTS5 table, which indexes its text. */
        private const val INSERT_WHOLE = "INSERT INTO source_line(rowid, text, file_id, line, entity_id) VALUES (?,?,?,?,?)"

        /** Deletes the lines of [files], in the order of their slots, from the index of [connection]. */
        fun delete(connection: Connection, files: List<ReplacedIndex.File>) =
            connection.prepareStatement("DELETE FROM source_line WHERE rowid BETWEEN ? AND ?").use { delete ->
                for (file in files) {
                    delete.setLong(1, file.firstRow)
                    delete.setLong(2, file.lastRow)
                    delete.executeUpdate()
                }
            }

        /** A search needs three characters: a shorter line can never match, and has no row. */
        private fun hasRow(line: String) = line.codePointCount(0, line.length) >= 3

        /**
         * Inserts the lines of the files at [indexes] through `source_line`: what [SourceTextIndex] indexes. The rowid
         * of a file's first line is [firstRow]'s, and the others follow it, a line without a row counted. [text] gives
         * a file's text; [fileDone] is told once each file's lines are given.
         */
        fun insertLines(writer: RowWriter, indexes: Iterable<Int>, firstRow: (Int) -> Long, text: (Int) -> String, fileDone: () -> Unit) {
            writer.insert(INSERT).use { insert ->
                for (index in indexes) {
                    val lines = text(index).lines()
                    val first = firstRow(index)
                    for ((i, line) in lines.withIndex()) {
                        if (!hasRow(line)) continue
                        insert.setLong(1, first + i)
                        insert.setString(2, line)
                        insert.add()
                        writer.flushIfFull()
                    }
                    fileDone()
                }
            }
        }
    }
}
