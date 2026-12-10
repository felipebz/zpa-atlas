//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** A dictionary synonym whose target is a standalone subprogram created in the sources: its keys carry a signature. */
class DictionarySynonymTargetTest {
    @TempDir
    lateinit var temp: Path

    private val sources = """
        create or replace function zz_s(p varchar2) return date is begin return sysdate; end;
        /
        create or replace procedure zz_p(p varchar2) is begin null; end;
        /
        create or replace package g_api as
          procedure put(p varchar2);
          procedure put(p number);
          procedure put(p date);
        end;
        /
        create or replace package body g_api as
          procedure put(p varchar2) is begin null; end;
          procedure put(p number) is begin null; end;
          procedure put(p date) is begin null; end;
        end;
        /
        create or replace procedure p_use is
        begin
          g_api.put(zz_pub('abc'));
          g_api.put(zz_priv('abc'));
          zz_proc_syn('abc');
        end;
        /
    """.trimIndent() + "\n"

    private fun index(): Path {
        val dir = Files.createDirectories(temp.resolve("src"))
        Files.writeString(dir.resolve("all.sql"), sources)
        val db = temp.resolve("target.db")
        val dictionary = AtlasDictionary.of("target", listOf("YARD"), emptyList(),
            synonyms = listOf(
                DictionarySynonym("PUBLIC", "ZZ_PUB", "YARD", "ZZ_S", "FUNCTION"),
                DictionarySynonym("YARD", "ZZ_PRIV", "YARD", "ZZ_S", "FUNCTION"),
                DictionarySynonym("PUBLIC", "ZZ_PROC_SYN", "YARD", "ZZ_P", "PROCEDURE")
            ),
            objects = mapOf("YARD" to mapOf("ZZ_PRIV" to "SYNONYM", "ZZ_S" to "FUNCTION", "ZZ_P" to "PROCEDURE", "G_API" to "PACKAGE", "P_USE" to "PROCEDURE"),
                "PUBLIC" to mapOf("ZZ_PUB" to "SYNONYM", "ZZ_PROC_SYN" to "SYNONYM")))
        Indexer().index(IndexOptions(dir, db, compilationSchema = "YARD", dictionary = dictionary, threads = 1))
        return db
    }

    private fun targetOf(db: Path, synonym: String) = Fixture.query(db,
        "SELECT t.key FROM relation r JOIN entity f ON f.id = r.from_id JOIN entity t ON t.id = r.to_id " +
            "WHERE f.key = '$synonym' AND r.kind = 'SYNONYM_FOR'")

    private fun calledEntity(db: Path, written: String) = Fixture.query(db,
        "SELECT e.key || ' ' || o.status FROM occurrence o JOIN entity e ON e.id = o.entity_id WHERE o.roles = 'CALL' AND o.written = '$written'")

    @Test
    fun `a synonym of a standalone function relates to the function the call reaches`() {
        val db = index()
        val function = Fixture.query(db, "SELECT key FROM entity WHERE kind = 'FUNCTION' AND name = 'ZZ_S' AND parent_id IS NULL").single()
        assertThat(calledEntity(db, "zz_pub")).containsExactly("$function RESOLVED")
        assertThat(targetOf(db, "db:PUBLIC.ZZ_PUB")).containsExactly(function)
        assertThat(Fixture.query(db, "SELECT e.key FROM occurrence o JOIN entity e ON e.id = o.entity_id WHERE o.roles = 'CALL' AND o.written = 'g_api.put' ORDER BY o.start_line, o.id").first())
            .contains("DATE")
    }

    @Test
    fun `a private synonym of a standalone function relates to the function`() {
        val db = index()
        val function = Fixture.query(db, "SELECT key FROM entity WHERE kind = 'FUNCTION' AND name = 'ZZ_S' AND parent_id IS NULL").single()
        assertThat(calledEntity(db, "zz_priv")).containsExactly("$function RESOLVED")
        assertThat(targetOf(db, "db:YARD.ZZ_PRIV")).containsExactly(function)
    }

    @Test
    fun `a synonym of a standalone procedure relates to the procedure`() {
        val db = index()
        val procedure = Fixture.query(db, "SELECT key FROM entity WHERE kind = 'PROCEDURE' AND name = 'ZZ_P' AND parent_id IS NULL").single()
        assertThat(calledEntity(db, "zz_proc_syn")).containsExactly("$procedure RESOLVED")
        assertThat(targetOf(db, "db:PUBLIC.ZZ_PROC_SYN")).containsExactly(procedure)
    }
}
