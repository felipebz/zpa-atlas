//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The query blocks of static SQL, how their rows come back, and the comparisons that read a column. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QueryBlocksTest {
    private lateinit var temp: Path
    private lateinit var db: Path

    @BeforeAll
    fun index(@TempDir folder: Path) {
        temp = folder
        val sources = Files.createDirectories(temp.resolve("src"))
        Files.writeString(sources.resolve("depot.sql"), """
            create table depot (yard_id number, depot_no number, name varchar2(30), opened date, constraint depot_pk primary key (yard_id, depot_no));
            create table bin (yard_id number, depot_no number, bin_no number, label varchar2(10));
            create or replace package pk_depot as
              c_main constant number := 1;
              procedure run(p_yard number, p_depot number, p_day date);
            end;
            /
            create or replace package body pk_depot as
              cursor c_depot(cp_yard number, cp_depot number) is
                select d.name from depot d where d.yard_id = cp_yard and d.depot_no = cp_depot;

              procedure run(p_yard number, p_depot number, p_day date) is
                l_name varchar2(30);
                l_count number;
                l_label varchar2(10);
              begin
                -- 1: by the whole key
                select d.name into l_name from depot d where d.yard_id = p_yard and d.depot_no = p_depot;
                -- 2: through a join to a child table
                select b.label into l_label from depot d, bin b
                 where b.yard_id = d.yard_id and b.depot_no = d.depot_no and d.yard_id = p_yard and d.depot_no = p_depot and b.bin_no = c_main;
                -- 3: an aggregate
                select count(*) into l_count from depot d where d.yard_id = p_yard and d.depot_no = p_depot;
                -- 4: the first row
                select d.name into l_name from depot d where d.yard_id = p_yard and rownum = 1;
                -- 5: a scalar subquery correlated by the key
                for r in (select b.label, (select d.name from depot d where d.yard_id = b.yard_id and d.depot_no = b.depot_no) depot_name from bin b) loop
                  null;
                end loop;
                -- 6: the cursor fetched once
                open c_depot(p_yard, p_depot);
                fetch c_depot into l_name;
                close c_depot;
                -- 8, 9, 10, 11
                select d.name into l_name from depot d
                 where d.yard_id in (select b.yard_id from bin b)
                   and d.depot_no = nvl(:p_no, d.depot_no)
                   and (d.name = 'MAIN' or d.name is null)
                   and trunc(d.opened) = p_day;
                begin
                  select d.name into l_name from depot d where d.yard_id = p_yard and d.depot_no = p_depot;
                exception
                  when too_many_rows then null;
                end;
                begin
                  select d.name into l_name from depot d where d.yard_id = p_yard and d.depot_no = p_depot;
                exception
                  when others then null;
                end;
              end;

              procedure loop_all is
              begin
                -- 7: the same cursor in a FOR loop
                for r in c_depot(1, 2) loop
                  null;
                end loop;
              end;
            end;
            /
            create or replace procedure fetch_twice is
              cursor c_one(cp_yard number) is select name from depot where yard_id = cp_yard;
              l_name varchar2(30);
            begin
              open c_one(1);
              fetch c_one into l_name;
              close c_one;
            end;
            /
            create or replace procedure limits(p_y number) is
              v1 varchar2(30); v2 varchar2(30); v3 varchar2(30); v4 varchar2(30); v5 varchar2(30);
            begin
              select name into v1 from depot where yard_id = p_y and rownum < 10;
              select name into v2 from depot where yard_id = p_y and rownum <= 1;
              select name into v3 from depot where yard_id = p_y fetch first 5 rows only;
              select name into v4 from depot where yard_id = p_y fetch first 1 row only;
              select name into v5 from depot where yard_id = p_y and rownum < p_y;
            end;
            /
            create or replace procedure per_row is
              cursor c_two(cp_y number, cp_d number) is select name from depot where yard_id = cp_y and depot_no = cp_d;
              v varchar2(30);
            begin
              for b in (select yard_id, depot_no from bin) loop
                open c_two(b.yard_id, b.depot_no);
                fetch c_two into v;
                close c_two;
              end loop;
            end;
            /
            create or replace package pk_pub is
              procedure op(p number);
              procedure rd(p number);
            end;
            /
            create or replace package body pk_pub is
              cursor c_pub(c_y number) return depot%rowtype is select * from depot where yard_id = c_y;
              procedure op(p number) is begin open c_pub(p); end;
              procedure rd(p number) is r depot%rowtype; begin fetch c_pub into r; end;
            end;
            /
            create or replace procedure log_it(p_text varchar2) is
            begin
              null;
            end;
            /
            create or replace procedure handlers(p_y number, p_d number) is
              w1 varchar2(30); w2 varchar2(30); w3 varchar2(30); n number;
            begin
              begin
                select name into w1 from depot where yard_id = p_y and depot_no = p_d;
              exception
                when others then raise;
              end;
              begin
                select name into w2 from depot where yard_id = p_y and depot_no = p_d;
              exception
                when too_many_rows then log_it('more than one');
              end;
              with w as (select yard_id from depot where depot_no = p_d) select yard_id into n from w;
            exception
              when too_many_rows then raise_application_error(-20001, 'more than one');
            end;
            /
            create or replace procedure grouped(p_y number, p_d number) is
              g1 number; g2 varchar2(30); g3 varchar2(30); g4 varchar2(30);
            begin
              select max(sum(depot_no)) into g1 from depot where yard_id = p_y and depot_no = p_d group by name;
              select max(name) into g2 from depot where yard_id = p_y and depot_no = p_d group by yard_id;
              select max(name) into g3 from depot where yard_id = p_y and depot_no = p_d group by name;
              select max(name) into g4 from depot where (yard_id = p_y or yard_id = 0) group by yard_id;
              for r in (select d.yard_id, d.depot_no, max(b.label) l from depot d, bin b
                         where b.yard_id = d.yard_id and b.depot_no = d.depot_no group by d.yard_id, d.depot_no) loop
                null;
              end loop;
              for r in (select d.yard_id, d.depot_no, max(b.label) l from depot d, bin b
                         where b.yard_id = d.yard_id and b.depot_no = d.depot_no and d.yard_id = p_y and d.depot_no = p_d group by d.yard_id, d.depot_no) loop
                null;
              end loop;
            end;
            /
            create or replace procedure handled(p_y number) is
              w3 varchar2(30);
            begin
              begin
                select name into w3 from depot where yard_id = p_y;
              exception
                when others then raise;
              end;
            exception
              when too_many_rows then null;
            end;
            /
        """.trimIndent())
        db = temp.resolve("atlas.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "YARD", threads = 1))
    }

    /** The blocks of the statement starting at [line]: role, rows, caught by, parent's role. */
    private fun blocks(line: Int) = Fixture.query(db, """
        SELECT b.role, coalesce(b.rows, '-'), coalesce(b.caught_by, '-'), coalesce(p.role, '-')
        FROM query_block b JOIN sql_statement s ON s.id = b.statement_id LEFT JOIN query_block p ON p.id = b.parent_id
        WHERE s.start_line = $line ORDER BY b.id""")

    /** The comparisons of the statement starting at [line]: column, table reference, operator, other side and flags. */
    private fun predicates(line: Int) = Fixture.query(db, """
        SELECT c.written, coalesce(t.written, '-'), p.clause, p.operator, p.negated, p.compared_with, coalesce(e.name, '-'), p.under_or,
               coalesce(p.column_functions, '-'), p.other_function, p.optional
        FROM sql_predicate p JOIN query_block b ON b.id = p.block_id JOIN sql_statement s ON s.id = b.statement_id
        JOIN occurrence c ON c.id = p.column_occurrence_id LEFT JOIN occurrence t ON t.id = p.source_occurrence_id
        LEFT JOIN entity e ON e.id = p.other_entity_id
        WHERE s.start_line = $line ORDER BY c.start_line, c.start_col""")

    /** The first line of the module that holds [text]. */
    private fun line(text: String) = Files.readAllLines(temp.resolve("src/depot.sql")).indexOfFirst { it.contains(text) } + 1

    @Test
    fun `a SELECT INTO by the whole key compares each key column with a parameter`() {
        val at = line("select d.name into l_name from depot d where d.yard_id = p_yard and d.depot_no = p_depot;")
        assertThat(blocks(at)).containsExactly("TOP\tINTO\t-\t-")
        assertThat(predicates(at)).containsExactly(
            "d.yard_id\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_YARD\t0\t-\t0\t0",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_DEPOT\t0\t-\t0\t0"
        )
    }

    @Test
    fun `a join compares the key with the other table's columns, and a named constant is a constant`() {
        val at = line("select b.label into l_label from depot d, bin b")
        assertThat(blocks(at)).containsExactly("TOP\tINTO\t-\t-")
        assertThat(predicates(at)).containsExactly(
            "b.yard_id\tbin\tWHERE\tEQUAL\t0\tCOLUMN\tYARD_ID\t0\t-\t0\t0",
            "d.yard_id\tdepot\tWHERE\tEQUAL\t0\tCOLUMN\tYARD_ID\t0\t-\t0\t0",
            "b.depot_no\tbin\tWHERE\tEQUAL\t0\tCOLUMN\tDEPOT_NO\t0\t-\t0\t0",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tCOLUMN\tDEPOT_NO\t0\t-\t0\t0",
            "d.yard_id\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_YARD\t0\t-\t0\t0",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_DEPOT\t0\t-\t0\t0",
            "b.bin_no\tbin\tWHERE\tEQUAL\t0\tCONSTANT\tC_MAIN\t0\t-\t0\t0"
        )
    }

    @Test
    fun `an aggregate without GROUP BY is one row, and ROWNUM limits the rows`() {
        assertThat(blocks(line("select count(*) into l_count"))).containsExactly("TOP\tONE_ROW\t-\t-")
        val first = line("rownum = 1;")
        assertThat(blocks(first)).containsExactly("TOP\tLIMITED\t-\t-")
        assertThat(predicates(first)).containsExactly("d.yard_id\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_YARD\t0\t-\t0\t0")
    }

    @Test
    fun `a scalar subquery in a select list is correlated by the key with the outer table`() {
        val at = line("for r in (select b.label")
        assertThat(blocks(at)).containsExactly("TOP\tCURSOR_LOOP\t-\t-", "SCALAR\t-\t-\tTOP")
        assertThat(predicates(at)).containsExactly(
            "d.yard_id\tdepot\tWHERE\tEQUAL\t0\tCOLUMN\tYARD_ID\t0\t-\t0\t0",
            "b.yard_id\tbin\tWHERE\tEQUAL\t0\tCOLUMN\tYARD_ID\t0\t-\t0\t0",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tCOLUMN\tDEPOT_NO\t0\t-\t0\t0",
            "b.depot_no\tbin\tWHERE\tEQUAL\t0\tCOLUMN\tDEPOT_NO\t0\t-\t0\t0"
        )
    }

    @Test
    fun `a cursor's query is compared with its parameters, and a cursor fetched once is read once, unless a FOR loop also reads it`() {
        val at = line("select d.name from depot d where d.yard_id = cp_yard")
        assertThat(blocks(at)).containsExactly("TOP\tCURSOR_LOOP\t-\t-")
        assertThat(predicates(at)).containsExactly(
            "d.yard_id\tdepot\tWHERE\tEQUAL\t0\tCURSOR_PARAMETER\t-\t0\t-\t0\t0",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tCURSOR_PARAMETER\t-\t0\t-\t0\t0"
        )
        val once = line("cursor c_one(cp_yard number)")
        assertThat(blocks(once)).containsExactly("TOP\tCURSOR_ONCE\t-\t-")
        assertThat(predicates(once)).containsExactly("yard_id\tdepot\tWHERE\tEQUAL\t0\tCURSOR_PARAMETER\t-\t0\t-\t0\t0")
    }

    @Test
    fun `IN a subquery, an optional filter, a comparison under OR and a function on the column`() {
        val at = line("where d.yard_id in (select b.yard_id from bin b)") - 1
        assertThat(blocks(at)).containsExactly("TOP\tINTO\t-\t-", "PREDICATE\t-\t-\tTOP")
        assertThat(predicates(at)).containsExactly(
            "d.yard_id\tdepot\tWHERE\tIN_SUBQUERY\t0\tSUBQUERY\t-\t0\t-\t0\t0",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\t-\t0\t-\t1\t1",
            "d.depot_no\tdepot\tWHERE\tEQUAL\t0\tSAME_ROW\t-\t0\tNVL\t0\t0",
            "d.name\tdepot\tWHERE\tEQUAL\t0\tLITERAL\t-\t1\t-\t0\t0",
            "d.name\tdepot\tWHERE\tIS_NULL\t0\tNONE\t-\t1\t-\t0\t0",
            "d.opened\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_DAY\t0\tTRUNC\t0\t0"
        )
    }

    @Test
    fun `a SELECT INTO says which enclosing handler catches its rows' error`() {
        val lines = Files.readAllLines(temp.resolve("src/depot.sql"))
        val inner = lines.withIndex().filter { it.value.trim() == "select d.name into l_name from depot d where d.yard_id = p_yard and d.depot_no = p_depot;" }
            .map { it.index + 1 }
        assertThat(inner).hasSize(3)
        assertThat(inner.map { blocks(it).single() }).containsExactly("TOP\tINTO\t-\t-", "TOP\tINTO\tTOO_MANY_ROWS\t-", "TOP\tINTO\tOTHERS\t-")
    }

    @Test
    fun `only a limit of one row is LIMITED, and a SELECT INTO with a larger limit is INTO`() {
        assertThat(blocks(line("rownum < 10;"))).containsExactly("TOP\tINTO\t-\t-")
        assertThat(blocks(line("rownum <= 1;"))).containsExactly("TOP\tLIMITED\t-\t-")
        assertThat(blocks(line("fetch first 5 rows only;"))).containsExactly("TOP\tINTO\t-\t-")
        assertThat(blocks(line("fetch first 1 row only;"))).containsExactly("TOP\tLIMITED\t-\t-")
        assertThat(blocks(line("rownum < p_y;"))).containsExactly("TOP\tINTO\t-\t-")
    }

    @Test
    fun `a cursor opened and fetched once in the same loop body is fetched once`() {
        assertThat(blocks(line("cursor c_two("))).containsExactly("TOP\tCURSOR_ONCE\t-\t-")
    }

    @Test
    fun `a package cursor fetched in a routine that does not open it is read elsewhere`() {
        assertThat(blocks(line("cursor c_pub("))).containsExactly("TOP\tCURSOR_ELSEWHERE\t-\t-")
    }

    @Test
    fun `a handler that raises again does not catch, and one that calls a project routine does`() {
        // The inner handler raises again; the outer one ends in RAISE_APPLICATION_ERROR: nothing catches.
        assertThat(blocks(line("select name into w1"))).containsExactly("TOP\tINTO\t-\t-")
        assertThat(blocks(line("select name into w2"))).containsExactly("TOP\tINTO\tTOO_MANY_ROWS\t-")
        // The inner handler raises again, the outer one catches.
        assertThat(blocks(line("select name into w3"))).containsExactly("TOP\tINTO\tTOO_MANY_ROWS\t-")
    }

    @Test
    fun `a WITH query is nested in the block of the query its clause belongs to`() {
        val at = line("with w as (select yard_id")
        assertThat(blocks(at)).containsExactly("WITH\t-\t-\tTOP", "TOP\tINTO\t-\t-")
        assertThat(predicates(at)).containsExactly("depot_no\tdepot\tWHERE\tEQUAL\t0\tVARIABLE\tP_D\t0\t-\t0\t0")
    }

    @Test
    fun `a GROUP BY returns one row for an aggregate of an aggregate, or when the block fixes every grouped column by equality`() {
        assertThat(blocks(line("into g1"))).containsExactly("TOP\tONE_ROW\t-\t-")
        assertThat(blocks(line("into g2"))).containsExactly("TOP\tONE_ROW\t-\t-")
        assertThat(blocks(line("into g3"))).containsExactly("TOP\tINTO\t-\t-")
        // A comparison under OR does not fix the column.
        assertThat(blocks(line("into g4"))).containsExactly("TOP\tINTO\t-\t-")
        // A join returns a group per depot; the same join with the key fixed by parameters returns one.
        val joins = Files.readAllLines(temp.resolve("src/depot.sql")).withIndex().filter { it.value.contains("max(b.label) l from depot d, bin b") }.map { it.index + 1 }
        assertThat(joins.map { blocks(it).single() }).containsExactly("TOP\tCURSOR_LOOP\t-\t-", "TOP\tONE_ROW\t-\t-")
    }
}
