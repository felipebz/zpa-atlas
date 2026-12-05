//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.api.project.ProjectExternalDatatype.LengthSemantics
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
 * A concatenation that also adds or subtracts: `+`, `-` and `||` group from left to right, so `a || b + c` is
 * `(a || b) + c`, a number, and `a || b + c || d` a text whose first operand is `a || b + c`.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MixedConcatenationsTest {
    private val temp: Path = Files.createTempDirectory("atlas-mixed-concatenations-test")
    private lateinit var db: Path

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        Files.writeString(sources.resolve("pk_mix.sql"), """
            create or replace package pk_mix as
              procedure run(p_id number);
            end;
            /
            create or replace package body pk_mix as
              procedure run(p_id number) is
                w1 varchar2(5 char); w2 varchar2(5 char); w3 varchar2(5 char); w4 varchar2(5 char);
                n number := 1;
                v varchar2(200);
              begin
                execute immediate 'select ' || n + 1 || ' from dual' into w1;
                execute immediate 'select ' || (n + 1) || ' from dual' into w1;
                v := 'select ' || n + 1 || ' from dual';
                execute immediate v into w1;
                v := 'select ' || (n + 1) || ' from dual';
                execute immediate v into w1;
                select code || n + 1 into w2 from orders where order_id = p_id;
                select code || n + 1 || 'x' into w3 from orders where order_id = p_id;
                select code || (n + 1) into w4 from orders where order_id = p_id;
              end;
            end;
            /
        """.trimIndent() + "\n")
        db = temp.resolve("mix.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", dictionary = shopTables(
            "ORDERS" to listOf("ORDER_ID" to number(10), "CODE" to varchar2(20, LengthSemantics.CHAR))), threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    @Test
    fun `a dynamic text that adds after a concatenation is one expression, its bracketed neighbour a text with a hole`() {
        assertThat(Fixture.query(db, "SELECT start_line || ' ' || reason FROM occurrence WHERE status = 'DYNAMIC' ORDER BY start_line")).containsExactly(
            "11 EXPRESSION",
            "12 PARSED_WITH_HOLES",
            "14 VARIABLE_NO_LITERAL",
            "16 VARIABLE_PARSED_WITH_HOLES"
        )
    }

    @Test
    fun `a select item that adds last is arithmetic, one that concatenates last a concatenation of its last operands`() {
        // code || n + 1: a number. code || n + 1 || 'x': code is in the first operand, not a part of the text.
        assertThat(Fixture.query(db, "SELECT p.target_written || (CASE WHEN p.concatenated = 1 THEN ' ||' ELSE '' END) FROM column_place p"))
            .containsExactly("w4 ||")
        assertThat(Fixture.query(db, "SELECT message FROM coverage_note WHERE kind = 'COLUMN_VALUE_NOT_FOLLOWED' AND message LIKE 'EXPRESSION%' ORDER BY message")
            .map { it.substringBefore(":") }).containsExactly("EXPRESSION_CONCATENATION", "EXPRESSION_OTHER_ARITHMETIC")
    }
}
