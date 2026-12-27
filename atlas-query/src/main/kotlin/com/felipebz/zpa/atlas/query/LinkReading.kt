//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/** What a value goes through to where it lands: the [functions], outer first, whether [concatenated], and what they make of its length. */
internal class LinkWay(val functions: List<String>, val concatenated: Boolean, val kept: Kept?)

/**
 * One link from a column to a written column, or to a target ([field] the target's field, for a record), its writes
 * gathered; [ways] differ in what lands, the row being of the worst.
 */
internal class Link(
    val from: Long, val column: Long, val via: WrittenVia, val through: Long?, val written: String?, val parameter: Long?, val viaView: Boolean,
    val writes: Set<Pair<Long, Int>>, val file: Long, val line: Int?, val sure: Boolean, val doubts: List<LinkDoubt>, val ways: List<LinkWay>,
    val passedThrough: List<Long> = emptyList(), val files: Map<Long, WriteCount> = emptyMap(), val field: String? = null
)

/** The target whose columns are asked for: its [ids] (a parameter's spec and body are one), all of it or its [field]. */
internal class AskedTarget(val id: Long, val ids: Set<Long>, val field: String?)

/** What [LinkReading] does with what it does not follow. */
internal interface LinkNotFollowed {
    fun count(reason: NotFollowed, n: Int)

    /** Whether a call of the routine of the Forms code parameter [parameterKey] leaves its arguments bound to no parameter ([FormsCallers]). */
    fun callersUnbound(parameterKey: String): Boolean

    /** The reads of [names], each with the fields of it that count (null for the name read whole), are followed whole only. */
    fun readWhole(names: Map<Long, Set<String?>>)

    /** The arguments, each with the parameter it is bound to, whose expression reads one of [columns]. */
    fun argumentsReading(columns: Set<Long>): Map<Pair<Long, Int>, Long>

    /** The [arguments] read a value inside an expression, which is not followed: each counts once, whatever it reads. */
    fun readInside(arguments: Set<Pair<Long, Int>>)
}

/**
 * Finds the links from the column [from] to where its value is written: from the column and the view columns computed
 * from it, its places and their targets, read from [evidence]; [path] gives a file's path, for the first write of a
 * link, and [notFollowed] is told what is not followed.
 */
internal class LinkReading(
    private val from: Long, private val viewed: Set<Long>, private val evidence: LinkEvidence, private val path: (Long) -> String,
    private val notFollowed: LinkNotFollowed? = null
) {
    private val places = evidence.placesOf(viewed)
    private val targets = places.mapNotNull { it.target }.distinct()
    private val byTarget = places.filter { it.target != null }.groupBy { it.target!! }
    private val doubts = targetDoubts()

    /** The writes [links] leaves out, of the column's value to itself or to a view column computed from it. */
    val ownWrites = HashSet<Pair<Long, Int>>()

    /** A write a link may take: of [column] with the value at [file] and [line] (none for a Forms block's), what writes it, and how sure. */
    private class Candidate(
        val write: Pair<Long, Int>, val column: Long, val file: Long, val line: Int?, val via: WrittenVia, val through: Long?, val written: String?,
        val parameter: Long?, val viaView: Boolean, val doubts: Set<LinkDoubt>, val functions: List<String>, val concatenated: Boolean, val kept: Kept?,
        val passedThrough: List<Long> = emptyList(), val field: String? = null
    )

    /** The [argument] that passes the column on: what a [place] of it reads it into, or the field of [record] of its type. */
    private class Passed(
        val argument: LinkArgument, val place: LinkPlace?, val column: Long, val record: Long? = null, val field: String? = null, val chain: List<Long> = emptyList()
    )

    /** The links to the columns written with the value; a column [viewed] from this one is left out. */
    fun links(): List<Link> {
        notFollowed?.count(NotFollowed.TARGET_NOT_KNOWN, places.count { it.target == null })
        notFollowed?.count(NotFollowed.CALLERS_NOT_FOLLOWED, places.count { it.parameter && it.targetKey?.startsWith("forms:") == true && notFollowed.callersUnbound(it.targetKey) })
        val (reached, twins) = parametersReached()
        val found = own() + throughTargets() + recordFields() + throughParameters(reached, twins) + formsBlocks() + expressions()
        notFollowed?.let { countParameterExpressions(it, twins.keys, found) }
        notFollowed?.let(::countColumnArguments)
        val (own, others) = found.partition { it.column in viewed }
        own.mapTo(ownWrites) { it.write }
        return gather(others)
    }

    /**
     * The links to [asked] itself: the places that read the column into it, and the arguments that pass it to the
     * parameter, followed as [throughParameters] follows them, or name the column itself (a call in SQL).
     */
    fun linksInto(asked: AskedTarget): List<Link> {
        val read = places.filter { it.target in asked.ids && (asked.field == null || it.field == asked.field) }.map { place ->
            Candidate(place.id to READ_INTO, asked.id, place.file, place.line, WrittenVia.TARGET, null, place.written, null, viaView(place.column),
                setOfNotNull(LinkDoubt.VALUE_CHANGED.takeIf { place.changed }), place.functions, place.concatenated, place.kept, field = place.field)
        }
        val passed = ArrayList<Candidate>()
        if (asked.field == null) {
            evidence.argumentsNaming(viewed).filter { it.parameter in asked.ids }.mapTo(passed) { argument ->
                Candidate(argument.id, asked.id, argument.file, argument.line, WrittenVia.PARAMETER, null, argument.value, argument.parameter,
                    viaView(argument.entity!!), emptySet(), emptyList(), false, null)
            }
            parametersReached { level ->
                level.filter { it.argument.parameter in asked.ids && it.chain.none(asked.ids::contains) }
                    .mapTo(passed) { it.candidate(it.argument.id, asked.id, it.argument.file, it.argument.line, it.argument.value, it.argument.parameter!!) }
            }
        }
        return gather(read + passed)
    }

    /** [candidates] as links, one candidate per write: a sure one before a doubtful one, then the one through the fewest parameters. */
    private fun gather(candidates: List<Candidate>): List<Link> = candidates.groupBy { it.write }.values
        .map { same -> same.minWith(compareBy({ it.doubts.size }, { it.passedThrough.size })) }
        .groupBy { listOf(it.column, it.via, it.through, it.parameter, it.viaView, it.field) }.values.map(::link)

    /** The link of the writes of one column by one way ([group]): sure when one of them is, the first in path and line order shown. */
    private fun link(group: List<Candidate>): Link {
        val first = group.minWith(compareBy<Candidate>({ path(it.file) }, { it.line ?: 0 }))
        val sure = group.filter { it.doubts.isEmpty() }
        val lands = sure.ifEmpty { group }.distinctBy { it.kept }
        val ways = if (lands.size > 1) lands.map { LinkWay(it.functions, it.concatenated, it.kept) }
            else listOf(LinkWay(group.firstNotNullOfOrNull { it.functions.takeIf { f -> f.isNotEmpty() } }.orEmpty(), group.any { it.concatenated }, lands.single().kept))
        return Link(from, first.column, first.via, first.through, first.written, first.parameter, first.viaView, group.mapTo(HashSet()) { it.write }, first.file, first.line,
            sure.isNotEmpty(), if (sure.isNotEmpty()) emptyList() else group.flatMap { it.doubts }.distinct().sorted(),
            ways, first.passedThrough, group.groupBy { it.file }.mapValues { (_, writes) -> WriteCount(writes.size, writes.count { it.doubts.isEmpty() }) }, first.field)
    }

    private fun viaView(column: Long) = column != from

    /** The values that name the column itself: one statement's, or a row trigger's correlation name. */
    private fun own(): List<Candidate> = evidence.valuesNaming(viewed).map { value ->
        val via = if (value.value?.startsWith(":") == true) WrittenVia.TRIGGER_ROW else WrittenVia.SAME_STATEMENT
        Candidate(value.write, value.column, value.file, value.line, via, null, value.value, null, viaView(value.entity!!), emptySet(), emptyList(), false, null)
    }

    /** The values that name a target the column is read into (or its field), or a record written whole. */
    private fun throughTargets(): List<Candidate> = evidence.valuesNaming(targets).flatMap { value ->
        byTarget[value.entity!!].orEmpty().filter { it.field == value.field }.map { place ->
            val via = if (value.kind == FIELD) WrittenVia.RECORD else WrittenVia.TARGET
            Candidate(value.write, value.column, value.file, value.line, via, place.target, value.value, null, viaView(place.column), doubtsOf(place),
                place.functions, place.concatenated, place.kept)
        }
    }

    /**
     * The fields of records that stand for the column: a cursor loop's, sure, or one no place reads any column into
     * ([LinkEvidence.filledFields]), by its type alone.
     */
    private fun recordFields(): List<Candidate> {
        val values = evidence.valuesTyped(viewed)
        val filled = evidence.filledFields(values.mapNotNull { it.entity })
        return values.filter { it.entity == null || it.entity to it.field !in filled }.map { value ->
            val via = if (value.kind == FIELD) WrittenVia.RECORD else WrittenVia.TARGET
            Candidate(value.write, value.column, value.file, value.line, via, value.entity, value.value, null, viaView(value.columnId!!),
                setOfNotNull(LinkDoubt.TYPE_ONLY.takeIf { value.entity != null }), emptyList(), false, null)
        }
    }

    private fun doubtsOf(place: LinkPlace): Set<LinkDoubt> =
        doubts[place.target!! to place.field].orEmpty() + listOfNotNull(LinkDoubt.VALUE_CHANGED.takeIf { place.changed })

    /** The writes of the parameters reached ([parametersReached]): through the parameter, and its spec or body twin, written to a column. */
    private fun throughParameters(reached: Map<Long, List<Passed>>, twins: Map<Long, Long>): List<Candidate> {
        if (reached.isEmpty()) return emptyList()
        val written = evidence.valuesNaming(twins.keys).filter { it.field == null }.groupBy { twins.getValue(it.entity!!) }
        return reached.flatMap { (parameter, passes) ->
            passes.flatMap { pass -> written[parameter].orEmpty().map { pass.candidate(it.write, it.column, it.file, it.line, it.value, parameter) } }
        }
    }

    private fun Passed.candidate(write: Pair<Long, Int>, column: Long, file: Long, line: Int?, written: String?, parameter: Long): Candidate {
        val linked = place?.let { doubtsOf(it) } ?: setOfNotNull(LinkDoubt.TYPE_ONLY.takeIf { record != null })
        return Candidate(write, column, file, line, WrittenVia.PARAMETER, place?.target ?: record, written, parameter, viaView(this.column), linked,
            place?.functions.orEmpty(), place?.concatenated == true, place?.kept, chain)
    }

    /** Counts the expressions written to a column that read one of the [parameters] reached, but for those [found] to take the value another way. */
    private fun countParameterExpressions(notFollowed: LinkNotFollowed, parameters: Set<Long>, found: List<Candidate>) {
        val expressions = evidence.readsOf(parameters).filter { it.value.field == null }.mapTo(HashSet()) { it.value.write }
        if (expressions.isNotEmpty()) found.forEach { expressions -= it.write }
        notFollowed.count(NotFollowed.READ_IN_EXPRESSION, expressions.size)
    }

    /**
     * Counts the arguments that name the column itself, or read it inside an expression, in a call in SQL or as a row
     * trigger's `:new.a`, and pass it to a parameter whose value is written to a column.
     */
    private fun countColumnArguments(notFollowed: LinkNotFollowed) {
        val whole = evidence.argumentsNaming(viewed).mapNotNull { it.parameter }
        val inside = notFollowed.argumentsReading(viewed)
        val written = parametersWritten(whole + inside.values)
        notFollowed.count(NotFollowed.COLUMN_ARGUMENT, whole.count(written::contains))
        notFollowed.readInside(inside.filterValues(written::contains).keys)
    }

    /** Those of [parameters] whose value is written to a column: by itself or inside an expression, there or through the parameters it is passed on to. */
    private fun parametersWritten(parameters: List<Long>): Set<Long> {
        if (parameters.isEmpty()) return emptySet()
        // Each parameter reached, with those that pass their value to it.
        val from = HashMap<Long, MutableSet<Long>>()
        val twins = HashMap<Long, Long>()
        val reached = parameters.toHashSet()
        var level: Collection<Long> = reached.toList()
        while (level.isNotEmpty()) {
            val partners = evidence.partners(level)
            for ((parameter, ids) in partners) ids.forEach { twins[it] = parameter }
            val passed = evidence.argumentsNaming(partners.values.flatten()).filter { it.field == null && it.parameter != null }
            passed.forEach { from.getOrPut(it.parameter!!) { HashSet() } += twins.getValue(it.entity!!) }
            level = passed.map { it.parameter!! }.filter(reached::add)
        }
        val written = (evidence.valuesNaming(twins.keys) + evidence.readsOf(twins.keys).map { it.value }).filter { it.field == null }
            .mapTo(LinkedHashSet()) { twins.getValue(it.entity!!) }
        var back: Collection<Long> = written.toList()
        while (back.isNotEmpty()) back = back.flatMap { from[it].orEmpty() }.filter(written::add)
        return written
    }

    /**
     * The parameters the column, or a target it is read into, is passed to. A record's field passed that stands for the
     * column by its type links as [recordFields] says: a cursor loop record's, sure; a named record's, by type alone,
     * and only when no place reads a column into that field. A parameter reached is followed on into the parameters it is
     * passed to as is (the parameter itself, as the first step takes a target: not inside a function or an expression),
     * level by level, each parameter once, with the doubts of the pass that first reached it. A call not tied to a
     * parameter, a routine without a body in the index, and an argument that reads a target or a parameter reached inside
     * an expression, are counted in [notFollowed] at every level; a call of Oracle's own (a built-in function, a routine
     * of `STANDARD`, `DBMS_STANDARD` or another Oracle-supplied package, a supplied type's constructor) is not: it writes
     * no column of the code. Each level is given to [onLevel]. Returns the parameters reached, each with one pass per
     * origin (place, column, record and field) of the level that first reached it, whatever argument or chain brings it,
     * and by id the parameter each parameter or twin stands for.
     */
    private fun parametersReached(onLevel: (List<Passed>) -> Unit = {}): Pair<Map<Long, List<Passed>>, Map<Long, Long>> {
        val reached = LinkedHashMap<Long, List<Passed>>()
        val twins = HashMap<Long, Long>()
        notFollowed?.readWhole(targets.associateWith { target -> byTarget[target].orEmpty().mapTo(HashSet()) { it.field } })
        var level = passedFirst()
        while (level.isNotEmpty()) {
            onLevel(level)
            // Counted once per argument, whatever the places of the target passed.
            val unbound = level.filter { it.argument.parameter == null }.distinctBy { it.argument.id }
            notFollowed?.count(NotFollowed.ARGUMENT_NOT_BOUND, unbound.count { it.argument.called })
            notFollowed?.count(NotFollowed.CALL_NOT_RESOLVED, unbound.count { !it.argument.called })
            val bound = level.filter { it.argument.parameter != null && it.argument.parameter !in reached }
            val outside = evidence.withoutBody(bound.map { it.argument.parameter!! }.distinct())
            notFollowed?.count(NotFollowed.ROUTINE_NOT_INDEXED, bound.filter { it.argument.parameter in outside }.distinctBy { it.argument.id }.size)
            val added = bound.filter { it.argument.parameter !in outside }.groupBy { it.argument.parameter!! }
                .mapValues { (_, passes) -> passes.distinctBy { listOf(it.place, it.column, it.record, it.field) } }
            reached += added
            val partners = evidence.partners(added.keys)
            partners.forEach { (parameter, ids) -> ids.forEach { twins[it] = parameter } }
            // The next level: the arguments that pass one of the new parameters (or its twin) on as is.
            val ids = partners.values.flatten()
            notFollowed?.readWhole(ids.associateWith { setOf(null) })
            level = evidence.argumentsNaming(ids).filter { it.field == null }.flatMap { argument ->
                val from = twins.getValue(argument.entity!!)
                reached.getValue(from).map { Passed(argument, it.place, it.column, it.record, it.field, it.chain + from) }
            }
        }
        return reached to twins
    }

    /** The arguments that pass a target the column is read into, or a record's field that stands for it by its type. */
    private fun passedFirst(): List<Passed> {
        val byTargets = evidence.argumentsNaming(targets).flatMap { argument ->
            byTarget[argument.entity!!].orEmpty().filter { it.field == argument.field }.map { Passed(argument, it, it.column) }
        }
        val byType = evidence.argumentsTyped(viewed)
        val filled = evidence.filledFields(byType.mapNotNull { it.entity })
        return byTargets + byType.filter { it.entity == null || it.entity to it.field !in filled }.map { Passed(it, null, it.columnId!!, it.entity, it.field) }
    }

    /** The columns the blocks of the Forms items the column is read into write from them, without code. */
    private fun formsBlocks(): List<Candidate> =
        evidence.blockWritesFrom(targets.filter { byTarget[it]?.first()?.targetKind == "FORMS_ITEM" }).flatMap { write ->
            byTarget[write.item].orEmpty().filter { it.field == null }.map { place ->
                Candidate(write.occurrence to 0, write.column, write.file, null, WrittenVia.TARGET, write.item, null, null, viaView(place.column), doubtsOf(place),
                    place.functions, place.concatenated, place.kept)
            }
        }

    /**
     * The expressions written to a column in the statement that reads, inside them, the column or a target it is read
     * into; a record's field read there links the column of that field alone, and the whole record read there none.
     * A read through a function that gives the value another length (`rpad(code, 10)`), or of a target that holds one
     * (`upper(v)` of a `v` read through `substr`), says what lands, as a place does.
     * A read whose field the index cannot tell (an element's field, `l(i).f`, inside an expression) of a target the
     * column is read into field by field links none, and is counted in [notFollowed].
     */
    private fun expressions(): List<Candidate> = evidence.readsOf(viewed + targets).flatMap { read ->
        val value = read.value
        val name = value.entity!!
        if (name in viewed) {
            val resized = read.around?.takeIf { it.kept != null }
            return@flatMap listOf(Candidate(value.write, value.column, value.file, value.line, WrittenVia.SAME_STATEMENT, null, null, null,
                viaView(name), setOf(LinkDoubt.EXPRESSION), resized?.functions.orEmpty(), resized?.concatenated == true, resized?.kept))
        }
        val into = byTarget[name].orEmpty()
        if (value.field == null && into.none { it.field == null }) notFollowed?.count(NotFollowed.FIELD_NOT_KNOWN, 1)
        into.filter { it.field == value.field }.map { place ->
            val (functions, concatenated, kept) = read.around?.over(place) ?: Triple(place.functions, place.concatenated, null)
            Candidate(value.write, value.column, value.file, value.line, WrittenVia.TARGET, name, null, null, viaView(place.column),
                doubtsOf(place) + LinkDoubt.EXPRESSION, functions, concatenated, kept)
        }
    }

    /**
     * Why a link through each target and field is not sure, the value changed aside: it is written at lines where no
     * place writes it, other columns are read into it (into the same field), it is a Forms global.
     */
    private fun targetDoubts(): Map<Pair<Long, String?>, Set<LinkDoubt>> {
        if (targets.isEmpty()) return emptyMap()
        val landings = evidence.landings(targets)
        val others = landings.filter { it.column !in viewed }.mapTo(HashSet()) { it.target to it.field }
        val elsewhere = evidence.writtenElsewhere(targets, landings)
        return places.filter { it.target != null }.associate { place ->
            val target = place.target!!
            (target to place.field) to buildSet {
                if (target in elsewhere) add(LinkDoubt.TARGET_WRITTEN_ELSEWHERE)
                if (target to place.field in others) add(LinkDoubt.TARGET_HOLDS_OTHER_COLUMNS)
                if (place.targetKind == "FORMS_GLOBAL") add(LinkDoubt.FORMS_GLOBAL)
            }
        }
    }

    internal companion object {
        /** The value kind of a record written whole. */
        const val FIELD = "FIELD"

        /** The row a place has as a write, which no value or argument has. */
        private const val READ_INTO = -1
    }
}
