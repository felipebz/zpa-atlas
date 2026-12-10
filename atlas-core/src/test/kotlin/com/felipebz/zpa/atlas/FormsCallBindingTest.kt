//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText

class FormsCallBindingTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `module types select overloads and changing only an item type invalidates its calls`() {
        val source = temp.resolve("src").createDirectory()
        source.resolve("yard_api.pks").writeText("""
            create package yard_api as
              procedure set_value(p_key varchar2, p_value number);
              procedure set_value(p_key varchar2, p_value varchar2);
              procedure set_value(p_key varchar2, p_value date);
              function lookup(p_value yard_keys.quantity%type) return number;
              function lookup(p_value yard_keys.label%type) return number;
            end;
            /
        """.trimIndent())
        val module = source.resolve("yard_fmb.xml")
        fun writeModule(qtyType: String) = module.writeText("""
            <Module Dump="All"><FormModule Name="YARD">
              <Block Name="ENTRY" DatabaseDataBlock="false">
                <Item Name="QTY" DataType="$qtyType"/>
                <Item Name="LABEL" DataType="CHAR"/>
                <Item Name="STAMP" DataType="DATE"/>
                <Item Name="LEGACY" DataType="INTEGER"/>
              </Block>
              <ModuleParameter Name="LIMIT_QTY" ParameterDataType="NUMBER"/>
              <Alert Name="CONFIRM_CHANGE"/>
              <LOV Name="AVAILABLE_LABELS"/>
              <Trigger Name="WHEN-NEW-FORM-INSTANCE" TriggerText="declare n number; begin
                yard_api.set_value('qty', :entry.qty);
                yard_api.set_value('label', :entry.label);
                yard_api.set_value('stamp', :entry.stamp);
                yard_api.set_value('legacy', :entry.legacy);
                yard_api.set_value('limit', :parameter.limit_qty);
                n := yard_api.lookup(:entry.qty);
              end;"/>
            </FormModule></Module>
        """.trimIndent())
        val dictionary = shopTables("YARD_KEYS" to listOf("QUANTITY" to number(), "LABEL" to varchar2(30)))
        fun index(output: Path, incremental: Boolean) = Indexer().index(
            IndexOptions(source, output, compilationSchema = "SHOP", dictionary = dictionary, threads = 2), incremental = incremental
        )
        fun calls(output: Path) = Fixture.query(output, """
            SELECT o.status || '/' || coalesce(o.reason, '-') || '/' || coalesce(e.key, '-')
            FROM occurrence o JOIN source_file f ON f.id=o.file_id LEFT JOIN entity e ON e.id=o.entity_id
            WHERE f.path='yard_fmb.xml' AND o.roles='CALL' ORDER BY o.start_line,o.start_col
        """.trimIndent())
        val incremental = temp.resolve("incremental.db")
        writeModule("NUMBER")
        index(incremental, true)
        val expected = listOf(
            "RESOLVED/-/db:SHOP.YARD_API.SET_VALUE(P_KEY IN VARCHAR2,P_VALUE IN NUMBER)",
            "RESOLVED/-/db:SHOP.YARD_API.SET_VALUE(P_KEY IN VARCHAR2,P_VALUE IN VARCHAR2)",
            "RESOLVED/-/db:SHOP.YARD_API.SET_VALUE(P_KEY IN VARCHAR2,P_VALUE IN DATE)",
            "RESOLVED/-/db:SHOP.YARD_API.SET_VALUE(P_KEY IN VARCHAR2,P_VALUE IN NUMBER)",
            "RESOLVED/-/db:SHOP.YARD_API.SET_VALUE(P_KEY IN VARCHAR2,P_VALUE IN NUMBER)",
            "RESOLVED/-/db:SHOP.YARD_API.LOOKUP(P_VALUE IN YARD_KEYS.QUANTITY%TYPE)"
        )
        assertThat(calls(incremental)).containsExactlyElementsOf(expected)

        writeModule("CHAR")
        index(incremental, true)
        val full = temp.resolve("full.db")
        index(full, false)
        assertThat(calls(incremental)).containsExactlyElementsOf(expected.toMutableList().apply {
            this[0] = expected[1]
            this[5] = "RESOLVED/-/db:SHOP.YARD_API.LOOKUP(P_VALUE IN YARD_KEYS.LABEL%TYPE)"
        })
        val tables = Fixture.query(full, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
        for (table in tables.filterNot { it == "run" || it.startsWith("source_line_") }) {
            val sql = "SELECT rowid, * FROM $table ORDER BY rowid"
            assertThat(Fixture.query(incremental, sql)).describedAs(table).isEqualTo(Fixture.query(full, sql))
        }
    }
}
