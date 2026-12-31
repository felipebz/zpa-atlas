//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.model.*

/**
 * The rows that belong to the whole run: the run, the entities, the relations and the like. With [replaced], [writer]
 * writes to a copy of it: of its large tables only the rows that differ are written, and the small ones are written again.
 */
internal class GlobalRows(private val writer: RowWriter, private val replaced: ReplacedIndex? = null) {
    /** Writes the rows of [rows] that belong to no file, and returns once they are written. */
    fun write(rows: RunRows) {
        if (replaced != null) writer.execute { connection ->
            connection.createStatement().use { statement -> for (table in WRITTEN_AGAIN) statement.executeUpdate("DELETE FROM $table") }
        }
        insertRun(rows.input.run)
        insertEntities(rows.entities, rows.ids)
        insertRelations(rows.relations, rows.ids)
        insertTriggerEvents(rows.triggerEvents, rows.ids)
        insertDeclaredTexts(rows.declaredTexts, rows.ids)
        insertUsesGaps(rows.usesGaps, rows.ids)
        insertMembersGaps(rows.membersGaps, rows.ids)
        insertKeys(rows.input.keys, rows.ids)
        writer.drain()
    }

    private fun insertRun(run: RunInfo) {
        prepare("INSERT INTO run(id, schema_version, atlas_version, zpa_version, sources_root, source_encoding, metadata_origin, compilation_schema, schema_paths, database_version, database_version_origin, ccflags, nls_length_semantics, started_at, finished_at) VALUES (1,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use {
            it.setInt(1, AtlasWriter.SCHEMA_VERSION)
            it.setString(2, run.atlasVersion)
            it.setString(3, run.zpaVersion)
            it.setString(4, run.sourcesRoot)
            it.setString(5, run.sourceEncoding)
            it.setNullableString(6, run.metadataOrigin)
            it.setNullableString(7, run.compilationSchema)
            it.setNullableString(8, run.schemaPaths)
            it.setNullableString(9, run.databaseVersion)
            it.setNullableString(10, run.databaseVersionOrigin)
            it.setNullableString(11, run.ccflags)
            it.setString(12, run.nlsLengthSemantics)
            it.setString(13, run.startedAt)
            it.setString(14, run.finishedAt)
            it.add()
        }
    }

    /** The entities in the order of their ids, as the table keeps them. */
    private fun insertEntities(entities: Map<String, EntityFact>, ids: EntityIds) {
        merged("entity", listOf("id", "key", "kind", "schema_name", "name", "parent_id", "display", "external"), 1).use { insert ->
            for (key in entities.keys.sortedBy(ids::getValue)) {
                val entity = entities.getValue(key)
                insert.setLong(1, ids.getValue(key))
                insert.setString(2, key)
                insert.setString(3, entity.kind.name)
                insert.setNullableString(4, entity.schemaName)
                insert.setString(5, entity.name)
                insert.setNullableLong(6, entity.parentKey?.let { ids.getValue(it) })
                insert.setString(7, entity.display)
                insert.setInt(8, if (entity.external) 1 else 0)
                insert.add()
                writer.flushIfFull()
            }
        }
    }

    private fun insertRelations(facts: List<RelationFact>, ids: EntityIds) {
        // A dictionary synonym may name an object neither the files nor the dictionary hold: it relates to nothing.
        val rows = facts.mapNotNull { fact ->
            if (fact.kind == RelationKind.SYNONYM_FOR && fact.toKey !in ids) return@mapNotNull null
            Triple(ids.place(fact.fromKey), fact.kind, ids.place(fact.toKey))
        }.distinct()
            // An update compares them with those of the index in the order of its key.
            .sortedWith(if (replaced == null) compareBy({ it.first }, { it.second }, { it.third }) else compareBy({ ids.at(it.first) }, { it.second.name }, { ids.at(it.third) }))
        merged("relation", listOf("from_id", "kind", "to_id"), 3).use { insert ->
            for ((from, kind, to) in rows) {
                insert.setLong(1, ids.at(from))
                insert.setString(2, kind.name)
                insert.setLong(3, ids.at(to))
                insert.add()
                writer.flushIfFull()
            }
        }
    }

    private fun insertTriggerEvents(facts: List<TriggerEventFact>, ids: EntityIds) {
        val rows = facts.distinct().sortedWith(compareBy({ ids.place(it.triggerKey) }, { it.event }, { it.timing }, { it.level }, { it.columnKey?.let(ids::place) ?: -1 }))
        prepare("INSERT INTO trigger_event(trigger_id, timing, level, event, column_id) VALUES (?,?,?,?,?)").use { insert ->
            for (row in rows) {
                insert.setLong(1, ids.getValue(row.triggerKey))
                insert.setString(2, row.timing.name)
                insert.setNullableString(3, row.level?.name)
                insert.setString(4, row.event)
                insert.setNullableLong(5, row.columnKey?.let { ids.getValue(it) })
                insert.add()
                writer.flushIfFull()
            }
        }
    }

    /**
     * The declared texts, one row per entity: when several files declare the same entity (a package cursor's spec and
     * body), the first file in path order that has a type gives it, and the first that has a value gives it.
     */
    private fun insertDeclaredTexts(facts: List<DeclaredTextFact>, ids: EntityIds) {
        // A column of a `CREATE TABLE` the run never mentioned has no entity: its datatype is left out.
        val byEntity = facts.filter { it.entityKey in ids }.groupBy { ids.getValue(it.entityKey) }.toSortedMap()
        merged("declared_text", listOf("entity_id", "datatype", "value", "value_cut"), 1).use { insert ->
            for ((id, same) in byEntity) {
                val valued = same.firstOrNull { it.value != null }
                insert.setLong(1, id)
                insert.setNullableString(2, same.firstNotNullOfOrNull { it.datatype })
                insert.setNullableString(3, valued?.value)
                insert.setInt(4, if (valued?.valueCut == true) 1 else 0)
                insert.add()
                writer.flushIfFull()
            }
        }
    }

    /** The body globals whose uses may be incomplete: one row per entity, its reasons comma-separated in order. */
    private fun insertUsesGaps(facts: List<UsesGapFact>, ids: EntityIds) {
        prepare("INSERT INTO uses_gap(entity_id, reasons) VALUES (?,?)").use { insert ->
            for ((id, fact) in facts.associateBy { ids.getValue(it.entityKey) }.toSortedMap()) {
                insert.setLong(1, id)
                insert.setString(2, fact.reasons.joinToString(","))
                insert.add()
                writer.flushIfFull()
            }
        }
    }

    /** The types whose listed attributes may not be all: one row per entity, its reasons comma-separated. */
    private fun insertMembersGaps(facts: List<MembersGapFact>, ids: EntityIds) {
        prepare("INSERT INTO members_gap(entity_id, reasons) VALUES (?,?)").use { insert ->
            for ((id, fact) in facts.associateBy { ids.getValue(it.entityKey) }.toSortedMap()) {
                insert.setLong(1, id)
                insert.setString(2, fact.reasons.joinToString(","))
                insert.add()
                writer.flushIfFull()
            }
        }
    }

    /**
     * The dictionary keys, numbered in their order (owner, then name), and their columns: a foreign key's referenced
     * key by its id when it is among them, its name always.
     */
    private fun insertKeys(facts: List<KeyFact>, ids: EntityIds) {
        val keyIds = HashMap<Pair<String, String>, Long>()
        facts.forEachIndexed { index, key -> keyIds[key.owner to key.name] = index + 1L }
        prepare("""INSERT INTO dictionary_key(id, owner, name, kind, table_owner, table_name, relation_id, enabled, delete_rule,
                   referenced_owner, referenced_name, referenced_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""").use { insert ->
            facts.forEachIndexed { index, key ->
                insert.setLong(1, index + 1L)
                insert.setString(2, key.owner)
                insert.setString(3, key.name)
                insert.setString(4, key.kind.name)
                insert.setString(5, key.tableOwner)
                insert.setString(6, key.tableName)
                insert.setNullableLong(7, key.relationKey?.let(ids::getValue))
                insert.setInt(8, if (key.enabled) 1 else 0)
                insert.setNullableString(9, key.deleteRule)
                insert.setNullableString(10, key.referencedOwner)
                insert.setNullableString(11, key.referencedName)
                insert.setNullableLong(12, key.referencedName?.let { keyIds[key.referencedOwner to it] })
                insert.add()
                writer.flushIfFull()
            }
        }
        prepare("INSERT INTO dictionary_key_column(key_id, position, column_name, column_id) VALUES (?,?,?,?)").use { insert ->
            facts.forEachIndexed { index, key ->
                key.columns.forEachIndexed { position, (name, columnKey) ->
                    insert.setLong(1, index + 1L)
                    insert.setInt(2, position + 1)
                    insert.setString(3, name)
                    insert.setNullableLong(4, columnKey?.let(ids::getValue))
                    insert.add()
                    writer.flushIfFull()
                }
            }
        }
    }

    private fun prepare(sql: String): RowInsert = writer.insert(sql)

    /** The insert of the rows of [table], given in the order of the first [keys] of [columns]. */
    private fun merged(table: String, columns: List<String>, keys: Int): RowInsert {
        val insert = "INSERT INTO $table(${columns.joinToString()}) VALUES (${columns.joinToString(",") { "?" }})"
        return if (replaced == null) prepare(insert) else MergedInsert(writer, table, columns, keys, insert, replaced.rows(table, columns, keys))
    }

    private companion object {
        /** The tables of a few rows. */
        val WRITTEN_AGAIN = listOf("run", "trigger_event", "uses_gap", "members_gap", "dictionary_key_column", "dictionary_key")
    }
}

/**
 * The rows of [table] in an index that has those of [before]: given all the rows it should have, in the order of the first
 * [keys] of [columns], which identify a row, it inserts those that are new, replaces those that differ, and deletes those
 * not given once it is closed.
 */
private class MergedInsert(
    private val writer: RowWriter, table: String, columns: List<String>, private val keys: Int, sql: String, private val before: ReplacedIndex.Rows
) : RowInsert(sql) {
    // Made before the insert: a row is deleted before the one that replaces it is inserted.
    private val delete = writer.insert("DELETE FROM $table WHERE ${columns.take(keys).joinToString(" AND ") { "$it = ?" }}")
    private val insert = writer.insert(sql)
    private var old = before.next()

    override fun add() {
        var order = -1
        while (order < 0) {
            val current = old ?: break
            order = compareKeys(current)
            if (order == 0 && current.indices.all { same(current[it], row[it]) }) {
                old = before.next()
                return
            }
            if (order <= 0) {
                delete(current)
                old = before.next()
            }
        }
        insert.add(row)
    }

    override fun close() {
        while (true) delete(old ?: break).also { old = before.next() }
        before.close()
        delete.close()
        insert.close()
    }

    private fun delete(row: Array<Any?>) {
        delete.add(row.copyOf(keys))
        writer.flushIfFull()
    }

    /** Whether [old] comes before the row given (negative), after it, or is the row of the same key (0). */
    private fun compareKeys(old: Array<Any?>): Int {
        for (key in 0 until keys) {
            val before = old[key]
            val given = row[key]
            val order = if (before is Number) before.toLong().compareTo((given as Number).toLong()) else (before as String).compareTo(given as String)
            if (order != 0) return order
        }
        return 0
    }

    private fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toLong() == b.toLong() else a == b
}
