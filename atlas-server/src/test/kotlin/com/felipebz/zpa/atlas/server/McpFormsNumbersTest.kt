//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.query.AtlasIndex
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** A number column's value in Forms numeric items and in texts, through MCP, on a yard module. */
class McpFormsNumbersTest {
    private val temp: Path get() = ServerFixture.temp

    /**
     * Bins, read by two base-table blocks into number items of maximum length 6 and 10 (the weight, `NUMBER(10,2)`,
     * into one of 10), and by a program unit into a number item with a mask, an integer item, a character item, and
     * the label (text) into a number item; a procedure reads the bin into two texts.
     */
    private fun yard(): AtlasIndex {
        val folder = temp.resolve("yard-numbers")
        val output = folder.resolve("yard.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("bins.sql"), "create table bins (bin_id number(6), weight number(10,2), label varchar2(4));\n")
        Files.writeString(sources.resolve("yard_codes.prc"), """
            create or replace procedure yard_codes is
              v_short varchar2(5);
              v_long varchar2(10);
            begin
              select bin_id into v_short from bins where rownum = 1;
              select bin_id into v_long from bins where rownum = 1;
            end;
            /
        """.trimIndent() + "\n")
        val nl = "&#10;"
        val reads = listOf("bin_id" to "masked_id", "bin_id" to "int_id", "bin_id" to "char_id", "label" to "label_num")
            .joinToString("") { (column, item) -> "  select $column into :ctrl.$item from bins where rownum = 1;$nl" }
        Files.writeString(sources.resolve("yard_fmb.xml"), """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="YARD_DESK">
            |<Block Name="BINS_A" QueryDataSourceName="BINS">
            |<Item Name="BIN_ID" DataType="Number" MaximumLength="6"/>
            |<Item Name="WEIGHT" DataType="Number" MaximumLength="10"/>
            |</Block>
            |<Block Name="BINS_B" QueryDataSourceName="BINS">
            |<Item Name="BIN_ID" DataType="Number" MaximumLength="10"/>
            |</Block>
            |<Block Name="CTRL" DatabaseBlock="false">
            |<Item Name="MASKED_ID" DatabaseItem="false" DataType="Number" MaximumLength="12" FormatMask="9990"/>
            |<Item Name="INT_ID" DatabaseItem="false" DataType="Integer" MaximumLength="8"/>
            |<Item Name="CHAR_ID" DatabaseItem="false" DataType="Char" MaximumLength="30"/>
            |<Item Name="LABEL_NUM" DatabaseItem="false" DataType="Number" MaximumLength="10"/>
            |</Block>
            |<ProgramUnit Name="READ_BINS" ProgramUnitType="Procedure" ProgramUnitText="PROCEDURE read_bins IS${nl}BEGIN$nl$reads${nl}END;"/>
            |</FormModule></Module>""".trimMargin())
        Indexer().index(IndexOptions(sources, output, compilationSchema = "YARD", threads = 1))
        return AtlasIndex(output, sources)
    }

    /** Each place as `target class declaredType verdict[ reason] fitsUpTo length[ mask]`. */
    private suspend fun places(client: io.modelcontextprotocol.kotlin.sdk.client.Client, key: String): List<String> {
        val result = client.call("find_column_places", args { put("key", key); put("size", 8) }).json().jsonObject["result"]!!.jsonObject
        return result["rows"]!!.jsonArray.map { it.jsonObject }.map { row ->
            fun text(name: String) = row[name]?.jsonPrimitive?.content
            listOfNotNull(text("targetWritten"), text("placeClass"), text("declaredType"), text("verdict"), text("verdictReason"),
                "upTo=${text("fitsUpTo")}", "length=${text("length")}", text("maskDigits")?.let { "mask=$it" }).joinToString(" ")
        }
    }

    @Test
    fun `a number is sized by the characters it shows in a Forms numeric item and in a text`() = mcp(yard()) { client ->
        assertThat(places(client, "db:YARD.BINS.BIN_ID")).containsExactlyInAnyOrder(
            // A base-table block's number item: Forms refuses a number longer than its maximum length.
            "YARD/BINS_A/BIN_ID FIXED_SIZE NUMBER SMALLER upTo=6 length=6",
            "YARD/BINS_B/BIN_ID FIXED_SIZE NUMBER FITS upTo=10 length=10",
            // Room for the digits, but the mask shows four: ######.
            ":ctrl.masked_id FIXED_SIZE NUMBER MASKED upTo=4 length=12 mask=4",
            ":ctrl.int_id FIXED_SIZE INTEGER FITS upTo=8 length=8",
            // Eight digits in thirty characters.
            ":ctrl.char_id FIXED_SIZE CHAR FITS upTo=30 length=30",
            "v_short FIXED_SIZE varchar2(5) SMALLER upTo=5 length=5",
            "v_long FIXED_SIZE varchar2(10) FITS upTo=10 length=10"
        )
        // NUMBER(10,2) at 8 digits before the point: 8 digits, the point and 2 decimals, 11 characters.
        assertThat(places(client, "db:YARD.BINS.WEIGHT")).containsExactly("YARD/BINS_A/WEIGHT FIXED_SIZE NUMBER SMALLER upTo=7 length=10")
        // A text's digits are not known.
        assertThat(places(client, "db:YARD.BINS.LABEL")).containsExactly(":ctrl.label_num FIXED_SIZE NUMBER UNKNOWN OTHER_KIND upTo=null length=10")
    }
}
