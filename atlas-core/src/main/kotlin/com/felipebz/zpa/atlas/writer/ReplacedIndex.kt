//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.writer.ReplacedIndex.Companion.of
import com.felipebz.zpa.atlas.index.LongSet
import org.sqlite.SQLiteConfig
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException

/**
 * The index an incremental run replaces, read for the ids its files and its entities keep, and for what an update of it
 * has to change. It stays open, and is the same index whatever replaces the file meanwhile, until [close].
 */
internal class ReplacedIndex private constructor(private val connection: Connection) : AutoCloseable by connection {
    /**
     * A file of the index at [slot]: its rows have the ids from [firstRow] to [lastRow], where the next file's start, and
     * [checksums] tell what they are.
     */
    class File(val slot: Long, val firstRow: Long, val lastRow: Long, val checksums: FileChecksums)

    /** When the run that wrote it started and ended: no two runs of an index have the same. */
    val run: String? = read { runOf(it) }

    /** The slot of each file, by path; null when it cannot be read. */
    fun slots(): Map<String, Long>? = read { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT path, id FROM source_file").use { rows ->
                buildMap { while (rows.next()) put(rows.getString(1), rows.getLong(2)) }
            }
        }
    }

    /** Tells [entity] the key and the id of each entity; false when they cannot all be read. */
    fun entities(entity: (key: String, id: Long) -> Unit): Boolean = read { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT key, id FROM entity").use { rows -> while (rows.next()) entity(rows.getString(1), rows.getLong(2)) }
        }
        true
    } ?: false

    /**
     * The files by path, when the index can be updated: its tables and indexes are those this build writes, and it has
     * the checksums of every file. Null when it has to be written again.
     */
    fun files(slots: FileSlots): Map<String, File>? = read { connection ->
        if (!hasThisSchema(connection)) return@read null
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """SELECT f.path, f.id, lead(f.id) OVER (ORDER BY f.id), c.rows, c.text, c.containers, c.row_count, c.line_count, c.source, c.keys
                   FROM source_file f LEFT JOIN file_checksum c ON c.file_id = f.id ORDER BY f.id"""
            ).use { rows ->
                val files = HashMap<String, File>()
                while (rows.next()) {
                    val checksum = rows.getString(4) ?: return@read null
                    val next = rows.getLong(3).takeUnless { rows.wasNull() }
                    files[rows.getString(1)] = File(
                        rows.getLong(2), slots.firstRow(rows.getLong(2)), next?.let { slots.firstRow(it) - 1 } ?: Long.MAX_VALUE,
                        FileChecksums(checksum, rows.getString(5), rows.getString(6), rows.getInt(7), rows.getInt(8), rows.getString(9), LongSet.hashes(rows.getBytes(10)))
                    )
                }
                files
            }
        }
    }

    /** The rows of [table], [columns] of each, in the order of its first [keys] columns. */
    fun rows(table: String, columns: List<String>, keys: Int): Rows {
        val order = columns.take(keys).joinToString()
        return Rows(connection.createStatement().executeQuery("SELECT ${columns.joinToString()} FROM $table ORDER BY $order"), columns.size)
    }

    /** The rows of [results], [width] values each, one after another. */
    class Rows(private val results: ResultSet, private val width: Int) : AutoCloseable {
        fun next(): Array<Any?>? = if (results.next()) Array(width) { results.getObject(it + 1) } else null

        override fun close() = results.statement.close()
    }

    /** Whether it is of this build's schema, with ids by file slot: an index of an earlier build numbers its rows from 1. */
    private fun hasSlots(slots: FileSlots): Boolean = read { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """SELECT (SELECT schema_version FROM run),
                          (SELECT min(id) FROM (SELECT min(id) AS id FROM unit UNION ALL SELECT min(id) FROM sql_statement UNION ALL SELECT min(id) FROM occurrence))"""
            ).use { rows ->
                rows.next()
                val version = rows.getInt(1)
                val first = rows.getLong(2)
                version == AtlasWriter.SCHEMA_VERSION && (rows.wasNull() || first > slots.block)
            }
        }
    } ?: false

    /** Whether the tables and indexes are the ones this build creates, whatever the schema version says; the tables FTS5 makes aside. */
    private fun hasThisSchema(connection: Connection): Boolean = connection.createStatement().use { statement ->
        statement.executeQuery("SELECT sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'source\\_line\\_%' ESCAPE '\\'").use { rows ->
            buildSet { while (rows.next()) add(rows.getString(1)) } == (tableDdl() + FILE_CHECKSUM_DDL + indexDdl()).toSet()
        }
    }

    private fun <T> read(body: (Connection) -> T): T? = try {
        body(connection)
    } catch (_: SQLException) {
        null
    }

    companion object {
        /** The index file [index] when its ids are by [slots], for the caller to close; null when there is none, or none that can be read. */
        fun of(index: Path, slots: FileSlots): ReplacedIndex? {
            if (!Files.isRegularFile(index)) return null
            val replaced = try {
                ReplacedIndex(SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:$index"))
            } catch (_: SQLException) {
                return null
            }
            if (replaced.hasSlots(slots)) return replaced
            replaced.close()
            return null
        }

        /** The [run] of the index of [connection]. */
        fun runOf(connection: Connection): String? = connection.createStatement().use { statement ->
            statement.executeQuery("SELECT started_at || ' ' || finished_at FROM run").use { rows -> if (rows.next()) rows.getString(1) else null }
        }
    }
}
