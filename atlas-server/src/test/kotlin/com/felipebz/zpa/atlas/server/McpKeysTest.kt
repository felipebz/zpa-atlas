//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

@file:OptIn(ZpaExperimentalApi::class)

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.api.annotations.ZpaExperimentalApi
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.DictionaryKey
import com.felipebz.zpa.atlas.index.IndexOptions
import com.felipebz.zpa.atlas.index.Indexer
import com.felipebz.zpa.atlas.model.KeyKind
import com.felipebz.zpa.atlas.number
import com.felipebz.zpa.atlas.query.AtlasIndex
import com.felipebz.zpa.atlas.tableDictionary
import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The foreign keys followed from table to table, and the source of an entity, through MCP, on a documents module. */
class McpKeysTest {
    private val temp: Path get() = ServerFixture.temp

    /**
     * Documents and their children: lines (the foreign key inside their primary key), tags (inside a unique key), notes
     * (in no key) and versions (partly inside their primary key); lots under the lines' key, and files under the
     * versions' key; a line refers to its parent line and to its current lot, which refers back to the line. Links
     * reference documents twice (from and to), their key holding one of the two, with marks under it; line notes
     * reference a document in no key and a line inside their key, with tags under it. An archive table is created by
     * the sources, the others only given by the dictionary.
     */
    private fun documents(): AtlasIndex {
        val folder = temp.resolve("documents")
        val output = folder.resolve("documents.db")
        val sources = folder.resolve("src")
        if (Files.exists(output)) return AtlasIndex(output, sources)
        Files.createDirectories(sources)
        Files.writeString(sources.resolve("doc_purge.prc"), """
            create or replace procedure doc_purge(p_id number) is
            begin
              delete from doc_notes where doc_id = p_id;
            end;
            /
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("doc_archive.sql"), """
            create table doc_archive (
              doc_id number(10),
              archived date
            );
        """.trimIndent() + "\n")
        Files.writeString(sources.resolve("pk_docs.sql"), """
            create or replace package pk_docs as
              procedure close_doc(p_id number);
            end;
            /
            create or replace package body pk_docs as
              procedure close_doc(p_id number) is
              begin
                update doc_heads set version_no = version_no + 1 where doc_id = p_id;
              end;
            end;
            /
        """.trimIndent() + "\n")
        val n = number(10)
        val tables = tableDictionary(
            "SHOP",
            "DOC_HEADS" to listOf("DOC_ID" to n, "VERSION_NO" to n),
            "DOC_LINES" to listOf("DOC_ID" to n, "LINE_NO" to n, "ITEM_ID" to n, "PARENT_LINE_NO" to n, "CURRENT_LOT_NO" to n),
            "DOC_TAGS" to listOf("TAG_ID" to n, "DOC_ID" to n, "TAG_CODE" to n),
            "DOC_NOTES" to listOf("NOTE_ID" to n, "DOC_ID" to n),
            "DOC_VERSIONS" to listOf("DOC_ID" to n, "VERSION_NO" to n, "SEQ_NO" to n),
            "VERSION_FILES" to listOf("DOC_ID" to n, "SEQ_NO" to n, "FILE_NO" to n),
            "LINE_LOTS" to listOf("DOC_ID" to n, "LINE_NO" to n, "LOT_NO" to n),
            "DOC_LINKS" to listOf("FROM_DOC" to n, "TO_DOC" to n, "SEQ_NO" to n),
            "LINK_MARKS" to listOf("FROM_DOC" to n, "SEQ_NO" to n, "MARK_NO" to n),
            "LINE_NOTES" to listOf("NOTE_ID" to n, "DOC_ID" to n, "LINE_NO" to n, "HEAD_DOC" to n),
            "NOTE_TAGS" to listOf("NOTE_ID" to n, "DOC_ID" to n, "LINE_NO" to n, "TAG_NO" to n)
        )
        fun key(name: String, kind: KeyKind, table: String, columns: List<String>, references: String? = null) =
            DictionaryKey("SHOP", name, kind, "SHOP", table, columns, true, references?.let { "NO ACTION" }, references?.let { "SHOP" }, references)
        val keys = listOf(
            key("PK_DOC_HEADS", KeyKind.PRIMARY_KEY, "DOC_HEADS", listOf("DOC_ID")),
            key("UK_DOC_HEADS_VERSION", KeyKind.UNIQUE, "DOC_HEADS", listOf("DOC_ID", "VERSION_NO")),
            key("PK_DOC_LINES", KeyKind.PRIMARY_KEY, "DOC_LINES", listOf("DOC_ID", "LINE_NO")),
            key("FK_LINES_HEAD", KeyKind.FOREIGN_KEY, "DOC_LINES", listOf("DOC_ID"), "PK_DOC_HEADS"),
            key("FK_LINES_PARENT", KeyKind.FOREIGN_KEY, "DOC_LINES", listOf("DOC_ID", "PARENT_LINE_NO"), "PK_DOC_LINES"),
            key("FK_LINES_LOT", KeyKind.FOREIGN_KEY, "DOC_LINES", listOf("DOC_ID", "LINE_NO", "CURRENT_LOT_NO"), "PK_LINE_LOTS"),
            key("PK_DOC_TAGS", KeyKind.PRIMARY_KEY, "DOC_TAGS", listOf("TAG_ID")),
            key("UK_DOC_TAGS_CODE", KeyKind.UNIQUE, "DOC_TAGS", listOf("DOC_ID", "TAG_CODE")),
            key("FK_TAGS_HEAD", KeyKind.FOREIGN_KEY, "DOC_TAGS", listOf("DOC_ID"), "PK_DOC_HEADS"),
            key("PK_DOC_NOTES", KeyKind.PRIMARY_KEY, "DOC_NOTES", listOf("NOTE_ID")),
            key("FK_NOTES_HEAD", KeyKind.FOREIGN_KEY, "DOC_NOTES", listOf("DOC_ID"), "PK_DOC_HEADS"),
            key("PK_DOC_VERSIONS", KeyKind.PRIMARY_KEY, "DOC_VERSIONS", listOf("DOC_ID", "SEQ_NO")),
            key("FK_VERSIONS_HEAD", KeyKind.FOREIGN_KEY, "DOC_VERSIONS", listOf("DOC_ID", "VERSION_NO"), "UK_DOC_HEADS_VERSION"),
            key("PK_VERSION_FILES", KeyKind.PRIMARY_KEY, "VERSION_FILES", listOf("DOC_ID", "SEQ_NO", "FILE_NO")),
            key("FK_FILES_VERSION", KeyKind.FOREIGN_KEY, "VERSION_FILES", listOf("DOC_ID", "SEQ_NO"), "PK_DOC_VERSIONS"),
            key("PK_LINE_LOTS", KeyKind.PRIMARY_KEY, "LINE_LOTS", listOf("DOC_ID", "LINE_NO", "LOT_NO")),
            key("FK_LOTS_LINE", KeyKind.FOREIGN_KEY, "LINE_LOTS", listOf("DOC_ID", "LINE_NO"), "PK_DOC_LINES"),
            key("PK_DOC_LINKS", KeyKind.PRIMARY_KEY, "DOC_LINKS", listOf("FROM_DOC", "SEQ_NO")),
            key("FK_LINKS_FROM", KeyKind.FOREIGN_KEY, "DOC_LINKS", listOf("FROM_DOC"), "PK_DOC_HEADS"),
            key("FK_LINKS_TO", KeyKind.FOREIGN_KEY, "DOC_LINKS", listOf("TO_DOC"), "PK_DOC_HEADS"),
            key("PK_LINK_MARKS", KeyKind.PRIMARY_KEY, "LINK_MARKS", listOf("FROM_DOC", "SEQ_NO", "MARK_NO")),
            key("FK_MARKS_LINK", KeyKind.FOREIGN_KEY, "LINK_MARKS", listOf("FROM_DOC", "SEQ_NO"), "PK_DOC_LINKS"),
            key("PK_LINE_NOTES", KeyKind.PRIMARY_KEY, "LINE_NOTES", listOf("NOTE_ID", "DOC_ID", "LINE_NO")),
            key("FK_LNOTES_HEAD", KeyKind.FOREIGN_KEY, "LINE_NOTES", listOf("HEAD_DOC"), "PK_DOC_HEADS"),
            key("FK_LNOTES_LINE", KeyKind.FOREIGN_KEY, "LINE_NOTES", listOf("DOC_ID", "LINE_NO"), "PK_DOC_LINES"),
            key("PK_NOTE_TAGS", KeyKind.PRIMARY_KEY, "NOTE_TAGS", listOf("NOTE_ID", "DOC_ID", "LINE_NO", "TAG_NO")),
            key("FK_NTAGS_NOTE", KeyKind.FOREIGN_KEY, "NOTE_TAGS", listOf("NOTE_ID", "DOC_ID", "LINE_NO"), "PK_LINE_NOTES")
        )
        val dictionary = AtlasDictionary.of("documents", listOf("SHOP"), tables.relations, keys = keys)
        Indexer().index(IndexOptions(sources, output, compilationSchema = "SHOP", dictionary = dictionary, threads = 1))
        return AtlasIndex(output, sources)
    }

    /** A row as `level name -> references [childKeys]`, each child key as `NAME HOLDS` and, for PART, the columns inside. */
    private fun row(row: JsonObject): String {
        val keys = row["childKeys"]?.jsonArray.orEmpty().joinToString(", ") { key ->
            val k = key.jsonObject
            val inside = k["inside"]?.jsonArray?.joinToString(",", " (", ")") { it.jsonPrimitive.content }.orEmpty()
            "${k["name"]!!.jsonPrimitive.content.substringAfter('.')} ${k["holds"]!!.jsonPrimitive.content}$inside"
        }
        return "${row["level"]!!.jsonPrimitive.content} ${row["name"]!!.jsonPrimitive.content} -> ${row["references"]!!.jsonPrimitive.content.substringAfter('.')} [$keys]"
    }

    @Test
    fun `each foreign key says which keys of its own table hold its columns, all of them or part`() = mcp(documents()) { client ->
        val result = client.call("find_referencing_keys", args { put("key", "db:SHOP.DOC_HEADS") }).json().jsonObject["result"]!!.jsonObject
        assertThat(result["rows"]!!.jsonArray.map { row(it.jsonObject) }).containsExactly(
            "1 FK_LINES_HEAD -> PK_DOC_HEADS [PK_DOC_LINES ALL]",
            "1 FK_LINKS_FROM -> PK_DOC_HEADS [PK_DOC_LINKS ALL]",
            "1 FK_LINKS_TO -> PK_DOC_HEADS []",
            "1 FK_NOTES_HEAD -> PK_DOC_HEADS []",
            "1 FK_TAGS_HEAD -> PK_DOC_HEADS [UK_DOC_TAGS_CODE ALL]",
            "1 FK_VERSIONS_HEAD -> UK_DOC_HEADS_VERSION [PK_DOC_VERSIONS PART (DOC_ID)]",
            "1 FK_LNOTES_HEAD -> PK_DOC_HEADS []"
        )
        assertThat(result["total"]!!.jsonPrimitive.int).isEqualTo(7)
    }

    @Test
    fun `depth follows the keys that hold the columns carrying the key asked about, each table once`() = mcp(documents()) { client ->
        suspend fun rows(key: String, depth: Int, limit: Int = 100, offset: Int = 0) = client.call("find_referencing_keys", args {
            put("key", key); put("depth", depth); put("limit", limit); put("offset", offset)
        }).json().jsonObject["result"]!!.jsonObject
        // From the table: links are followed by the key that holds one of their two foreign keys, so their marks come
        // next; line notes, reached first by a foreign key in no key, are followed later through their line, so their
        // tags come at level 3. The versions' key holds only part of what carries the documents' unique key, so it stops
        // there; the lines' parent line and the lots' current lot point back at tables already followed, and end.
        val table = rows("db:SHOP.DOC_HEADS", 5)
        assertThat(table["rows"]!!.jsonArray.map { row(it.jsonObject) }).containsExactly(
            "1 FK_LINES_HEAD -> PK_DOC_HEADS [PK_DOC_LINES ALL]",
            "1 FK_LINKS_FROM -> PK_DOC_HEADS [PK_DOC_LINKS ALL]",
            "1 FK_LINKS_TO -> PK_DOC_HEADS []",
            "1 FK_NOTES_HEAD -> PK_DOC_HEADS []",
            "1 FK_TAGS_HEAD -> PK_DOC_HEADS [UK_DOC_TAGS_CODE ALL]",
            "1 FK_VERSIONS_HEAD -> UK_DOC_HEADS_VERSION [PK_DOC_VERSIONS PART (DOC_ID)]",
            "1 FK_LNOTES_HEAD -> PK_DOC_HEADS []",
            "2 FK_LINES_PARENT -> PK_DOC_LINES [PK_DOC_LINES PART (DOC_ID)]",
            "2 FK_LOTS_LINE -> PK_DOC_LINES [PK_LINE_LOTS ALL]",
            "2 FK_LNOTES_LINE -> PK_DOC_LINES [PK_LINE_NOTES ALL]",
            "2 FK_MARKS_LINK -> PK_DOC_LINKS [PK_LINK_MARKS ALL]",
            "3 FK_LINES_LOT -> PK_LINE_LOTS [PK_DOC_LINES PART (DOC_ID,LINE_NO)]",
            "3 FK_NTAGS_NOTE -> PK_LINE_NOTES [PK_NOTE_TAGS ALL]"
        )
        // Paging and total cover every level.
        val second = rows("db:SHOP.DOC_HEADS", 5, limit = 3, offset = 6)
        assertThat(second["total"]!!.jsonPrimitive.int).isEqualTo(13)
        assertThat(second["rows"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }).containsExactly("FK_LNOTES_HEAD", "FK_LINES_PARENT", "FK_LOTS_LINE")
        assertThat(second["nextOffset"]!!.jsonPrimitive.int).isEqualTo(9)
        // From one column of the key: the versions' key holds the column that references it, so their files follow.
        val column = rows("db:SHOP.DOC_HEADS.DOC_ID", 3)["rows"]!!.jsonArray.map { row(it.jsonObject) }
        assertThat(column).contains("2 FK_FILES_VERSION -> PK_DOC_VERSIONS [PK_VERSION_FILES ALL]").hasSize(14)
        assertThat(client.call("find_referencing_keys", args { put("key", "db:SHOP.DOC_HEADS"); put("depth", AtlasIndex.REFERENCING_DEPTH_MAX + 1) }).isError)
            .isTrue()
    }

    @Test
    fun `get_source by key reads the definition, a body before its spec, a table's CREATE, and refuses an entity with nothing in the sources`() = mcp(documents()) { client ->
        suspend fun source(key: String) = client.call("get_source", args { put("key", key) })
        fun text(answer: JsonObject) = answer["result"]!!.jsonObject["lines"]!!.jsonArray.joinToString("\n") { it.jsonObject["text"]!!.jsonPrimitive.content.trim() }
        fun definitions(answer: JsonObject) = answer["result"]!!.jsonObject["definitions"]!!.jsonArray.map {
            val d = it.jsonObject
            "${d["path"]!!.jsonPrimitive.content}:${d["line"]!!.jsonPrimitive.content}-${d["endLine"]!!.jsonPrimitive.content} ${d["unitKind"]?.jsonPrimitive?.content}" +
                if (d["shown"] != null) " shown" else ""
        }
        val procedure = source("db:SHOP.DOC_PURGE(P_ID IN NUMBER)").json().jsonObject
        assertThat(text(procedure)).startsWith("create or replace procedure doc_purge").endsWith("end;")
        assertThat(definitions(procedure)).containsExactly("doc_purge.prc:1-4 PROCEDURE shown")
        // A package routine: its body, the spec's declaration listed.
        val routine = source("db:SHOP.PK_DOCS.CLOSE_DOC(P_ID IN NUMBER)").json().jsonObject
        assertThat(text(routine)).startsWith("procedure close_doc(p_id number) is").contains("update doc_heads").endsWith("end;")
        assertThat(definitions(routine)).containsExactly("pk_docs.sql:2-2 PACKAGE", "pk_docs.sql:6-9 PACKAGE_BODY shown")
        // A package: its body, its spec listed first.
        val pack = source("db:SHOP.PK_DOCS").json().jsonObject
        assertThat(text(pack)).startsWith("create or replace package body pk_docs").endsWith("end;")
        assertThat(definitions(pack)).hasSize(2).last().asString().endsWith("PACKAGE_BODY shown")
        // A table the sources create: its CREATE statement.
        val created = source("db:SHOP.DOC_ARCHIVE").json().jsonObject
        assertThat(text(created)).startsWith("create table doc_archive (").endsWith(");")
        assertThat(definitions(created)).hasSize(1).first().asString().startsWith("doc_archive.sql:1-4").endsWith("shown")
        // A column of a table the dictionary gives has nothing in the sources.
        assertThat(source("db:SHOP.DOC_HEADS.DOC_ID").error()).contains("has nothing in the indexed files")
    }
}
