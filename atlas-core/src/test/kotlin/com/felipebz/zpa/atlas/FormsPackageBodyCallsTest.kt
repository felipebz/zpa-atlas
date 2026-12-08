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
 * A call in the body of a package a Forms module declares: the module is no part of the database project, and the
 * package's specification is another program unit of the module, so the specification decides what the body's names mean.
 */
class FormsPackageBodyCallsTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `the calls in the body of a module's package are typed by its column anchors and its cursor's fields`() {
        val source = temp.resolve("src").createDirectory()
        source.resolve("yard_t.sql").writeText("create table yard_t (id number(6), at date, code varchar2(4));\n")
        source.resolve("g_api.pks").writeText("""
            create package g_api as
              procedure set_value(k varchar2, v varchar2);
              procedure set_value(k varchar2, v number);
              procedure set_value(k varchar2, v date);
            end;
            /
        """.trimIndent())
        val nl = "&amp;#10;"
        val specification = "PACKAGE pack_copy IS${nl}  PROCEDURE run;${nl}END;"
        val body = listOf(
            "PACKAGE BODY pack_copy IS",
            "  CURSOR cur IS SELECT yard_t.id, yard_t.at FROM yard_t WHERE yard_t.code = :ctl.code;",
            "  PROCEDURE run IS",
            "    v_at yard_t.at%TYPE;",
            "  BEGIN",
            "    FOR r IN cur LOOP",
            "      g_api.set_value('ID', r.id);",
            "    END LOOP;",
            "    g_api.set_value('AT', v_at);",
            "  END;",
            "END;"
        ).joinToString(nl)
        source.resolve("yard_fmb.xml").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="YARD">
            |<Block Name="CTL" DatabaseBlock="false">
            |<Item Name="CODE" DatabaseItem="false" DataType="Char" MaximumLength="4"/>
            |</Block>
            |<ProgramUnit Name="PACK_COPY" ProgramUnitText="$specification"/>
            |<ProgramUnit Name="PACK_COPY" ProgramUnitText="$body"/>
            |</FormModule></Module>""".trimMargin()
        )
        val output = temp.resolve("atlas.db")
        Indexer().index(
            IndexOptions(
                source, output, compilationSchema = "SHOP", threads = 1,
                dictionary = shopTables("YARD_T" to listOf("ID" to number(6), "AT" to date(), "CODE" to varchar2(4)))
            )
        )
        assertThat(Fixture.query(output, """
            SELECT o.status || '/' || coalesce(o.reason, '-') || '/' || coalesce(e.key, '-')
            FROM occurrence o JOIN source_file f ON f.id=o.file_id LEFT JOIN entity e ON e.id=o.entity_id
            WHERE f.path='yard_fmb.xml' AND o.roles='CALL' ORDER BY o.start_line,o.start_col
        """.trimIndent())).containsExactly(
            "RESOLVED/-/db:SHOP.G_API.SET_VALUE(K IN VARCHAR2,V IN NUMBER)",
            "RESOLVED/-/db:SHOP.G_API.SET_VALUE(K IN VARCHAR2,V IN DATE)"
        )
    }
}
