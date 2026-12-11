//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

@file:OptIn(ZpaExperimentalApi::class)

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.api.annotations.ZpaExperimentalApi
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.number
import com.felipebz.zpa.atlas.shopTables
import com.felipebz.zpa.atlas.varchar2
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * An OUT parameter keeps the numeric precision of its declared type, so its place is decided by that type; a
 * character parameter has no length of its own and stays with its caller. The callers' arguments are places either way.
 */
class OutParameterPrecisionPlacesTest {
    @TempDir
    lateinit var temp: Path

    private val sql = """
        create or replace package acct_api as
          subtype code3 is number(3);
          procedure get_code(p_id number, p_code out acct.code%type);
          procedure get_ref(p_id number, p_ref out ledger.ref%type);
          procedure get_small(p_id number, p_small out code3);
          procedure get_label(p_id number, p_label out acct.label%type);
          procedure get_count(p_id number, p_count out pls_integer);
        end;
        /
        create or replace package body acct_api as
          procedure get_code(p_id number, p_code out acct.code%type) is
          begin
            select code into p_code from acct where acct_id = p_id;
          end;
          procedure get_ref(p_id number, p_ref out ledger.ref%type) is
          begin
            select code into p_ref from acct where acct_id = p_id;
          end;
          procedure get_small(p_id number, p_small out code3) is
          begin
            select code into p_small from acct where acct_id = p_id;
          end;
          procedure get_label(p_id number, p_label out acct.label%type) is
          begin
            select label into p_label from acct where acct_id = p_id;
          end;
          procedure get_count(p_id number, p_count out pls_integer) is
          begin
            select code into p_count from acct where acct_id = p_id;
          end;
        end;
        /
        create or replace procedure show_all is
          v_code number(8);
          v_ref number(8);
          v_small number(8);
          v_label varchar2(30);
          v_count number(8);
        begin
          acct_api.get_code(1, v_code);
          acct_api.get_ref(1, v_ref);
          acct_api.get_small(1, v_small);
          acct_api.get_label(1, v_label);
          acct_api.get_count(1, v_count);
        end;
        /
    """.trimIndent() + "\n"

    private val functionsSql = """
        create or replace function code_of(p_id number) return ledger.ref%type is
          v acct.code%type;
        begin
          select code into v from acct where acct_id = p_id;
          return v;
        end;
        /
        create or replace function code_any(p_id number) return number is
          v acct.code%type;
        begin
          select code into v from acct where acct_id = p_id;
          return v;
        end;
        /
        create or replace procedure show_results is
          r_of number(8);
          r_any number(8);
        begin
          r_of := code_of(1);
          r_any := code_any(1);
        end;
        /
    """.trimIndent() + "\n"

    private fun places(column: String, size: Int, text: String = sql): List<ColumnPlace> {
        val sources = temp.resolve("src").also { it.toFile().mkdirs() }
        sources.resolve("acct_api.sql").writeText(text)
        val db = temp.resolve("acct.db")
        val dictionary = shopTables(
            "ACCT" to listOf("ACCT_ID" to number(10), "CODE" to number(6), "LABEL" to varchar2(20)),
            "LEDGER" to listOf("REF" to number(4)))
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", dictionary = dictionary, threads = 1))
        return AtlasIndex(db, sources).columnPlaces("db:SHOP.ACCT.$column", PlaceFilter(size, Verdict.entries.toSet())).result!!.rows
    }

    @Test
    fun `a function keeps the numeric precision of its return type, its callers' variables stay places`() {
        val rows = places("CODE", 8, functionsSql)
        val results = rows.filter { it.target?.kind == "FUNCTION" }
        assertThat(results.map { "${it.target?.key} ${it.placeClass} ${it.verdict}" }.single())
            .contains("CODE_OF").endsWith("ANCHORED_ELSEWHERE SMALLER")
        assertThat(results.any { it.target?.key?.contains("CODE_ANY") == true }).isFalse()
        assertThat(rows.filter { it.targetWritten.startsWith("r_") }.map { "${it.targetWritten} ${it.placeClass} ${it.verdict} ${it.source}" })
            .containsExactlyInAnyOrder("r_of FIXED_SIZE FITS RETURNED", "r_any FIXED_SIZE FITS RETURNED")
    }

    @Test
    fun `an OUT parameter with a numeric precision is decided by its type, its callers' arguments stay places`() {
        val rows = places("CODE", 8)
        val byTarget = rows.associateBy { it.targetWritten }
        assertThat(byTarget.getValue("p_code").let { "${it.placeClass} ${it.verdict} ${it.parameterMode}" }).isEqualTo("ANCHORED_TO_COLUMN FOLLOWS OUT")
        assertThat(byTarget.getValue("p_ref").let { "${it.placeClass} ${it.verdict} ${it.parameterMode}" }).isEqualTo("ANCHORED_ELSEWHERE SMALLER OUT")
        assertThat(byTarget.getValue("p_small").let { "${it.placeClass} ${it.verdict} ${it.parameterMode}" }).isEqualTo("FIXED_SIZE SMALLER OUT")
        // A range bounds a PLS_INTEGER as a precision bounds a NUMBER: a value out of it raises, as for a variable.
        assertThat(byTarget.getValue("p_count").let { "${it.placeClass} ${it.verdict} ${it.parameterMode}" }).isEqualTo("FIXED_SIZE UNKNOWN OUT")
        // The value lands in the caller's argument too, which must hold it.
        assertThat(rows.filter { it.targetWritten.startsWith("v_") }.map { "${it.targetWritten} ${it.source}" })
            .containsExactlyInAnyOrder("v_code OUT_ARGUMENT", "v_ref OUT_ARGUMENT", "v_small OUT_ARGUMENT", "v_count OUT_ARGUMENT")
        assertThat(rows.filter { it.targetWritten.startsWith("p_") }.mapNotNull { it.callersNotFollowed }).isEmpty()
    }

    @Test
    fun `an OUT parameter of a character type stays with its caller, whose argument is a place`() {
        val rows = places("LABEL", 30)
        assertThat(rows.map { "${it.targetWritten} ${it.placeClass} ${it.verdict}" }).containsExactlyInAnyOrder(
            "p_label CALLER_DECIDES CALLER_DECIDES", "v_label FIXED_SIZE FITS")
    }
}
