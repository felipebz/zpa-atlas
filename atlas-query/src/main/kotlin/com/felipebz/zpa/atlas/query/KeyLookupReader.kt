//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection
import java.util.*

/**
 * The statements that look a table or view up by a set of its columns `K`: each table reference whose comparisons
 * (`sql_predicate`) cover `K` by equality, with the verdict of a second row with the same values ([KeyLookupVerdicts]).
 * A view's own columns are compared; the rows its query reads are not followed. A column that is an argument of a routine
 * that is no Oracle built-in does not cover the key and is no join.
 */
internal class KeyLookupReader(private val connection: Connection) {
    private class Key(val table: EntitySummary, val columns: List<Pair<Long, String>>, val from: String)

    private class Comparison(
        val block: Long, val column: Long, val operator: String, val negated: Boolean, val with: String, val other: Long?, val underOr: Boolean,
        val optional: Boolean, val functions: String?
    ) {
        var throughRoutine = false

        /**
         * Equality, not negated, with something that is not the row's own column: it looks the row up. A column that is an
         * argument of a routine that is no Oracle built-in is no lookup: the routine decides what the row is compared by.
         */
        val covers get() = (operator == "EQUAL" || operator == "IN_LIST") && !negated && with != "SAME_ROW" && with != "NONE" && !throughRoutine
    }

    /** A call of a statement, as written (blanks left out, upper-cased unless quoted) and whether it is an Oracle built-in. */
    private class Call(val name: String, val line: Int, val col: Int, val builtIn: Boolean)

    private class Read(val statement: Long, val comparison: Comparison, val line: Int, val col: Int)

    /** A table reference: its statement and place, and the block of its first comparison, should no block hold the place. */
    private class Reference(
        val statement: Long, val line: Int, val col: Int, val comparisonBlock: Long, val roles: String, val comparisons: MutableList<Comparison> = ArrayList()
    )

    private class Block(val id: Long, val statement: Long, val parent: Long?, val shape: LookupBlock, val startLine: Int, val startCol: Int, val endLine: Int, val endCol: Int) {
        fun holds(line: Int, col: Int) = (line > startLine || line == startLine && col >= startCol) && (line < endLine || line == endLine && col < endCol)
    }

    private class Statement(val path: String, val line: Int, val endLine: Int, val kind: String, val container: Long?)

    private class Lookup(val row: KeyLookupRow, val verdict: LookupVerdict, val routine: EntitySummary?, val order: Long)

    /** The lookups of [key] by [columns] (its primary key when empty) under [filter]; null when there is no such entity. */
    fun page(key: String, columns: List<String>, filter: KeyLookupFilter, offset: Int, limit: Int): KeyLookupPage? {
        val asked = key(key, columns) ?: return null
        val all = kept(asked, filter)
        val byVerdict = LookupVerdict.entries.mapNotNull { v -> all.count { it.verdict == v }.takeIf { it > 0 }?.let { Count(v.name, it.toLong()) } }
        val kept = all.filter { filter.verdicts == null || it.verdict in filter.verdicts }
        val page = kept.drop(offset).take(limit)
        val forms = FormsLines(connection)
        val rows = page.map { lookup ->
            val row = lookup.row
            row.copy(code = forms.codeAt(row.path, row.line), occurrenceCode = row.occurrenceLine?.let { forms.codeAt(row.path, it) })
        }
        return KeyLookupPage(asked.table, asked.columns.map { it.second }, asked.from, byVerdict, kept.size, offset, rows,
            (offset + page.size).takeIf { it < kept.size })
    }

    /** The lookups [page] lists for the same arguments, counted by [dimensions]; null when there is no such entity. */
    fun groups(key: String, columns: List<String>, filter: KeyLookupFilter, dimensions: List<LookupDimension>, offset: Int, limit: Int): GroupPage? {
        val asked = key(key, columns) ?: return null
        val kept = kept(asked, filter).filter { filter.verdicts == null || it.verdict in filter.verdicts }
        return groupPage(dimensions.map { it.name }, kept, offset, limit) { lookup ->
            dimensions.map { dimension ->
                when (dimension) {
                    LookupDimension.VERDICT -> GroupValue(text = lookup.verdict.name)
                    LookupDimension.ROUTINE -> GroupValue(entity = lookup.routine)
                    LookupDimension.FILE -> GroupValue(path = lookup.row.path)
                    LookupDimension.CAUGHT_BY -> GroupValue(text = lookup.row.caughtBy ?: NOT_CAUGHT)
                }
            }
        }
    }

    /** The lookups of [asked] of the coverages and in the files [filter] keeps, of every verdict. */
    private fun kept(asked: Key, filter: KeyLookupFilter): List<Lookup> {
        val paths = filter.paths.paths(connection)
        val coverage = filter.coverage.map { it.name }
        return lookups(asked).filter { it.row.coverage in coverage && (paths == null || it.row.path in paths) }
    }

    /** The table [key] and `K`: [columns] by name or key, else its primary key. */
    private fun key(key: String, columns: List<String>): Key? {
        val table = connection.query("SELECT id, key, kind, display, external, name FROM entity WHERE key = ?", listOf(key)) {
            it.getLong(1) to EntitySummary(it.getString(2), it.getString(3), it.getString(4), it.getInt(5) == 1, it.getString(6))
        }.singleOrNull() ?: return null
        if (table.second.kind !in RELATION_KINDS) {
            throw InvalidQueryException("find_key_lookups answers for a TABLE or VIEW; $key is a ${table.second.kind}.")
        }
        val own = connection.query("SELECT id, key, name FROM entity WHERE parent_id = ? AND kind = 'COLUMN' ORDER BY name", listOf(table.first)) {
            Triple(it.getLong(1), it.getString(2), it.getString(3))
        }
        if (columns.isNotEmpty()) {
            val chosen = columns.map { asked ->
                own.firstOrNull { it.second == asked || it.third.equals(asked, ignoreCase = true) }
                    ?: throw InvalidQueryException("$key has no column $asked; its columns: ${own.joinToString(", ") { it.third }}")
            }.distinct()
            return Key(table.second, chosen.map { it.first to it.third }, "ASKED")
        }
        val primary = connection.query(
            """SELECT c.column_id, c.column_name FROM dictionary_key k JOIN dictionary_key_column c ON c.key_id = k.id
               WHERE k.relation_id = ? AND k.kind = 'PRIMARY_KEY' ORDER BY k.id, c.position""", listOf(table.first)
        ) { (if (it.getObject(1) == null) null else it.getLong(1)) to it.getString(2) }
        val resolved = primary.map { (id, name) -> (id ?: own.firstOrNull { it.third.equals(name, ignoreCase = true) }?.first) to name }
        if (resolved.isEmpty() || resolved.any { it.first == null }) {
            throw InvalidQueryException("$key has no primary key in the index: pass columns, the columns to look it up by.")
        }
        return Key(table.second, resolved.map { it.first!! to it.second }, "PRIMARY_KEY")
    }

    /** Every lookup of the table by `K`, by verdict, file and line. */
    private fun lookups(key: Key): List<Lookup> {
        val ids = key.columns.map { it.first }
        val references = references(key, ids)

        val candidates = references.filterValues { reference -> reference.comparisons.any { it.covers } }
        val blocks = blocks(candidates.values.map { it.statement }.toSet())
        val byStatement = blocks.values.groupBy { it.statement }
        // The reference's own block is the innermost that holds it. Only a comparison there looks it up: in a subquery
        // nested in that block, its column is a correlation, the subquery looking its own table up by it.
        val owned = candidates.mapValues { (_, reference) -> ownBlock(reference, byStatement[reference.statement].orEmpty()) ?: blocks.getValue(reference.comparisonBlock) }
        val looked = candidates.filter { (occurrence, reference) -> reference.comparisons.any { it.covers && it.block == owned.getValue(occurrence).id } }
        val statements = byIds(connection, blocks.values.map { it.statement }.toSet(),
            "SELECT s.id, f.path, s.start_line, s.end_line, s.kind, s.container_entity_id FROM sql_statement s JOIN source_file f ON f.id = s.file_id", "s.id"
        ) { Statement(it.getString(2), it.getInt(3), it.getInt(4), it.getString(5), it.getLong(6).takeIf { _ -> !it.wasNull() }) }
        val entityIds = looked.values.flatMap { r -> r.comparisons.mapNotNull { it.other } } + statements.values.mapNotNull { it.container }
        val entities = byIds(connection, entityIds.toSet(), "SELECT id, key, kind, display, external, name FROM entity") {
            EntitySummary(it.getString(2), it.getString(3), it.getString(4), it.getInt(5) == 1, it.getString(6))
        }
        val names = key.columns.toMap()
        return looked.map { (occurrence, reference) ->
            val own = owned.getValue(occurrence)
            val best = best(reference, own, ids)
            val covered = best.values.count { it != null }
            val full = covered == ids.size
            val target = TARGET_ROLES.any { it in reference.roles.split(',') }
            val chain = generateSequence(own) { block -> block.parent?.let { blocks[it] } }.toList()
            val join = reference.comparisons.any { it.covers && it.with == "COLUMN" && it.block == own.id }
            val decision = KeyLookupVerdicts.decide(chain.map { it.shape }, full, join, target)
            val statement = statements.getValue(own.statement)
            val routine = statement.container?.let { entities[it] }
            val row = KeyLookupRow(
                statement.path, statement.line, statement.endLine, statement.kind, routine, own.shape.role, own.shape.rows,
                if (full) LookupCoverage.FULL.name else LookupCoverage.PARTIAL.name, decision.verdict.name,
                decision.at?.takeIf { it > 0 }?.let { chain[it].shape.role }, decision.caughtBy,
                ids.map { column -> shown(names.getValue(column), best[column], entities) }, occurrence, reference.line
            )
            Lookup(row, decision.verdict, routine, occurrence)
        }.sortedWith(compareBy({ it.verdict.ordinal }, { it.row.path }, { it.row.line }, { it.order }))
    }

    /** The comparisons of [key]'s table by the columns [ids], by the reference that makes them, with the routine arguments marked. */
    private fun references(key: Key, ids: List<Long>): LinkedHashMap<Long, Reference> {
        val references = LinkedHashMap<Long, Reference>()
        val read = ArrayList<Read>()
        connection.query(
            """SELECT p.source_occurrence_id, p.block_id, t.roles, c.entity_id, p.operator, p.negated, p.compared_with, p.other_entity_id,
                      p.under_or, p.optional, p.column_functions, t.statement_id, t.start_line, t.start_col, c.start_line, c.start_col
               FROM occurrence t JOIN sql_predicate p ON p.source_occurrence_id = t.id JOIN occurrence c ON c.id = p.column_occurrence_id
               WHERE t.entity_id = (SELECT id FROM entity WHERE key = ?) AND c.entity_id IN (${ids.joinToString(",") { "?" }})
               ORDER BY p.source_occurrence_id, c.start_line, c.start_col""", listOf(key.table.key) + ids
        ) { rs ->
            val reference = references.getOrPut(rs.getLong(1)) { Reference(rs.getLong(12), rs.getInt(13), rs.getInt(14), rs.getLong(2), rs.getString(3)) }
            val comparison = Comparison(rs.getLong(2), rs.getLong(4), rs.getString(5), rs.getInt(6) == 1, rs.getString(7),
                rs.getLong(8).takeIf { !rs.wasNull() }, rs.getInt(9) == 1, rs.getInt(10) == 1, rs.getString(11))
            reference.comparisons += comparison
            if (comparison.functions != null) read += Read(reference.statement, comparison, rs.getInt(15), rs.getInt(16))
        }
        markRoutineArguments(read)
        return references
    }

    /** For each of the columns [ids], the comparison of [reference] in [own] that [shown] shows: the least conditional, then without functions. */
    private fun best(reference: Reference, own: Block, ids: List<Long>): Map<Long, Comparison?> = ids.associateWith { column ->
        reference.comparisons.filter { it.column == column && it.covers && it.block == own.id }
            .minWithOrNull(compareBy({ (if (it.underOr) 1 else 0) + (if (it.optional) 1 else 0) }, { if (it.functions != null) 1 else 0 }))
    }

    /**
     * Marks the comparisons in [read] whose column is an argument of a function that is not an Oracle built-in. A
     * function's call is the nearest one of that name before the column in the same statement; it is a built-in when the
     * index gives that reason for it (unresolved, or in code parsed only in part), and a routine of the code or the
     * dictionary, or a name not known, when not.
     */
    private fun markRoutineArguments(read: List<Read>) {
        if (read.isEmpty()) return
        val calls = HashMap<Long, MutableList<Call>>()
        for (chunk in read.map { it.statement }.distinct().chunked(500)) {
            connection.query(
                """SELECT s.id, o.written, o.status, o.reason, o.start_line, o.start_col FROM sql_statement s
                   JOIN occurrence o ON o.file_id = s.file_id AND o.start_line BETWEEN s.start_line AND s.end_line AND o.statement_id = s.id
                   WHERE s.id IN (${chunk.joinToString(",") { "?" }}) AND instr(',' || o.roles || ',', ',CALL,') > 0""", chunk
            ) {
                it.getLong(1) to Call(written(it.getString(2)), it.getInt(5), it.getInt(6), it.getString(4) == "ORACLE_BUILT_IN")
            }.forEach { (statement, call) -> calls.getOrPut(statement) { ArrayList() } += call }
        }
        for (item in read) {
            val here = calls[item.statement].orEmpty()
            item.comparison.throughRoutine = item.comparison.functions!!.split(',').any { name ->
                val call = here.filter { it.name == name && (it.line < item.line || it.line == item.line && it.col < item.col) }
                    .maxWithOrNull(compareBy({ it.line }, { it.col }))
                call == null || !call.builtIn
            }
        }
    }

    private fun written(text: String): String {
        val name = text.filterNot { it.isWhitespace() }
        return if (name.length >= 2 && name.startsWith('"') && name.endsWith('"')) name.substring(1, name.length - 1) else name.uppercase(Locale.ROOT)
    }

    /** How the column [name] is compared by [comparison], its name alone when not by equality. */
    private fun shown(name: String, comparison: Comparison?, entities: Map<Long, EntitySummary>): KeyComparison =
        if (comparison == null) KeyComparison(name)
        else KeyComparison(name, comparison.with, comparison.operator, comparison.other?.let { entities[it] },
            comparison.underOr.takeIf { it }, comparison.optional.takeIf { it }, comparison.functions)

    /** The innermost of [blocks] that holds [reference]. */
    private fun ownBlock(reference: Reference, blocks: List<Block>): Block? = blocks.filter { it.holds(reference.line, reference.col) }
        .minByOrNull { (it.endLine - it.startLine).toLong() * 100_000 + (it.endCol - it.startCol) }

    /** Every block of the [statements], by id. */
    private fun blocks(statements: Set<Long>): Map<Long, Block> {
        val result = HashMap<Long, Block>()
        for (chunk in statements.chunked(500)) {
            connection.query(
                """SELECT id, statement_id, parent_id, role, rows, caught_by, start_line, start_col, end_line, end_col FROM query_block
                   WHERE statement_id IN (${chunk.joinToString(",") { "?" }})""", chunk
            ) {
                Block(it.getLong(1), it.getLong(2), it.getLong(3).takeIf { _ -> !it.wasNull() }, LookupBlock(it.getString(4), it.getString(5), it.getString(6)),
                    it.getInt(7), it.getInt(8), it.getInt(9), it.getInt(10))
            }.forEach { result[it.id] = it }
        }
        return result
    }

    private companion object {
        val RELATION_KINDS = setOf("TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE")
        val TARGET_ROLES = listOf("SQL_UPDATE", "SQL_DELETE", "SQL_MERGE")
    }
}
