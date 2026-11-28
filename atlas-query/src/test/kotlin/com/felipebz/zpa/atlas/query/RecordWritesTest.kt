//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import kotlin.io.path.writeText

/**
 * The columns a record written whole fills (`insert ... values r`, `update ... set row = r`, `values l(i)` in a
 * `forall`): each takes the record's field at its position, as Oracle pairs them, whatever the fields are named.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RecordWritesTest {
    private val sql = """
        create table crate (crate_id number(6), code varchar2(10));
        create table crate_hist (code varchar2(10), crate_id number(6));
        create or replace procedure keep_history(p_id number) is
          r crate%rowtype;
          h crate_hist%rowtype;
          cursor c is select crate_id, code from crate;
          rc c%rowtype;
          type t_pair is record (a varchar2(10), b number);
          p t_pair;
          type t_rows is table of crate%rowtype;
          l t_rows;
        begin
          select * into r from crate where crate_id = p_id;
          insert into crate values r;
          update crate set row = r where crate_id = p_id;
          insert into crate_hist values r;
          insert into crate values h;
          open c;
          fetch c into rc;
          close c;
          insert into crate_hist values rc;
          insert into crate_hist values p;
          select * bulk collect into l from crate;
          forall i in 1 .. l.count insert into crate_hist values l(i);
          for x in (select code, crate_id from crate) loop
            insert into crate values x;
          end loop;
          insert into crate values missing_rec;
        end;
        /
    """.trimIndent() + "\n"

    private lateinit var index: AtlasIndex

    @BeforeAll
    fun index() {
        val temp = Files.createTempDirectory("atlas-record-writes")
        val sources = temp.resolve("src").also { it.toFile().mkdirs() }
        sources.resolve("history.sql").writeText(sql)
        val db = temp.resolve("history.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        index = AtlasIndex(db, sources)
    }

    private val routine = "db:SHOP.KEEP_HISTORY(P_ID IN NUMBER)"

    private fun groups(key: String) = index.values(key).result!!.map {
        "${it.valueKind} ${it.value} ${it.entity?.key?.removePrefix(routine)} ${it.field} ${it.column?.key} ${it.columnReason} ${it.count}"
    }

    @Test
    fun `a record of the same table's, another table's or a cursor's row, or of a record type, gives the field at each column's position`() {
        assertThat(groups("db:SHOP.CRATE.CODE")).containsExactlyInAnyOrder(
            "FIELD R .R CODE db:SHOP.CRATE.CODE null 2",
            "FIELD H .H CRATE_ID db:SHOP.CRATE_HIST.CRATE_ID null 1",
            "FIELD X null CRATE_ID db:SHOP.CRATE.CRATE_ID null 1",
            "FIELD MISSING_REC null null null RECORD_NOT_KNOWN 1"
        )
        assertThat(groups("db:SHOP.CRATE_HIST.CODE")).containsExactlyInAnyOrder(
            "FIELD R .R CRATE_ID db:SHOP.CRATE.CRATE_ID null 1",
            "FIELD RC .RC CRATE_ID db:SHOP.CRATE.CRATE_ID null 1",
            "FIELD P .P A null null 1",
            "FIELD L(I) .L CRATE_ID db:SHOP.CRATE.CRATE_ID null 1"
        )
    }

    @Test
    fun `the sites of each group are as many as its count`() {
        for (key in listOf("db:SHOP.CRATE.CODE", "db:SHOP.CRATE.CRATE_ID", "db:SHOP.CRATE_HIST.CODE", "db:SHOP.CRATE_HIST.CRATE_ID")) {
            for (group in index.values(key).result!!) {
                val name = NameGroup(group.entity?.key, group.field, group.column?.key, group.columnReason)
                val sites = index.valueSites(key, group.valueKind, group.value, name = name).result!!
                assertThat(sites.rows.size.toLong()).describedAs("$key $group").isEqualTo(group.count)
            }
        }
    }
}
