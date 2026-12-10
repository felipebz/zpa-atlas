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

/**
 * An item of a legacy Forms data type such as Integer reaches PL/SQL as a NUMBER, so a call passing it picks the numeric overload.
 */
class FormsLegacyItemTypeTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `an Integer item is typed as a number when it is passed to an overloaded procedure`() {
        val source = temp.resolve("src").createDirectory()
        source.resolve("g_api.pks").writeText("""
            create package g_api as
              procedure p(v number);
              procedure p(v varchar2);
            end;
            /
        """.trimIndent())
        source.resolve("stock_fmb.xml").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="STOCK">
            |<Block Name="BLK" DatabaseBlock="false">
            |<Item Name="QTY" DatabaseItem="false" DataType="Integer"/>
            |<Trigger Name="WHEN-NEW-FORM-INSTANCE" TriggerText="g_api.p(:blk.qty);"/>
            |</Block>
            |</FormModule></Module>""".trimMargin()
        )
        val output = temp.resolve("atlas.db")
        Indexer().index(IndexOptions(source, output, compilationSchema = "SHOP", threads = 1))
        assertThat(Fixture.query(output, """
            SELECT o.status || '/' || coalesce(o.reason, '-') || '/' || coalesce(e.key, '-')
            FROM occurrence o JOIN source_file f ON f.id=o.file_id LEFT JOIN entity e ON e.id=o.entity_id
            WHERE f.path='stock_fmb.xml' AND o.roles='CALL' ORDER BY o.start_line,o.start_col
        """.trimIndent())).containsExactly("RESOLVED/-/db:SHOP.G_API.P(V IN NUMBER)")
    }
}
