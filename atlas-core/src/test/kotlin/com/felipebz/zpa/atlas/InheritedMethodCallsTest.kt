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
 * Which method a call reaches when a subtype declares an overload of a supertype's method, through `SELF` and through
 * the type, and which methods a plain name reaches from a static and from a member method.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InheritedMethodCallsTest {
    private val temp: Path = Files.createTempDirectory("atlas-inherited-methods-test")
    private lateinit var db: Path

    @BeforeAll
    fun build() {
        val sources = Files.createDirectories(temp.resolve("src"))
        fun write(name: String, text: String) = Files.writeString(sources.resolve(name), text.trimIndent() + "\n")
        write("crate_types.sql", """
            create or replace type base_t as object (n number,
              member procedure note(p number),
              static procedure mk(p number)
            ) not final;
            /
            create or replace type sub_t under base_t (
              member procedure note(p date),
              static procedure mk(p date),
              member procedure run
            );
            /
            create or replace type body sub_t as
              member procedure note(p date) is begin null; end;
              static procedure mk(p date) is begin null; end;
              member procedure run is
              begin
                self.note(1);
                self.note(sysdate);
                self.note(null);
              end;
            end;
            /
            create or replace procedure call_mk is begin sub_t.mk(1); end;
            /
        """)
        write("gate_types.sql", """
            create or replace type gate_t as object (n number,
              member procedure tag(p varchar2),
              member procedure init(p varchar2)
            ) not final;
            /
            create or replace type dock_t under gate_t (
              member procedure tag(p number),
              member procedure init(p varchar2, q number := null),
              member procedure run
            );
            /
            create or replace type body dock_t as
              member procedure tag(p number) is begin null; end;
              member procedure init(p varchar2, q number := null) is begin null; end;
              member procedure run is
              begin
                self.tag('5');
                self.init('x');
              end;
            end;
            /
        """)
        write("yard_t.sql", """
            create or replace type yard_t as object (n number,
              static function f1 return number,
              static function f2 return number,
              member function m return number,
              static function s_to_m return number
            );
            /
            create or replace type body yard_t as
              static function f1 return number is begin return 1; end;
              static function f2 return number is begin return f1; end;
              member function m return number is begin return f1; end;
              static function s_to_m return number is begin return m; end;
            end;
            /
        """)
        db = temp.resolve("crate.db")
        Indexer().index(IndexOptions(sources, db, threads = 1))
    }

    @AfterAll
    fun clean() {
        temp.toFile().deleteRecursively()
    }

    /** Each call of [path] as `line written status reason entity [candidates]`. */
    private fun calls(path: String) = Fixture.query(db,
        """SELECT o.start_line || ' ' || o.written || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-') ||
                  coalesce(' [' || (SELECT group_concat(k.key, ' | ') FROM (SELECT ce.key FROM occurrence_candidate oc
                  JOIN entity ce ON ce.id = oc.entity_id WHERE oc.occurrence_id = o.id ORDER BY ce.key) k) || ']', '')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE f.path = '$path' AND o.roles = 'CALL' ORDER BY o.start_line, o.start_col""")

    @Test
    fun `through self and through the type a supertype's overload is a candidate, and the actual chooses`() {
        assertThat(calls("crate_types.sql")).containsExactly(
            "17 self.note RESOLVED - db:~.BASE_T.NOTE(P IN NUMBER)",
            "18 self.note RESOLVED - db:~.SUB_T.NOTE(P IN DATE)",
            "19 self.note AMBIGUOUS AMBIGUOUS - [db:~.BASE_T.NOTE(P IN NUMBER) | db:~.SUB_T.NOTE(P IN DATE)]",
            "23 sub_t.mk RESOLVED - db:~.BASE_T.MK(P IN NUMBER)"
        )
    }

    @Test
    fun `a supertype's method that takes the actual as it is wins over a subtype's that needs it converted, else the nearest`() {
        assertThat(calls("gate_types.sql")).containsExactly(
            "17 self.tag RESOLVED - db:~.GATE_T.TAG(P IN VARCHAR2)",
            "18 self.init RESOLVED - db:~.DOCK_T.INIT(P IN VARCHAR2,Q IN NUMBER)"
        )
    }

    @Test
    fun `a plain name reaches a static method from a static one only, and a member method from a member one only`() {
        assertThat(calls("yard_t.sql")).containsExactly(
            "10 f1 RESOLVED - db:~.YARD_T.F1() RETURN NUMBER",
            // Oracle rejects a static method called on the instance, so the call stays unresolved.
            "11 f1 UNRESOLVED LOCAL_SUBPROGRAM -"
            // Line 12 names the member method m alone inside a static function: Oracle reads it as a call of m without
            // an instance and rejects it (wrong number or types of arguments). zpa decides no binding for the name and
            // gives no candidate, so no call is recorded.
        )
    }
}
