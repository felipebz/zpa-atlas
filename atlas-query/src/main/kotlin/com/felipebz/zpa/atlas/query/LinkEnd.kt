//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/**
 * The rows of the index that can link a column to where links end, the column [column] or the target [asked], and no
 * others ([rows] holds more): the values written there, the targets and parameters they name, and, call by call, what is passed to those
 * parameters. A [LinkReading] from one of [sources] over them finds the links it finds over the whole index
 * ([LinkRows]) that end there: every row on the way to the end is here, and each says as much as it does there.
 */
internal class LinkEnd private constructor(private val rows: LinkEndRows, columns: List<Long>, val asked: AskedTarget?) : LinkEvidence {
    constructor(rows: LinkEndRows, column: Long) : this(rows, listOf(column), null)
    constructor(rows: LinkEndRows, asked: AskedTarget) : this(rows, emptyList(), asked)

    val column = columns.singleOrNull()
    val values = rows.valuesWrittenTo(columns)
    val reads = rows.readsWrittenTo(columns)
    val blockWrites = rows.blockWritesTo(columns)

    /** The arguments bound to the parameters on the way, those of [asked] among them. */
    val arguments: List<LinkArgument>

    /** The parameters on the way, each with the ids that stand for it ([partners]). */
    val twins: Map<Long, List<Long>>

    init {
        val found = ArrayList<LinkArgument>()
        val twins = HashMap<Long, List<Long>>()
        var level: Collection<Long> = when {
            asked == null -> parameters(values.filter { it.field == null }.mapNotNull { it.entity })
            asked.field == null -> parameters(asked.ids)
            else -> emptyList()
        }
        while (level.isNotEmpty()) {
            rows.knowPartners(level)
            for (ids in level.map(rows::partners)) ids.forEach { id -> twins[id] = listOf(id) + (ids - id) }
            val passed = rows.argumentsTo(level.flatMapTo(LinkedHashSet()) { twins.getValue(it) })
            found += passed
            level = parameters(passed.filter { it.field == null }.mapNotNull { it.entity }).filter { it !in twins }
        }
        this.twins = twins
        arguments = found.distinctBy { it.id }
    }

    /** What a column may be read into on the way. */
    private val targets: Set<Long> = buildSet {
        values.mapNotNullTo(this) { it.entity }
        reads.mapNotNullTo(this) { it.value.entity }
        arguments.mapNotNullTo(this) { it.entity }
        blockWrites.mapTo(this) { it.item }
        asked?.let { addAll(it.ids) }
    }
    private val places = rows.placesInto(targets)

    /** Every column a link to the end may start from, in no order that matters. */
    val sources: Set<Long> = run {
        val named = values.mapNotNull { it.entity } + reads.mapNotNull { it.value.entity } +
            arguments.filter { asked != null && it.parameter in asked.ids }.mapNotNull { it.entity }
        rows.bases(rows.ofKind(named, "COLUMN") + values.mapNotNull { it.columnId } + arguments.mapNotNull { it.columnId } + places.map { it.column })
    }

    private val placesByColumn by lazy { places.groupBy { it.column } }
    private val filled by lazy { places.mapTo(HashSet()) { it.target!! to it.field } }
    private val valuesByName by lazy { values.filter { it.entity != null }.groupBy { it.entity!! } }
    private val valuesByType by lazy { values.filter { it.columnId != null }.groupBy { it.columnId!! } }
    private val argumentsByName by lazy { arguments.filter { it.entity != null }.groupBy { it.entity!! } }
    private val argumentsByType by lazy { arguments.filter { it.columnId != null }.groupBy { it.columnId!! } }
    private val readsByName by lazy { reads.groupBy { it.value.entity!! } }
    private val blockWritesByItem by lazy { blockWrites.groupBy { it.item } }
    private val elsewhere by lazy { rows.writtenElsewhere(filledTargets) }
    private val outside by lazy { rows.withoutBody(arguments.mapNotNull { it.parameter }.distinct()) }
    private val filledTargets: Set<Long> get() = places.mapTo(HashSet()) { it.target!! }

    override fun placesOf(columns: Collection<Long>) = columns.flatMap { placesByColumn[it].orEmpty() }.sortedWith(LinkPlace.ORDER)
    override fun valuesNaming(entities: Collection<Long>) = entities.flatMap { valuesByName[it].orEmpty() }.sortedWith(LinkValue.BY_NAME)
    override fun valuesTyped(columns: Collection<Long>) = columns.flatMap { valuesByType[it].orEmpty() }.sortedWith(LinkValue.BY_TYPE)
    override fun argumentsNaming(entities: Collection<Long>) = entities.flatMap { argumentsByName[it].orEmpty() }.sortedWith(LinkArgument.BY_NAME)
    override fun argumentsTyped(columns: Collection<Long>) = columns.flatMap { argumentsByType[it].orEmpty() }.sortedWith(LinkArgument.BY_TYPE)
    override fun readsOf(entities: Collection<Long>) = entities.flatMap { readsByName[it].orEmpty() }.sortedWith(LinkRead.ORDER)
    override fun blockWritesFrom(items: Collection<Long>) = items.flatMap { blockWritesByItem[it].orEmpty() }.sortedWith(compareBy({ it.item }, { it.occurrence }))
    override fun landings(targets: Collection<Long>) = rows.landingsInto(targets)
    override fun writtenElsewhere(targets: Collection<Long>, landings: List<LinkLanding>) = targets.filterTo(HashSet()) { it in elsewhere }
    override fun filledFields(records: Collection<Long>) = filled
    override fun partners(parameters: Collection<Long>) = parameters.associateWith { twins.getValue(it) }
    override fun withoutBody(parameters: Collection<Long>) = parameters.filterTo(HashSet()) { it in outside }

    private fun parameters(entities: Collection<Long>): Set<Long> = rows.ofKind(entities, "PARAMETER")

    companion object {
        /** An end for each of [columns], what they need read for all of them at once. */
        fun ofAll(rows: LinkEndRows, columns: List<Long>): Sequence<LinkEnd> {
            val all = LinkEnd(rows, columns, null)
            rows.knowAssigned(all.filledTargets)
            rows.withoutBody(all.arguments.mapNotNull { it.parameter }.distinct())
            rows.knowColumns(all.sources, columns)
            return columns.asSequence().map { LinkEnd(rows, it) }
        }
    }
}
