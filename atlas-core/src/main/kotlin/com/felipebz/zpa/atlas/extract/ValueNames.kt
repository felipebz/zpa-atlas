//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlPunctuator
import com.felipebz.zpa.atlas.model.*

/**
 * What the `NAME` values written to columns or passed to calls name ([ValueName]), once the file is walked: the entity
 * the code reads at the name (a variable, constant, parameter, column, Forms item or global), and for a record's field
 * the field and, when the code names the record (a cursor `FOR` loop record, a variable, a parameter), the record as
 * [IntoTargets.record] finds it for `target := r.f`. A name with no read entity and no record keeps no [ValueName].
 * A record written whole (a `FIELD` value) keeps the entity read at its name and the record ([IntoTargets.wholeRecord]),
 * with the position of each column it fills. An expression with the shape of a collection's element (`l(i)`) or of the
 * field right after one (`l(i).f`) whose collection the code reads at the name's last segment (not a function or a
 * method it calls) is a `NAME` too: the collection, and that field.
 */
internal class ValueNames(private val state: FileState, private val targets: IntoTargets) {
    fun resolve(shapes: TypeShapes) {
        if (state.elementValues.isEmpty() && state.occurrences.none { occurrence -> occurrence.arguments.any { it.valueKind == ValueKind.NAME } ||
                occurrence.writtenValues.any { it.valueKind in NAMED } }) return
        val withEntity = state.occurrences.filter { it.entityKey != null }
        val bySpan = withEntity.groupBy { it.span }
        val reads = withEntity.filter { Role.READ in it.roles }.groupBy { it.span }
        fun name(span: SourceSpan, kind: ValueKind, value: String?): ValueName? =
            if (kind == ValueKind.NAME) name(span, value.orEmpty(), bySpan, reads, shapes) else null
        // The records written whole, once per record: each of its columns gives it at its own position.
        val records = HashMap<SourceSpan, ValueName>()
        fun written(value: WrittenValueFact): WrittenValueFact = when (value.valueKind) {
            ValueKind.FIELD -> value.copy(name = records.getOrPut(value.span) { record(value.span, bySpan, reads, shapes) }.copy(position = value.name?.position))
            ValueKind.EXPRESSION -> element(value.span, bySpan, reads, shapes)?.let { (text, name) -> value.copy(valueKind = ValueKind.NAME, value = text, name = name) } ?: value
            else -> value.copy(name = name(value.span, value.valueKind, value.value))
        }
        fun argument(argument: CallArgumentFact): CallArgumentFact = when (argument.valueKind) {
            ValueKind.EXPRESSION -> element(argument.span, bySpan, reads, shapes)?.let { (text, name) -> argument.copy(valueKind = ValueKind.NAME, value = text, name = name) } ?: argument
            else -> argument.copy(name = name(argument.span, argument.valueKind, argument.value))
        }
        for ((index, occurrence) in state.occurrences.withIndex()) {
            if (occurrence.arguments.none { it.valueKind == ValueKind.NAME || it.span in state.elementValues } &&
                occurrence.writtenValues.none { it.valueKind in NAMED || it.span in state.elementValues }) continue
            state.occurrences[index] = occurrence.copy(
                arguments = occurrence.arguments.map(::argument),
                writtenValues = occurrence.writtenValues.map(::written)
            )
        }
    }

    /** The record written whole at [span]: the entity read there, and the record as a target; neither in a dynamic text. */
    private fun record(
        span: SourceSpan, bySpan: Map<SourceSpan, List<OccurrenceFact>>, reads: Map<SourceSpan, List<OccurrenceFact>>, shapes: TypeShapes
    ): ValueName {
        val node = state.valueNames[span] ?: return ValueName(null, null, null)
        val name = if (node.type == PlSqlGrammar.METHOD_CALL) node.firstChild else node
        return ValueName(reads[spanOf(name)]?.firstOrNull()?.entityKey, null, targets.wholeRecord(node, bySpan, shapes))
    }

    private fun name(
        span: SourceSpan, value: String, bySpan: Map<SourceSpan, List<OccurrenceFact>>, reads: Map<SourceSpan, List<OccurrenceFact>>, shapes: TypeShapes
    ): ValueName? {
        val node = state.valueNames[span]
        val entity = reads[node?.let { spanOf(it) } ?: span]?.firstOrNull()?.entityKey
        // A record the code names: one with an entity is the entity read there (not the sequence of `seq.nextval`).
        val row = node?.takeIf { it.type == PlSqlGrammar.MEMBER_EXPRESSION }?.let { targets.record(it, bySpan, shapes) }
            ?.takeIf { it.entityKey == null || it.entityKey == entity }
        val segments = value.split('.')
        val field = when {
            entity != null -> fieldAfter(entity, segments)
            row != null -> segments.last()
            else -> null
        }
        if (entity == null && row == null) return null
        return ValueName(entity, field, row)
    }

    /**
     * The element or element's field at [span] ([FileState.elementValues]) as a `NAME`: its text, the collection the code
     * reads at its name, the field written after the element and the element as a record. The collection is the entity
     * read at the name's last segment before the parentheses (`VET` in `pk.vet(i)`, the record field `TAB` in
     * `r.tab(2)`); null when the code reads no entity of that name there: a function's or a method's call (`f(x)`,
     * `o.get(1)`, `v.next(i)`), or a name the index does not bind.
     */
    private fun element(
        span: SourceSpan, bySpan: Map<SourceSpan, List<OccurrenceFact>>, reads: Map<SourceSpan, List<OccurrenceFact>>, shapes: TypeShapes
    ): Pair<String, ValueName>? {
        val node = state.elementValues[span] ?: return null
        val call = if (node.type == PlSqlGrammar.METHOD_CALL) node else node.firstChild
        val name = call.firstChild
        val last = if (name.type == PlSqlGrammar.MEMBER_EXPRESSION) name.lastChild else name
        val own = normalizeIdentifier(last.tokenOriginalValue)
        val entity = (reads[spanOf(last)].orEmpty() + reads[spanOf(name)].orEmpty()).firstNotNullOfOrNull { read ->
            read.entityKey?.takeIf { it.substringAfterLast('.').substringBefore('@').substringBefore('#') == own }
        } ?: return null
        val fields = if (node.type == PlSqlGrammar.METHOD_CALL) emptyList()
            else node.children.drop(1).filter { it.type != PlSqlPunctuator.DOT }.map { normalizeIdentifier(it.tokenOriginalValue) }
        val row = targets.target(call, bySpan, shapes).takeIf { it.entityKey == entity && fields.isNotEmpty() }
        return ExpressionValues.text(node) to ValueName(entity, fields.joinToString(".").ifEmpty { null }, row)
    }

    private companion object {
        val NAMED = setOf(ValueKind.NAME, ValueKind.FIELD)
    }

    /** The segments of [segments] after the one the entity [key] is named by, joined; null when none follow. */
    private fun fieldAfter(key: String, segments: List<String>): String? {
        val own = key.substringAfterLast('.').substringBefore('@').substringBefore('#')
        val at = segments.indexOfLast { it == own }
        return if (at < 0 || at == segments.lastIndex) null else segments.drop(at + 1).joinToString(".")
    }
}
