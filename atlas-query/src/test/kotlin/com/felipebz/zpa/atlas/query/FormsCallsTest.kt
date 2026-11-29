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
 * The calls of a Forms module's own program units: each argument bound to its parameter, positional or named, of a
 * standalone routine or of a package's member; an overload the call does not decide left unbound; and what follows from
 * it, the columns written from a column passed and the callers of an `OUT` parameter.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FormsCallsTest {
    private val sql = """
        create table crate (crate_id number(6), code varchar2(10));
        create table bin (code varchar2(10));
        create table shelf (code varchar2(10));
        create table lot (code varchar2(20));
        create table dock (code varchar2(10));
    """.trimIndent() + "\n"

    private fun unit(name: String, text: String) = """      <ProgramUnit Name="$name" ProgramUnitText="${xml(text)}"/>"""

    private fun xml(text: String) = text.trimIndent().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace("\n", "&#10;")

    private val module = """
        <?xml version = '1.0' encoding = 'UTF-8'?>
        <Module version="122010300" xmlns="http://xmlns.oracle.com/Forms">
           <FormModule Name="DEPOT_DESK" Title="Depot desk">
              <Block Name="CRATE" QueryDataSourceName="CRATE">
                 <Item Name="CRATE_ID"/>
                 <Item Name="CODE"/>
                 <Trigger Name="POST-QUERY" TriggerText="${xml("""
                    DECLARE
                      v_code varchar2(5);
                      v_other varchar2(5);
                    BEGIN
                      keep_code(:crate.code);
                      relay_code(:crate.code);
                      depot_util.keep(p_note => 'x', p_code => :crate.code);
                      depot_util.pick(:crate.code);
                      pack_x.run(:crate.code);
                      fetch_code(:crate.crate_id, v_code);
                      depot_util.find(:crate.crate_id, v_other);
                    END;
                 """)}"/>
              </Block>
        ${unit("KEEP_CODE", """
            PROCEDURE keep_code(p_code varchar2) IS
            BEGIN
              insert into bin (code) values (p_code);
            END;
        """)}
        ${unit("RELAY_CODE", """
            PROCEDURE relay_code(p_relay varchar2) IS
            BEGIN
              hand_code(p_relay);
            END;
        """)}
        ${unit("HAND_CODE", """
            PROCEDURE hand_code(p_hand varchar2) IS
            BEGIN
              insert into dock (code) values (p_hand);
            END;
        """)}
        ${unit("FETCH_CODE", """
            PROCEDURE fetch_code(p_id number, p_code OUT varchar2) IS
            BEGIN
              select code into p_code from crate where crate_id = p_id;
            END;
        """)}
        ${unit("DEPOT_UTIL", """
            PACKAGE depot_util IS
              PROCEDURE keep(p_code varchar2, p_note varchar2 DEFAULT NULL, p_tag varchar2 DEFAULT NULL);
              PROCEDURE pick(p varchar2);
              PROCEDURE pick(p number);
              PROCEDURE find(p_id number, p_code OUT varchar2);
              PROCEDURE find(p_id varchar2, p_code OUT varchar2);
            END;
        """)}
        ${unit("DEPOT_UTIL", """
            PACKAGE BODY depot_util IS
              PROCEDURE keep(p_code varchar2, p_note varchar2 DEFAULT NULL, p_tag varchar2 DEFAULT NULL) IS
              BEGIN
                insert into shelf (code) values (p_code);
              END;
              PROCEDURE pick(p varchar2) IS
              BEGIN
                insert into lot (code) values (p);
              END;
              PROCEDURE pick(p number) IS
              BEGIN
                NULL;
              END;
              PROCEDURE find(p_id number, p_code OUT varchar2) IS
              BEGIN
                select code into p_code from crate where crate_id = p_id;
              END;
              PROCEDURE find(p_id varchar2, p_code OUT varchar2) IS
              BEGIN
                p_code := NULL;
              END;
            END;
        """)}
           </FormModule>
        </Module>
    """.trimIndent() + "\n"

    private lateinit var index: AtlasIndex

    @BeforeAll
    fun index() {
        val temp = Files.createTempDirectory("atlas-forms-calls")
        val sources = temp.resolve("src").also { it.toFile().mkdirs() }
        sources.resolve("depot.sql").writeText(sql)
        sources.resolve("depot_desk_fmb.xml").writeText(module)
        val db = temp.resolve("depot.db")
        Indexer().index(IndexOptions(sources, db, compilationSchema = "SHOP", threads = 1))
        index = AtlasIndex(db, sources)
    }

    private fun arguments(name: String) = index.queryOccurrences(OccurrenceQuery(name = name, roles = setOf("CALL")), null, 10).result.rows
        .flatMap { row -> row.arguments.map { "${row.written} ${it.ordinal} ${it.label ?: "-"} ${it.parameter?.key?.removePrefix("forms:DEPOT_DESK/") ?: "unbound"}" } }

    @Test
    fun `an argument is bound to the parameter of the routine the call decides, positional or named`() {
        assertThat(arguments("keep_code")).containsExactly("keep_code 1 - KEEP_CODE.P_CODE")
        assertThat(arguments("fetch_code")).containsExactly("fetch_code 1 - FETCH_CODE.P_ID", "fetch_code 2 - FETCH_CODE.P_CODE")
        // A member of the package: its call is the package's, its arguments its routine's; a parameter left to its default.
        assertThat(arguments("depot_util")).contains(
            "depot_util.keep 1 P_NOTE DEPOT_UTIL.KEEP(P_CODE IN VARCHAR2,P_NOTE IN VARCHAR2,P_TAG IN VARCHAR2).P_NOTE",
            "depot_util.keep 2 P_CODE DEPOT_UTIL.KEEP(P_CODE IN VARCHAR2,P_NOTE IN VARCHAR2,P_TAG IN VARCHAR2).P_CODE",
            // Two overloads take one argument: the call does not decide.
            "depot_util.pick 1 - unbound"
        )
    }

    @Test
    fun `a column passed to a program unit is followed into the columns its parameter is written to`() {
        val page = index.writtenColumns("db:SHOP.CRATE.CODE").result!!
        assertThat(page.rows.map { "${it.column.key} ${it.via} ${it.parameter?.key?.substringAfterLast('.')}" })
            .contains("db:SHOP.BIN.CODE PARAMETER P_CODE", "db:SHOP.SHELF.CODE PARAMETER P_CODE", "db:SHOP.DOCK.CODE PARAMETER P_HAND")
            .noneMatch { it.startsWith("db:SHOP.LOT.CODE") }
        // Through two program units: the first parameter the value is passed to, then the one it is written from.
        assertThat(page.rows.single { it.column.key == "db:SHOP.DOCK.CODE" }.passedThrough?.map { it.key })
            .containsExactly("forms:DEPOT_DESK/RELAY_CODE.P_RELAY")
        // The undecided overload stays counted as an argument not bound; a routine in no source, whose call the index did
        // not resolve though it keys it, as a call not resolved.
        assertThat(page.notFollowed).contains(Count("ARGUMENT_NOT_BOUND", 1), Count("CALL_NOT_RESOLVED", 1))
    }

    @Test
    fun `a column read into an OUT parameter of a program unit gives its caller's argument`() {
        val rows = index.columnPlaces("db:SHOP.CRATE.CODE", PlaceFilter(verdicts = Verdict.entries.toSet())).result!!.rows
        assertThat(rows.map { "${it.source} ${it.targetWritten} ${it.placeClass} ${it.verdict} ${it.callersNotFollowed}" })
            .contains("SELECT_INTO p_code CALLER_DECIDES CALLER_DECIDES null", "OUT_ARGUMENT v_code FIXED_SIZE SMALLER null")
        // The undecided overload's OUT parameter: its call binds no argument, so its caller is not followed.
        assertThat(rows.filter { it.targetWritten == "p_code" }.map { "${it.target?.key?.removePrefix("forms:DEPOT_DESK/")} ${it.callersNotFollowed}" })
            .containsExactlyInAnyOrder("FETCH_CODE.P_CODE null", "DEPOT_UTIL.FIND(P_ID IN NUMBER,P_CODE OUT VARCHAR2).P_CODE FORMS_CODE")
        assertThat(rows.map { it.targetWritten }).doesNotContain("v_other")
        assertThat(index.writtenColumns("db:SHOP.CRATE.CODE").result!!.notFollowed).contains(Count("CALLERS_NOT_FOLLOWED", 1))
    }
}
