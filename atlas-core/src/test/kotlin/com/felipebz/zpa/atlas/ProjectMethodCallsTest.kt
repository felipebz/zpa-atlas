//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas

import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ProjectMethodCallsTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `project bindings decide overloads and reject calls while a local method keeps its target`() {
        val sources = sources()
        val db = temp.resolve("index.db")
        index(sources, db, incremental = true)
        val original = calls(db)
        assertThat(original).contains(
            "box.sql:24 RESOLVED - db:SHOP.BOX_T.TAG(P IN NUMBER)",
            "box.sql:25 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:34 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:35 RESOLVED - db:SHOP.BOX_T.TAG(P IN NUMBER)",
            "box.sql:36 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:37 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:40 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:42 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:43 RESOLVED - db:SHOP.BOX_T.NUM(P IN PLS_INTEGER)",
            "box.sql:44 UNRESOLVED WRONG_KIND -",
            "box.sql:45 UNRESOLVED NO_APPLICABLE_CANDIDATE -",
            "box.sql:46 RESOLVED - db:SHOP.CRATE_T.RANK_VALUE(P IN PLS_INTEGER)",
            "box.sql:47 AMBIGUOUS AMBIGUOUS -",
            "box.sql:48 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)",
            "box.sql:49 RESOLVED - db:SHOP.CRATE_T.MAKE(P IN NUMBER)",
            "box.sql:50 UNRESOLVED NO_APPLICABLE_CANDIDATE -",
            "box.sql:51 UNRESOLVED NO_APPLICABLE_CANDIDATE -",
            "box.sql:52 UNRESOLVED INVALID_NOTATION -",
            "box.sql:53 RESOLVED - db:SHOP.BOX_T.TAG(P IN NUMBER)",
            "box.sql:54 UNRESOLVED NO_APPLICABLE_CANDIDATE -",
            "dock.tpb:4 UNRESOLVED NO_APPLICABLE_CANDIDATE -",
            "dock.tpb:5 UNRESOLVED NO_APPLICABLE_CANDIDATE -",
            "dock.tpb:6 RESOLVED - db:SHOP.CRATE_T.TAG(P IN VARCHAR2)"
        )

        val spec = sources.resolve("box.sql")
        Files.writeString(spec, Files.readString(spec).replace("tag(p varchar2)", "tag(p char)"))
        index(sources, db, incremental = true)
        val full = temp.resolve("full.db")
        index(sources, full)
        assertSameIndex(db, full)
        assertThat(calls(db)).contains("dock.tpb:6 RESOLVED - db:SHOP.CRATE_T.TAG(P IN CHAR)")
    }

    private fun sources(): Path = Files.createDirectory(temp.resolve("src")).also { sources ->
        for (name in listOf("box.sql", "dock.tps", "dock.tpb")) {
            javaClass.getResourceAsStream("/method-bindings/$name")!!.use { Files.copy(it, sources.resolve(name)) }
        }
    }

    private fun index(sources: Path, output: Path, incremental: Boolean = false) =
        Indexer().index(IndexOptions(sources, output, compilationSchema = "SHOP", threads = 1), incremental = incremental)

    private fun calls(db: Path) = Fixture.query(db,
        """SELECT f.path || ':' || o.start_line || ' ' || o.status || ' ' || coalesce(o.reason, '-') || ' ' || coalesce(e.key, '-')
           FROM occurrence o JOIN source_file f ON f.id = o.file_id LEFT JOIN entity e ON e.id = o.entity_id
           WHERE o.roles = 'CALL' ORDER BY f.path, o.start_line, o.start_col""")

    /** The rows of both are the same, with every entity by its key: its id depends on the runs before. */
    private fun assertSameIndex(incremental: Path, full: Path) {
        val tables = Fixture.query(full, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
        for (table in tables.filterNot { it == "run" || it.startsWith("source_line_") }) {
            val entities = Fixture.query(full, "SELECT \"from\" FROM pragma_foreign_key_list('$table') WHERE \"table\" = 'entity'") +
                if (table == "source_line") listOf("entity_id") else emptyList()
            val columns = Fixture.query(full, "SELECT name FROM pragma_table_info('$table')").filterNot { table == "entity" && it == "id" }
                .map { if (it in entities) "(SELECT key FROM entity WHERE id = t.$it)" else "t.$it" }
            val sql = "SELECT ${columns.joinToString()} FROM $table t"
            assertThat(Fixture.query(incremental, sql).sorted()).describedAs(table).isEqualTo(Fixture.query(full, sql).sorted())
        }
    }
}
