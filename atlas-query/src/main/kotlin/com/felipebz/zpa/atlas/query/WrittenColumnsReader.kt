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
 * columns a Forms item's block writes, and the expressions that read it or one of its targets. Each link says how sure
 * the index is of it ([LinkDoubt]); what cannot be followed is counted ([NotFollowed]).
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
        val byFile = WrittenDimension.FILE in dimensions
        val entries = walk.rows.indices.flatMap { i ->
            val at = walk.writesAt[i]
            if (byFile) at.map { (path, count) -> Triple(walk.rows[i], path, count) }
            else listOf(Triple(walk.rows[i], null, WriteCount(at.values.sumOf { it.writes }, at.values.sumOf { it.sure })))
        }
        val groups = entries.groupBy { (row, path) ->
            dimensions.map { if (it == WrittenDimension.COLUMN) GroupValue(entity = row.column) else GroupValue(path = path) }
        }.map { (values, rows) ->
            val writes = rows.sumOf { it.third.writes }
            WrittenColumnGroup(values, rows.size, writes, rows.any { it.third.sure > 0 }, worstVerdict(rows.map { it.first.verdict }))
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
                val links = Reading(column, notFollowed).links().sortedWith(compareBy<Link>({ !it.sure }, { entity(it.column).key }, { it.via.ordinal }))
                val types = types(links.map { it.column }.toSet())
                for (link in links.take(limit - rows.size)) {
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

    /** What a value goes through to a written column: the [functions], outer first, whether [concatenated], and what they make of its length. */
    private class Way(val functions: List<String>, val concatenated: Boolean, val kept: Kept?)

    /** One link to a written column, its writes gathered ([candidates]); [ways] differ in what lands, the row being of the worst. */
    private class Link(
        val from: Long, val column: Long, val via: WrittenVia, val through: Long?, val written: String?, val parameter: Long?, val viaView: Boolean,
        val writes: Int, val file: Long, val line: Int?, val sure: Boolean, val doubts: List<LinkDoubt>, val ways: List<Way>,
        val passedThrough: List<Long> = emptyList(), val files: Map<Long, WriteCount> = emptyMap()
    )

    /** A place of the column: its target and field, and what the value goes through on the way. */
    private class Place(
        val column: Long, val target: Long?, val targetKey: String?, val targetKind: String?, val field: String?, val placeClass: String,
        val functions: List<String>, val concatenated: Boolean, val kept: Kept?, val parameter: Boolean
    ) {
        val changed: Boolean get() = functions.isNotEmpty() || concatenated
    }

    /** A column write a link may take: of [column] with the value at [file] and [line] (none for a Forms block's), what writes it, and how sure. */
    private class Candidate(
        val write: Pair<Long, Int>, val column: Long, val file: Long, val line: Int?, val via: WrittenVia, val through: Long?, val written: String?,
        val parameter: Long?, val viaView: Boolean, val doubts: Set<LinkDoubt>, val functions: List<String>, val concatenated: Boolean, val kept: Kept?,
        val passedThrough: List<Long> = emptyList()
    )

    /** A row of `written_value`: the write it is a value of, the column written, what the value names, and the line the value is on. */
    private class Value(
        val occurrence: Long, val row: Int, val kind: String, val value: String?, val entity: Long?, val field: String?, val columnId: Long?,
        val column: Long, val file: Long, val line: Int?
    )

    /**
     * What the links from the column [from] to the columns written with its value are found from: the column and the
     * view columns computed from it, its places and their targets; [notFollowed] counts what is not followed.
     */
    private inner class Reading(private val from: Long, private val notFollowed: MutableMap<String, Long>) {
        private val viewed = viewed(from)
        private val places = places(viewed)
        private val targets = places.mapNotNull { it.target }.distinct()
        private val byTarget = places.filter { it.target != null }.groupBy { it.target!! }
        private val doubts = targetDoubts(targets, places, viewed)

        fun viaView(column: Long) = column != from

        fun links(): List<Link> {
            notFollowed.mergeCount(NotFollowed.TARGET_NOT_KNOWN, places.count { it.target == null })
            notFollowed.mergeCount(NotFollowed.CALLERS_NOT_FOLLOWED, places.count { it.parameter && it.targetKey?.let { key -> key.startsWith("forms:") && formsCallers.notFollowed(key) } == true })
            val candidates = own() + throughTargets() + recordFields() + throughParameters(targets, byTarget, viewed, doubts, notFollowed, ::viaView) +
                formsBlocks(targets.filter { target -> byTarget[target]?.first()?.targetKind == "FORMS_ITEM" }, byTarget, doubts, ::viaView) +
                expressions(viewed, targets, byTarget, doubts, notFollowed, ::viaView)
            // One candidate per write: a sure one before a doubtful one, then the one through the fewest parameters.
            val best = candidates.filter { it.column !in viewed }.groupBy { it.write }.values
                .map { same -> same.minWith(compareBy({ it.doubts.size }, { it.passedThrough.size })) }
            return best.groupBy { listOf(it.column, it.via, it.through, it.parameter, it.viaView) }.values.map(::link)
        }

        /** The values that name the column itself: one statement's, or a row trigger's correlation name. */
        private fun own(): List<Candidate> = values(BY_ENTITY, viewed).map { value ->
            val via = if (value.value?.startsWith(":") == true) WrittenVia.TRIGGER_ROW else WrittenVia.SAME_STATEMENT
            Candidate(value.occurrence to value.row, value.column, value.file, value.line, via, null, value.value, null, viaView(value.entity!!),
                emptySet(), emptyList(), false, null)
        }

        /** The values that name a target the column is read into (or its field), or a record written whole. */
        private fun throughTargets(): List<Candidate> = values(BY_ENTITY, targets).flatMap { value ->
            byTarget[value.entity!!].orEmpty().filter { it.field == value.field }.map { place -> throughPlace(value, place, doubts, viaView(place.column)) }
        }

        /**
         * The fields of records that stand for the column: a cursor loop's, sure, or one no place reads any column into
         * ([filledFields]), by its type alone.
         */
        private fun recordFields(): List<Candidate> {
            val values = values("w.column_id", viewed)
            val filled = filledFields(values.mapNotNull { it.entity })
            return values.mapNotNull { value -> recordField(value, filled) }
        }

        private fun recordField(value: Value, filled: Set<Pair<Long, String?>>): Candidate? {
            val record = value.entity
            if (record != null && record to value.field in filled) return null
            val via = if (value.kind == FIELD) WrittenVia.RECORD else WrittenVia.TARGET
            return Candidate(value.occurrence to value.row, value.column, value.file, value.line, via, record, value.value, null, viaView(value.columnId!!),
                if (record == null) emptySet() else setOf(LinkDoubt.TYPE_ONLY), emptyList(), false, null)
        }

        /** The link of the writes of one column by one way ([group]): sure when one of them is, the first in path and line order shown. */
        private fun link(group: List<Candidate>): Link {
            val first = group.minWith(compareBy<Candidate>({ path(it.file) }, { it.line ?: 0 }))
            val sure = group.filter { it.doubts.isEmpty() }
            val lands = sure.ifEmpty { group }.distinctBy { it.kept }
            val ways = if (lands.size > 1) lands.map { Way(it.functions, it.concatenated, it.kept) }
                else listOf(Way(group.firstNotNullOfOrNull { it.functions.takeIf { f -> f.isNotEmpty() } }.orEmpty(), group.any { it.concatenated }, lands.single().kept))
            return Link(from, first.column, first.via, first.through, first.written, first.parameter, first.viaView, group.size, first.file, first.line,
                sure.isNotEmpty(), if (sure.isNotEmpty()) emptyList() else group.flatMap { it.doubts }.distinct().sorted(),
                ways, first.passedThrough, group.groupBy { it.file }.mapValues { (_, writes) -> WriteCount(writes.size, writes.count { it.doubts.isEmpty() }) })
        }
    }

    /**
     * The targets and fields of [records] that some place reads a column into: a field so filled holds what those
     * columns give, and its type says nothing more.
     */
    private fun filledFields(records: Collection<Long>): Set<Pair<Long, String?>> = records.distinct().chunked(CHUNK).flatMap { chunk ->
        connection.query("SELECT DISTINCT target_entity_id, field FROM column_place WHERE target_entity_id IN (${marks(chunk)})", chunk) {
            it.getLong(1) to it.getString(2)
        }
    }.toSet()

    /** The write of [value], which names the target of [place]: through the target, or a record written whole. */
    private fun throughPlace(value: Value, place: Place, doubts: Map<Pair<Long, String?>, Set<LinkDoubt>>, viaView: Boolean): Candidate {
        val via = if (value.kind == FIELD) WrittenVia.RECORD else WrittenVia.TARGET
        return Candidate(value.occurrence to value.row, value.column, value.file, value.line, via, place.target, value.value, null, viaView,
            doubtsOf(place, doubts), place.functions, place.concatenated, place.kept)
    }

    private fun doubtsOf(place: Place, doubts: Map<Pair<Long, String?>, Set<LinkDoubt>>): Set<LinkDoubt> =
        doubts[place.target!! to place.field].orEmpty() + listOfNotNull(LinkDoubt.VALUE_CHANGED.takeIf { place.changed })

    /**
     * The writes of the parameters the column, or a target it is read into, is passed to: through the parameter, and its
     * spec or body twin, written to a column. A record's field passed that stands for the column by its type links as
     * [recordFields] says: a cursor loop record's, sure; a named record's, by type alone, and only when no place reads
     * a column into that field. A parameter reached is followed on into the parameters it is passed to as is (the
     * parameter itself, as the first step takes a target: not inside a function or an expression), level by level,
     * each parameter once, with the doubts of the pass that first reached it. A call not tied to a parameter, a
     * routine without a body in the index, and an argument that reads a target or a parameter reached inside an
     * expression ([inExpressions]), are counted in [notFollowed] at every level; a call of Oracle's own (a built-in
     * function, a routine of `STANDARD`, `DBMS_STANDARD` or another Oracle-supplied package, a supplied type's
     * constructor) is not: it writes no column of the code.
     */
    private fun throughParameters(
        targets: List<Long>, byTarget: Map<Long, List<Place>>, viewed: Set<Long>, doubts: Map<Pair<Long, String?>, Set<LinkDoubt>>,
        notFollowed: MutableMap<String, Long>, viaView: (Long) -> Boolean
    ): List<Candidate> {
        class Passed(
            val argument: Pair<Long, Int>, val parameter: Long?, val called: Boolean, val place: Place?, val column: Long,
            val record: Long? = null, val field: String? = null, val chain: List<Long> = emptyList()
        )
        val passed = ArrayList<Passed>()
        // A call the index did not resolve may still name a placeholder entity (`db:~.PKG.RUN`): not a routine it knows.
        val argument = "a.occurrence_id, a.ordinal, a.parameter_entity_id, o.entity_id IS NOT NULL AND o.status <> 'UNRESOLVED'"
        val call = "FROM call_argument a JOIN occurrence o ON o.id = a.occurrence_id AND coalesce(o.reason, '') <> '$ORACLE_BUILT_IN'"
        for (chunk in targets.chunked(CHUNK)) connection.query("SELECT $argument, a.entity_id, a.field $call WHERE a.entity_id IN (${marks(chunk)})", chunk) { rs ->
            val (target, field) = rs.getLong(5) to rs.getString(6)
            byTarget[target].orEmpty().filter { it.field == field }
                .map { Passed(rs.getLong(1) to rs.getInt(2), longOrNull(rs, 3), rs.getInt(4) == 1, it, it.column) }
        }.forEach { passed += it }
        val byType = viewed.toList().chunked(CHUNK).flatMap { chunk ->
            connection.query("SELECT $argument, a.column_id, a.entity_id, a.field $call WHERE a.column_id IN (${marks(chunk)})", chunk) { rs ->
                Passed(rs.getLong(1) to rs.getInt(2), longOrNull(rs, 3), rs.getInt(4) == 1, null, rs.getLong(5), longOrNull(rs, 6), rs.getString(7))
            }
        }
        val filled = filledFields(byType.mapNotNull { it.record })
        passed += byType.filter { it.record == null || it.record to it.field !in filled }
        // The parameters reached, each with one pass per origin (place, column, record and field) of the level that first
        // reached it, whatever argument or chain brings it, and the spec or body twin of each.
        val reached = LinkedHashMap<Long, List<Passed>>()
        val twins = HashMap<Long, Long>()
        val inExpression = HashSet<Pair<Long, Int>>()
        inExpression += inExpressions(targets.associateWith { target -> byTarget[target].orEmpty().mapTo(HashSet()) { it.field } })
        var level: List<Passed> = passed
        while (level.isNotEmpty()) {
            // Counted once per argument, whatever the places of the target passed.
            val unbound = level.filter { it.parameter == null }.distinctBy { it.argument }
            notFollowed.mergeCount(NotFollowed.ARGUMENT_NOT_BOUND, unbound.count { it.called })
            notFollowed.mergeCount(NotFollowed.CALL_NOT_RESOLVED, unbound.count { !it.called })
            val bound = level.filter { it.parameter != null && it.parameter !in reached }
            val outside = withoutBody(bound.map { it.parameter!! }.distinct())
            notFollowed.mergeCount(NotFollowed.ROUTINE_NOT_INDEXED, bound.filter { it.parameter in outside }.distinctBy { it.argument }.size)
            val added = bound.filter { it.parameter !in outside }.groupBy { it.parameter!! }
                .mapValues { (_, passes) -> passes.distinctBy { listOf(it.place, it.column, it.record, it.field) } }
            reached += added
            val partners = partnersOf(added.keys)
            partners.forEach { (parameter, ids) -> ids.forEach { twins[it] = parameter } }
            // The next level: the arguments that pass one of the new parameters (or its twin) on as is.
            val ids = partners.values.flatten()
            inExpression += inExpressions(ids.associateWith { setOf(null) })
            level = ids.chunked(CHUNK).flatMap { chunk ->
                connection.query("SELECT $argument, a.entity_id $call WHERE a.entity_id IN (${marks(chunk)}) AND a.field IS NULL", chunk) { rs ->
                    val from = twins.getValue(rs.getLong(5))
                    reached.getValue(from).map { origin ->
                        Passed(rs.getLong(1) to rs.getInt(2), longOrNull(rs, 3), rs.getInt(4) == 1, origin.place, origin.column, origin.record, origin.field,
                            origin.chain + from)
                    }
                }.flatten()
            }
        }
        notFollowed.mergeCount(NotFollowed.READ_IN_EXPRESSION, inExpression.size)
        if (reached.isEmpty()) return emptyList()
        val written = values(BY_ENTITY, twins.keys).filter { it.field == null }.groupBy { twins.getValue(it.entity!!) }
        return reached.flatMap { (parameter, passes) ->
            passes.flatMap { pass ->
                written[parameter].orEmpty().map { value ->
                    val place = pass.place
                    val linked = place?.let { doubtsOf(it, doubts) } ?: setOfNotNull(LinkDoubt.TYPE_ONLY.takeIf { pass.record != null })
                    Candidate(value.occurrence to value.row, value.column, value.file, value.line, WrittenVia.PARAMETER, place?.target ?: pass.record, value.value,
                        parameter, viaView(pass.column), linked, place?.functions.orEmpty(), place?.concatenated == true, place?.kept, pass.chain)
                }
            }
        }
    }

    private fun at(line: Int, column: Int): Long = line.toLong() * LINE_WIDTH + column

    /** A read of a name, by its line and its span in its file. */
    private class Read(val line: Int, val start: Long, val end: Long)

    /**
     * The arguments, as (call, ordinal), whose expression reads one of [names] (each with the fields of it that count,
     * null for the name read whole) inside it, not as the whole argument: a read of the name within the span of an
     * argument of a call of the code, which starts at most [reach] lines above the read. A call of Oracle's own is left out.
     */
    private fun inExpressions(names: Map<Long, Set<String?>>): Set<Pair<Long, Int>> {
        val byFile = readsByFile(names)
        if (byFile.isEmpty()) return emptySet()
        val reaches = reach()
        val found = HashSet<Pair<Long, Int>>()
        connection.prepareStatement(
            """SELECT a.occurrence_id, a.ordinal, a.start_line, a.start_col, a.end_line, a.end_col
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
                byFile.getOrPut(rs.getLong(4)) { ArrayList() } += Read(rs.getInt(5), at(rs.getInt(5), rs.getInt(6)), at(rs.getInt(7), rs.getInt(8)))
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
    private fun holding(statement: java.sql.PreparedStatement, file: Long, range: IntArray, reads: List<Read>): List<Pair<Long, Int>> {
        statement.setLong(1, file)
        statement.setInt(2, range[0])
        statement.setInt(3, range[1])
        val found = ArrayList<Pair<Long, Int>>()
        statement.executeQuery().use { rs ->
            while (rs.next()) {
                val start = at(rs.getInt(3), rs.getInt(4))
                val first = reads.binarySearchBy(start) { it.start }.let { if (it < 0) -it - 1 else it }
                if (first < reads.size && reads[first].end <= at(rs.getInt(5), rs.getInt(6))) found += rs.getLong(1) to rs.getInt(2)
            }
        }
        return found
    }

    /** Each of [parameters] with the ids that stand for it: itself, and the parameter of the same name of its routine's spec or body. */
    private fun partnersOf(parameters: Collection<Long>): Map<Long, List<Long>> {
        val result = parameters.associateWithTo(LinkedHashMap()) { mutableListOf(it) }
        for (chunk in parameters.toList().chunked(CHUNK)) {
            connection.query("SELECT e.id, p.id FROM entity e $PARAMETER_PARTNERS WHERE e.id IN (${marks(chunk)})", chunk) { it.getLong(1) to it.getLong(2) }
                .forEach { (parameter, twin) -> result.getValue(parameter) += twin }
        }
        return result
    }

    /**
     * The [parameters] whose routine has no body in the index: a routine outside the sources, or a member of a package
     * or type specification whose body is not there.
     */
    private fun withoutBody(parameters: List<Long>): Set<Long> = parameters.chunked(CHUNK).flatMap { chunk ->
        connection.query(
            """SELECT p.id FROM entity p JOIN entity r ON r.id = p.parent_id LEFT JOIN entity o ON o.id = r.parent_id
               WHERE p.id IN (${marks(chunk)}) AND (r.external = 1 OR o.kind IN ('PACKAGE', 'TYPE') AND r.key NOT LIKE '%@BODY%'
                 AND NOT EXISTS (SELECT 1 FROM relation i WHERE i.kind = 'IMPLEMENTS' AND (i.from_id = r.id OR i.to_id = r.id)))""", chunk
        ) { it.getLong(1) }
    }.toSet()

    /** The columns the blocks of the Forms [items] write from them, without code. */
    private fun formsBlocks(
        items: List<Long>, byTarget: Map<Long, List<Place>>, doubts: Map<Pair<Long, String?>, Set<LinkDoubt>>, viaView: (Long) -> Boolean
    ): List<Candidate> = items.chunked(CHUNK).flatMap { chunk ->
        connection.query(
            """SELECT o.id, o.container_entity_id, o.entity_id, o.file_id FROM occurrence o JOIN entity b ON b.id = o.entity_id AND b.kind = 'COLUMN'
               WHERE o.container_entity_id IN (${marks(chunk)}) AND o.origin = 'FORMS_IMPLICIT' AND instr(',' || o.roles || ',', ',WRITE,') > 0""", chunk
        ) { rs -> listOf(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)) }.flatMap { (occurrence, item, column, file) ->
            byTarget[item].orEmpty().filter { it.field == null }.map { place ->
                Candidate(occurrence to 0, column, file, null, WrittenVia.TARGET, item, null, null, viaView(place.column), doubtsOf(place, doubts),
                    place.functions, place.concatenated, place.kept)
            }
        }
    }

    /**
     * What a read inside a written expression goes through ([expressions]), [trims] the trim of blanks among it. Told only
     * of a value that some function gives another length, in the expression or on the way to the target read.
     */
    private class Around(val functions: List<String>, val concatenated: Boolean, val trims: String?, val kept: Kept?) {
        /** What the value goes through to land in the column: [place]'s functions, then these. */
        fun over(place: Place): Triple<List<String>, Boolean, Kept?> =
            if (kept == null && place.kept == null) Triple(place.functions, place.concatenated, null)
            else Triple(functions + place.functions, concatenated || place.concatenated,
                (kept ?: Kept.NOTHING).after(place.kept, functions.any { it == "REPLACE" || it == "REGEXP_REPLACE" }, trims))
    }

    /**
     * The expressions written to a column in the statement that reads, inside them, the column or a target it is read
     * into; a record's field read there links the column of that field alone, and the whole record read there none.
     * A read through a function that gives the value another length (`rpad(code, 10)`), or of a target that holds one
     * (`upper(v)` of a `v` read through `substr`), says what lands, as a place does.
     * A read whose field the index cannot tell (an element's field, `l(i).f`, inside an expression) of a target the
     * column is read into field by field links none, and is counted in [notFollowed].
     */
    private fun expressions(
        viewed: Set<Long>, targets: List<Long>, byTarget: Map<Long, List<Place>>, doubts: Map<Pair<Long, String?>, Set<LinkDoubt>>,
        notFollowed: MutableMap<String, Long>, viaView: (Long) -> Boolean
    ): List<Candidate> = (viewed + targets).toList().chunked(CHUNK).flatMap { chunk ->
        connection.query(
            """SELECT r.entity_id, w.occurrence_id, w.row_number, o.entity_id, o.file_id, w.start_line, e.key, r.written, v.functions, v.concatenated, v.trims, ${Kept.columns("v")}
               FROM occurrence r JOIN entity e ON e.id = r.entity_id JOIN sql_statement s ON s.id = r.statement_id
               JOIN occurrence o ON o.file_id = r.file_id AND o.start_line BETWEEN s.start_line AND s.end_line AND o.statement_id = r.statement_id AND o.id <> r.id
               JOIN written_value w ON w.occurrence_id = o.id AND w.value_kind = 'EXPRESSION'
               LEFT JOIN written_value_read v ON v.occurrence_id = w.occurrence_id AND v.row_number = w.row_number
                 AND (v.start_line < r.start_line OR v.start_line = r.start_line AND v.start_col <= r.start_col)
                 AND (v.end_line > r.end_line OR v.end_line = r.end_line AND v.end_col >= r.end_col)
               WHERE r.entity_id IN (${marks(chunk)}) AND instr(',' || r.roles || ',', ',READ,') > 0
                 AND (w.start_line < r.start_line OR w.start_line = r.start_line AND w.start_col <= r.start_col)
                 AND (w.end_line > r.end_line OR w.end_line = r.end_line AND w.end_col >= r.end_col)""", chunk
        ) { rs ->
            Value(rs.getLong(2), rs.getInt(3), "EXPRESSION", null, rs.getLong(1), fieldRead(rs.getString(7), rs.getString(8)), null, rs.getLong(4), rs.getLong(5), rs.getInt(6)) to
                rs.getObject(10)?.let { Around(rs.getString(9)?.split(',').orEmpty(), rs.getInt(10) == 1, rs.getString(11), Kept.read(rs, 12)) }
        }.flatMap { (value, around) ->
            val read = value.entity!!
            if (read in viewed) {
                val resized = around?.takeIf { it.kept != null }
                listOf(Candidate(value.occurrence to value.row, value.column, value.file, value.line, WrittenVia.SAME_STATEMENT, null, null, null,
                    viaView(read), setOf(LinkDoubt.EXPRESSION), resized?.functions.orEmpty(), resized?.concatenated == true, resized?.kept))
            }
            else byTarget[read].orEmpty().also { places ->
                if (value.field == null && places.none { it.field == null }) notFollowed.mergeCount(NotFollowed.FIELD_NOT_KNOWN, 1)
            }.filter { it.field == value.field }.map { place ->
                val (functions, concatenated, kept) = around?.over(place) ?: Triple(place.functions, place.concatenated, null)
                Candidate(value.occurrence to value.row, value.column, value.file, value.line, WrittenVia.TARGET, read, null, null, viaView(place.column),
                    doubtsOf(place, doubts) + LinkDoubt.EXPRESSION, functions, concatenated, kept)
            }
        }
    }

    /**
     * Why a link through each target and field is not sure, the value changed aside: it is written at lines where no
     * place writes it, other columns are read into it (into the same field), it is a Forms global.
     */
    private fun targetDoubts(targets: List<Long>, places: List<Place>, viewed: Set<Long>): Map<Pair<Long, String?>, Set<LinkDoubt>> {
        if (targets.isEmpty()) return emptyMap()
        val (placeLines, others) = placesOf(targets, viewed)
        val elsewhere = writtenElsewhere(targets, placeLines)
        return places.filter { it.target != null }.associate { place ->
            val target = place.target!!
            (target to place.field) to buildSet {
                if (target in elsewhere) add(LinkDoubt.TARGET_WRITTEN_ELSEWHERE)
                if (target to place.field in others) add(LinkDoubt.TARGET_HOLDS_OTHER_COLUMNS)
                if (place.targetKind == "FORMS_GLOBAL") add(LinkDoubt.FORMS_GLOBAL)
            }
        }
    }

    /** The lines each of [targets] is a place at, of any column, and the targets and fields columns other than [viewed] are read into. */
    private fun placesOf(targets: List<Long>, viewed: Set<Long>): Pair<Map<Long, Set<Pair<Long, Int>>>, Set<Pair<Long, String?>>> {
        val placeLines = HashMap<Long, MutableSet<Pair<Long, Int>>>()
        val others = HashSet<Pair<Long, String?>>()
        for (chunk in targets.chunked(CHUNK)) connection.query(
            "SELECT target_entity_id, field, column_id, file_id, start_line FROM column_place WHERE target_entity_id IN (${marks(chunk)})", chunk
        ) { rs ->
            val target = rs.getLong(1)
            longOrNull(rs, 5)?.let { line -> placeLines.getOrPut(target) { HashSet() } += rs.getLong(4) to line.toInt() }
            if (rs.getLong(3) !in viewed) others += target to rs.getString(2)
        }
        return placeLines to others
    }

    /** The [targets] written at a line where none of their places is ([placeLines]). */
    private fun writtenElsewhere(targets: List<Long>, placeLines: Map<Long, Set<Pair<Long, Int>>>): Set<Long> = targets.chunked(CHUNK).flatMap { chunk ->
        connection.query(
            "SELECT entity_id, file_id, start_line FROM occurrence WHERE entity_id IN (${marks(chunk)}) AND instr(',' || roles || ',', ',WRITE,') > 0", chunk
        ) { rs -> Triple(rs.getLong(1), rs.getLong(2), longOrNull(rs, 3)?.toInt()) }
            .filter { (target, file, line) -> line == null || (file to line) !in placeLines[target].orEmpty() }.map { it.first }
    }.toSet()

    /** The column [id] and the view columns computed from it, through every level of views. */
    private fun viewed(id: Long): Set<Long> = connection.query(
        """WITH RECURSIVE viewed(id) AS (SELECT ? UNION SELECT r.from_id FROM relation r JOIN viewed v ON r.to_id = v.id AND r.kind = 'VIEW_BASE')
           SELECT id FROM viewed""", listOf(id)
    ) { it.getLong(1) }.toSet()

    private fun places(columns: Set<Long>): List<Place> = columns.toList().chunked(CHUNK).flatMap { chunk ->
        connection.query(
            """SELECT p.column_id, p.target_entity_id, t.key, t.kind, p.field, p.class, p.functions, p.concatenated, p.parameter_mode, ${Kept.columns("p")}
               FROM column_place p LEFT JOIN entity t ON t.id = p.target_entity_id WHERE p.column_id IN (${marks(chunk)})""", chunk
        ) { rs ->
            Place(rs.getLong(1), longOrNull(rs, 2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                rs.getString(7)?.split(',').orEmpty(), rs.getInt(8) == 1, Kept.read(rs, 10), rs.getString(9) != null)
        }
    }

    /** The values written to columns whose [column] (`w.entity_id` or `w.column_id`) is one of [ids]. */
    private fun values(column: String, ids: Collection<Long>): List<Value> = ids.toList().chunked(CHUNK).flatMap { chunk ->
        connection.query(
            """SELECT w.occurrence_id, w.row_number, w.value_kind, w.value, w.entity_id, w.field, w.column_id, o.entity_id, o.file_id, w.start_line
               FROM written_value w JOIN occurrence o ON o.id = w.occurrence_id
               WHERE $column IN (${marks(chunk)}) AND o.entity_id IS NOT NULL""", chunk
        ) { rs ->
            Value(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), longOrNull(rs, 5), rs.getString(6), longOrNull(rs, 7), rs.getLong(8),
                rs.getLong(9), longOrNull(rs, 10)?.toInt())
        }
    }

    /** The declared type of each of [columns]. */
    private fun types(columns: Set<Long>): Map<Long, String?> = columns.toList().chunked(CHUNK).flatMap { chunk ->
        connection.query("SELECT e.id, d.datatype FROM entity e LEFT JOIN declared_text d ON d.entity_id = e.id WHERE e.id IN (${marks(chunk)})", chunk) {
            it.getLong(1) to it.getString(2)
        }
    }.toMap()

    /**
     * The row of [link] at [hop], [against] `S` as [PlaceVerdicts] decides a place of the column's size; a column that
     * [grows] with the one asked about follows it.
     */
    private fun row(link: Link, hop: Int, again: Boolean, datatype: String?, against: Against, grows: Boolean): WrittenColumn {
        val size = PlaceVerdicts.size(datatype, optionUnit)
        val placeClass = placeClass(size, grows)
        val (way, decided) = link.ways.map { it to PlaceVerdicts.decide(placeClass, OwnSize(size?.length, size?.unit), null, against.copy(kept = it.kept), it.concatenated) }
            .minBy { (_, decided) -> verdictRank(decided.verdict.name) }
        return WrittenColumn(
            entity(link.column), ColumnSize(size?.datatype, size?.length, size?.unit, size?.scale), entity(link.from), hop, link.via.name,
            link.through?.let(::entity), link.written, link.parameter?.let(::entity), path(link.file), link.line, link.writes, link.viaView, link.sure,
            link.doubts.map { it.name }, way.functions, way.concatenated, decided.verdict.name, decided.reason?.name, decided.room, again,
            link.passedThrough.map(::entity).ifEmpty { null }
        )
    }

    private fun path(file: Long): String = paths.getOrPut(file) { connection.query("SELECT path FROM source_file WHERE id = ?", listOf(file)) { it.getString(1) }.single() }

    private fun MutableMap<String, Long>.mergeCount(reason: NotFollowed, n: Int) {
        if (n > 0) merge(reason.name, n.toLong(), Long::plus)
    }

    private fun marks(ids: Collection<*>) = ids.joinToString(",") { "?" }

    internal companion object {
        /** Ids per `IN` list. */
        const val CHUNK = 500

        /** The value kind of a record written whole. */
        const val FIELD = "FIELD"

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

        /** [values] by what the value names. */
        const val BY_ENTITY = "w.entity_id"
    }
}
