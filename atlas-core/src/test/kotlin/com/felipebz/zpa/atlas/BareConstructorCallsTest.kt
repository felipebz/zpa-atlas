//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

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
 * An object type name written without parentheses is a call of the type's constructor without parameters when the type
 * declares one: the same occurrence as `kv_t()`, and an actual of the type. A type that declares none is not a value, and
 * a local declaration of the name takes it first.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BareConstructorCallsTest {
    private val temp: Path = Files.createTempDirectory("atlas-bare-constructor-test")
    private val sources: Path = Files.createDirectories(temp.resolve("src"))
    private lateinit var db: Path

    private val kvType = "db:SHOP.KV_T"

    @BeforeAll
    fun build() {
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("types.sql", """
            create or replace type kv_t as object (n number, constructor function kv_t return self as result);
            /
            create or replace type body kv_t as
              constructor function kv_t return self as result is begin self.n := 0; return; end;
            end;
            /
            create or replace type kv_n_t as object (n number, constructor function kv_n_t(p number) return self as result);
            /
            create or replace type body kv_n_t as
              constructor function kv_n_t(p number) return self as result is begin self.n := p; return; end;
            end;
            /
            create or replace type kv_d_t as object (n number);
            /
            create or replace type kv_box as object (
              id number,
              member procedure put(k varchar2, v varchar2),
              member procedure put(k varchar2, v number),
              member procedure put(k varchar2, v kv_t)
            );
            /
            create or replace type kv_box_n as object (
              id number,
              member procedure put(k varchar2, v varchar2),
              member procedure put(k varchar2, v number),
              member procedure put(k varchar2, v kv_n_t),
              member procedure put(k varchar2, v kv_d_t)
            );
            /
        """)
        write("kv_api.pks", """
            create or replace package kv_api is
              procedure put(k varchar2, v varchar2);
              procedure put(k varchar2, v number);
              procedure put(k varchar2, v kv_t);
            end;
            /
        """)
        write("kv_run.sql", """
            create or replace procedure kv_run(b kv_box, bn kv_box_n) is
              x kv_t;
            begin
              b.put('k', kv_t);
              b.put('k', kv_t());
              x := kv_t;
              kv_api.put('k', kv_t);
              bn.put('k', kv_n_t);
              bn.put('k', kv_d_t);
            end;
            /
            create or replace procedure kv_shadow is
              kv_t varchar2(10);
            begin
              kv_api.put('k', kv_t);
            end;
            /
        """)
        db = temp.resolve("shop.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    private fun lineOf(path: String, text: String, occurrence: Int = 1): Int =
        Files.readAllLines(sources.resolve(path)).withIndex().filter { text in it.value }[occurrence - 1].index + 1

    /** The uses of [path] at [line] but definitions, as `written roles status reason entity`. */
    private fun uses(path: String, line: Int) = Fixture.query(db,
        """SELECT o.written || ' ' || o.roles || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = '$path' AND o.start_line = $line AND o.roles NOT IN ('DEFINITION', 'DECLARATION') ORDER BY o.start_col""")

    private fun typeUses(line: Int) = uses("kv_run.sql", line).filter { it.endsWith(" - $kvType") }

    @Test
    fun `the bare type name is the same call of the type as the constructor written with parentheses`() {
        val bare = typeUses(lineOf("kv_run.sql", "b.put('k', kv_t);"))
        assertThat(bare).containsExactly("kv_t CALL RESOLVED - $kvType")
        assertThat(typeUses(lineOf("kv_run.sql", "b.put('k', kv_t());"))).isEqualTo(bare)
        assertThat(typeUses(lineOf("kv_run.sql", "x := kv_t;"))).isEqualTo(bare)
        assertThat(typeUses(lineOf("kv_run.sql", "kv_api.put('k', kv_t);"))).isEqualTo(bare)
    }

    @Test
    fun `a method and a package procedure overloaded on the type are resolved to it`() {
        val member = "put CALL RESOLVED - db:SHOP.KV_BOX.PUT(K IN VARCHAR2,V IN KV_T)"
        assertThat(uses("kv_run.sql", lineOf("kv_run.sql", "b.put('k', kv_t);"))).contains(member)
        assertThat(uses("kv_run.sql", lineOf("kv_run.sql", "b.put('k', kv_t());"))).contains(member)
        assertThat(uses("kv_run.sql", lineOf("kv_run.sql", "kv_api.put('k', kv_t);")))
            .anyMatch { it.startsWith("kv_api.put CALL RESOLVED - ") && it.endsWith("PUT(K IN VARCHAR2,V IN KV_T)") }
    }

    @Test
    fun `a type without a constructor that has no parameters is no value and records no use of the type`() {
        for (type in listOf("kv_n_t", "kv_d_t")) {
            val line = lineOf("kv_run.sql", "bn.put('k', $type);")
            assertThat(uses("kv_run.sql", line)).noneMatch { it.startsWith("$type ") && it.contains(" RESOLVED ") }
            assertThat(uses("kv_run.sql", line)).anyMatch { it.startsWith("put CALL AMBIGUOUS") }
        }
    }

    @Test
    fun `a local declaration of the name takes it before the type`() {
        assertThat(typeUses(lineOf("kv_run.sql", "kv_api.put('k', kv_t);", occurrence = 2))).isEmpty()
    }
}
