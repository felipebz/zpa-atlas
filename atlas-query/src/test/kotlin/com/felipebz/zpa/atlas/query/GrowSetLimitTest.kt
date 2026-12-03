//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

@file:OptIn(ZpaExperimentalApi::class)

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.api.annotations.ZpaExperimentalApi
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionaryKey
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.model.KeyKind
import com.felipebz.zpa.atlas.tableDictionary
import com.felipebz.zpa.atlas.varchar2
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** The time a [GrowSetReader] follows written columns, checked column by column within a round. */
class GrowSetLimitTest {
    @TempDir
    lateinit var temp: Path

    /**
     * ORDERS.DEPOT_CODE references DEPOT.CODE, which SHIPMENT.DEPOT_CODE references too; the code is written into
     * ORDER_LOG, and ORDER_LOG's into ARCHIVE.
     */
    private fun index(): Path {
        val sources = temp.resolve("src")
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("copies.prc"), """
            create or replace procedure copies is
            begin
              insert into order_log (code) select depot_code from orders;
              insert into archive (code) select code from order_log;
            end;
            /
        """.trimIndent() + "\n")
        val code = varchar2(6)
        val tables = tableDictionary(
            "YARD",
            "DEPOT" to listOf("CODE" to code), "ORDERS" to listOf("DEPOT_CODE" to code), "SHIPMENT" to listOf("DEPOT_CODE" to code),
            "ORDER_LOG" to listOf("CODE" to code), "ARCHIVE" to listOf("CODE" to code)
        )
        fun key(name: String, kind: KeyKind, table: String, references: String? = null) =
            DictionaryKey("YARD", name, kind, "YARD", table, listOf(if (table == "DEPOT") "CODE" else "DEPOT_CODE"), true,
                references?.let { "NO ACTION" }, references?.let { "YARD" }, references)
        val keys = listOf(
            key("PK_DEPOT", KeyKind.PRIMARY_KEY, "DEPOT"),
            key("FK_ORDERS_DEPOT", KeyKind.FOREIGN_KEY, "ORDERS", "PK_DEPOT"),
            key("FK_SHIPMENT_DEPOT", KeyKind.FOREIGN_KEY, "SHIPMENT", "PK_DEPOT")
        )
        val db = temp.resolve("yard.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "YARD", dictionary = AtlasDictionary.of("yard", listOf("YARD"), tables.relations, keys = keys), threads = 1))
        return db
    }

    /** The set of ORDERS.DEPOT_CODE at 10, with a clock that moves on by [step] nanoseconds while each column's writes are followed. */
    private fun set(db: Path, step: Long) = DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
        val written = WrittenColumnsReader(connection)
        var now = 0L
        GrowSetReader(connection, written, budgetMillis = 1000, clock = { now }, follow = { id, against, notFollowed ->
            now += step
            written.linksFrom(id, against, notFollowed)
        }).read("db:YARD.ORDERS.DEPOT_CODE", 10)!!
    }

    @Test
    fun `the time runs out partway through a round, the columns not yet followed counted and the members found so far kept`() {
        val db = index()
        val whole = set(db, 0)
        assertThat(whole.members.map { "${it.round} ${it.column.key}" })
            .containsExactly("1 db:YARD.DEPOT.CODE", "1 db:YARD.ORDER_LOG.CODE", "2 db:YARD.ARCHIVE.CODE", "2 db:YARD.SHIPMENT.DEPOT_CODE")
        assertThat(whole.stopped).isNull()
        // Following a column's writes takes 0.6 s: the root and DEPOT.CODE are followed, ORDER_LOG.CODE no longer.
        val cut = set(db, 600_000_000)
        assertThat(cut.members.map { "${it.round} ${it.column.key}" })
            .containsExactly("1 db:YARD.DEPOT.CODE", "1 db:YARD.ORDER_LOG.CODE", "2 db:YARD.SHIPMENT.DEPOT_CODE")
        assertThat(cut.stopped).isEqualTo(
            "Following the written columns took over 1 s: those of 1 column(s) of round 2 were not followed, nor anything past " +
                "that round; ask again from one of the last columns."
        )
    }
}
