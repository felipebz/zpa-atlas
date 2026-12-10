//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.api.project.ProjectExternalMetadata
import com.felipebz.zpa.api.project.ProjectExternalSynonym
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * A routine STANDARD or DBMS_STANDARD declares is the routine a one-segment name reaches: a public synonym of the same
 * name, held only by zpa's metadata, is not followed, and no entity or relation is written for it. A public synonym of
 * any other name is followed.
 */
class StandardRoutineSynonymCallsTest {
    @TempDir
    lateinit var temp: Path

    private lateinit var db: Path

    private val sources = """
        create or replace function zz_n(p number) return date is begin return sysdate; end;
        /
        create or replace function zz_s(p varchar2) return date is begin return sysdate; end;
        /
        create or replace procedure zz_p(p varchar2) is begin null; end;
        /
        create or replace function zz_lu return varchar2 is begin return 'x'; end;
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
          l_user varchar2(30);
        begin
          g_api.put(exp(1));
          g_api.put(length('abc'));
          g_api.put(zz_pub('abc'));
          zz_pp('x');
          l_user := login_user;
        end;
        /
    """.trimIndent() + "\n"

    @BeforeEach
    fun index() {
        val dir = Files.createDirectories(temp.resolve("src"))
        Files.writeString(dir.resolve("all.sql"), sources)
        db = temp.resolve("target.db")
        val metadata = ProjectExternalMetadata.builder("fixture").completeSchema("YARD")
            .synonym(ProjectExternalSynonym.of("PUBLIC", "EXP", "YARD", "ZZ_N", null))
            .synonym(ProjectExternalSynonym.of("PUBLIC", "LENGTH", "YARD", "ZZ_S", null))
            .synonym(ProjectExternalSynonym.of("PUBLIC", "ZZ_PUB", "YARD", "ZZ_S", null))
            .synonym(ProjectExternalSynonym.of("PUBLIC", "ZZ_PP", "YARD", "ZZ_P", null))
            .synonym(ProjectExternalSynonym.of("PUBLIC", "LOGIN_USER", "YARD", "ZZ_LU", null))
            .completePublicSynonyms()
            .build()
        val objects = mapOf("YARD" to mapOf("ZZ_N" to "FUNCTION", "ZZ_S" to "FUNCTION", "ZZ_P" to "PROCEDURE", "ZZ_LU" to "FUNCTION",
            "G_API" to "PACKAGE", "P_USE" to "PROCEDURE"))
        val dictionary = AtlasDictionary.lookupOnly(metadata, setOf("YARD"), emptyList(), objects)
        Indexer().index(IndexOptions(dir, db, compilationSchema = "YARD", dictionary = dictionary, threads = 1))
    }

    private fun calledEntity(written: String) = Fixture.query(db,
        "SELECT coalesce(e.key, '-') || ' ' || o.status FROM occurrence o LEFT JOIN entity e ON e.id = o.entity_id " +
            "WHERE o.roles LIKE '%CALL%' AND o.written = '$written'")

    private fun targetOf(synonym: String) = Fixture.query(db,
        "SELECT t.key FROM relation r JOIN entity f ON f.id = r.from_id JOIN entity t ON t.id = r.to_id " +
            "WHERE f.key = '$synonym' AND r.kind = 'SYNONYM_FOR'")

    private fun functionKey(name: String) =
        Fixture.query(db, "SELECT key FROM entity WHERE kind IN ('FUNCTION', 'PROCEDURE') AND name = '$name' AND parent_id IS NULL").single()

    @Test
    fun `a call named like a STANDARD routine does not reach the public synonym`() {
        val reached = setOf(functionKey("ZZ_N"), functionKey("ZZ_S"))
        for (written in listOf("exp", "length")) {
            assertThat(calledEntity(written)).hasSize(1).noneMatch { entry -> reached.any { entry.startsWith("$it ") } }
        }
        assertThat(Fixture.query(db, "SELECT key FROM entity WHERE key IN ('db:PUBLIC.EXP', 'db:PUBLIC.LENGTH', 'db:PUBLIC.LOGIN_USER')")).isEmpty()
        assertThat(Fixture.query(db, "SELECT f.key FROM relation r JOIN entity f ON f.id = r.from_id WHERE r.kind = 'SYNONYM_FOR' AND f.key IN ('db:PUBLIC.EXP', 'db:PUBLIC.LENGTH')")).isEmpty()
    }

    @Test
    fun `a name read without parentheses that DBMS_STANDARD declares does not reach the public synonym`() {
        assertThat(Fixture.query(db, "SELECT key FROM entity WHERE key = 'db:PUBLIC.LOGIN_USER'")).isEmpty()
        assertThat(Fixture.query(db, "SELECT o.id FROM occurrence o JOIN entity e ON e.id = o.entity_id WHERE o.written = 'login_user' AND e.name = 'ZZ_LU'")).isEmpty()
    }

    @Test
    fun `a public synonym of any other name is followed`() {
        assertThat(calledEntity("zz_pub")).containsExactly("${functionKey("ZZ_S")} RESOLVED")
        assertThat(targetOf("db:PUBLIC.ZZ_PUB")).containsExactly(functionKey("ZZ_S"))
        assertThat(calledEntity("zz_pp")).containsExactly("${functionKey("ZZ_P")} RESOLVED")
        assertThat(targetOf("db:PUBLIC.ZZ_PP")).containsExactly(functionKey("ZZ_P"))
    }
}
