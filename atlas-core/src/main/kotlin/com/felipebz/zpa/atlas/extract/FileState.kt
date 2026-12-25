//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.flr.api.AstNodeType
import com.felipebz.zpa.api.AggregateSqlFunctionsGrammar
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.SingleRowSqlFunctionsGrammar
import com.felipebz.zpa.api.dynamicsql.DynamicSqlText
import com.felipebz.zpa.api.project.ProjectParameterMode
import com.felipebz.zpa.atlas.model.*
import java.util.*

/**
 * The facts of one file in the order they are found (the writer numbers them by position), and the counters of what is
 * counted rather than indexed. Every collaborator of [FileExtractor] adds to the same lists.
 */
internal class FileState(strings: FactStrings = FactStrings()) {
    /**
     * A list that keeps what is added with the run's instances of its strings. It holds nothing of the state around it:
     * the file's facts keep the list until the index is written, long after the file's tree and state are gone.
     */
    private class Interned(private val strings: FactStrings) : ArrayList<OccurrenceFact>() {
        override fun add(element: OccurrenceFact): Boolean = super.add(strings.occurrence(element))

        override fun set(index: Int, element: OccurrenceFact): OccurrenceFact = super.set(index, strings.occurrence(element))
    }

    val units = ArrayList<UnitFact>()
    val partialUnits = ArrayList<Boolean>()
    val statements = ArrayList<StatementFact>()
    val queryBlocks = ArrayList<QueryBlockFact>()
    val predicates = ArrayList<PredicateFact>()

    /**
     * Added to at the end, replaced in place with the same statement and span, or cut back from the end through
     * [removeOccurrencesFrom], never otherwise: [occurrencesOf] and [occurrencesAt] find them by position. What is added
     * holds the run's instances of its strings ([FactStrings]).
     */
    val occurrences: ArrayList<OccurrenceFact> = Interned(strings)

    /** The positions in [occurrences] of each statement's occurrences and of each span's, for those [indexed]. */
    private val byStatement = HashMap<Int, MutableList<Int>>()
    private val bySpan = HashMap<SourceSpan, MutableList<Int>>()
    private var indexed = 0

    /** The occurrences of the statement [statementId] so far, in the order they were added. */
    fun occurrencesOf(statementId: Int): List<OccurrenceFact> = catchUp().let { byStatement[statementId]?.map { occurrences[it] }.orEmpty() }

    /** The occurrences at [span] so far, in the order they were added. */
    fun occurrencesAt(span: SourceSpan): List<OccurrenceFact> = catchUp().let { bySpan[span]?.map { occurrences[it] }.orEmpty() }

    /** Removes the occurrences from position [from] on, the last ones added, from the list and from its lookups. */
    fun removeOccurrencesFrom(from: Int) {
        // Each lookup's positions grow: those removed are the last of their lists.
        for (position in indexed - 1 downTo from) {
            val occurrence = occurrences[position]
            occurrence.statementLocalId?.let { drop(byStatement, it) }
            drop(bySpan, occurrence.span)
        }
        indexed = minOf(indexed, from)
        if (from < occurrences.size) occurrences.subList(from, occurrences.size).clear()
    }

    private fun <K> drop(lookup: HashMap<K, MutableList<Int>>, key: K) {
        val positions = lookup.getValue(key)
        positions.removeAt(positions.lastIndex)
        if (positions.isEmpty()) lookup.remove(key)
    }

    private fun catchUp() {
        while (indexed < occurrences.size) {
            val occurrence = occurrences[indexed]
            occurrence.statementLocalId?.let { byStatement.getOrPut(it) { ArrayList(4) } += indexed }
            bySpan.getOrPut(occurrence.span) { ArrayList(1) } += indexed
            indexed++
        }
    }
    val entities = ArrayList<EntityFact>()
    val relations = ArrayList<RelationFact>()
    val coverage = ArrayList<CoverageFact>()
    val triggerEvents = ArrayList<TriggerEventFact>()
    /** The datatypes the columns of the file's `CREATE TABLE` statements write, by column key ([DdlTargets]). */
    val columnTypes = ArrayList<DeclaredTextFact>()
    var recoveredRegions = 0

    /** Datatype names captured by a local declaration: counted, not indexed (locals are not entities). */
    var localTypeReferences = 0

    /**
     * Names in SQL, of the code or of its dynamic texts, that may be a column of a source with unknown columns or a name
     * a declaration may take: counted, not indexed.
     */
    var undecidedSqlNames = 0

    /**
     * Names of a dynamic text that a concatenated value zpa could not read may change, or of a text zpa did not
     * analyze: counted, not indexed.
     */
    var undecidedDynamicNames = 0

    /** Column writes with no value, by reason ([WrittenValues]). */
    val unvaluedWrites = sortedMapOf<String, Int>()

    /** Modes of the formals that resolved calls bind their actual expressions to, for the roles of the values passed. */
    val argumentModes = IdentityHashMap<AstNode, ProjectParameterMode>()

    /** The entity each datatype node names (its `TYPE_USE`), null when the use has none: read by [TypeShapes]. */
    val typeTargets = IdentityHashMap<AstNode, String?>()

    /** The written fields after the package variable an anchor's `TYPE_USE` names (`code` of `pkg.g_rec.code%TYPE`): read by [TypeShapes]. */
    val anchorFields = IdentityHashMap<AstNode, List<String>>()

    /**
     * The member of a Forms module's package specification each name of the module's code names (`pks.t_code`,
     * `pks.g_rec.code`, `pks.g_tab` of `pks.g_tab(1)`), by the span of the name ([FormsNames.Member]): its use is the
     * package's, but what the name holds is the member's declaration, which [TypeShapes] and [IntoClauses] follow, and
     * by which [FieldUses] tells the fields zpa binds through the database's package of the same name.
     */
    val formsMembers = HashMap<SourceSpan, FormsNames.Member>()

    /**
     * The uses of members of packages nothing declares ([SegmentValue.NotInProject]), kept apart until the file's facts
     * are assembled: they name no declaration, so no other part of the extraction (an `INTO` target, an argument's
     * value, a comparison) takes them for one.
     */
    val missingMembers = ArrayList<OccurrenceFact>()

    /** The select items of each explicit cursor's query, by the query node ([IntoClauses]). */
    val cursorItems = IdentityHashMap<AstNode, List<QueryItem>>()

    /** What reads a column's value into PL/SQL without being followed, by shape ([IntoClauses]): counted. */
    val placesLeftOut = sortedMapOf<String, Int>()

    /**
     * The name each `NAME` value written to a column or passed to a call is, its parentheses unwrapped, by the value's
     * span, in the code of the file (not in a dynamic text): what it names is asked once the file is walked ([ValueNames]).
     */
    val valueNames = HashMap<SourceSpan, AstNode>()

    /**
     * The expressions with the shape of a collection's element or a field of one, by span, in the code of the file:
     * [ValueNames] makes a `NAME` of each whose collection the code reads.
     */
    val elementValues = HashMap<SourceSpan, AstNode>()

    /** The other expressions written to columns, by span, in the code of the file: [IntoClauses.writtenReads] reads their value functions. */
    val writtenExpressions = HashMap<SourceSpan, AstNode>()

    /** Notes the name [expression] is when its [value] is a `NAME`, or may be an element's, in the code of the file. */
    fun nameValue(expression: AstNode, value: ExpressionValue, context: Context) {
        if (context.dynamic != null) return
        if (value.kind == ValueKind.NAME) valueNames[spanOf(expression)] = ExpressionValues.nameNode(expression)
        else if (value.kind == ValueKind.EXPRESSION) ExpressionValues.elementNode(expression)?.let { elementValues[spanOf(expression)] = it }
    }

    fun leftOut(shape: String, count: Int = 1) {
        if (count > 0) placesLeftOut.merge(shape, count, Int::plus)
    }

    fun addUnit(unit: UnitFact, partial: Boolean): Int {
        units += unit
        partialUnits += partial
        return units.size - 1
    }

    /** Removes the entities and relations added since the marks (up to [entityEnd] and [relationEnd]). */
    fun rollBack(entityMark: Int, relationMark: Int, entityEnd: Int = entities.size, relationEnd: Int = relations.size) {
        entities.subList(entityMark, entityEnd).clear()
        relations.subList(relationMark, relationEnd).clear()
    }
}

internal fun status(normal: Status, partial: Boolean) = if (partial) Status.PARTIAL_SOURCE else normal

internal fun names(unitName: AstNode?): List<String> =
    unitName?.getChildren(PlSqlGrammar.IDENTIFIER_NAME)?.map { normalizeIdentifier(it.tokenOriginalValue) }.orEmpty()

/**
 * A DML trigger seen from its body: the correlation names, the relation they read and write ([target], null for a
 * nested-table trigger), and the `WHEN` expression, where correlation names are written without a colon.
 */
internal class TriggerScope(val key: String, val newNames: Set<String>, val oldNames: Set<String>, val target: ResolvedRelation?, val whenExpression: AstNode?)

internal class Context(
    val unitIndex: Int,
    val partial: Boolean,
    val schema: String?,
    val container: String?,
    val trigger: TriggerScope?,
    /** The package spec or body around the code, as written in its CREATE; null elsewhere. */
    val enclosingPackage: List<String>? = null,
    /** Variables, cursors and types declared at the level of the package body around the code. */
    val bodyNames: Set<String> = emptySet(),
    /** In a type body, the key of its type (`db:S.T`); null elsewhere. */
    val objectType: String? = null,
    /** The SQL text of a dynamic statement being walked; null in the code of the file. */
    val dynamic: DynamicSqlText? = null
) {
    /** The origin of the occurrences found here: in a dynamic text, `DYNAMIC_LITERAL`. */
    val origin: Origin get() = if (dynamic == null) Origin.STATIC else Origin.DYNAMIC_LITERAL

    fun inside(container: String) = Context(unitIndex, partial, schema, container, trigger, enclosingPackage, bodyNames, objectType, dynamic)

    /**
     * The walk of a dynamic [text] run by this code: same unit, container and schema, and nothing of the code around it
     * (its declarations, its package, the body's private names, its object type, its trigger): Oracle compiles the text on its
     * own, and `:new` / `:old` in it are bind variables.
     */
    fun dynamicText(text: DynamicSqlText) = Context(unitIndex, partial, schema, container, null, dynamic = text)

    /** Whether [node] is or contains a placeholder of the dynamic text: never a name. */
    fun hasHoles(node: AstNode): Boolean = dynamic != null && dynamic.holesIn(node).isNotEmpty()
}

internal val PSEUDOCOLUMNS = setOf("NEXTVAL", "CURRVAL")

/** Names static SQL captures itself: never a column of a source, never a PL/SQL name. */
internal val SQL_PSEUDOCOLUMNS = setOf(
    "ROWNUM", "ROWID", "LEVEL", "CONNECT_BY_ISLEAF", "CONNECT_BY_ISCYCLE", "ORA_ROWSCN", "COLUMN_VALUE", "OBJECT_VALUE", "OBJECT_ID"
)

internal val COLUMN_READ = setOf(Role.READ)

/** Built-in SQL functions the grammar parses as their own expression, named by a synonym in the dictionary. */
internal val KEYWORD_FUNCTIONS = arrayOf<AstNodeType>(
    AggregateSqlFunctionsGrammar.XMLAGG_EXPRESSION, SingleRowSqlFunctionsGrammar.XMLSEQUENCE_EXPRESSION,
    // `json(x)` with one argument: a constructor of a user type `JSON` (PL/JSON) below version 21.
    SingleRowSqlFunctionsGrammar.JSON_CONSTRUCTOR
)

internal fun FileState.valueOccurrence(span: SourceSpan, written: String, context: Context, statementId: Int?, status: Status, entityKey: String?,
                                       reason: String?, candidates: List<String>, roles: Set<Role>) {
    occurrences += OccurrenceFact(context.unitIndex, context.container, statementId, span, written, entityKey,
        roles, status(status, context.partial), context.origin, reason, candidates)
}

/** A function called without parentheses: a `CALL` occurrence without actuals. */
internal fun FileState.callOccurrence(name: AstNode, context: Context, statementId: Int?, outcome: CallOutcome.Call) {
    occurrences += OccurrenceFact(context.unitIndex, context.container, statementId, spanOf(name), writtenText(name), outcome.entityKey,
        setOf(Role.CALL), status(outcome.status, context.partial), context.origin, outcome.reason, outcome.candidateKeys)
}
