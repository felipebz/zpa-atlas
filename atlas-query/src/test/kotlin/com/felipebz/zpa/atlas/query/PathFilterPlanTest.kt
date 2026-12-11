//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * The values of a column that writes of two folders give, with and without a path filter: the same answer as the
 * files kept alone decide, and a statement that still starts from the values, not from every occurrence of every file
 * kept.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PathFilterPlanTest {
    private val temp: Path = Files.createTempDirectory("atlas-path-filter-plan-test")
    private lateinit var db: Path
    private lateinit var index: AtlasIndex

    private val column = "db:SHOP.ITEM.STATE"
    private val legacyOut = PathFilter(leaveOut = listOf("legacy/"))

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) {
            Files.createDirectories(sources.resolve(name).parent)
            Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        }
        write("tables.sql", "create table item (code varchar2(6), state varchar2(1));")
        write("app/ship.prc", """
            create or replace procedure ship_item is
            begin
              insert into item (code, state) values ('A1', 'S');
              update item set state = 'N' where code = 'A1';
            end;
            /
        """)
        write("legacy/old.prc", """
            create or replace procedure old_item is
            begin
              insert into item (code, state) values ('B1', 'S');
              insert into item (code, state) values ('B2', 'X');
            end;
            /
        """)
        db = temp.resolve("shop.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        index = AtlasIndex(db, sources)
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    @Test
    fun `a path filter keeps the values written in the files it keeps`() {
        assertThat(index.values(column).result).containsExactlyInAnyOrder(
            ValueGroup("STRING", "S", 2), ValueGroup("STRING", "N", 1), ValueGroup("STRING", "X", 1))
        assertThat(index.values(column, legacyOut).result).containsExactlyInAnyOrder(ValueGroup("STRING", "S", 1), ValueGroup("STRING", "N", 1))
        assertThat(index.values(column, PathFilter(keep = listOf("legacy/"))).result).containsExactlyInAnyOrder(
            ValueGroup("STRING", "S", 1), ValueGroup("STRING", "X", 1))
        assertThat(index.valueSites(column, "STRING", "S", paths = legacyOut).result!!.rows.map { it.path }).containsExactly("app/ship.prc")
        assertThat(index.valueSites(column, "STRING", "X", paths = legacyOut).result!!.rows).isEmpty()
    }

    @Test
    fun `the values of a column are read from its written values with a path filter as without`() {
        val filters = listOf(PathFilter(), legacyOut, PathFilter(keep = listOf("app/")), PathFilter(keep = listOf("*.prc"), leaveOut = listOf("legacy/")))
        val match = UsageReader.ValueMatch("STRING", "S", false, NameGroup())
        DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
            val reader = UsageReader(connection)
            for (filter in filters) {
                val statements = listOf(reader.valuesStatement(column, filter)!!, reader.valueSitesStatement(column, match, filter)!!)
                for (statement in statements) {
                    assertThat(firstRead(connection, statement)).describedAs("$filter: ${statement.sql}").startsWith("SCAN w")
                }
            }
        }
    }

    /** The plan step the statement runs first: the table it starts from, as `EXPLAIN QUERY PLAN` shows it. */
    private fun firstRead(connection: Connection, statement: UsageReader.Statement): String =
        connection.query("EXPLAIN QUERY PLAN ${statement.sql}", statement.parameters) { it.getInt(2) to it.getString(4) }
            .first { (parent, detail) -> parent == 0 && (detail.startsWith("SCAN") || detail.startsWith("SEARCH")) }.second
}
