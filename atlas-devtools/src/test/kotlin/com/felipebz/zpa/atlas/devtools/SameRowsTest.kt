//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.devtools

import com.felipebz.zpa.atlas.Fixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager

class SameRowsTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `two runs over the same corpus are the same, a changed cell is reported with its table and column`() {
        val first = Fixture.index(temp.resolve("first.db"))
        val second = Fixture.index(temp.resolve("second.db"))
        val same = SameRows.compare(first, second)
        assertThat(same.identical).isTrue()
        assertThat(same.lines).anyMatch { it.startsWith("occurrence: same (") }

        DriverManager.getConnection("jdbc:sqlite:$second").use { connection ->
            connection.createStatement().use { it.executeUpdate("UPDATE call_argument SET label = 'CHANGED' WHERE rowid = (SELECT max(rowid) FROM call_argument)") }
        }
        val changed = SameRows.compare(first, second)
        assertThat(changed.identical).isFalse()
        assertThat(changed.lines).anyMatch { it.startsWith("call_argument: row ") && it.contains("differs in label") }
        // A table left out is not compared, and is listed as such.
        val except = SameRows.compare(first, second, setOf("call_argument"))
        assertThat(except.identical).isTrue()
        assertThat(except.lines).contains("call_argument: left out")
    }

    @Test
    fun `ids are compared as the rows they name, and a difference names them`() {
        val first = Fixture.index(temp.resolve("first.db"))
        val second = Fixture.index(temp.resolve("second.db"))
        val rows = Fixture.query(second, "SELECT count(*) FROM occurrence").single()
        fun change(vararg statements: String) = DriverManager.getConnection("jdbc:sqlite:$second").use { connection ->
            connection.createStatement().use { statement -> statements.forEach(statement::executeUpdate) }
        }
        // Every entity with another id, wherever the index names it.
        val named = Fixture.query(second, "SELECT m.name, f.\"from\" FROM sqlite_master m JOIN pragma_foreign_key_list(m.name) f WHERE m.type = 'table' AND f.\"table\" = 'entity'")
            .map { it.substringBefore('\t') to it.substringAfter('\t') }
        change(
            "UPDATE entity SET id = -id", "UPDATE entity SET id = id + 1 - (SELECT min(id) FROM entity)",
            "CREATE TEMP TABLE moved AS SELECT row_number() OVER (ORDER BY key) AS old, id AS new FROM entity",
            "CREATE INDEX temp.moved_old ON moved(old)",
            *named.map { (table, column) -> "UPDATE $table SET $column = -(SELECT new FROM moved WHERE old = $column) WHERE $column IS NOT NULL" }.toTypedArray(),
            *named.map { (table, column) -> "UPDATE $table SET $column = -$column WHERE $column IS NOT NULL" }.toTypedArray(),
            "UPDATE source_line_content SET c3 = (SELECT new FROM moved WHERE old = c3) WHERE c3 IS NOT NULL"
        )
        val moved = SameRows.compare(first, second)
        assertThat(moved.lines.filterNot { ": same (" in it || ": compared as " in it }).isEmpty()
        assertThat(moved.lines).contains("occurrence: same ($rows rows)")

        change("UPDATE occurrence SET entity_id = (SELECT id FROM entity WHERE key = 'db:HR.COMPANY.ID') WHERE id = (SELECT min(id) FROM occurrence WHERE entity_id = (SELECT id FROM entity WHERE key = 'db:HR.COMPANY'))")
        val changed = SameRows.compare(first, second)
        assertThat(changed.identical).isFalse()
        assertThat(changed.lines.single { it.startsWith("occurrence: ") }).endsWith("differs in entity_id: db:HR.COMPANY vs db:HR.COMPANY.ID")

        // Terms left in the full-text index by a line that is gone.
        change(
            "INSERT INTO source_line(text, file_id, line) VALUES ('leftover', 1, 1)",
            "DELETE FROM source_line_content WHERE id = (SELECT max(id) FROM source_line_content)"
        )
        assertThat(SameRows.compare(first, second).lines.single { it.startsWith("source_line_data: ") }).contains(" differs")
    }
}
