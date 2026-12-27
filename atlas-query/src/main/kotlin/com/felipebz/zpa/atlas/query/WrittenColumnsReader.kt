//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection
import java.util.*

/**
 * The columns written with a column's value, decided when the index is read from what it holds: the values written
 * that name the column (or a view column computed from it), the places it is read into and the values that name those
 * targets, the arguments that pass them to a parameter written to a column, the fields of records that stand for it, the
 * columns a Forms item's block writes, and the expressions that read it or one of its targets ([LinkReading]). Each link
 * says how sure the index is of it ([LinkDoubt]); what cannot be followed is counted ([NotFollowed]).
 */
internal class WrittenColumnsReader(
    private val connection: Connection,
    /** For each file, how many lines an argument written as an expression ends at most below the start of its call ([argumentReach]). */
    private val reach: () -> Map<Long, Int> = { argumentReach(connection) }
) {
    private val summaries = HashMap<Long, EntitySummary>()
    private val paths = HashMap<Long, String>()
    private val optionUnit = connection.query("SELECT nls_length_semantics FROM run") { it.getString(1) }.single()
    private val formsCallers = FormsCallers(connection)
    private val links = LinkRows(connection)

    fun entity(id: Long) = summaries.getOrPut(id) { summary(connection, id) }

    /**
     * The columns written from the column [key], [hops] links away at most, [limit] rows from [offset]; null when there
     * is no such entity. The walk reads one row past the page, to tell whether another page follows.
     */
    fun read(key: String, size: Int?, hops: Int, offset: Int, limit: Int, growing: Set<String> = emptySet(), countAll: Boolean = false): WrittenColumnsPage? {
        val walked = walk(key, size, hops, growing, if (countAll) Int.MAX_VALUE else offset + limit + 1) ?: return null
        val (own, walk) = walked
        val more = walk.rows.size > offset + limit
        return WrittenColumnsPage(
            ColumnSize(own?.datatype, own?.length, own?.unit, own?.scale), size ?: own?.length, size != null, hops, walk.rows.drop(offset).take(limit),
            offset, (offset + limit).takeIf { more }, walk.notFollowed.map { (reason, count) -> Count(reason, count) }, EntityReader(connection).parentColumns(key),
            walk.rows.size.takeIf { countAll }
        )
    }

    /**
     * Every row [read] finds for the same arguments, counted by [dimensions]: the written column, the file of each write
     * (a row with writes in several files counts in each); null when there is no such entity.
     */
    fun groups(key: String, size: Int?, hops: Int, growing: Set<String>, dimensions: List<WrittenDimension>, offset: Int, limit: Int): WrittenColumnGroupsPage? {
        val (own, walk) = walk(key, size, hops, growing, Int.MAX_VALUE) ?: return null
        val groups = groupWrites(walk.rows, walk.writesAt, dimensions) { it.column }.map { (values, rows) ->
            WrittenColumnGroup(values, rows.size, rows.sumOf { it.second.writes }, rows.any { it.second.sure > 0 }, worstVerdict(rows.map { it.first.verdict }))
        }.sortedWith(compareByDescending<WrittenColumnGroup> { it.count }.thenBy { groupOrder(it.values) })
        val page = groups.drop(offset).take(limit)
        return WrittenColumnGroupsPage(
            ColumnSize(own?.datatype, own?.length, own?.unit, own?.scale), size ?: own?.length, size != null, hops, walk.rows.size,
            dimensions.map { it.name }, page, groups.size, offset, (offset + page.size).takeIf { it < groups.size },
            walk.notFollowed.map { (reason, count) -> Count(reason, count) }
        )
    }

    /**
     * The columns written with the value of the column [id], one link away, each with its id, [against] `S`; a column
     * written with its own value is left out. [notFollowed] counts the writes not followed on.
     */
    fun linksFrom(id: Long, against: Against, notFollowed: MutableMap<String, Long>): List<Pair<Long, WrittenColumn>> {
        val walk = Walk(id, Int.MAX_VALUE, against, emptySet())
        walk.hop(1, listOf(id))
        walk.notFollowed.forEach { (reason, count) -> notFollowed.merge(reason, count, Long::plus) }
        return walk.columns.zip(walk.rows).filter { !it.second.again }
    }

    /** What a column of [datatype] makes of a value of size `S` ([against]), as a written column's row decides it. */
    fun verdict(datatype: String?, against: Against): Decided {
        val size = PlaceVerdicts.size(datatype, optionUnit)
        return PlaceVerdicts.decide(placeClass(size, false), OwnSize(size?.length, size?.unit), null, against, false)
    }

    /** The type of a column of [datatype], as a row gives it. */
    fun columnSize(datatype: String?): ColumnSize = PlaceVerdicts.size(datatype, optionUnit).let { ColumnSize(it?.datatype, it?.length, it?.unit, it?.scale) }

    private fun placeClass(size: TypeSize?, grows: Boolean) = when {
        grows -> "ANCHORED_TO_COLUMN"
        size == null -> "UNKNOWN"
        size.length != null -> "FIXED_SIZE"
        else -> "NO_SIZE"
    }

    /** The column [key]'s size and the walk of its links, [limit] rows at most; null when there is no such entity. */
    private fun walk(key: String, size: Int?, hops: Int, growing: Set<String>, limit: Int): Pair<TypeSize?, Walk>? {
        val (id, datatype) = connection.query(
            "SELECT e.id, d.datatype FROM entity e LEFT JOIN declared_text d ON d.entity_id = e.id WHERE e.key = ?", listOf(key)
        ) { it.getLong(1) to it.getString(2) }.singleOrNull() ?: return null
        val own = PlaceVerdicts.size(datatype, optionUnit)
        val walk = Walk(id, limit, Against(size ?: own?.length, own?.unit, scale = own?.scale), growingColumns(connection, growing))
        var frontier = listOf(id)
        for (hop in 1..hops) {
            frontier = walk.hop(hop, frontier)
            if (walk.full || frontier.isEmpty()) break
        }
        return own to walk
    }

    /**
     * The rows found from the column [start], [limit] at most, each [against] `S`: by hop, then by
     * the column followed, in the order its row came, so that a walk that stops early gives the first rows of a longer one.
     */
    private inner class Walk(start: Long, private val limit: Int, private val against: Against, private val growing: Set<Long>) {
        val rows = ArrayList<WrittenColumn>()
        /** For each of [rows], its writes and the sure ones among them by the path of their file. */
        val writesAt = ArrayList<Map<String, WriteCount>>()
        /** For each of [rows], the id of its column. */
        val columns = ArrayList<Long>()
        val notFollowed = TreeMap<String, Long>()
        val full get() = rows.size >= limit
        private val reached = hashSetOf(start)

        /**
         * The rows of the links from the columns of [frontier], at [hop]; returns the columns to follow on. A column
         * reached at an earlier hop, or the column asked about, is not followed again; several links to one column of
         * this hop follow it once.
         */
        fun hop(hop: Int, frontier: List<Long>): List<Long> {
            val before = reached.toSet()
            val next = LinkedHashSet<Long>()
            for (column in frontier) {
                if (full) break
                val counted = Unfollowed(notFollowed)
                val found = LinkReading(column, links.viewed(column), links, ::path, counted).links()
                    .sortedWith(compareBy<Link>({ !it.sure }, { entity(it.column).key }, { it.via.ordinal }))
                counted.addArguments()
                val types = types(found.map { it.column }.toSet())
                for (link in found.take(limit - rows.size)) {
                    val again = link.column in before
                    rows += row(link, hop, again, types[link.column], against, link.column in growing)
                    writesAt += link.files.mapKeys { (file, _) -> path(file) }
                    columns += link.column
                    if (!again) next += link.column
                }
            }
            reached += next
            return next.toList()
        }
    }

    /** Counts in [counts] what the reading of one column's links does not follow. */
    private inner class Unfollowed(private val counts: MutableMap<String, Long>) : LinkNotFollowed {
        private val arguments = HashSet<Pair<Long, Int>>()

        override fun count(reason: NotFollowed, n: Int) {
            if (n > 0) counts.merge(reason.name, n.toLong(), Long::plus)
        }

        override fun callersUnbound(parameterKey: String) = formsCallers.notFollowed(parameterKey)

        override fun readWhole(names: Map<Long, Set<String?>>) {
            arguments += inExpressions(names).keys
        }

        override fun argumentsReading(columns: Set<Long>): Map<Pair<Long, Int>, Long> =
            inExpressions(columns.associateWith { setOf(null) }).mapNotNull { (argument, parameter) -> parameter?.let { argument to it } }.toMap()

        override fun readInside(arguments: Set<Pair<Long, Int>>) {
            this.arguments += arguments
        }

        /** Counts the arguments that read one of the names inside an expression, each once. */
        fun addArguments() = count(NotFollowed.READ_IN_EXPRESSION, arguments.size)
    }

    /** A read of a name, by its line and its span in its file. */
    private class Read(val line: Int, val start: Long, val end: Long)

    /**
     * The arguments, as (call, ordinal), each with the parameter it is bound to, whose expression reads one of [names] (each with the fields of it that count,
     * null for the name read whole) inside it, not as the whole argument: a read of the name within the span of an
     * argument of a call of the code, which starts at most [reach] lines above the read. A call of Oracle's own is left out.
     */
    private fun inExpressions(names: Map<Long, Set<String?>>): Map<Pair<Long, Int>, Long?> {
        val byFile = readsByFile(names)
        if (byFile.isEmpty()) return emptyMap()
        val reaches = reach()
        val found = HashMap<Pair<Long, Int>, Long?>()
        connection.prepareStatement(
            """SELECT a.occurrence_id, a.ordinal, a.start_line, a.start_col, a.end_line, a.end_col, a.parameter_entity_id
               FROM occurrence o JOIN call_argument a ON a.occurrence_id = o.id AND a.value_kind = 'EXPRESSION'
               WHERE o.file_id = ? AND o.start_line BETWEEN ? AND ? AND instr(',' || o.roles || ',', ',CALL,') > 0
                 AND coalesce(o.reason, '') <> '$ORACLE_BUILT_IN'"""
        ).use { statement ->
            for ((file, reads) in byFile) {
                val lines = reaches[file] ?: continue
                reads.sortBy { it.start }
                for (range in callRanges(reads, lines)) found += holding(statement, file, range, reads)
            }
        }
        return found
    }

    /** The reads of [names] (with a field [inExpressions] counts), by file. */
    private fun readsByFile(names: Map<Long, Set<String?>>): Map<Long, MutableList<Read>> {
        val byFile = HashMap<Long, MutableList<Read>>()
        for (chunk in names.keys.toList().chunked(CHUNK)) connection.query(
            """SELECT r.entity_id, e.key, r.written, r.file_id, r.start_line, r.start_col, r.end_line, r.end_col
               FROM occurrence r JOIN entity e ON e.id = r.entity_id
               WHERE r.entity_id IN (${marks(chunk)}) AND instr(',' || r.roles || ',', ',READ,') > 0 AND r.start_line IS NOT NULL""", chunk
        ) { rs ->
            if (fieldRead(rs.getString(2), rs.getString(3)) in names.getValue(rs.getLong(1))) {
                byFile.getOrPut(rs.getLong(4)) { ArrayList() } += Read(rs.getInt(5), LinkRows.at(rs.getInt(5), rs.getInt(6)), LinkRows.at(rs.getInt(7), rs.getInt(8)))
            }
        }
        return byFile
    }

    /**
     * The lines a call holding one of [reads] (in order) may start at, [lines] above each at most; ranges close to each
     * other merged, for fewer queries.
     */
    private fun callRanges(reads: List<Read>, lines: Int): List<IntArray> {
        val ranges = ArrayList<IntArray>()
        for (read in reads) {
            val last = ranges.lastOrNull()
            if (last != null && read.line - lines <= last[1] + RANGE_GAP) last[1] = read.line else ranges += intArrayOf(read.line - lines, read.line)
        }
        return ranges
    }

    /** The expression arguments of the calls starting in [range] of [file] that hold one of [reads] (in order of start), by [statement]. */
    private fun holding(statement: java.sql.PreparedStatement, file: Long, range: IntArray, reads: List<Read>): List<Pair<Pair<Long, Int>, Long?>> {
        statement.setLong(1, file)
        statement.setInt(2, range[0])
        statement.setInt(3, range[1])
        val found = ArrayList<Pair<Pair<Long, Int>, Long?>>()
        statement.executeQuery().use { rs ->
            while (rs.next()) {
                val start = LinkRows.at(rs.getInt(3), rs.getInt(4))
                val first = reads.binarySearchBy(start) { it.start }.let { if (it < 0) -it - 1 else it }
                if (first < reads.size && reads[first].end <= LinkRows.at(rs.getInt(5), rs.getInt(6))) found += (rs.getLong(1) to rs.getInt(2)) to longOrNull(rs, 7)
            }
        }
        return found
    }

    /** The declared type of each of [columns]. */
    fun types(columns: Set<Long>): Map<Long, String?> = columns.toList().chunked(CHUNK).flatMap { chunk ->
        connection.query("SELECT e.id, d.datatype FROM entity e LEFT JOIN declared_text d ON d.entity_id = e.id WHERE e.id IN (${marks(chunk)})", chunk) {
            it.getLong(1) to it.getString(2)
        }
    }.toMap()

    /**
     * The row of [link] at [hop], [against] `S` as [PlaceVerdicts] decides a place of the column's size; a column that
     * [grows] with the one asked about follows it.
     */
    fun row(link: Link, hop: Int, again: Boolean, datatype: String?, against: Against, grows: Boolean): WrittenColumn {
        val size = PlaceVerdicts.size(datatype, optionUnit)
        val placeClass = placeClass(size, grows)
        val (way, decided) = link.ways.map { it to PlaceVerdicts.decide(placeClass, OwnSize(size?.length, size?.unit), null, against.copy(kept = it.kept), it.concatenated) }
            .minBy { (_, decided) -> verdictRank(decided.verdict.name) }
        return WrittenColumn(
            entity(link.column), ColumnSize(size?.datatype, size?.length, size?.unit, size?.scale), entity(link.from), hop, link.via.name,
            link.through?.let(::entity), link.written, link.parameter?.let(::entity), path(link.file), link.line, link.writes.size, link.viaView, link.sure,
            link.doubts.map { it.name }, way.functions, way.concatenated, decided.verdict.name, decided.reason?.name, decided.room, again,
            link.passedThrough.map(::entity).ifEmpty { null }
        )
    }

    fun path(file: Long): String = paths.getOrPut(file) { connection.query("SELECT path FROM source_file WHERE id = ?", listOf(file)) { it.getString(1) }.single() }

    private fun marks(ids: Collection<*>) = ids.joinToString(",") { "?" }

    internal companion object {
        /** Ids per `IN` list. */
        const val CHUNK = 500

        /**
         * The field of the entity [key] that [written], a name as the code writes it, reads: the segments after the one
         * the entity is named by, as a `NAME` value's field; null when none follow (the entity read whole).
         */
        fun fieldRead(key: String, written: String): String? {
            val own = key.substringAfterLast('.').substringBefore('@').substringBefore('#')
            val segments = written.split('.').map { if (it.length > 1 && it.startsWith('"') && it.endsWith('"')) it.substring(1, it.length - 1) else it.uppercase(Locale.ROOT) }
            val at = segments.indexOfLast { it == own }
            return if (at < 0 || at == segments.lastIndex) null else segments.drop(at + 1).joinToString(".")
        }

        /**
         * For each file with an argument written as an expression of a call of the code, how many lines at most it ends
         * below the start of its call: a read inside one lies no further below the call.
         */
        fun argumentReach(connection: Connection): Map<Long, Int> = connection.query(
            """SELECT o.file_id, max(a.end_line - o.start_line) FROM call_argument a JOIN occurrence o ON o.id = a.occurrence_id
               WHERE a.value_kind = 'EXPRESSION' AND coalesce(o.reason, '') <> '$ORACLE_BUILT_IN' GROUP BY o.file_id"""
        ) { it.getLong(1) to it.getInt(2) }.toMap()

        /** The most lines between two ranges of [inExpressions] read in one query. */
        const val RANGE_GAP = 200

        /** More columns than any line has: a line and column as one number, in order. */
        const val LINE_WIDTH = 1L shl 20

        /** The reason of a call of Oracle's own, which the index does not follow. */
        const val ORACLE_BUILT_IN = "ORACLE_BUILT_IN"
    }
}

/**
 * [rows] grouped by [dimensions], each with its writes in the group: those of [writesAt], by the path of their file, a
 * row with writes in several files being in the group of each; [column] is the column a row is counted by.
 */
internal fun <R> groupWrites(
    rows: List<R>, writesAt: List<Map<String, WriteCount>>, dimensions: List<WrittenDimension>, column: (R) -> EntitySummary
): Map<List<GroupValue>, List<Pair<R, WriteCount>>> = rows.zip(writesAt).flatMap { (row, at) ->
    if (WrittenDimension.FILE in dimensions) at.map { (path, count) -> Triple(row, path, count) }
    else listOf(Triple(row, null, WriteCount(at.values.sumOf { it.writes }, at.values.sumOf { it.sure })))
}.groupBy({ (row, path) -> dimensions.map { if (it == WrittenDimension.COLUMN) GroupValue(entity = column(row)) else GroupValue(path = path) } }) { it.first to it.third }
