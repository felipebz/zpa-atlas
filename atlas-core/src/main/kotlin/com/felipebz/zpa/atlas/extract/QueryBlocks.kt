//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.*
import com.felipebz.zpa.api.semantics.CursorBinding
import com.felipebz.zpa.api.semantics.NameBinding
import com.felipebz.zpa.atlas.model.*
import java.util.*

/**
 * The query blocks of a static SQL statement and the comparisons of their `WHERE`, `ON` and `HAVING` that read a
 * column: where each block stands, how its rows come back, which handler catches its error about them, and for each
 * column read what it is compared with. The column reads and table references are those the statement recorded.
 */
internal class QueryBlocks(
    private val state: FileState,
    /** What zpa binds a name of the file to. */
    private val nameBinding: (AstNode) -> NameBinding,
    /** The explicit cursor zpa decides a name denotes. */
    private val cursorBinding: (AstNode) -> CursorBinding,
    /** The kind of a declared entity of the project, or null. */
    private val declaredKind: (String) -> EntityKind?
) {
    private var tree: AstNode? = null
    private var cursors: Map<Pair<Int, Int>, BlockRows> = emptyMap()
    private var cursorParameters: Set<Pair<Int, Int>> = emptySet()
    private val fileKinds = HashMap<String, EntityKind>()
    private var kindsSeen = 0

    fun statement(statement: Statement, kind: StatementKind) {
        if (kind == StatementKind.LOCK) return
        val root = statement.root
        prepare(root)
        val nodes = ArrayList<AstNode>()
        if (kind != StatementKind.SELECT) nodes += root
        nodes += root.getDescendants(DmlGrammar.QUERY_BLOCK)
        val ids = IdentityHashMap<AstNode, Int>()
        for (node in nodes) ids[node] = state.queryBlocks.size + ids.size
        val context = if (kind == StatementKind.SELECT) selectRows(root) else null
        val inCursor = root.parentOrNull?.type == PlSqlGrammar.CURSOR_DECLARATION
        // The comparisons first: a GROUP BY of columns the block fixes by equality returns one row.
        val firstPredicate = state.predicates.size
        for (node in nodes) {
            val block = ids.getValue(node)
            for ((clause, expression) in clauses(node, ids)) conditions(statement, block, clause, expression, underOr = false, negated = false)
        }
        val predicates = state.predicates.subList(firstPredicate, state.predicates.size).groupBy { it.blockLocalId }
        for (node in nodes) {
            val id = ids.getValue(node)
            val role = if (node === root) BlockRole.TOP else role(node, root)
            val rows = when {
                node === root -> dmlRows(root, kind)
                isOneRow(statement, node, predicates[id].orEmpty()) -> BlockRows.ONE_ROW
                isLimited(node) -> BlockRows.LIMITED
                role == BlockRole.TOP -> context
                else -> null
            }
            val caught = when {
                inCursor -> null
                rows == BlockRows.INTO -> caughtBy(root, scalar = false)
                role == BlockRole.SCALAR -> caughtBy(root, scalar = true)
                else -> null
            }
            state.queryBlocks += QueryBlockFact(id, statement.id, parentOf(node, root, ids), role, rows, spanOf(node), caught)
        }
    }

    // ---- blocks ---------------------------------------------------------------------------------------------------

    /**
     * The block [node] is nested in. A query of a `WITH` clause is nested in the first block of the query the clause
     * belongs to, not beside it.
     */
    private fun parentOf(node: AstNode, root: AstNode, ids: Map<AstNode, Int>): Int? {
        if (node === root) return null
        var child = node
        var parent = node.parentOrNull
        while (parent != null) {
            ids[parent]?.let { return it }
            if (parent.type == DmlGrammar.SELECT_EXPRESSION && child.type == DmlGrammar.WITH_CLAUSE) {
                parent.getFirstChildOrNull(DmlGrammar.QUERY_BLOCK)?.let { ids[it] }?.let { return it }
            }
            if (parent === root) return null
            child = parent
            parent = parent.parentOrNull
        }
        return null
    }

    /** Where the query block [node] (not the statement's own DML) stands, from what holds its `SELECT_EXPRESSION`. */
    private fun role(node: AstNode, root: AstNode): BlockRole {
        val select = node.parentOrNull ?: return BlockRole.OTHER
        if (select === root) return BlockRole.TOP
        var holder = select.parentOrNull ?: return BlockRole.OTHER
        while (holder.type == PlSqlGrammar.UNARY_EXPRESSION || holder.type == PlSqlGrammar.BRACKED_EXPRESSION) holder = holder.parentOrNull ?: return BlockRole.OTHER
        return when {
            holder.type == PlSqlGrammar.IN_EXPRESSION || holder.type == PlSqlGrammar.EXISTS_EXPRESSION -> BlockRole.PREDICATE
            holder.type == PlSqlGrammar.COMPARISON_EXPRESSION && quantifier(holder) != null -> BlockRole.PREDICATE
            holder.type in INLINE_HOLDERS -> BlockRole.INLINE_VIEW
            holder.type == DmlGrammar.SUBQUERY_FACTORING_CLAUSE -> BlockRole.WITH
            holder.type is DmlGrammar && holder.type !in VALUE_HOLDERS -> BlockRole.OTHER
            else -> BlockRole.SCALAR
        }
    }

    private fun dmlRows(root: AstNode, kind: StatementKind): BlockRows {
        val returning = root.getFirstChildOrNull(DmlGrammar.RETURNING_INTO_CLAUSE)?.getFirstChildOrNull(DmlGrammar.INTO_CLAUSE)
        val single = returning != null && !returning.hasDirectChildren(PlSqlKeyword.BULK)
        return if (single && (kind == StatementKind.UPDATE || kind == StatementKind.DELETE)) BlockRows.INTO else BlockRows.DML
    }

    /** How the rows of a `SELECT` statement come back, from what runs it. */
    private fun selectRows(root: AstNode): BlockRows {
        val parent = root.parentOrNull
        return when (parent?.type) {
            PlSqlGrammar.SELECT_STATEMENT -> {
                val into = root.getFirstChildOrNull(DmlGrammar.QUERY_BLOCK)?.getFirstChildOrNull(DmlGrammar.INTO_CLAUSE)
                if (into != null && !into.hasDirectChildren(PlSqlKeyword.BULK)) BlockRows.INTO else BlockRows.MANY
            }
            PlSqlGrammar.CURSOR_DECLARATION -> {
                val name = parent.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME)
                name?.let { cursors[it.token.line to it.token.column] } ?: BlockRows.CURSOR_ELSEWHERE
            }
            PlSqlGrammar.OPEN_FOR_STATEMENT -> BlockRows.MANY
            else -> if (inLoopIterator(root)) BlockRows.CURSOR_LOOP else BlockRows.MANY
        }
    }

    private fun inLoopIterator(root: AstNode): Boolean {
        val loop = root.getFirstAncestorOrNull(PlSqlGrammar.FOR_STATEMENT) ?: return false
        val body = loop.getFirstChildOrNull(PlSqlGrammar.STATEMENTS) ?: return true
        return !isInside(root, body)
    }

    /** An aggregate in the select list of a block without `GROUP BY`: one row whatever the rows it reads. */
    /**
     * A block that returns one row whatever rows it reads: an aggregate without `GROUP BY`, an aggregate of an aggregate
     * (`MAX(SUM(x))`, which folds the groups into one), or a `GROUP BY` whose every expression is a column the block's
     * [predicates] fix by equality in its `WHERE` (not negated, not under `OR`) to one value: a variable, a literal, a
     * subquery, an expression. A column of the row or of a joined table does not fix it: a join returns a group per value.
     */
    private fun isOneRow(statement: Statement, block: AstNode, predicates: List<PredicateFact>): Boolean {
        if (block.type != DmlGrammar.QUERY_BLOCK) return false
        val aggregates = block.getChildren(DmlGrammar.SELECT_COLUMN).filter { ownDescendants(it) { node -> node.type == DmlGrammar.ANALYTIC_CLAUSE }.isEmpty() }
            .flatMap { column -> ownDescendants(column) { it.type == PlSqlGrammar.METHOD_CALL && isAggregateCall(it) } }
        val groupBy = block.getFirstChildOrNull(DmlGrammar.GROUP_BY_CLAUSE) ?: return aggregates.isNotEmpty()
        if (aggregates.any { call -> ownDescendants(call) { it.type == PlSqlGrammar.METHOD_CALL && isAggregateCall(it) }.isNotEmpty() }) return true
        val fixed = predicates.filter {
            it.clause == PredicateClause.WHERE && it.operator == PredicateOperator.EQUAL && !it.negated && !it.underOr && it.comparedWith in FIXING
        }.mapTo(HashSet()) { state.occurrences[it.columnOccurrence].entityKey to it.sourceOccurrence }
        val expressions = groupBy.children.filter { it.type !is PlSqlKeyword && it.type !is PlSqlPunctuator }
        return expressions.isNotEmpty() && expressions.all { expression ->
            val reads = statement.readsAt[expression].orEmpty()
            reads.isNotEmpty() && reads.all { read ->
                val column = state.occurrences[read.occurrence].entityKey
                column != null && (column to statement.targetOccurrences[read.reference]) in fixed
            }
        }
    }

    private fun isAggregateCall(call: AstNode) = normalizeIdentifier(writtenText(call.firstChild)) in AGGREGATES

    /**
     * A block cut to its first row: `ROWNUM = 1`, `ROWNUM <= 1` or `ROWNUM < 2` in its `WHERE`, or a `FETCH FIRST` or
     * `NEXT` of one row of its query, without `PERCENT` or `WITH TIES`. A limit of more rows, or one a variable gives,
     * still lets several rows come back.
     */
    private fun isLimited(block: AstNode): Boolean {
        val fetch = block.parentOrNull?.getFirstChildOrNull(DmlGrammar.ROW_LIMITING_CLAUSE)?.getFirstChildOrNull(DmlGrammar.FETCH_ROW_CLAUSE)
        if (fetch != null && isOneRowFetch(fetch)) return true
        val where = block.getFirstChildOrNull(DmlGrammar.WHERE_CLAUSE) ?: return false
        return ownDescendants(where) { it.type == PlSqlGrammar.COMPARISON_EXPRESSION }.any { comparison ->
            val operator = comparison.getFirstChildOrNull(ConditionsOperator) ?: return@any false
            val index = comparison.children.indexOf(operator)
            val left = comparison.children.take(index).singleOrNull()
            val right = comparison.children.drop(index + 1).singleOrNull()
            val limit = ONE_ROW_LIMITS[operator.firstChild.type]
            limit != null && operator.children.size == 1 && left != null && writtenText(left).uppercase() == "ROWNUM" &&
                right?.type == PlSqlGrammar.LITERAL && writtenText(right) == limit
        }
    }

    private fun isOneRowFetch(fetch: AstNode): Boolean {
        if (fetch.hasDirectChildren(PlSqlKeyword.PERCENT) || fetch.hasDirectChildren(PlSqlKeyword.TIES)) return false
        if (fetch.hasDirectChildren(DmlGrammar.ROW_LIMITING_PARTITION)) return false
        val count = fetch.children.filter { it.type !is PlSqlKeyword }
        return count.isEmpty() || count.singleOrNull()?.let { it.type == PlSqlGrammar.LITERAL && writtenText(it) == "1" } == true
    }

    /**
     * The handler of an enclosing block of the routine that catches the error of the statement [root]: one naming
     * `TOO_MANY_ROWS` before one with `OTHERS` in the same block, only `OTHERS` for a [scalar] subquery (ORA-01427); a
     * handler that raises again lets the error go on. A block catches what its statements raise, not what its handlers
     * raise; the walk ends at the routine's own block.
     */
    private fun caughtBy(root: AstNode, scalar: Boolean): CaughtBy? {
        var child = root
        var parent = root.parentOrNull
        while (parent != null) {
            if (parent.type == PlSqlGrammar.STATEMENTS_SECTION && child.type == PlSqlGrammar.STATEMENTS) {
                catchIn(parent, scalar)?.let { return it }
                if (parent.parentOrNull?.type != PlSqlGrammar.BLOCK_STATEMENT) return null
            }
            child = parent
            parent = parent.parentOrNull
        }
        return null
    }

    /** The handler of [section] Oracle picks (one naming the exception, else `OTHERS`) when it does not raise again. */
    private fun catchIn(section: AstNode, scalar: Boolean): CaughtBy? {
        val handlers = section.getFirstChildOrNull(PlSqlGrammar.EXCEPTION_HANDLERS)?.getChildren(PlSqlGrammar.EXCEPTION_HANDLER).orEmpty()
        val named = if (scalar) null else handlers.firstOrNull { handler -> handler.children.any { isTooManyRows(it) } }
        val chosen = named ?: handlers.firstOrNull { it.hasDirectChildren(PlSqlKeyword.OTHERS) } ?: return null
        return when {
            raisesAgain(chosen) -> null
            chosen === named -> CaughtBy.TOO_MANY_ROWS
            else -> CaughtBy.OTHERS
        }
    }

    /**
     * Whether a handler ends by raising: its last statement is a `RAISE` or a call of `RAISE_APPLICATION_ERROR`. A call of
     * another routine may raise or not: the handler counts as catching.
     */
    private fun raisesAgain(handler: AstNode): Boolean {
        val last = handler.getFirstChildOrNull(PlSqlGrammar.STATEMENTS)?.getChildren(PlSqlGrammar.STATEMENT)?.lastOrNull()?.firstChild ?: return false
        if (last.type == PlSqlGrammar.RAISE_STATEMENT) return true
        if (last.type != PlSqlGrammar.CALL_STATEMENT) return false
        val call = last.children.firstOrNull { it.type != PlSqlGrammar.LABELS }
        val callee = if (call?.type == PlSqlGrammar.METHOD_CALL) call.firstChild else call
        return callee != null && normalizeIdentifier(callee.tokens.last().originalValue) == "RAISE_APPLICATION_ERROR"
    }

    private fun isTooManyRows(node: AstNode) = (node.type == PlSqlGrammar.VARIABLE_NAME || node.type == PlSqlGrammar.MEMBER_EXPRESSION) &&
        normalizeIdentifier(node.tokens.last().originalValue) == "TOO_MANY_ROWS"

    // ---- comparisons ----------------------------------------------------------------------------------------------

    /** The conditions [block] owns: its `WHERE`, its joins' `ON`, its `HAVING`, a `MERGE`'s `ON`. */
    private fun clauses(block: AstNode, ids: Map<AstNode, Int>): List<Pair<PredicateClause, AstNode>> {
        val result = ArrayList<Pair<PredicateClause, AstNode>>()
        for (clause in block.getDescendants(DmlGrammar.WHERE_CLAUSE, DmlGrammar.HAVING_CLAUSE, DmlGrammar.ON_OR_USING_EXPRESSION)) {
            if (nearest(clause, ids) !== block) continue
            val expression = clause.children.getOrNull(1)?.takeIf { clause.firstChild.type != PlSqlKeyword.USING } ?: continue
            val kind = when (clause.type) {
                DmlGrammar.WHERE_CLAUSE -> PredicateClause.WHERE
                DmlGrammar.HAVING_CLAUSE -> PredicateClause.HAVING
                else -> PredicateClause.ON
            }
            result += kind to expression
        }
        if (block.type == DmlGrammar.MERGE_EXPRESSION) {
            val on = block.children.indexOfFirst { it.type == PlSqlKeyword.ON }
            if (on >= 0) block.children.getOrNull(on + 2)?.let { result += PredicateClause.ON to it }
        }
        return result
    }

    private fun nearest(node: AstNode, ids: Map<AstNode, Int>): AstNode? {
        var parent = node.parentOrNull
        while (parent != null) {
            if (parent in ids) return parent
            parent = parent.parentOrNull
        }
        return null
    }

    /** The comparisons of a boolean [expression], through `AND`, `OR`, `NOT` and parentheses. */
    private fun conditions(statement: Statement, block: Int, clause: PredicateClause, expression: AstNode, underOr: Boolean, negated: Boolean) {
        when (expression.type) {
            PlSqlGrammar.AND_EXPRESSION, PlSqlGrammar.BRACKED_EXPRESSION -> expression.children.filter { it.type !is PlSqlKeyword && it.type !is PlSqlPunctuator }
                .forEach { conditions(statement, block, clause, it, underOr, negated) }
            PlSqlGrammar.OR_EXPRESSION -> expression.children.filter { it.type !is PlSqlKeyword }.forEach { conditions(statement, block, clause, it, true, negated) }
            PlSqlGrammar.NOT_EXPRESSION -> {
                val not = expression.hasDirectChildren(PlSqlKeyword.NOT)
                expression.children.filter { it.type !is PlSqlKeyword }.forEach { conditions(statement, block, clause, it, underOr, negated != not) }
            }
            PlSqlGrammar.COMPARISON_EXPRESSION, PlSqlGrammar.IN_EXPRESSION, ConditionsLike, ConditionsBooleanTest ->
                comparison(statement, block, clause, expression, underOr, negated)
        }
    }

    private class Shape(val operator: PredicateOperator, val negated: Boolean, val sides: List<List<AstNode>>)

    private fun shape(node: AstNode): Shape {
        val children = node.children
        val not = node.hasDirectChildren(PlSqlKeyword.NOT)
        val values = { from: Int -> children.drop(from).filter { it.type !is PlSqlKeyword && it.type !is PlSqlPunctuator } }
        return when (node.type) {
            PlSqlGrammar.IN_EXPRESSION -> {
                val list = values(children.indexOfFirst { it.type == PlSqlKeyword.IN } + 1)
                val subquery = list.singleOrNull()?.type == DmlGrammar.SELECT_EXPRESSION
                Shape(if (subquery) PredicateOperator.IN_SUBQUERY else PredicateOperator.IN_LIST, not, listOf(listOf(children.first()), list))
            }
            ConditionsLike -> {
                val like = children.indexOfFirst { it.type != PlSqlKeyword.NOT && it.type is PlSqlKeyword }
                Shape(PredicateOperator.LIKE, not, listOf(listOf(children.first()), listOfNotNull(children.getOrNull(like + 1))))
            }
            ConditionsBooleanTest -> Shape(PredicateOperator.IS_NULL, not, listOf(listOf(children.first()), emptyList()))
            else -> {
                val operator = node.getFirstChildOrNull(ConditionsOperator)
                val between = children.indexOfFirst { it.type == PlSqlKeyword.BETWEEN }
                when {
                    operator != null -> relational(node, operator, values)
                    between > 0 -> Shape(PredicateOperator.BETWEEN, not, listOf(children.subList(0, between).filter { it.type != PlSqlKeyword.NOT }, values(between + 1)))
                    else -> {
                        val operands = values(0)
                        Shape(PredicateOperator.OTHER, not, listOf(operands.take(1), operands.drop(1)))
                    }
                }
            }
        }
    }

    /** A comparison by a relational [operator]: `= ANY` is `IN`, `<> ALL` is `NOT IN`; another quantified operator compares with each value. */
    private fun relational(node: AstNode, operator: AstNode, values: (Int) -> List<AstNode>): Shape {
        val index = node.children.indexOf(operator)
        val right = values(index + 1)
        val quantifier = quantifier(node)?.type
        val equals = operator.firstChild.type == PlSqlGrammar.EQUALS_OPERATOR
        val notIn = quantifier == PlSqlKeyword.ALL && operator.firstChild.type == PlSqlGrammar.NOTEQUALS_OPERATOR
        val op = when {
            notIn || equals && quantifier != null && quantifier != PlSqlKeyword.ALL ->
                if (right.any { containsSelect(it) }) PredicateOperator.IN_SUBQUERY else PredicateOperator.IN_LIST
            equals -> PredicateOperator.EQUAL
            else -> PredicateOperator.COMPARISON
        }
        return Shape(op, notIn, listOf(node.children.subList(0, index), right))
    }

    private class Side {
        val reads = ArrayList<Pair<AstNode, ColumnRead>>()
        val parts = EnumSet.noneOf(ComparedWith::class.java)
        val keys = EnumMap<ComparedWith, MutableSet<String>>(ComparedWith::class.java)
        var function = false
    }

    private fun comparison(statement: Statement, block: Int, clause: PredicateClause, node: AstNode, underOr: Boolean, negated: Boolean) {
        val shape = shape(node)
        val sides = shape.sides.map { side -> Side().also { summary -> side.forEach { visit(statement, it, summary) } } }
        for ((index, side) in sides.withIndex()) {
            for ((name, read) in side.reads) {
                val other = Side()
                val sameColumn = sides.filterIndexed { i, _ -> i != index }.fold(false) { same, summary -> otherSide(summary, read, other) || same }
                val with = other.parts.firstOrNull() ?: ComparedWith.NONE
                val optional = sameColumn && (ComparedWith.VARIABLE in other.parts || ComparedWith.CURSOR_PARAMETER in other.parts || ComparedWith.UNKNOWN in other.parts)
                state.predicates += PredicateFact(block, clause, read.occurrence, statement.targetOccurrences[read.reference], shape.operator,
                    shape.negated != negated, with, other.keys[with]?.singleOrNull(), underOr, functionsAround(name, node), other.function, optional)
            }
        }
    }

    /**
     * Adds [summary], an operand on the other side of [read], to [other]: its column reads are the same row's when they
     * read [read]'s table reference, else another table's. Returns whether it reads [read]'s very column.
     */
    private fun otherSide(summary: Side, read: ColumnRead, other: Side): Boolean {
        val column = state.occurrences[read.occurrence].entityKey
        other.parts += summary.parts
        summary.keys.forEach { (kind, set) -> other.keys.getOrPut(kind) { HashSet() } += set }
        other.function = other.function || summary.function
        var sameColumn = false
        for ((_, otherRead) in summary.reads) {
            val otherColumn = state.occurrences[otherRead.occurrence].entityKey
            if (otherRead.reference === read.reference) {
                other.parts += ComparedWith.SAME_ROW
                sameColumn = sameColumn || otherColumn != null && otherColumn == column
            } else {
                otherColumn?.let { other.add(ComparedWith.COLUMN, it) } ?: run { other.parts += ComparedWith.COLUMN }
            }
        }
        return sameColumn
    }

    /** What one operand holds: its column reads, and the kinds of its other parts; a subquery is a part, not looked into. */
    private fun visit(statement: Statement, node: AstNode, side: Side) {
        if (node.type == DmlGrammar.SELECT_EXPRESSION) {
            side.parts += ComparedWith.SUBQUERY
            return
        }
        statement.readsAt[node]?.let { reads ->
            reads.forEach { side.reads += node to it }
            return
        }
        when (node.type) {
            PlSqlGrammar.METHOD_CALL -> {
                side.function = true
                val callee = node.firstChild
                val reads = statement.readsAt[callee]
                if (reads != null) reads.forEach { side.reads += callee to it } else call(callee, side)
                node.children.drop(1).forEach { visit(statement, it, side) }
                return
            }
            PlSqlGrammar.VARIABLE_NAME, PlSqlGrammar.MEMBER_EXPRESSION -> {
                name(node, side)
                return
            }
            PlSqlGrammar.LITERAL, PlSqlGrammar.NULL_LITERAL -> {
                side.parts += ComparedWith.LITERAL
                return
            }
        }
        node.children.forEach { visit(statement, it, side) }
    }

    private fun call(callee: AstNode, side: Side) {
        val key = occurrenceAt(callee)?.takeIf { Role.CALL in it.roles }?.entityKey
        if (key == null) side.parts += ComparedWith.EXPRESSION else side.add(ComparedWith.FUNCTION, key)
    }

    private fun name(node: AstNode, side: Side) {
        val occurrence = occurrenceAt(node)
        val key = occurrence?.entityKey
        when {
            key != null -> entityName(key, occurrence, side)
            node.tokens.size == 1 && normalizeIdentifier(node.tokens.first().originalValue) in SQL_PSEUDOCOLUMNS -> side.parts += ComparedWith.EXPRESSION
            node.getFirstDescendantOrNull(PlSqlGrammar.HOST_AND_INDICATOR_VARIABLE) != null -> side.parts += ComparedWith.VARIABLE
            else -> side.parts += boundName(node, occurrence)
        }
    }

    private fun entityName(key: String, occurrence: OccurrenceFact, side: Side) {
        val kind = kindOf(key)
        when {
            Role.CALL in occurrence.roles -> side.add(ComparedWith.FUNCTION, key)
            kind in CONSTANTS -> side.add(ComparedWith.CONSTANT, key)
            kind == EntityKind.SEQUENCE -> side.parts += ComparedWith.EXPRESSION
            else -> side.add(ComparedWith.VARIABLE, key)
        }
    }

    /** A name with no entity: a declaration zpa binds it to (a cursor's parameter, a local), a built-in, or not known. */
    private fun boundName(node: AstNode, occurrence: OccurrenceFact?): ComparedWith {
        val declaration = when (val binding = nameBinding(node)) {
            is NameBinding.Local -> binding.declaration
            is NameBinding.ColumnOrLocal -> binding.declaration
            else -> null
        }
        return when {
            declaration != null && declaration.fileId == null && (declaration.line to declaration.column) in cursorParameters -> ComparedWith.CURSOR_PARAMETER
            declaration != null -> ComparedWith.VARIABLE
            occurrence != null && occurrence.status == Status.UNRESOLVED && occurrence.reason == ORACLE_BUILT_IN -> ComparedWith.EXPRESSION
            else -> ComparedWith.UNKNOWN
        }
    }

    private fun Side.add(kind: ComparedWith, key: String) {
        parts += kind
        keys.getOrPut(kind) { HashSet() } += key
    }

    private fun occurrenceAt(node: AstNode): OccurrenceFact? =
        state.occurrencesAt(spanOf(node)).firstOrNull() ?: node.children.firstOrNull()?.let { state.occurrencesAt(spanOf(it)).firstOrNull() }

    /** The functions the column read at [name] is an argument of, inside the comparison [top], outer first. */
    private fun functionsAround(name: AstNode, top: AstNode): List<String> {
        val result = ArrayList<String>()
        var child = name
        var parent = name.parentOrNull
        while (parent != null && parent !== top) {
            if (parent.type == PlSqlGrammar.METHOD_CALL && child !== parent.firstChild) result += normalizeIdentifier(writtenText(parent.firstChild))
            child = parent
            parent = parent.parentOrNull
        }
        return result.asReversed()
    }

    private fun kindOf(key: String): EntityKind? {
        declaredKind(key)?.let { return it }
        while (kindsSeen < state.entities.size) {
            val entity = state.entities[kindsSeen++]
            fileKinds.putIfAbsent(entity.key, entity.kind)
        }
        return fileKinds[key]
    }

    // ---- the file's cursors ---------------------------------------------------------------------------------------

    /** The cursors and cursor parameters of the tree [node] is in, read once per tree. */
    private fun prepare(node: AstNode) {
        var top = node
        while (true) top = top.parentOrNull ?: break
        if (top === tree) return
        tree = top
        cursorParameters = top.getDescendants(PlSqlGrammar.CURSOR_PARAMETER_DECLARATION).mapNotNullTo(HashSet()) { declaration ->
            declaration.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME)?.token?.let { it.line to it.column }
        }
        cursors = cursorRows(top)
    }

    /**
     * How the code of the tree reads each cursor declared in it, by the position of its name: a package cursor fetched
     * in a routine that does not open it is [BlockRows.CURSOR_ELSEWHERE]; a `FOR` loop over it, or a `FETCH` in a loop
     * that does not open it again, [BlockRows.CURSOR_LOOP]; a `BULK COLLECT` fetch, or several fetches,
     * [BlockRows.MANY]; one fetch per `OPEN` [BlockRows.CURSOR_ONCE]. zpa's cursor binding ties each `FETCH` and loop to the
     * declaration, whichever routine of the file holds them; a cursor no code of the file reads is not here.
     */
    private fun cursorRows(top: AstNode): Map<Pair<Int, Int>, BlockRows> {
        val fetches = HashMap<Pair<Int, Int>, MutableList<AstNode>>()
        for (fetch in top.getDescendants(PlSqlGrammar.FETCH_STATEMENT)) {
            val name = fetch.getFirstChildOrNull(PlSqlGrammar.MEMBER_EXPRESSION, PlSqlGrammar.VARIABLE_NAME) ?: continue
            declarationOf(name)?.let { fetches.getOrPut(it) { ArrayList() } += fetch }
        }
        val opens = HashMap<Pair<Int, Int>, MutableList<AstNode>>()
        for (open in top.getDescendants(PlSqlGrammar.OPEN_STATEMENT)) {
            val name = open.getFirstChildOrNull(PlSqlGrammar.MEMBER_EXPRESSION, PlSqlGrammar.VARIABLE_NAME) ?: continue
            declarationOf(name)?.let { opens.getOrPut(it) { ArrayList() } += open }
        }
        val packageLevel = packageCursors(top)
        val loops = top.getDescendants(PlSqlGrammar.FOR_STATEMENT).flatMapTo(HashSet()) { loopedCursors(it) }
        val result = HashMap<Pair<Int, Int>, BlockRows>()
        for (cursor in fetches.keys + loops) {
            val reads = fetches[cursor].orEmpty()
            val opened = opens[cursor].orEmpty()
            result[cursor] = when {
                // A package cursor stays open between calls: a routine that fetches it without opening it reads as its callers call it.
                cursor in packageLevel && reads.any { fetch -> routineOf(fetch).let { routine -> opened.none { isInside(it, routine) } } } -> BlockRows.CURSOR_ELSEWHERE
                cursor in loops || reads.any { readsSeveral(it, opened) } -> BlockRows.CURSOR_LOOP
                reads.size > 1 || reads.any { it.getFirstChildOrNull(DmlGrammar.INTO_CLAUSE)?.hasDirectChildren(PlSqlKeyword.BULK) == true } -> BlockRows.MANY
                else -> BlockRows.CURSOR_ONCE
            }
        }
        return result
    }

    /** A `FETCH` reads several rows of one `OPEN` when a loop around it does not also hold an `OPEN` of the cursor. */
    private fun readsSeveral(fetch: AstNode, opens: List<AstNode>): Boolean {
        var loop = fetch.getFirstAncestorOrNull(*LOOPS)
        while (loop != null) {
            val around = loop
            if (opens.none { isInside(it, around) }) return true
            loop = loop.getFirstAncestorOrNull(*LOOPS)
        }
        return false
    }

    /** The routine around [node], else the unit (a package body's initialization, an anonymous block). */
    private fun routineOf(node: AstNode): AstNode {
        node.getFirstAncestorOrNull(*ROUTINES)?.let { return it }
        var top = node
        while (true) top = top.parentOrNull ?: return top
    }

    /** The cursors declared at a package's level, in its specification or in its body outside any routine, by the position of their name. */
    private fun packageCursors(top: AstNode): Set<Pair<Int, Int>> = top.getDescendants(PlSqlGrammar.CURSOR_DECLARATION)
        .filter { it.getFirstAncestorOrNull(*ROUTINES) == null && it.getFirstAncestorOrNull(PlSqlGrammar.CREATE_PACKAGE, PlSqlGrammar.CREATE_PACKAGE_BODY) != null }
        .mapNotNullTo(HashSet()) { declaration -> declaration.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME)?.token?.let { it.line to it.column } }

    /** The cursors a `FOR` loop's iterator names, outside the queries it may hold. */
    private fun loopedCursors(loop: AstNode): List<Pair<Int, Int>> = loop.children.takeWhile { it.type != PlSqlKeyword.LOOP }
        .flatMap { it.getDescendants(PlSqlGrammar.VARIABLE_NAME, PlSqlGrammar.MEMBER_EXPRESSION) }
        .filter { it.getFirstAncestorOrNull(DmlGrammar.SELECT_EXPRESSION) == null }
        .mapNotNull { declarationOf(it) }

    private fun declarationOf(name: AstNode): Pair<Int, Int>? =
        (cursorBinding(name) as? CursorBinding.Local)?.declaration?.takeIf { it.fileId == null }?.let { it.line to it.column }


    // ---- tree helpers ---------------------------------------------------------------------------------------------

    private fun quantifier(comparison: AstNode): AstNode? =
        comparison.getFirstChildOrNull(ConditionsOperator)?.children?.firstOrNull { it.type == PlSqlKeyword.ANY || it.type == PlSqlKeyword.SOME || it.type == PlSqlKeyword.ALL }

    private fun containsSelect(node: AstNode) = node.type == DmlGrammar.SELECT_EXPRESSION || node.getFirstDescendantOrNull(DmlGrammar.SELECT_EXPRESSION) != null

    /** The descendants of [node] that [test] accepts, not looking into its subqueries. */
    private fun ownDescendants(node: AstNode, test: (AstNode) -> Boolean): List<AstNode> {
        val result = ArrayList<AstNode>()
        fun walk(current: AstNode) {
            for (child in current.children) {
                if (child.type == DmlGrammar.SELECT_EXPRESSION) continue
                if (test(child)) result += child
                walk(child)
            }
        }
        walk(node)
        return result
    }

    private fun isInside(node: AstNode, ancestor: AstNode): Boolean {
        var current: AstNode? = node
        while (current != null) {
            if (current === ancestor) return true
            current = current.parentOrNull
        }
        return false
    }

    private companion object {
        val ConditionsOperator = ConditionsGrammar.RELATIONAL_OPERATOR
        val ConditionsLike = ConditionsGrammar.LIKE_CONDITION
        val ConditionsBooleanTest = ConditionsGrammar.BOOLEAN_TEST_CONDITION
        const val ORACLE_BUILT_IN = "ORACLE_BUILT_IN"

        /** What holds an inline view: a `FROM` or `USING` source, the target of DML on a query. */
        val INLINE_HOLDERS = setOf(DmlGrammar.DML_TABLE_EXPRESSION_CLAUSE, DmlGrammar.DML_SUBQUERY_TARGET, DmlGrammar.TABLE_REFERENCE)

        /** The SQL clauses whose expressions take a subquery as one value. */
        val VALUE_HOLDERS = setOf(
            DmlGrammar.SELECT_COLUMN, DmlGrammar.UPDATE_COLUMN, DmlGrammar.VALUES_CLAUSE, DmlGrammar.WHERE_CLAUSE, DmlGrammar.HAVING_CLAUSE,
            DmlGrammar.ON_OR_USING_EXPRESSION, DmlGrammar.ORDER_BY_ITEM, DmlGrammar.GROUP_BY_CLAUSE
        )

        val LOOPS = arrayOf(PlSqlGrammar.LOOP_STATEMENT, PlSqlGrammar.FOR_STATEMENT, PlSqlGrammar.WHILE_STATEMENT)
        val ROUTINES = arrayOf(PlSqlGrammar.PROCEDURE_DECLARATION, PlSqlGrammar.FUNCTION_DECLARATION, PlSqlGrammar.CREATE_PROCEDURE, PlSqlGrammar.CREATE_FUNCTION)

        /** The `ROWNUM` comparisons that keep one row, with the literal each needs. */
        val ONE_ROW_LIMITS = mapOf(PlSqlGrammar.EQUALS_OPERATOR to "1", PlSqlGrammar.LESSTHANOREQUALS_OPERATOR to "1", PlSqlGrammar.LESSTHAN_OPERATOR to "2")

        val AGGREGATES = setOf(
            "COUNT", "SUM", "MIN", "MAX", "AVG", "LISTAGG", "STDDEV", "VARIANCE", "MEDIAN", "COLLECT", "XMLAGG", "JSON_ARRAYAGG",
            "JSON_OBJECTAGG", "STRING_AGG", "ANY_VALUE", "BIT_AND_AGG", "BIT_OR_AGG", "BIT_XOR_AGG", "CORR", "COVAR_POP", "COVAR_SAMP",
            "STDDEV_POP", "STDDEV_SAMP", "VAR_POP", "VAR_SAMP"
        )

        /** What a column compared by equality takes one value from, for the whole query. */
        val FIXING = setOf(
            ComparedWith.VARIABLE, ComparedWith.CURSOR_PARAMETER, ComparedWith.LITERAL, ComparedWith.CONSTANT, ComparedWith.SUBQUERY,
            ComparedWith.FUNCTION, ComparedWith.EXPRESSION
        )

        val CONSTANTS = setOf(EntityKind.LOCAL_CONSTANT, EntityKind.PACKAGE_CONSTANT)

        /** Names of SQL that are no column nor PL/SQL value: what they give is an expression. */
        val SQL_PSEUDOCOLUMNS = setOf("ROWNUM", "LEVEL", "SYSDATE", "SYSTIMESTAMP", "USER", "UID", "CURRENT_DATE", "CURRENT_TIMESTAMP", "LOCALTIMESTAMP", "ROWID")
    }
}
