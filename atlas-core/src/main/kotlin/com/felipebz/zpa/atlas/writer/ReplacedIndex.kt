//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import org.sqlite.SQLiteConfig
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException

/** The index an incremental run replaces, read for the ids its files and its entities keep. */
internal class ReplacedIndex private constructor(private val index: Path) {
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

    private fun <T> read(body: (Connection) -> T): T? = try {
        SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:$index").use(body)
    } catch (_: SQLException) {
        null
    }

    companion object {
        /** The index file [index] when its ids are by [slots]; null when there is none, or none that can be read. */
        fun of(index: Path, slots: FileSlots): ReplacedIndex? =
            if (Files.isRegularFile(index)) ReplacedIndex(index).takeIf { it.hasSlots(slots) } else null
    }
}
