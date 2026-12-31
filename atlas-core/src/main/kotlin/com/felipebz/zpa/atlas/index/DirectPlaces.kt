//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.extract.displayOf
import com.felipebz.zpa.atlas.index.PlaceLengths.LengthUnit
import com.felipebz.zpa.atlas.index.PlaceTypes.Decision
import com.felipebz.zpa.atlas.index.PlaceTypes.Node
import com.felipebz.zpa.atlas.model.*

/**
 * The places a file's own statements read columns into: the select item at position i goes to the target at position
 * i; a single target that takes several items, or a whole row, is a record that takes them field by field, in order; a
 * `BULK COLLECT` target is a collection whose element takes the value. Each place is decided by its target's type
 * ([types]) and its length's unit ([lengths]), as [place] builds it, which [RoutineFlow] builds its places with too.
 */
internal class DirectPlaces(private val types: PlaceTypes, private val lengths: PlaceLengths) {
    /** The same, each key looked up told to [lookups]. */
    fun telling(lookups: Lookups) = DirectPlaces(types.telling(lookups), lengths.telling(lookups))

    fun kindOf(key: String): EntityKind? = types.kindOf(key)

    /**
     * The places of [file], and what its `INTO`s and assignments read without being followed, by shape: the expression
     * items of one column, the fetches from an unknown cursor, the assignments of a row record's field whose column is
     * not known, and those of an expression of such a field. In a Forms module, each item its block's query reads a
     * column into ([PlaceSource.BLOCK_QUERY]: the implicit read of the item's column) is a place of the column.
     */
    fun of(file: FileFacts): Pair<List<ColumnPlaceFact>, Map<String, Int>> {
        val places = ArrayList<ColumnPlaceFact>()
        val leftOut = HashMap<String, Int>()
        blockQueries(file, places)
        for (into in file.intos) intoPlaces(file.path, into, places, leftOut)
        // The same column at the same target more than once (two branches of a compound query reading it, a field
        // concatenated twice): one place.
        return places.distinctBy { it.copy(functions = rowFunctions(it.functions)) } to leftOut
    }

    /** The places of the Forms items of [file] whose block's query reads a column into them. */
    private fun blockQueries(file: FileFacts, places: MutableList<ColumnPlaceFact>) {
        for (use in file.formsUses) {
            if (Role.IMPLICIT !in use.roles || Role.READ !in use.roles || types.kindOf(use.containerKey) != EntityKind.FORMS_ITEM || use.status !in COLUMN_STATUSES) continue
            places += blockQuery(
                file.path,
                use.containerKey,
                use.entityKey?.takeIf { types.kindOf(it) == EntityKind.COLUMN } ?: continue)
        }
    }

    /** The places [into], a statement of the file [path], reads columns into, and what it reads without following it, in [leftOut]. */
    private fun intoPlaces(
        path: String,
        into: IntoFact,
        places: MutableList<ColumnPlaceFact>,
        leftOut: MutableMap<String, Int>
    ) {
        if (into.source == PlaceSource.ASSIGNMENT) {
            assignment(path, into, places, leftOut)
            return
        }
        // The arguments of OUT parameters are followed from the places of their parameters, the values passed to IN
        // parameters from their calls ([RoutineFlow]).
        if (into.source == PlaceSource.OUT_ARGUMENT || into.source == PlaceSource.IN_ARGUMENT) return
        // A FETCH from a cursor variable, which has no entity: its row is not known.
        if (into.source == PlaceSource.FETCH && into.cursorKey == null && into.branches.isEmpty()) {
            leftOut.merge(fetchNotKnown(into, null), into.targets.size, Int::plus)
            return
        }
        for (items in branchesOf(into, leftOut) ?: return) branchPlaces(path, into, items, places, leftOut)
    }

    /** The branches of the query [into] reads: its cursor's row, for a cursor; null, counted in [leftOut], when that row is not known. */
    private fun branchesOf(into: IntoFact, leftOut: MutableMap<String, Int>): List<List<QueryItem>>? {
        val cursorKey = into.cursorKey ?: return into.branches
        val row = types.shapeOf(cursorKey) as? TypeShape.CursorRow
        if (row == null) {
            leftOut.merge(fetchNotKnown(into, cursorKey), into.targets.size, Int::plus)
            return null
        }
        return listOf(row.items)
    }

    /** The places of the select [items] of one branch of the query [into] reads, at the targets that take them. */
    private fun branchPlaces(
        path: String,
        into: IntoFact,
        items: List<QueryItem>,
        places: MutableList<ColumnPlaceFact>,
        leftOut: MutableMap<String, Int>
    ) {
        // A `*` whose columns are not known: no position can be told after it.
        val known = items.takeWhile { !it.opaque }
        val record = takesRecord(into, items, known.size)
        // A `*` over a relation or collection whose columns are not known: the positions after it cannot be told,
        // those before it only for a record.
        if (into.source == PlaceSource.FETCH && known.size < items.size) {
            leftOut.merge(PlaceShapes.FETCH_CURSOR_STAR_NOT_KNOWN, into.targets.size, Int::plus)
            if (known.isEmpty() || !record) return
        }
        // A cursor variable's query its targets do not match: Oracle raises at the FETCH, or the query is another one.
        if (into.cursorKind != null && !record && into.targets.size != known.size) {
            leftOut.merge(PlaceShapes.FETCH_CURSOR_ITEMS_NOT_MATCHED, into.targets.size, Int::plus)
            return
        }
        itemPlaces(path, into, known, record, places, leftOut)
    }

    /**
     * Whether the target of [into] is a single record that takes the [items] field by field, [known] of them before a `*`
     * whose columns are not known. From a cursor variable, a single target takes several items only when it is a record.
     */
    private fun takesRecord(into: IntoFact, items: List<QueryItem>, known: Int): Boolean = into.targets.size == 1 &&
        if (into.cursorKind != null) types.isRow(
            into.targets[0],
            into.bulk
        ) else items.size > 1 || known < items.size || types.isRow(into.targets[0], into.bulk)

    /** The places of the [known] items of [into], each at its target, or at its field of the single target when that is a [record]. */
    private fun itemPlaces(
        path: String,
        into: IntoFact,
        known: List<QueryItem>,
        record: Boolean,
        places: MutableList<ColumnPlaceFact>,
        leftOut: MutableMap<String, Int>
    ) {
        for ((index, item) in known.withIndex()) {
            val target = if (record) into.targets[0] else into.targets.getOrNull(index) ?: break
            // A function's result is followed by the INTO itself, except from a cursor of another unit.
            val counted = !item.routine || into.cursorKey != null
            if (item.expression != null && counted) leftOut.merge("EXPRESSION_${item.expression}", 1, Int::plus)
            // An expression of several columns that gives no place (`nvl(code, note)`): counted by its shape.
            if (item.combined != null && counted) leftOut.merge(
                "EXPRESSION_${PlaceShapes.SEVERAL_COLUMNS}${item.combined}",
                1,
                Int::plus
            )
            val field = index.takeIf { record }
            for (part in listOf(item) + item.parts) {
                places += place(path, into, target, field, part.columnKey ?: continue, part.functions)
            }
        }
    }

    /**
     * `target := r.f`: a place of the column `f` stands for when `r` is a row record (a cursor `FOR` loop record, a
     * variable of a `%ROWTYPE`, or of a cursor's row), decided as a `FETCH` from that cursor decides it. Any other record
     * is not a row: nothing. A field whose column is not known (an expression of the cursor's query, a cursor or
     * `%ROWTYPE` not known) is counted by why ([PlaceTypes.notKnown]), and so is an expression of the field
     * (`upper(r.code)`) by its shape.
     */
    private fun assignment(
        path: String,
        into: IntoFact,
        places: MutableList<ColumnPlaceFact>,
        leftOut: MutableMap<String, Int>
    ) {
        val row = types.rowRecord(into.row ?: return) ?: return
        if (into.expression?.startsWith(PlaceShapes.SEVERAL_COLUMNS) == true) {
            leftOut.merge(RECORD_ASSIGNMENT_EXPRESSION + into.expression, 1, Int::plus)
            return
        }
        val column = types.field(row, null, into.rowField).first as? Node.Column
        when {
            // A field that is a function's result is followed through the function; an expression of it is counted.
            column == null -> (types.notKnown(PlaceShapes.RECORD_ASSIGNMENT_COLUMN_NOT_KNOWN, row, into.rowField)
                ?: into.expression?.let { RECORD_ASSIGNMENT_EXPRESSION + it })?.let { leftOut.merge(it, 1, Int::plus) }

            into.expression != null -> leftOut.merge(RECORD_ASSIGNMENT_EXPRESSION + into.expression, 1, Int::plus)
            else -> for ((key, functions) in column.all) places += place(
                path,
                into,
                into.targets.single(),
                null,
                key,
                into.functions + functions
            )
        }
    }

    /**
     * The field [field] of the record [row], written or passed as a value, with the column it stands for, decided as
     * [assignment] decides it: none when the record is no row record; else the column, or why it is not known
     * ([PlaceTypes.notKnown], `SEVERAL_COLUMNS` for a cursor item of several columns, `FUNCTION_RESULT` for one that is
     * a function's result).
     */
    fun fieldColumn(row: IntoTarget, field: String): ValueField {
        val record = types.rowRecord(row) ?: return ValueField(field)
        val column = types.field(record, null, field).first as? Node.Column
            ?: return ValueField(field, reason = types.notKnown("", record, field) ?: FUNCTION_RESULT)
        return if (column.parts.isEmpty()) ValueField(field, column.key) else ValueField(field, reason = SEVERAL_COLUMNS)
    }

    /**
     * The field of the record [row] written whole at the column [position] (Oracle pairs them by position), with the
     * column it stands for when [row] is a row record, decided as [fieldColumn] decides it: a table's `%ROWTYPE` gives
     * that table's columns in order, a cursor's row its select items, a record type its fields. Where the position has
     * no field known, why.
     */
    fun positionField(row: IntoTarget, position: Int): ValueField {
        val record = types.rowRecord(row)
        val (node, name) = types.field(record ?: types.targetNode(row, false), position, null)
        return when {
            node is Node.Column && record != null -> if (node.parts.isEmpty()) ValueField(name, node.key) else ValueField(name, reason = SEVERAL_COLUMNS)
            node is Node.Failed -> ValueField(name, reason = name?.let { record?.let { types.notKnown("", it, name) } } ?: node.reason)
            record != null -> ValueField(name, reason = types.notKnown("", record, name) ?: FUNCTION_RESULT)
            else -> ValueField(name)
        }
    }

    /** The place of [column] in the item [item] of the file [path], which its block's query reads the column into: in no code. */
    private fun blockQuery(path: String, item: String, column: String): ColumnPlaceFact {
        val decision = types.classify(types.of(item), column, 0)
        val unit = lengths.unitOf(decision, path, null)
        return ColumnPlaceFact(
            null,
            item,
            null,
            null,
            column,
            PlaceSource.BLOCK_QUERY,
            false,
            item,
            displayOf(item),
            null,
            decision.placeClass,
            types.formsType(item),
            decision.length,
            unit.unit,
            decision.scale,
            null,
            null,
            decision.reason,
            unitSource = unit.source,
            number = decision.number,
            maskDigits = decision.maskDigits
        )
    }

    /** The place of [column] in [target] of [into], a statement of the file [path]. */
    fun place(
        path: String,
        into: IntoFact,
        target: IntoTarget,
        field: Int?,
        column: String,
        functions: List<String>
    ): ColumnPlaceFact {
        var node = types.targetNode(target, into.bulk)
        // A field written after the target (`r.f`, `l(i).f`) is the place's field, as the values that name it give theirs.
        var fieldName: String? = target.path.filter { it != IntoTarget.ELEMENT }.joinToString(".").ifEmpty { null }
        // The field of a Forms record written after its variable is the target, as zpa binds a database record's field.
        val targetKey: String? = types.recordField(target, node, field, into.bulk) ?: target.entityKey
        var text = targetKey?.let { types.textOf(it) ?: types.formsType(it) } ?: target.declaredType
        if (field != null) {
            val (reached, name) = types.field(node, field, null)
            node = reached
            fieldName = name
            if (reached is Node.Shape && reached.owner != null) types.textOf(reached.owner)?.let { text = it }
        }
        val decision = if (targetKey == null && target.local == null) Decision(
            PlaceClass.UNKNOWN,
            reason = target.reason ?: "TARGET_UNDECIDED"
        )
        else types.classify(node, column, 0)
        // The parameter itself, not a field or an element of it. Its size is the caller's argument's, except a numeric
        // precision its type keeps: Oracle raises on a value that has more digits, as for a variable of that type.
        val mode = (node as? Node.Shape)?.shape.let { it as? TypeShape.OutParameter }
            ?.takeIf { field == null && target.path.isEmpty() && !target.element && !into.bulk }?.mode
        val sized = mode == null || types.keepsNumericPrecision(decision)
        val placeClass = if (sized) decision.placeClass else PlaceClass.CALLER_DECIDES
        val unit = if (sized) lengths.unitOf(decision, path, into.unitIndex) else LengthUnit(null)
        // The type source is another entity whose declaration decides the type; the target's own declaration is not repeated.
        return ColumnPlaceFact(
            into.unitIndex,
            into.containerKey,
            into.statementLocalId,
            target.span,
            column,
            into.source,
            into.bulk,
            targetKey,
            target.written,
            fieldName,
            placeClass,
            text,
            decision.length.takeIf { sized },
            unit.unit,
            decision.scale.takeIf { sized },
            decision.source?.takeIf { it != targetKey },
            mode,
            decision.reason,
            functions,
            into.parameterKey,
            target.localKey.takeIf { mode != null },
            unitSource = unit.source,
            unitCompiledIn = unit.compiledIn,
            number = decision.number && sized,
            maskDigits = decision.maskDigits.takeIf { sized }
        )
    }

    /**
     * The place of [column] at the `RETURN` statement [into] of the file [path], in the function [function] (its entity
     * key) whose return type is declared under [returnKey]. A function's result is checked against the precision its
     * return type keeps, as a variable of that type is: the place is the function's, as the type decides it. Null when
     * the return type keeps no numeric precision (character, raw, `NUMBER` without precision, a type not known).
     */
    fun returned(
        path: String,
        into: IntoFact,
        function: String,
        returnKey: String,
        column: String,
        functions: List<String>
    ): ColumnPlaceFact? {
        val shape = types.shapeOf(returnKey) ?: return null
        val decision = types.classify(Node.Shape(shape, null), column, 0)
        if (!types.keepsNumericPrecision(decision)) return null
        val unit = lengths.unitOf(decision, path, into.unitIndex)
        return ColumnPlaceFact(
            into.unitIndex,
            into.containerKey,
            into.statementLocalId,
            into.targets.single().span,
            column,
            PlaceSource.ASSIGNMENT,
            false,
            function,
            RETURN_WRITTEN,
            null,
            decision.placeClass,
            null,
            decision.length,
            unit.unit,
            decision.scale,
            decision.source?.takeIf { it != function },
            null,
            decision.reason,
            functions,
            unitSource = unit.source,
            unitCompiledIn = unit.compiledIn,
            number = decision.number,
            maskDigits = decision.maskDigits
        )
    }

    /**
     * The shape a FETCH whose cursor's query is not known is counted under, by the cursor: `_STRONG` for a variable of
     * a `REF CURSOR` type with `RETURN` (its own entity [cursorKey], or the type the extraction found), else what the
     * extraction told ([IntoFact.cursorKind]: opened in the routine, or a parameter), else `_OTHER`.
     */
    private fun fetchNotKnown(into: IntoFact, cursorKey: String?): String {
        val strong =
            into.cursorKind == STRONG || types.refCursor(cursorKey?.let { types.shapeOf(it) })?.strongCursor == true ||
                types.refCursor(into.cursorType?.let { types.shapeOf(it) })?.strongCursor == true
        val kind = when {
            strong -> STRONG
            into.cursorKind != null -> into.cursorKind
            cursorKey != null && types.kindOf(cursorKey) == EntityKind.PARAMETER -> "PARAMETER"
            else -> "OTHER"
        }
        return PlaceShapes.FETCH_CURSOR_NOT_KNOWN + kind
    }

    companion object {
        private const val STRONG = "STRONG"

        /** What a function's return place is written as: the keyword of the statement that gives the value back. */
        private const val RETURN_WRITTEN = "RETURN"

        private const val FUNCTION_RESULT = "FUNCTION_RESULT"
        private const val SEVERAL_COLUMNS = "SEVERAL_COLUMNS"

        /** The prefix of the shape of an assignment of an expression of a row record's field, by the expression's shape. */
        private const val RECORD_ASSIGNMENT_EXPRESSION = "RECORD_ASSIGNMENT_EXPRESSION_"

        /** The statuses of a block query's read of its item's column that name the column. */
        private val COLUMN_STATUSES = setOf(Status.RESOLVED, Status.UNVERIFIED, Status.EXTERNAL, Status.PARTIAL_SOURCE)

        /**
         * The functions as a place row tells them: those a value went through, outer first, without the concatenations,
         * and whether there was one. Chains that differ only in where a concatenation is (`||,TRIM` and `TRIM,||`, after a
         * cycle that mixes them) are the same row, as those that differ only in what a trim with no padding inside takes off.
         */
        fun written(functions: List<String>) = ValueLengths.withoutIdleTrims(functions.filter { it != CONCATENATED }) to (CONCATENATED in functions)

        /** [functions] as the row tells them ([written]), as a list: the concatenation, if any, last. */
        private fun rowFunctions(functions: List<String>) =
            written(functions).let { (named, concatenated) -> if (concatenated) named + CONCATENATED else named }
    }
}
