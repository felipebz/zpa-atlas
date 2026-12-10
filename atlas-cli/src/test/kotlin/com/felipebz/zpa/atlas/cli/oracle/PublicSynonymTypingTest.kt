//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli.oracle

import com.felipebz.zpa.api.project.ProjectExternalColumn
import com.felipebz.zpa.api.project.ProjectExternalDatatype
import com.felipebz.zpa.api.project.ProjectExternalDatatype.LengthSemantics
import com.felipebz.zpa.api.project.ProjectExternalMetadata
import com.felipebz.zpa.api.project.ProjectExternalMethodParameter
import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.api.project.ProjectExternalSubprogram
import com.felipebz.zpa.api.project.ProjectExternalSubprogramParameter
import com.felipebz.zpa.api.project.ProjectExternalSynonym
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.oracle.metadata.OracleMetadataRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/**
 * A dictionary view and a dictionary package that a source names without their schema, so that only a public synonym
 * reaches them: zpa types a column of the view and the result of a function of the package, and binds the overload they
 * select, only when the metadata holds the public synonyms, as the request of the settings asks.
 */
class PublicSynonymTypingTest {
    @TempDir
    lateinit var temp: Path

    private val settings = OracleSettings("jdbc:oracle:thin:@//db.example.com:1521/hr", "hr", "", listOf("HR"), emptyList())

    private val synonyms = listOf(
        DictionarySynonym("PUBLIC", "ALL_OBJECTS", "SYS", "ALL_OBJECTS", "VIEW"),
        DictionarySynonym("PUBLIC", "DBMS_LOB", "SYS", "DBMS_LOB", "PACKAGE")
    )

    @Test
    fun `a name reached only through a public synonym is typed when the request of the settings brought the public synonyms`() {
        assertThat(calls(settings.request())).containsExactly("RESOLVED G_API.PUT(P_V IN VARCHAR2)", "RESOLVED G_API.PUT(P_V IN VARCHAR2)")
    }

    @Test
    fun `without the public synonyms the same calls bind no overload`() {
        assertThat(calls(OracleMetadataRequest.builder().schema("HR").build())).hasSize(2).noneMatch { it.startsWith("RESOLVED") }
    }

    private fun datatype(name: String) = ProjectExternalDatatype.of(name, null, null, null, null, null)

    private fun parameter(name: String, type: String, defaulted: Boolean = false) =
        ProjectExternalSubprogramParameter.of(name, ProjectExternalMethodParameter.Mode.IN, datatype(type), null, defaulted)

    private fun column(name: String, position: Int) =
        ProjectExternalColumn.of(name, position, ProjectExternalDatatype.of("VARCHAR2", null, 128, LengthSemantics.BYTE, null, null))

    /**
     * The metadata the acquisition of [request] gives to the session of `HR`: the view the loader asks for by name, as the
     * end of the synonym the sources write, and, only when the request asks for every public synonym, those synonyms with
     * the package they reach.
     */
    private fun acquired(request: OracleMetadataRequest): ProjectExternalMetadata {
        val builder = ProjectExternalMetadata.builder("fixture").completeSchema("HR")
            .relation(ProjectExternalRelation.view("SYS", "ALL_OBJECTS", true, listOf(column("OWNER", 1), column("OBJECT_NAME", 2))))
        if (request.publicSynonyms && request.publicSynonymTargets.isEmpty()) {
            builder.synonym(ProjectExternalSynonym.of("PUBLIC", "ALL_OBJECTS", "SYS", "ALL_OBJECTS", null))
                .synonym(ProjectExternalSynonym.of("PUBLIC", "DBMS_LOB", "SYS", "DBMS_LOB", null))
                .subprogram(
                    ProjectExternalSubprogram.function(
                        "SYS", "DBMS_LOB", "SUBSTR", 1,
                        listOf(parameter("LOB_LOC", "CLOB"), parameter("AMOUNT", "INTEGER", true), parameter("OFFSET", "INTEGER", true)), datatype("VARCHAR2")
                    )
                )
                .subprogram(
                    ProjectExternalSubprogram.function(
                        "SYS", "DBMS_LOB", "SUBSTR", 2,
                        listOf(parameter("LOB_LOC", "BLOB"), parameter("AMOUNT", "INTEGER", true), parameter("OFFSET", "INTEGER", true)), datatype("RAW")
                    )
                )
                .completePublicSynonyms()
        }
        return builder.build()
    }

    /** The status and the entity of each call of `g_api.put` the sources make, in source order. */
    private fun calls(request: OracleMetadataRequest): List<String> {
        val sources = Files.createDirectories(temp.resolve("src"))
        Files.writeString(sources.resolve("g_api.sql"), API)
        Files.writeString(sources.resolve("p_scan.sql"), SCAN)
        val output = temp.resolve("atlas.db")
        val dictionary = AtlasDictionary.lookupOnly(
            acquired(request), setOf("HR"), synonyms, mapOf("HR" to mapOf("G_API" to "PACKAGE", "P_SCAN" to "PROCEDURE"))
        )
        Indexer().index(IndexOptions(sources, output, compilationSchema = "HR", dictionary = dictionary, threads = 1))
        return DriverManager.getConnection("jdbc:sqlite:$output").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    """SELECT o.status || ' ' || coalesce(replace(e.key, 'db:HR.', ''), '-') FROM occurrence o
                       LEFT JOIN entity e ON e.id = o.entity_id
                       WHERE o.written = 'g_api.put' AND o.roles LIKE '%CALL%' ORDER BY o.start_line, o.start_col"""
                ).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
            }
        }
    }

    private companion object {
        const val API = """create or replace package g_api as
  procedure put(p_v varchar2);
  procedure put(p_v number);
  procedure put(p_v date);
end;
/
create or replace package body g_api as
  procedure put(p_v varchar2) is begin null; end;
  procedure put(p_v number) is begin null; end;
  procedure put(p_v date) is begin null; end;
end;
/
"""

        const val SCAN = """create or replace procedure p_scan(l_text clob) is
begin
  for r in (select owner, object_name from all_objects) loop
    g_api.put(r.object_name);
  end loop;
  g_api.put(dbms_lob.substr(l_text, 4000, 1));
end;
/
"""
    }
}
