//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.index.HistoryFile
import org.assertj.core.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.sql.DriverManager

/**
 * A reader refuses an index of another [AtlasWriter.SCHEMA_VERSION]: this checks that the schema the writer creates
 * (tables, columns, constraints with the values of the stored enums, indexes) is the one recorded for its version, so
 * that a change to it raises the version.
 */
class IndexSchemaVersionTest {
    @Test
    fun `the schema is the one recorded for its version`() {
        val digest = DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            createSchema(connection)
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT type, name, sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY type, name").use { rows ->
                    sha256(buildString { while (rows.next()) append(rows.getString(1)).append(' ').append(rows.getString(2)).append('\n').append(rows.getString(3)).append('\n') })
                }
            }
        }
        val version = AtlasWriter.SCHEMA_VERSION
        val recorded = HistoryFile.read(HISTORY)["$version"]
        val raise = "raise SCHEMA_VERSION to ${version + 1} in AtlasWriter and AtlasIndex, and add the line \"${version + 1} $digest\" to $HISTORY " +
            "(an existing index then needs a new index run)"
        when (recorded) {
            null -> fail<Unit>("No schema is recorded for version $version (digest $digest): add the line \"$version $digest\" to $HISTORY, or $raise.")
            digest -> Unit
            else -> fail<Unit>("The index schema changed (digest $digest, recorded $recorded for version $version): $raise.")
        }
    }

    private companion object {
        const val HISTORY = "index-schema-versions.txt"
    }
}
