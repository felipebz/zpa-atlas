//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path

/**
 * What an entity uses, on a yard whose package reads and writes tables, calls another package, a private procedure of
 * its own and a standalone procedure, takes a sequence, runs dynamic SQL and names what the index cannot find; a trigger
 * and a Forms module call it.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DependenciesTest {
    private val temp: Path = Files.createTempDirectory("atlas-dependencies-test")
    private lateinit var index: AtlasIndex

    private val yardApi = "db:YARD.YARD_API"
    private val move = "db:YARD.YARD_API.MOVE(P_CODE IN VARCHAR2)"
    private val logMove = "db:YARD.YARD_API.LOG_MOVE(P_CODE IN VARCHAR2)@BODY"

    @BeforeAll
    fun build() {
        val sources = temp.resolve("src")
        val app = Files.createDirectories(sources.resolve("app"))
        val forms = Files.createDirectories(sources.resolve("forms"))
        fun write(folder: Path, name: String, text: String) = Files.writeString(folder.resolve(name), text.trimIndent() + "\n")
        write(app, "tables.sql", """
            create table depot (code varchar2(6), name varchar2(20), constraint depot_pk primary key (code));
            create table bin (id number, code varchar2(6), depot_code varchar2(6));
            create table gate_log (code varchar2(6));
            create sequence bin_seq;
        """)
        write(app, "stock_api.pks", """
            create or replace package stock_api is
              function on_hand(p_code varchar2) return number;
            end;
            /
        """)
        write(app, "audit_row.prc", """
            create or replace procedure audit_row(p_code varchar2) is
            begin
              insert into gate_log (code) values (p_code);
            end;
            /
        """)
        write(app, "yard_api.pks", """
            create or replace package yard_api is
              procedure move(p_code varchar2);
            end;
            /
        """)
        write(app, "yard_api.pkb", """
            create or replace package body yard_api is
              procedure log_move(p_code varchar2) is
              begin
                audit_row(p_code);
              end;

              procedure move(p_code varchar2) is
                v_name depot.name%type;
                v_stock number;
              begin
                select name into v_name from depot where code = p_code;
                v_stock := stock_api.on_hand(p_code);
                update bin set code = p_code, id = bin_seq.nextval where depot_code = p_code;
                log_move(p_code);
                audit_row(p_code);
                execute immediate 'delete from gate_log where code = :1' using p_code;
                execute immediate p_code;
                execute immediate 'delete from gate_log where code = ''' || p_code || '''';
                ghost_proc(v_name);
                v_name := nvl(v_name, 'X');
              end;
            end;
            /
        """)
        write(app, "bin_trg.trg", """
            create or replace trigger bin_trg after insert on bin for each row
            begin
              yard_api.move(:new.code);
            end;
            /
        """)
        write(forms, "desk_fmb.xml", """
            <?xml version="1.0" encoding="UTF-8"?>
            <Module version="122010300" xmlns="http://xmlns.oracle.com/Forms"><FormModule Name="DESK">
            <Block Name="CTRL" DatabaseBlock="false">
            <Item Name="CODE" DatabaseItem="false" DataType="Char" MaximumLength="6"/>
            </Block>
            <ProgramUnit Name="READ_CODE" ProgramUnitType="Procedure" ProgramUnitText="PROCEDURE read_code IS&#10;BEGIN&#10;  select code into :ctrl.code from depot where code = 'F1';&#10;  yard_api.move(:ctrl.code);&#10;END;"/>
            </FormModule></Module>
        """)
        val db = temp.resolve("yard.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "YARD", threads = 1))
        index = AtlasIndex(db, sources)
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun uses(key: String, filter: DependencyFilter = DependencyFilter()) = index.dependencies(key, filter).result!!

    /** Each row as its entity's key, count and roles, a member as its key and count. */
    private fun DependencyPage.lines() = rows.map { row ->
        "${row.entity.key} ${row.count} ${row.roles.joinToString(",") { "${it.value}:${it.count}" }}" +
            row.members.joinToString("") { " [${it.entity.key} ${it.count}]" }
    }

    @Test
    fun `a package uses its tables with the columns it reads and writes, the routines it calls and the sequence, not its own`() {
        val page = uses(yardApi)
        assertThat(page.container.key).isEqualTo(yardApi)
        assertThat(page.rows.map { it.entity.key }).containsExactlyInAnyOrder(
            "db:YARD.BIN", "db:YARD.DEPOT", "db:YARD.GATE_LOG", "db:YARD.STOCK_API", "db:YARD.AUDIT_ROW(P_CODE IN VARCHAR2)", "db:YARD.BIN_SEQ"
        )
        val bin = page.rows.single { it.entity.key == "db:YARD.BIN" }
        assertThat(bin.members.associate { it.entity.key to it.roles.map { r -> r.value } }).containsEntry("db:YARD.BIN.CODE", listOf("SQL_UPDATE", "WRITE"))
            .containsEntry("db:YARD.BIN.DEPOT_CODE", listOf("READ"))
        assertThat(page.rows.single { it.entity.key == "db:YARD.STOCK_API" }.members.map { it.entity.key })
            .containsExactly("db:YARD.STOCK_API.ON_HAND(P_CODE IN VARCHAR2)")
        assertThat(page.rows.single { it.entity.key == "db:YARD.AUDIT_ROW(P_CODE IN VARCHAR2)" }.count).isEqualTo(2)
        // The dynamic SQL literal's table keeps where it was read from.
        assertThat(page.rows.single { it.entity.key == "db:YARD.GATE_LOG" }.origins).containsExactly(Count("DYNAMIC_LITERAL", 4))
        assertThat(page.byKind.associate { it.value to it.count }).containsEntry("TABLE", 3).containsEntry("COLUMN", 6).containsEntry("SEQUENCE", 1)
    }

    @Test
    fun `what was not decided is counted by status and reason, and Oracle's built-ins apart`() {
        val page = uses(yardApi)
        assertThat(page.undecided.map { "${it.status} ${it.count}" }).containsExactly("DYNAMIC 2", "UNRESOLVED 1")
        assertThat(page.undecided.single { it.status == "UNRESOLVED" }.names.map { it.written }).containsExactly("ghost_proc")
        assertThat(page.undecided.single { it.status == "UNRESOLVED" }.reasons).containsExactly(Count("NOT_IN_PROJECT", 1))
        assertThat(page.builtIns?.names?.map { it.written }).containsExactly("nvl")
        assertThat(page.uses).isEqualTo(page.rows.sumOf { it.count } + page.undecided.sumOf { it.count } + page.builtIns!!.count)
        assertThat(page.byStatus.sumOf { it.count }).isEqualTo(page.uses)
    }

    @Test
    fun `a dynamic statement whose text was read whole is not undecided, one read with gaps or not read is`() {
        val dynamic = uses(yardApi).undecided.single { it.status == "DYNAMIC" }
        assertThat(dynamic.reasons.map { it.value }).doesNotContain("PARSED").hasSize(2)
        assertThat(uses(yardApi).byStatus.single { it.value == "DYNAMIC" }.count).isEqualTo(2)
    }

    @Test
    fun `a routine's code is its body, and a private procedure of its package is a row of its own`() {
        val routine = uses(move)
        assertThat(routine.container.key).isEqualTo("$move@BODY")
        assertThat(routine.lines()).contains("$logMove 1 CALL:1")
        assertThat(routine.rows.map { it.entity.key }).doesNotContain(yardApi, move)
        assertThat(uses(logMove).lines()).containsExactly("db:YARD.AUDIT_ROW(P_CODE IN VARCHAR2) 1 CALL:1")
    }

    @Test
    fun `a trigger and a Forms module use the package's routine, and a Forms unit the module's item`() {
        assertThat(uses("db:YARD.BIN_TRG").lines()).contains("$yardApi 1 CALL:1 [$move 1]")
        val module = uses("forms:DESK")
        assertThat(module.lines()).contains("$yardApi 1 CALL:1 [$move 1]")
        assertThat(module.rows.map { it.entity.key }).doesNotContain("forms:DESK/CTRL/CODE")
        assertThat(uses("forms:DESK/READ_CODE").rows.map { it.entity.key }).contains("forms:DESK/CTRL/CODE")
    }

    @Test
    fun `every count is the number of uses the occurrence query finds with the same filters`() {
        for (key in listOf(yardApi, move, logMove, "db:YARD.BIN_TRG", "forms:DESK", "forms:DESK/READ_CODE")) {
            val page = uses(key)
            fun found(query: OccurrenceQuery) = index.querySummary(query).result.total
            val decided = setOf("RESOLVED", "UNVERIFIED", "EXTERNAL", "PARTIAL_SOURCE")
            for (row in page.rows) {
                assertThat(found(OccurrenceQuery(entity = row.entity.key, inside = true, container = page.container.key, statuses = decided)))
                    .describedAs("$key: ${row.entity.key}").isEqualTo(row.count)
                for (member in row.members) {
                    assertThat(found(OccurrenceQuery(entity = member.entity.key, container = page.container.key, statuses = decided)))
                        .describedAs("$key: ${member.entity.key}").isEqualTo(member.count)
                }
            }
            for (undecided in page.undecided) for (reason in undecided.reasons) {
                assertThat(found(OccurrenceQuery(container = page.container.key, statuses = setOf(undecided.status), reasons = setOf(reason.value))))
                    .describedAs("$key: ${undecided.status} ${reason.value}").isEqualTo(reason.count)
            }
        }
    }

    @Test
    fun `roles, kinds and paths narrow the uses counted`() {
        val writes = uses(yardApi, DependencyFilter(roles = setOf("WRITE"), kinds = setOf("TABLE", "COLUMN")))
        assertThat(writes.lines()).containsExactly("db:YARD.BIN 2 SQL_UPDATE:2,WRITE:2 [db:YARD.BIN.CODE 1] [db:YARD.BIN.ID 1]")
        assertThat(writes.undecided).isEmpty()
        assertThat(uses("forms:DESK", DependencyFilter(paths = PathFilter(leaveOut = listOf("forms/")))).rows).isEmpty()
    }

    @Test
    fun `an entity without code is refused, and an unknown one has no answer`() {
        assertThatThrownBy { index.dependencies("db:YARD.BIN.CODE") }.isInstanceOf(InvalidQueryException::class.java).hasMessageContaining("COLUMN")
        assertThatThrownBy { index.dependencies("db:YARD.BIN") }.isInstanceOf(InvalidQueryException::class.java).hasMessageContaining("triggers")
        assertThat(index.dependencies("db:YARD.NO_SUCH").result).isNull()
    }
}
