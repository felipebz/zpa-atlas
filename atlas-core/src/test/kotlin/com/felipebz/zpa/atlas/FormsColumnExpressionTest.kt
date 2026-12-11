//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.forms.FormsModuleReaders
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path

/**
 * An item whose Column Name is an expression stands for no column: Forms puts the text in the select list of the
 * block's query, so what the expression names is read when the block queries, at a line of the module text after its
 * code. A Column Name that is a name, quoted parts included, stays a column.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FormsColumnExpressionTest {
    private val temp: Path = Files.createTempDirectory("atlas-forms-expression-test")
    private val sources: Path = Files.createDirectories(temp.resolve("src"))
    private val db: Path = temp.resolve("atlas.db")

    @BeforeAll
    fun build() {
        Files.writeString(sources.resolve("pk.sql"), """
            create or replace package pk is
              function f(p number) return number;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("expr_desk_fmb.xml"), EXPR_DESK)
        Files.writeString(sources.resolve("still_desk_fmb.xml"), STILL_DESK)
        val dictionary = shopTables(
            "T" to listOf(
                "ID" to number(), "A" to number(), "B" to number(), "C" to number(), "PLAIN_COL" to number(), "QTY" to number(), "ODD.COL" to number(),
                "NÚMERO" to number()
            )
        )
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", dictionary = dictionary, threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun query(sql: String) = Fixture.query(db, sql)

    /** The line [line] of the module text the indexer builds and `get_source` shows. */
    private fun moduleLine(module: String, line: Int): String {
        val file = "${module.lowercase()}_fmb.xml"
        return FormsModuleReaders.BUILT_IN.text(file, Files.readAllBytes(sources.resolve(file)))!!.lines()[line - 1]
    }

    private fun reads(module: String) = query("""
        SELECT c.key || ' ' || o.roles || ' ' || o.status || ' ' || coalesce(e.key, '-') || ' @' || o.start_line
        FROM occurrence o JOIN entity c ON c.id = o.container_entity_id LEFT JOIN entity e ON e.id = o.entity_id
        JOIN source_file f ON f.id = o.file_id
        WHERE f.path = '${module.lowercase()}_fmb.xml' AND o.origin <> 'FORMS_IMPLICIT' AND c.kind = 'FORMS_ITEM' ORDER BY o.start_line, o.start_col""")

    @Test
    fun `an expression is no column of the table`() {
        assertThat(query("SELECT name FROM entity WHERE parent_id = (SELECT id FROM entity WHERE key = 'db:SHOP.T') ORDER BY name"))
            .containsExactly("A", "B", "C", "ID", "NÚMERO", "ODD.COL", "PLAIN_COL", "QTY")
        assertThat(query("SELECT key FROM entity WHERE kind = 'COLUMN' AND name LIKE '%(%'")).isEmpty()
    }

    @Test
    fun `only the items on a column relate to it and use it without code`() {
        assertThat(query("""
            SELECT f.name || ' ' || t.key FROM relation r JOIN entity f ON f.id = r.from_id JOIN entity t ON t.id = r.to_id
            WHERE r.kind = 'FORMS_ITEM_COLUMN' AND f.key LIKE 'forms:EXPR_DESK/%' ORDER BY 1"""))
            .containsExactly("NATIONAL db:SHOP.T.NÚMERO", "ODD db:SHOP.T.ODD.COL", "PLAIN_COL db:SHOP.T.PLAIN_COL", "QUALIFIED db:SHOP.T.QTY")
        assertThat(query("""
            SELECT DISTINCT c.name FROM occurrence o JOIN entity c ON c.id = o.container_entity_id
            WHERE o.origin = 'FORMS_IMPLICIT' AND c.kind = 'FORMS_ITEM' AND c.key LIKE 'forms:EXPR_DESK/%' ORDER BY 1"""))
            .containsExactly("NATIONAL", "ODD", "PLAIN_COL", "QUALIFIED")
        assertThat(query("SELECT e.name || ' [' || i.column_name || ']' FROM forms_item i JOIN entity e ON e.id = i.entity_id WHERE i.column_id IS NULL AND e.key LIKE 'forms:EXPR_DESK/%' ORDER BY 1"))
            .containsExactly("EITHER [NVL(T.A, T.B)]", "FROM_PK [PK.F(T.ID)]", "OR_ZERO [NVL(T.C, 0)]")
    }

    @Test
    fun `what an expression names is read by its item, at its line of the module text`() {
        val reads = reads("EXPR_DESK")
        assertThat(reads.filter { " READ " in it || " CALL " in it }.map { it.substringBefore(" @") }).containsExactly(
            // This dictionary has no STANDARD: NVL is not resolved.
            "forms:EXPR_DESK/LINES/EITHER CALL UNRESOLVED -",
            "forms:EXPR_DESK/LINES/EITHER READ RESOLVED db:SHOP.T.A",
            "forms:EXPR_DESK/LINES/EITHER READ RESOLVED db:SHOP.T.B",
            "forms:EXPR_DESK/LINES/OR_ZERO CALL UNRESOLVED -",
            "forms:EXPR_DESK/LINES/OR_ZERO READ RESOLVED db:SHOP.T.C",
            "forms:EXPR_DESK/LINES/FROM_PK CALL RESOLVED db:SHOP.PK.F(P IN NUMBER)",
            "forms:EXPR_DESK/LINES/FROM_PK READ RESOLVED db:SHOP.T.ID"
        )
        for (read in reads.filter { " READ " in it || " CALL " in it }) {
            val line = read.substringAfter(" @").toInt()
            val item = read.substringBefore(" ").substringAfterLast('/')
            assertThat(moduleLine("EXPR_DESK", line)).isEqualTo(EXPRESSIONS.getValue(item))
        }
        // No write: Forms would fail to insert or update an expression.
        assertThat(reads.filter { "WRITE" in it }).isEmpty()
    }

    @Test
    fun `the module's code keeps its lines, the expressions come after it`() {
        assertThat(query("""
            SELECT u.kind || ' ' || u.name || ' ' || u.start_line || '-' || u.end_line FROM unit u JOIN source_file f ON f.id = u.file_id
            WHERE f.path = 'expr_desk_fmb.xml' ORDER BY u.start_line""")).containsExactly(
            "FORMS_TRIGGER EXPR_DESK/LINES/POST-QUERY 1-3",
            "SQL_STATEMENT EXPR_DESK/RG 6-7",
            "FORMS_TRIGGER EXPR_DESK/WHEN-NEW-FORM-INSTANCE 9-11",
            "SQL_STATEMENT EXPR_DESK/LINES/EITHER 14-17",
            "SQL_STATEMENT EXPR_DESK/LINES/OR_ZERO 20-23",
            "SQL_STATEMENT EXPR_DESK/LINES/FROM_PK 26-29"
        )
    }

    @Test
    fun `an expression of a block that does not query reads nothing`() {
        assertThat(reads("STILL_DESK")).isEmpty()
        assertThat(query("SELECT key FROM entity WHERE key LIKE '%NVL%'")).isEmpty()
    }

    private companion object {
        val EXPRESSIONS = mapOf("EITHER" to "NVL(T.A, T.B)", "OR_ZERO" to "NVL(T.C, 0)", "FROM_PK" to "PK.F(T.ID)")

        const val EXPR_DESK = """<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="EXPR_DESK">
<Block Name="LINES" QueryDataSourceName="T">
<Item Name="PLAIN_COL"/>
<Item Name="QUALIFIED" ColumnName="T.QTY"/>
<Item Name="EITHER" ColumnName="NVL(T.A, T.B)"/>
<Item Name="OR_ZERO" ColumnName="NVL(T.C, 0)"/>
<Item Name="FROM_PK" ColumnName="PK.F(T.ID)"/>
<Item Name="ODD" ColumnName="T.&quot;ODD.COL&quot;"/>
<Item Name="NATIONAL" ColumnName="T . número"/>
<Trigger Name="POST-QUERY" TriggerText="NULL;"/>
</Block>
<RecordGroup Name="RG" RecordGroupQuery="select id from t"/>
<Trigger Name="WHEN-NEW-FORM-INSTANCE" TriggerText="NULL;"/>
</FormModule></Module>"""

        /** A block that does not allow queries, with an expression item. */
        const val STILL_DESK = """<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="STILL_DESK">
<Block Name="LINES" QueryDataSourceName="T" QueryAllowed="false"><Item Name="EITHER" ColumnName="NVL(T.A, T.B)"/></Block>
</FormModule></Module>"""
    }
}
