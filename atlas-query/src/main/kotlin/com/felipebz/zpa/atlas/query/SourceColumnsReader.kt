//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection

/**
 * The columns whose value lands in a column or a PL/SQL target: the links of [WrittenColumnsReader], found from where
 * they end. Each column that may link to the end ([LinkEnd.sources]) is read as the forward walk reads it
 * ([LinkReading]), over the rows that can reach the end alone.
 */
internal class SourceColumnsReader(private val connection: Connection, private val written: WrittenColumnsReader) {
    private val rows = LinkEndRows(LinkRows(connection))
    private val types = HashMap<Long, String?>()

    /** The columns whose value lands in the column or target [key] (in its [field]), [hops] links away at most, [limit] rows from [offset]; null when there is no such entity. */
    fun read(key: String, field: String?, hops: Int, offset: Int, limit: Int): SourceColumnsPage? {
        val walk = walk(key, field, hops) ?: return null
        return SourceColumnsPage(hops, walk.rows.drop(offset).take(limit), walk.rows.size, offset, (offset + limit).takeIf { it < walk.rows.size },
            walk.otherValues, walk.notFollowed)
    }

    /** Every row [read] finds for the same arguments, counted by [dimensions]: the source column, the file of each write. */
    fun groups(key: String, field: String?, hops: Int, dimensions: List<WrittenDimension>, offset: Int, limit: Int): SourceColumnGroupsPage? {
        val walk = walk(key, field, hops) ?: return null
        val groups = groupWrites(walk.rows, walk.writesAt, dimensions) { it.column }.map { (values, rows) ->
            SourceColumnGroup(values, rows.size, rows.sumOf { it.second.writes }, rows.any { it.second.sure > 0 })
        }.sortedWith(compareByDescending<SourceColumnGroup> { it.count }.thenBy { groupOrder(it.values) })
        val page = groups.drop(offset).take(limit)
        return SourceColumnGroupsPage(hops, walk.rows.size, dimensions.map { it.name }, page, groups.size, offset, (offset + page.size).takeIf { it < groups.size },
            walk.otherValues, walk.notFollowed)
    }

    /** The rows found going back from [start], by hop, then by the column or target they are written to, and what else lands in each of those. */
    private inner class Walk(private val start: Long) {
        val rows = ArrayList<SourceColumn>()
        /** For each of [rows], its writes and the sure ones among them by the path of their file. */
        val writesAt = ArrayList<Map<String, WriteCount>>()
        private val others = OtherValues(connection, this@SourceColumnsReader.rows)
        private val reached = hashSetOf(start)
        val otherValues get() = others.values.map { (value, n) -> Count(value, n) }
        val notFollowed get() = others.notFollowed.map { (reason, n) -> Count(reason.name, n) }

        /** The rows of the links that end at each of [ends], at [hop]; returns the columns to go on from, as the forward walk does. */
        fun hop(hop: Int, ends: Sequence<LinkEnd>): List<Long> {
            val before = reached.toSet()
            val next = LinkedHashSet<Long>()
            for (end in ends) {
                val (links, own) = linksTo(end)
                for (link in links) {
                    val again = link.from in before
                    rows += row(link, end.column ?: start, hop, again)
                    writesAt += link.files.mapKeys { (file, _) -> written.path(file) }
                    if (!again) next += link.from
                }
                others.count(end)
                others.countOwn(own - links.flatMapTo(HashSet()) { it.writes })
            }
            reached += next
            return next.toList()
        }
    }

    private fun walk(key: String, field: String?, hops: Int): Walk? {
        val (id, kind) = connection.query("SELECT id, kind FROM entity WHERE key = ?", listOf(key)) { it.getLong(1) to it.getString(2) }.singleOrNull() ?: return null
        val walk = Walk(id)
        var frontier = walk.hop(1, sequenceOf(end(key, id, kind, field)))
        for (hop in 2..hops) frontier = walk.hop(hop, LinkEnd.ofAll(rows, frontier))
        return walk
    }

    /** Where the links to the entity [id] of [kind] end; refused when no value is written to such a kind. */
    private fun end(key: String, id: Long, kind: String, field: String?): LinkEnd = when (kind) {
        "COLUMN" -> if (field == null) LinkEnd(rows, id) else throw InvalidQueryException("A COLUMN has no field: field goes with a record's key")
        "PARAMETER" -> LinkEnd(rows, AskedTarget(id, rows.partners(id).toSet(), field))
        in SOURCE_TARGET_KINDS -> LinkEnd(rows, AskedTarget(id, setOf(id), field))
        else -> throw InvalidQueryException(
            "$key is a $kind: the columns behind it need the key of a COLUMN, or of a variable, parameter or field (${SOURCE_TARGET_KINDS.joinToString(", ")}).")
    }

    /** The links that end at [end], in the order of their rows, and the writes there of the column's own value. */
    private fun linksTo(end: LinkEnd): Pair<List<Link>, Set<Pair<Long, Int>>> {
        val own = HashSet<Pair<Long, Int>>()
        val links = end.sources.flatMap { from ->
            val reading = LinkReading(from, rows.viewed(from), end, written::path)
            (end.asked?.let(reading::linksInto) ?: reading.links()).also { own += reading.ownWrites }
        }
        return links.sortedWith(compareBy({ !it.sure }, { written.entity(it.from).key }, { it.via.ordinal })) to own
    }

    /** The row the forward walk gives [link] from its column at the column's own size, told from the other end. */
    private fun row(link: Link, to: Long, hop: Int, again: Boolean): SourceColumn {
        val type = written.columnSize(type(link.from))
        val row = written.row(link, hop, again, type(link.column), Against(type.length, type.unit, scale = type.scale), false)
        return SourceColumn(row.from, type, written.entity(to), hop, row.via, row.through, row.written, row.parameter, row.path, row.line, row.writes, row.viaView,
            row.sure, row.doubts, row.functions, row.concatenated, again, row.passedThrough, link.field)
    }

    private fun type(id: Long): String? = types.getOrPut(id) { written.types(setOf(id))[id] }
}

/** The kinds of the targets [AtlasIndex.sourceColumns] takes besides a column: what a statement, a call or Forms puts a column's value into. */
val SOURCE_TARGET_KINDS = listOf("LOCAL_VARIABLE", "PACKAGE_VARIABLE", "PARAMETER", "RECORD_FIELD", "ATTRIBUTE", "FORMS_ITEM", "FORMS_PARAMETER", "FORMS_GLOBAL")
