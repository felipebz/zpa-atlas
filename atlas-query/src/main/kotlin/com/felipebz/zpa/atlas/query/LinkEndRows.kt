//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/**
 * The rows of [LinkRows] by what they lead to, each read once: the columns a walk goes back through share most of the
 * parameters and targets on the way, and are read together, a hop at a time ([LinkEnd.ofAll]).
 */
internal class LinkEndRows(private val rows: LinkRows) {
    val order get() = rows.order
    private val values = ById { ids -> rows.valuesWrittenTo(ids).groupBy { it.column } }
    private val reads = ById { ids -> rows.readsWrittenTo(ids).groupBy { it.value.column } }
    private val blockWrites = ById { ids -> rows.blockWritesTo(ids).groupBy { it.column } }
    private val arguments = ById { ids -> rows.argumentsTo(ids).groupBy { it.parameter!! } }
    private val places = ById { ids -> rows.placesInto(ids).groupBy { it.target!! } }
    private val landings = ById { ids -> places[ids].map(::landing).distinctBy { Triple(it.target, it.field, it.column) }.groupBy { it.target } }
    private val elsewhere = ById { ids -> rows.writesElsewhere(ids, places[ids].map(::landing)).groupBy({ it.first }, { it.second }) }
    private val kinds = ById { ids -> rows.kinds(ids).mapValues { listOf(it.value) } }
    private val partners = ById { ids -> rows.partners(ids) }
    private val outside = ById { ids -> rows.withoutBody(ids).associateWith { listOf(it) } }
    private val views = ById { ids -> rows.viewEdges(ids, toViews = true) }
    private val bases = ById { ids -> rows.viewEdges(ids, toViews = false) }
    private val written = ById { ids -> rows.written(ids).associateWith { listOf(it) } }
    private val unvalued = ById { ids -> rows.unvaluedWrites(ids).mapValues { listOf(it.value) } }

    /** The rows of each id, read for those not known yet, all at once. */
    private class ById<T>(private val load: (List<Long>) -> Map<Long, List<T>>) {
        private val known = HashMap<Long, List<T>>()

        operator fun get(ids: Collection<Long>): List<T> {
            val unknown = ids.filter { it !in known }.distinct()
            if (unknown.isNotEmpty()) load(unknown).let { found -> unknown.forEach { known[it] = found[it].orEmpty() } }
            return ids.flatMap { known.getValue(it) }
        }
    }

    fun valuesWrittenTo(columns: Collection<Long>) = values[columns]
    fun readsWrittenTo(columns: Collection<Long>) = reads[columns]
    fun blockWritesTo(columns: Collection<Long>) = blockWrites[columns]
    fun argumentsTo(parameters: Collection<Long>) = arguments[parameters]
    fun placesInto(targets: Collection<Long>) = places[targets]

    /** The columns read into each of [targets] and its fields, each once, at one of the lines it is read at. */
    fun landingsInto(targets: Collection<Long>) = landings[targets]

    /** The writes of the [target] at a line where no column is read into it, each as the target's name as written there. */
    fun writesElsewhere(target: Long): List<String> = elsewhere[listOf(target)]

    /** The [targets] with such a write. */
    fun writtenElsewhere(targets: Collection<Long>): Set<Long> {
        knowAssigned(targets)
        return targets.filterTo(HashSet()) { writesElsewhere(it).isNotEmpty() }
    }

    fun knowAssigned(targets: Collection<Long>) { elsewhere[targets] }

    fun knowKinds(entities: Collection<Long>) { kinds[entities] }
    fun kind(entity: Long): String? = kinds[listOf(entity)].singleOrNull()
    fun ofKind(entities: Collection<Long>, kind: String): Set<Long> {
        knowKinds(entities)
        return entities.filterTo(LinkedHashSet()) { kind(it) == kind }
    }

    /** The parameter [id] and its twin, as [LinkEvidence.partners] gives them. */
    fun partners(id: Long): List<Long> = partners[listOf(id)]
    fun knowPartners(parameters: Collection<Long>) { partners[parameters] }
    fun withoutBody(parameters: Collection<Long>): Set<Long> = outside[parameters].toSet()

    /** The column [id] and the view columns computed from it, through every level of views. */
    fun viewed(id: Long): Set<Long> = closure(listOf(id), views)

    /** [columns] and the columns the view columns among them are computed from, through every level of views. */
    fun bases(columns: Collection<Long>): Set<Long> = closure(columns, bases)

    /** The writes of the column [id] whose statement gives them no value. */
    fun unvaluedWrites(id: Long): Long = unvalued[listOf(id)].singleOrNull() ?: 0

    /** Whether something writes a view column computed from the column [id]. */
    fun viewWritten(id: Long): Boolean = written[viewed(id) - id].isNotEmpty()

    /** Reads what is asked of each of [sources] and [ends] ahead of asking it column by column. */
    fun knowColumns(sources: Collection<Long>, ends: Collection<Long>) {
        closure(sources + ends, views)
        written[closure(ends, views)]
        unvalued[ends]
    }

    private fun landing(place: LinkPlace) = LinkLanding(place.target!!, place.field, place.column, place.file, place.line)

    private fun closure(ids: Collection<Long>, edges: ById<Long>): Set<Long> {
        val reached = LinkedHashSet(ids)
        var level: Collection<Long> = reached.toList()
        while (level.isNotEmpty()) level = edges[level].filter(reached::add)
        return reached
    }
}
