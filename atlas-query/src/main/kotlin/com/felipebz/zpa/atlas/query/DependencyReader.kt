//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.query.DependencyReader.Companion.GROUPING_KINDS
import java.sql.Connection

/** [AtlasIndex.dependencies]: what an entity's code uses outside the entity. */
internal class DependencyReader(private val connection: Connection) {

    private class Use(
        val occurrence: Long, val entity: Long?, val roles: List<String>, val status: String, val origin: String, val written: String, val reason: String?
    )

    /** A used entity, and the entity whose row it is listed in ([group]), when that is another. */
    private class Named(val summary: EntitySummary, val group: Long?)

    /**
     * The entity [id] and its code: [holder], where its code is, and the entities inside it, with every entity that is
     * the entity's own (itself, its spec or body, what they contain), as common table expressions `code` and `own`. The
     * code of a subprogram nested in a routine or of a type's method, which no use has as container (they have the
     * routine or the type), is what lies inside its definition: [byDefinition].
     */
    private class Scope(id: Long, holder: Long, val byDefinition: Boolean) {
        val ctes = """WITH RECURSIVE
            code(id) AS (SELECT ? UNION ${OccurrenceQuerySql.contained("code")}),
            seed(id) AS (SELECT ? UNION SELECT ?
                         UNION SELECT from_id FROM relation WHERE kind = 'IMPLEMENTS' AND to_id = ?
                         UNION SELECT to_id FROM relation WHERE kind = 'IMPLEMENTS' AND from_id = ?),
            own(id) AS (SELECT id FROM seed UNION ${OccurrenceQuerySql.contained("own")})"""
        val parameters = listOf<Any?>(holder, id, holder, id, id)
    }

    fun dependencies(key: String, filter: DependencyFilter, offset: Int, limit: Int): DependencyPage? {
        val (id, entity) = connection.query("SELECT id, key, kind, display, external, name FROM entity WHERE key = ?", listOf(key)) {
            it.getLong(1) to EntitySummary(it.getString(2), it.getString(3), it.getString(4), it.getInt(5) == 1, it.getString(6))
        }.singleOrNull() ?: return null
        if (entity.kind !in CODE_KINDS) throw InvalidQueryException(noCode(entity))
        // A routine's spec holds its parameters only: its code is in the body that implements it.
        val holder = connection.query(
            "SELECT r.from_id FROM relation r JOIN entity b ON b.id = r.from_id WHERE r.kind = 'IMPLEMENTS' AND r.to_id = ? ORDER BY b.key LIMIT 1", listOf(id)
        ) { it.getLong(1) }.firstOrNull() ?: id
        val byDefinition = entity.kind in SUBPROGRAM_KINDS &&
            connection.query("SELECT 1 FROM occurrence WHERE container_entity_id = ? LIMIT 1", listOf(holder)) { true }.isEmpty()
        val scope = Scope(id, holder, byDefinition)
        val uses = uses(scope, filter)
        val named = named(uses.mapNotNullTo(HashSet()) { it.entity }, ancestors(listOf(id, holder)).values.flatten().mapTo(HashSet()) { it.id })
        val kept = if (filter.kinds.isEmpty()) uses else uses.filter { use -> use.entity?.let { named.getValue(it).summary.kind in filter.kinds } == true }
        val (builtIns, others) = kept.partition { it.reason == ORACLE_BUILT_IN }
        val (notDecided, decided) = others.partition { it.entity == null || it.status in UNDECIDED_STATUSES }
        val rows = rows(decided, named)
        val page = rows.drop(offset).take(limit)
        return DependencyPage(
            entity = entity,
            container = if (holder == id) entity else summary(connection, holder),
            rows = page,
            total = rows.size,
            uses = kept.size.toLong(),
            byKind = tally(rows.flatMap { row -> listOf(row.entity.kind) + row.members.map { it.entity.kind } }),
            byStatus = tally(kept.map { it.status }),
            byOrigin = tally(kept.map { it.origin }),
            undecided = undecided(notDecided),
            builtIns = builtInUses(builtIns),
            offset = offset,
            nextOffset = (offset + page.size).takeIf { it < rows.size },
            usesIncomplete = gaps(scope)
        )
    }

    /** The uses inside the code of [scope] whose entity is not its own, or was not decided, as [filter] keeps them. */
    private fun uses(scope: Scope, filter: DependencyFilter): List<Use> {
        val files = filter.paths.fileCondition("o.file_id", onlyFilter = true)
        val inCode = if (scope.byDefinition) {
            """FROM occurrence d JOIN occurrence o ON o.file_id = d.file_id AND o.start_line BETWEEN d.start_line AND d.end_line
               WHERE d.entity_id IN (SELECT id FROM code) AND d.roles = 'DEFINITION'
                 AND (o.start_line > d.start_line OR o.start_col >= d.start_col)
                 AND (o.end_line < d.end_line OR o.end_line = d.end_line AND o.end_col <= d.end_col)"""
        } else {
            "FROM occurrence o WHERE o.container_entity_id IN (SELECT id FROM code)"
        }
        return connection.query(
            """${scope.ctes}
               SELECT DISTINCT o.id, o.entity_id, o.roles, o.status, o.origin, o.written, o.reason $inCode
                 AND (o.entity_id IS NULL OR o.entity_id NOT IN (SELECT id FROM own))
                 ${files?.let { "AND ${it.first}" } ?: ""}
               ORDER BY o.id""",
            scope.parameters + files?.second.orEmpty()
        ) { Use(it.getLong(1), longOrNull(it, 2), roles(it.getString(3)), it.getString(4), it.getString(5), it.getString(6), it.getString(7)) }
            .filter { use -> filter.roles.isEmpty() || use.roles.any { it in filter.roles } }
            // A dynamic statement whose text was read whole names nothing itself: what it uses is in the rows already.
            .filterNot { it.status == "DYNAMIC" && it.reason in READ_WHOLE }
    }

    /**
     * Each entity of [ids] with the entity whose row lists it, and those entities too, by id. That row is the
     * outermost entity of a [GROUPING_KINDS] kind it is in, or is, that does not hold the asked entity ([enclosing]):
     * a column is in its table's row, a routine in its package's, the field of a record type of another package in
     * that package's. Every use of a row's entity or of what it contains is then in its row.
     */
    private fun named(ids: Set<Long>, enclosing: Set<Long>): Map<Long, Named> {
        val groups = ancestors(ids).mapValues { (_, chain) ->
            chain.filter { it.kind in GROUPING_KINDS && it.id !in enclosing }.maxByOrNull { it.depth }?.id
        }
        val summaries = summaries(ids + groups.values.filterNotNull())
        return summaries.mapValues { (id, summary) -> Named(summary, groups[id]?.takeIf { it != id }) }
    }

    private class Ancestor(val id: Long, val depth: Int, val kind: String)

    /** Each entity of [ids] with itself and every entity it is in, up the parent chain. */
    private fun ancestors(ids: Collection<Long>): Map<Long, List<Ancestor>> = connection.query(
        """WITH RECURSIVE up(start, id, depth) AS (
             SELECT value, value, 0 FROM json_each(?)
             UNION ALL SELECT u.start, e.parent_id, u.depth + 1 FROM up u JOIN entity e ON e.id = u.id WHERE e.parent_id IS NOT NULL)
           SELECT u.start, u.id, u.depth, e.kind FROM up u JOIN entity e ON e.id = u.id""",
        listOf(ids.joinToString(",", "[", "]"))
    ) { it.getLong(1) to Ancestor(it.getLong(2), it.getInt(3), it.getString(4)) }.groupBy({ it.first }, { it.second })

    private fun summaries(ids: Set<Long>): Map<Long, EntitySummary> = if (ids.isEmpty()) emptyMap() else connection.query(
        "SELECT e.id, e.key, e.kind, e.display, e.external, e.name FROM json_each(?) j JOIN entity e ON e.id = j.value",
        listOf(ids.joinToString(",", "[", "]"))
    ) { it.getLong(1) to EntitySummary(it.getString(2), it.getString(3), it.getString(4), it.getInt(5) == 1, it.getString(6)) }.toMap()

    /** The rows of the decided [uses]: one per entity, or per entity listing it ([named]), by count. */
    private fun rows(uses: List<Use>, named: Map<Long, Named>): List<UsedEntity> =
        uses.groupBy { it.entity!! }.entries.groupBy { (id, _) -> named.getValue(id).group ?: id }.map { (top, entries) ->
            val members = entries.filter { it.key != top }.map { (id, its) -> used(named.getValue(id).summary, its, emptyList()) }
            used(named.getValue(top).summary, entries.flatMap { it.value }, members.sortedWith(ORDER))
        }.sortedWith(ORDER)

    private fun used(entity: EntitySummary, uses: List<Use>, members: List<UsedEntity>) = UsedEntity(
        entity, uses.size.toLong(), tally(uses.flatMap { it.roles }), tally(uses.map { it.status }.filter { it != "RESOLVED" }),
        tally(uses.map { it.origin }.filter { it != "STATIC" }), members
    )

    /** The uses no entity was decided for, or of an undecided status, by status, then by the name as written. */
    private fun undecided(uses: List<Use>): List<UndecidedUses> {
        if (uses.isEmpty()) return emptyList()
        val candidates = candidates(uses.filter { it.status == "AMBIGUOUS" }.map { it.occurrence })
        return uses.groupBy { it.status }.toSortedMap().map { (status, its) ->
            val names = names(its, candidates)
            UndecidedUses(status, its.size.toLong(), tally(its.mapNotNull { it.reason }), names.take(NAMES_SHOWN), names.size)
        }
    }

    private fun builtInUses(uses: List<Use>): BuiltInUses? {
        if (uses.isEmpty()) return null
        val names = names(uses, emptyMap())
        return BuiltInUses(uses.size.toLong(), names.take(NAMES_SHOWN), names.size)
    }

    /** [uses] by the name as written, the most used first, an ambiguous name with its [candidates]. */
    private fun names(uses: List<Use>, candidates: Map<Long, List<EntitySummary>>): List<UndecidedName> =
        uses.groupBy { it.written.uppercase() }.values.map { same ->
            UndecidedName(
                same.first().written, same.size.toLong(), tally(same.flatMap { it.roles }),
                tally(same.map { it.origin }.filter { it != "STATIC" }),
                same.flatMap { candidates[it.occurrence].orEmpty() }.distinct().sortedBy { it.key }.take(CANDIDATES_SHOWN)
            )
        }.sortedWith(compareByDescending<UndecidedName> { it.count }.thenBy { it.written })

    private fun candidates(occurrences: List<Long>): Map<Long, List<EntitySummary>> = if (occurrences.isEmpty()) emptyMap() else connection.query(
        """SELECT c.occurrence_id, e.key, e.kind, e.display, e.external, e.name
           FROM json_each(?) j JOIN occurrence_candidate c ON c.occurrence_id = j.value JOIN entity e ON e.id = c.entity_id""",
        listOf(occurrences.joinToString(",", "[", "]"))
    ) { it.getLong(1) to EntitySummary(it.getString(2), it.getString(3), it.getString(4), it.getInt(5) == 1, it.getString(6)) }
        .groupBy({ it.first }, { it.second })

    private fun gaps(scope: Scope): List<UsesGap>? = connection.query(
        """${scope.ctes}
           SELECT e.key, g.reasons FROM uses_gap g JOIN entity e ON e.id = g.entity_id WHERE g.entity_id IN (SELECT id FROM own) ORDER BY e.key""",
        scope.parameters
    ) { UsesGap(it.getString(1), it.getString(2).split(',')) }.ifEmpty { null }

    companion object {
        private val SUBPROGRAM_KINDS = setOf("PROCEDURE", "FUNCTION")

        /** The kinds whose code the index holds: a package or type with its body, a routine, a trigger, a view, a cursor, a Forms object. */
        val CODE_KINDS = setOf(
            "PACKAGE", "PROCEDURE", "FUNCTION", "TYPE", "TRIGGER", "VIEW", "MATERIALIZED_VIEW", "CURSOR", "FORMS_MODULE", "FORMS_BLOCK",
            "FORMS_ITEM", "FORMS_TRIGGER", "FORMS_PROGRAM_UNIT", "FORMS_RECORD_GROUP", "FORMS_LIBRARY"
        )

        /** The kinds whose row lists what they contain: a relation's columns, a package's or type's members, a library's units. */
        private val GROUPING_KINDS = setOf("TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE", "UNKNOWN_RELATION", "PACKAGE", "TYPE", "FORMS_LIBRARY")

        private val ORDER = compareByDescending<UsedEntity> { it.count }.thenBy { it.entity.key }

        /** The most names of one status an answer lists, the most used first. */
        const val NAMES_SHOWN = 50

        private const val CANDIDATES_SHOWN = 10

        /** The statuses of a use whose entity was not decided, even when the index gives it one to stand for the name. */
        val UNDECIDED_STATUSES = setOf("UNRESOLVED", "AMBIGUOUS", "DYNAMIC")

        /** The reasons of a dynamic statement whose text was read whole. */
        private val READ_WHOLE = setOf("PARSED", "VARIABLE_PARSED")

        /** The reason of a use of a name Oracle provides (a built-in, a supplied package or type) that the sources do not declare. */
        private const val ORACLE_BUILT_IN = "ORACLE_BUILT_IN"

        private fun noCode(entity: EntitySummary) = "${entity.key} is a ${entity.kind}, which holds no code, so it uses nothing. " + when (entity.kind) {
            "COLUMN" -> "Who reads and writes it is who uses it; a view column is computed from its base columns."
            "TABLE", "OBJECT_TABLE", "UNKNOWN_RELATION" -> "Its triggers are entities of their own: ask for one of them."
            else -> "Ask for the package, routine, trigger, view or Forms object it is in."
        }
    }
}
