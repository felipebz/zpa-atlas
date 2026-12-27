//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection
import java.util.*

/**
 * Counts what lands where links end ([LinkEnd]) besides the columns the links give: [values] by value kind, and in
 * [notFollowed] what a column's value may be behind ([SourceNotFollowed]). A parameter written there stands for what
 * its calls pass, each argument counted once; without a call, it is a name that leads to no column. A name no column is
 * read into may still hold one when the code assigns it, alone or in an expression: [SourceNotFollowed.ASSIGNED], as when
 * it is asked about itself.
 */
internal class OtherValues(private val connection: Connection, private val rows: LinkEndRows) {
    val values = TreeMap<String, Long>()
    val notFollowed = TreeMap<SourceNotFollowed, Long>()
    private val names = Names()
    private val formsCallers = FormsCallers(connection)

    fun count(end: LinkEnd) = Counting(end).count()

    /** Counts the [writes] that give the column its own value back, and no other column's. */
    fun countOwn(writes: Set<Pair<Long, Int>>) = other(SELF, writes.size.toLong())

    private fun other(kind: String, n: Long = 1) {
        if (n > 0) values.merge(kind, n, Long::plus)
    }

    private fun skip(reason: SourceNotFollowed, n: Long = 1) {
        if (n > 0) notFollowed.merge(reason, n, Long::plus)
    }

    private inner class Counting(private val end: LinkEnd) {
        private val counted = HashSet<Long>()

        fun count() {
            names.know(end.values.mapNotNull { it.entity } + end.reads.mapNotNull { it.value.entity } + end.arguments.mapNotNull { it.entity } + end.twins.keys +
                end.blockWrites.map { it.item })
            names.learn(end)
            rows.knowAssigned((end.values.mapNotNull { it.entity } + end.reads.mapNotNull { it.value.entity } + end.arguments.mapNotNull { it.entity } + end.blockWrites.map { it.item })
                .filterNot { names.holdsColumn(Name(it, null)) })
            end.column?.let(::countColumn)
            end.asked?.let(::countTarget)
        }

        private fun countColumn(column: Long) {
            val reads = end.reads.groupBy({ it.value.write }, { Name(it.value.entity!!, it.value.field) })
            for (value in end.values) when (value.kind) {
                "NAME", LinkReading.FIELD -> named(value.kind, value.entity, value.field, value.columnId) { names.unkeyed(value.container, value.value) }
                "EXPRESSION" -> expression(reads[value.write].orEmpty())
                else -> other(value.kind)
            }
            for (item in end.blockWrites.map { it.item }.distinct()) named(FORMS_ITEM, item, null, null) { false }
            skip(SourceNotFollowed.NO_VALUE, rows.unvaluedWrites(column))
            if (rows.viewWritten(column)) skip(SourceNotFollowed.THROUGH_VIEW, UsageReader(connection).writesThroughViews(column))
        }

        private fun countTarget(asked: AskedTarget) {
            if (asked.field == null) passed(asked.id) else asked.ids.forEach { id -> names.parameter(id)?.arguments?.forEach { other(it.kind) } }
            skip(SourceNotFollowed.ASSIGNED, asked.ids.sumOf { id -> names.assignments(Name(id, asked.field)) }.toLong())
        }

        /** A name written or passed: a column's, one a column is read into, or [typed] as a column, is a link's. */
        private fun named(kind: String, entity: Long?, field: String?, typed: Long?, unkeyed: () -> Boolean) {
            val linked = typed != null || entity != null && names.holdsColumn(Name(entity, field))
            val calls = entity != null && field == null && passed(entity)
            val assigned = !linked && entity != null && names.assignments(Name(entity, field)) > 0
            if (assigned) skip(SourceNotFollowed.ASSIGNED)
            if (linked || calls || assigned) return
            if (entity == null && unkeyed()) skip(SourceNotFollowed.TARGET_NOT_KNOWN) else other(kind)
        }

        /** The expression written, by the names it reads: each column, or target one is read into, is a link's. */
        private fun expression(reads: List<Name>) {
            val unknown = reads.count { names.fieldUnknown(it) }
            val fed = reads.any { !names.holdsColumn(it) && names.fed(it) }
            skip(SourceNotFollowed.FIELD_NOT_KNOWN, unknown.toLong())
            if (fed) skip(SourceNotFollowed.READ_IN_EXPRESSION)
            val assigned = assigned(reads)
            if (unknown == 0 && !fed && !assigned && reads.none(names::holdsColumn)) other("EXPRESSION")
        }

        /** Whether an expression reads one of [reads] that the code sets with no column read into it, counted once. */
        private fun assigned(reads: List<Name>): Boolean {
            val assigned = reads.any { !names.holdsColumn(it) && !names.fieldUnknown(it) && names.assignments(it) > 0 }
            if (assigned) skip(SourceNotFollowed.ASSIGNED)
            return assigned
        }

        /** The [arguments] passed as an expression, by the names each reads. */
        private fun passedInside(arguments: List<LinkArgument>) {
            val read = names.readsIn(arguments)
            rows.knowAssigned(read.flatten().filterNot(names::holdsColumn).map { it.entity })
            for (reads in read) {
                val fed = reads.any(names::fed)
                if (fed) skip(SourceNotFollowed.READ_IN_EXPRESSION)
                if (!assigned(reads) && !fed) other("EXPRESSION")
            }
        }

        /** What the calls pass to the parameter [id], counted the first time; false when it is no parameter or has no call. */
        private fun passed(id: Long): Boolean {
            val parameter = names.parameter(id) ?: return false
            if (parameter.arguments.isEmpty() && parameter.unbound.isEmpty()) return false
            if (!counted.add(parameter.id)) return true
            parameter.unbound.forEach { (reason, n) -> skip(reason, n) }
            val (expressions, others) = parameter.arguments.partition { it.kind == "EXPRESSION" }
            passedInside(expressions)
            for (argument in others) when (argument.kind) {
                "NAME", LinkReading.FIELD ->
                    if (argument.columnId == null && names.isColumn(argument.entity) && argument.parameter !in end.asked?.ids.orEmpty()) skip(SourceNotFollowed.COLUMN_ARGUMENT)
                    else named(argument.kind, argument.entity, argument.field, argument.columnId) { false }
                else -> other(argument.kind)
            }
            return true
        }
    }

    /** A name as it is read: its entity, and the field of it. */
    private data class Name(val entity: Long, val field: String?)

    /** A parameter ([id] the first of its spec's and body's), what its calls pass to it, and its calls that bind no argument to it, by reason. */
    private class Parameter(val id: Long, val arguments: List<LinkArgument>, unbound: () -> Map<SourceNotFollowed, Long>) {
        val unbound by lazy(unbound)
    }

    /** A call with an argument tied to no parameter: [called] when the index knows the routine, and the parameters its other arguments are [bound] to. */
    private class UndecidedCall(val called: Boolean, val bound: Set<Long>)

    /** What the names met hold, read from the index once each. */
    private inner class Names {
        private val filled = HashMap<Long, Set<String?>>()
        private val parameters = HashMap<Long, Parameter>()
        private val fed = HashMap<Long, Boolean>()
        private val keys = HashMap<Long, String>()
        private val undecided = HashMap<List<Long>, List<UndecidedCall>>()

        /** The names places write that have no entity, by their container. */
        private val unkeyed by lazy {
            connection.query("SELECT container_entity_id, target_written FROM column_place WHERE target_entity_id IS NULL") {
                longOrNull(it, 1) to it.getString(2).filterNot(Char::isWhitespace).uppercase(Locale.ROOT)
            }.toSet()
        }

        fun know(entities: Collection<Long>) {
            val unknown = entities.filter { it !in filled }.distinct()
            if (unknown.isEmpty()) return
            rows.knowKinds(unknown)
            val fields = rows.placesInto(unknown).groupBy({ it.target!! }, { it.field })
            unknown.forEach { filled[it] = fields[it].orEmpty().toSet() }
        }

        /** The parameters on the way to [end], with what it read of them. */
        fun learn(end: LinkEnd) {
            val passed = end.arguments.groupBy { it.parameter }
            for (ids in end.twins.values.map { it.sorted() }.distinct()) {
                if (ids.none(parameters::containsKey)) known(ids, ids.flatMap { passed[it].orEmpty() })
            }
        }

        private fun known(ids: List<Long>, arguments: List<LinkArgument>): Parameter {
            val parameter = Parameter(ids.min(), arguments) { unbound(ids) }
            ids.forEach { parameters[it] = parameter }
            return parameter
        }

        fun isColumn(entity: Long?) = entity != null && rows.kind(entity) == "COLUMN"

        fun unkeyed(container: Long?, value: String?) = value != null && container to value.uppercase(Locale.ROOT) in unkeyed

        /** The field of [entity] that [written] names ([WrittenColumnsReader.fieldRead]). */
        fun field(entity: Long, written: String): String? = WrittenColumnsReader.fieldRead(
            keys.getOrPut(entity) { connection.query("SELECT key FROM entity WHERE id = ?", listOf(entity)) { it.getString(1) }.single() }, written)

        /** How many writes of [name] in the code read no column into it: of the target whole, or of the same field of it. */
        fun assignments(name: Name): Int = rows.writesElsewhere(name.entity).count { written ->
            name.field == null || field(name.entity, written).let { it == null || it == name.field }
        }

        /** Whether [name] is a column or a target, or field of one, some column is read into. */
        fun holdsColumn(name: Name) = isColumn(name.entity) || name.field in filled[name.entity].orEmpty()

        /** Whether [name] is read whole while columns are read into its fields alone. */
        fun fieldUnknown(name: Name) = name.field == null && !filled[name.entity].isNullOrEmpty() && !holdsColumn(name)

        /** Whether some column's value may reach [name]: it holds one, or it is a parameter some call passes one to, whole or in an expression. */
        fun fed(name: Name): Boolean = holdsColumn(name) || fieldUnknown(name) || name.field == null && fed.getOrPut(name.entity) {
            // A cycle back to the parameter brings nothing of its own.
            fed[name.entity] = false
            val arguments = parameter(name.entity)?.arguments.orEmpty()
            arguments.any { it.columnId != null || it.entity != null && holdsColumn(Name(it.entity, it.field)) } ||
                arguments.any { it.entity != null && it.field == null && fed(Name(it.entity, null)) } ||
                readsIn(arguments.filter { it.kind == "EXPRESSION" }).any { it.any(::fed) }
        }

        fun parameter(id: Long): Parameter? {
            if (rows.kind(id) != "PARAMETER") return null
            return parameters[id] ?: run {
                val ids = rows.partners(id)
                known(ids, rows.argumentsTo(ids).also { arguments -> know(arguments.mapNotNull { it.entity }) })
            }
        }

        /**
         * The calls of the routine of the parameter [ids] with an argument tied to no parameter, and none to this one: of
         * a routine the index knows, or of one among the candidates of a call it did not decide.
         */
        private fun unbound(ids: List<Long>): Map<SourceNotFollowed, Long> {
            val marks = ids.joinToString(",") { "?" }
            val (keys, routines) = connection.query("SELECT key, parent_id FROM entity WHERE id IN ($marks)", ids) { it.getString(1) to it.getLong(2) }.unzip()
            if (keys.any { it.startsWith("forms:") }) {
                return if (keys.any(formsCallers::notFollowed)) mapOf(SourceNotFollowed.CALLERS_NOT_FOLLOWED to 1L) else emptyMap()
            }
            return undecided.getOrPut(routines.sorted()) { undecided(routines) }.filter { call -> ids.none(call.bound::contains) }
                .groupingBy { if (it.called) SourceNotFollowed.ARGUMENT_NOT_BOUND else SourceNotFollowed.CALL_NOT_RESOLVED }.eachCount().mapValues { it.value.toLong() }
        }

        /** The calls of [routines], or that may be of one of them, with an argument tied to no parameter: read once, for all their parameters. */
        private fun undecided(routines: List<Long>): List<UndecidedCall> {
            val marks = routines.joinToString(",") { "?" }
            return connection.query(
                """SELECT o.id, o.entity_id IS NOT NULL AND o.status <> 'UNRESOLVED', a.parameter_entity_id FROM occurrence o JOIN call_argument a ON a.occurrence_id = o.id
                   WHERE o.id IN (SELECT id FROM occurrence WHERE entity_id IN ($marks) UNION SELECT occurrence_id FROM occurrence_candidate WHERE entity_id IN ($marks))
                     AND instr(',' || o.roles || ',', ',CALL,') > 0
                     AND EXISTS (SELECT 1 FROM call_argument n WHERE n.occurrence_id = o.id AND n.parameter_entity_id IS NULL)""", routines + routines
            ) { Triple(it.getLong(1), it.getInt(2) == 1, longOrNull(it, 3)) }
                .groupBy { it.first }.values.map { arguments -> UndecidedCall(arguments.first().second, arguments.mapNotNullTo(HashSet()) { it.third }) }
        }

        /** The names read inside each of [arguments]. */
        fun readsIn(arguments: List<LinkArgument>): List<List<Name>> {
            if (arguments.isEmpty()) return emptyList()
            val read = connection.prepareStatement(
                """SELECT r.entity_id, e.key, r.written, r.start_line, r.start_col, r.end_line, r.end_col FROM occurrence r JOIN entity e ON e.id = r.entity_id
                   WHERE r.file_id = ? AND r.start_line BETWEEN ? AND ? AND instr(',' || r.roles || ',', ',READ,') > 0"""
            ).use { statement ->
                arguments.map { argument ->
                    statement.bind(listOf(argument.file, argument.line, argument.end / WrittenColumnsReader.LINE_WIDTH))
                    statement.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) {
                                if (LinkRows.at(rs.getInt(4), rs.getInt(5)) < argument.start || LinkRows.at(rs.getInt(6), rs.getInt(7)) > argument.end) continue
                                add(Name(rs.getLong(1), WrittenColumnsReader.fieldRead(rs.getString(2), rs.getString(3))))
                            }
                        }
                    }
                }
            }
            know(read.flatten().map { it.entity })
            return read
        }
    }

    private companion object {
        /** What [values] counts the Forms items saved to the column under, which are no value of the code. */
        const val FORMS_ITEM = "FORMS_ITEM"

        /** What [values] counts the writes of the column's own value under. */
        const val SELF = "SELF"
    }
}
