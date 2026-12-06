//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlKeyword
import com.felipebz.zpa.api.project.*
import com.felipebz.zpa.api.semantics.CallBinding
import com.felipebz.zpa.api.semantics.LocalCallStatus
import com.felipebz.zpa.api.semantics.ScalarFamily
import com.felipebz.zpa.api.semantics.ValueCategory
import com.felipebz.zpa.atlas.model.Reason
import com.felipebz.zpa.atlas.model.Status
import com.felipebz.zpa.atlas.model.ValueKind
import com.felipebz.zpa.api.project.ProjectMethodCallResolution.Status as MethodStatus

internal class NestedCalls(private val bound: BoundNames, private val typeMembers: ObjectTypeMembers, private val catalog: DeclarationCatalog) {
    fun method(resolution: ProjectMethodCallResolution, explicitObjectReceiver: Boolean = false): CallOutcome.Call {
        fun key(candidate: ProjectMethodCallResolution.Candidate): String? {
            val method = candidate.type.methods[candidate.method.ordinal]
            val range = method.sourceRange
            return typeMembers.methodAt(candidate.type.fileId, catalog.keyOf(method.declaringType), range.startLine, range.startColumn)
        }

        return when (resolution.status) {
            MethodStatus.RESOLVED -> key(resolution.selected.get())?.let { CallOutcome.Call(Status.RESOLVED, it, null) }
                ?: CallOutcome.Call(Status.UNVERIFIED, null, Reason.PARTIAL_DECLARATIONS.name)
            MethodStatus.AMBIGUOUS, MethodStatus.SEVERAL_APPLICABLE -> CallOutcome.Call(Status.AMBIGUOUS, null, Reason.AMBIGUOUS.name,
                resolution.candidates.asSequence().filter { it.applicability == ProjectCallCandidate.Applicability.APPLICABLE }
                    .mapNotNull(::key).distinct().toList())
            MethodStatus.UNDECIDED -> CallOutcome.Call(Status.UNVERIFIED, null, Reason.PARTIAL_DECLARATIONS.name)
            MethodStatus.NO_APPLICABLE_CANDIDATE, MethodStatus.NO_COMPATIBLE_CANDIDATE ->
                if (resolution.receiver == ProjectMethodCallResolution.Receiver.TYPE_NAME && explicitObjectReceiver &&
                    resolution.candidates.any { it.method.methodKind != ProjectTypeMethodKind.STATIC }) {
                    CallOutcome.Call(Status.UNVERIFIED, null, null)
                } else {
                    CallOutcome.Call(Status.UNRESOLVED, null, Reason.NO_APPLICABLE_CANDIDATE.name)
                }
            MethodStatus.WRONG_KIND, MethodStatus.STATIC_ON_INSTANCE, MethodStatus.MEMBER_ON_TYPE ->
                CallOutcome.Call(Status.UNRESOLVED, null, Reason.WRONG_KIND.name)
            MethodStatus.INVALID_NOTATION -> CallOutcome.Call(Status.UNRESOLVED, null, Reason.INVALID_NOTATION.name)
        }
    }

    /**
     * The call of a nested subprogram or of a method of the type whose body holds [callee], written as [segments]
     * (`helper`, `self.m`), of [kind], with [arguments] whose values are of the kinds [actuals] gives (null where not known); [evidence] is
     * zpa's binding of a call with parentheses, null for a name without them. First the subprogram zpa binds the call
     * to, then the methods of the type: a plain name its own (a static one only from a static method, a member one only
     * from another), `SELF.m` its own or the nearest supertype's members. Null when none is reached.
     */
    fun call(
        callee: AstNode, segments: List<String>, kind: ProjectCallKind, arguments: List<WrittenArgument>, actuals: () -> List<ActualKind?>, evidence: CallEvidence?,
        context: Context
    ): CallOutcome.Call? {
        if (context.dynamic != null) return null
        bound(callee, evidence, context)?.let { return it }
        val type = context.objectType ?: return null
        val names = segments.map { normalizeIdentifier(it) }
        val fromStatic = isInStaticMethod(callee)
        val levels = when {
            names.size == 1 -> listOf(typeMembers.declared(type, names[0]).filter { it.static == fromStatic })
            names.size == 2 && names[0] == "SELF" && !fromStatic -> typeMembers.reachable(type, names[1]).map { level -> level.filter { !it.static } }
            else -> return null
        }
        return chosen(levels, kind, arguments, actuals)
    }

    /**
     * The call of a static method written with its type, `t.m` or `s.t.m`, from a unit compiling in [context]'s schema:
     * the static methods named so of the type and of its supertypes. Null when none is reached.
     */
    fun staticCall(segments: List<String>, kind: ProjectCallKind, arguments: List<WrittenArgument>, actuals: () -> List<ActualKind?>, context: Context): CallOutcome.Call? {
        if (context.dynamic != null || segments.size !in 2..3) return null
        val names = segments.map { normalizeIdentifier(it) }
        if (names[0] == "SELF") return null
        val type = if (names.size == 3) dbKey(names[0], names[1]) else dbKey(context.schema ?: UNKNOWN_SCHEMA, names[0])
        return chosen(typeMembers.reachable(type, names.last()).map { level -> level.filter { it.static } }, kind, arguments, actuals)
    }

    /**
     * The call of the method [name] on a value whose declared type is the object type [typeKey]: the member methods so
     * named of the type and of its supertypes, chosen as for `SELF.m`. Null when none is reached (a static method is
     * not called on a value).
     */
    fun valueCall(typeKey: String, name: String, kind: ProjectCallKind, arguments: List<WrittenArgument>, actuals: () -> List<ActualKind?>): CallOutcome.Call? =
        chosen(typeMembers.reachable(typeKey, name).map { level -> level.filter { !it.static } }, kind, arguments, actuals)

    private fun bound(callee: AstNode, evidence: CallEvidence?, context: Context): CallOutcome.Call? {
        // A method named without arguments is left to the methods of the type, which tell a static one from a member one.
        if (evidence == null) return bound.subprogramOf(callee, context)?.takeUnless(typeMembers::isMethod)?.let { CallOutcome.Call(Status.RESOLVED, it, null) }
        val binding = evidence.binding as? CallBinding.Local ?: return null
        return when (binding.status) {
            LocalCallStatus.RESOLVED -> evidence.nestedAt(binding.selected!!)?.let { CallOutcome.Call(Status.RESOLVED, it, null) }
            LocalCallStatus.AMBIGUOUS -> binding.candidates.map { evidence.nestedAt(it) ?: return null }.distinct()
                .let { CallOutcome.Call(Status.AMBIGUOUS, null, ProjectCallResolution.Status.AMBIGUOUS.name, it) }
            else -> null
        }
    }

    /**
     * The one method of [levels] (the methods of a type, then of each supertype) a call of [kind] with [arguments]
     * applies to, or the several it may; null for none. Several are narrowed to those whose parameters take each actual
     * of a known kind as it is, and among those to the nearest type's, as Oracle prefers a supertype's method that takes
     * the actuals as they are to a subtype's that needs them converted, and a subtype's to a supertype's otherwise. When
     * an actual of unknown kind is for parameters of different kinds, the types are not told apart.
     */
    private fun chosen(levels: List<List<ObjectTypeMembers.Method>>, kind: ProjectCallKind, arguments: List<WrittenArgument>, actuals: () -> List<ActualKind?>): CallOutcome.Call? {
        val applicable = levels.map { level -> level.filter { !it.constructor && it.function == (kind == ProjectCallKind.FUNCTION) && applies(it, arguments) } }
            .filter { it.isNotEmpty() }
        val all = applicable.flatten()
        if (all.size <= 1) return all.singleOrNull()?.let { CallOutcome.Call(Status.RESOLVED, it.key, null) }
        val kinds = actuals()
        val taking = applicable.map { level -> level.filter { takesActuals(it, arguments, kinds) } }.filter { it.isNotEmpty() }
        val chosen = when {
            taking.isEmpty() -> all
            taking.size == 1 || differsWhereUnknown(taking.flatten(), arguments, kinds) -> taking.flatten().takeIf { it.size == 1 } ?: all
            else -> taking.first().takeIf { it.size == 1 } ?: all
        }
        return chosen.singleOrNull()?.let { CallOutcome.Call(Status.RESOLVED, it.key, null) }
            ?: CallOutcome.Call(Status.AMBIGUOUS, null, ProjectCallResolution.Status.AMBIGUOUS.name, chosen.map { it.key }.distinct())
    }

    /** Whether an actual of [arguments] whose kind [kinds] does not know is for parameters of [methods] of different kinds. */
    private fun differsWhereUnknown(methods: List<ObjectTypeMembers.Method>, arguments: List<WrittenArgument>, kinds: List<ActualKind?>): Boolean =
        arguments.indices.any { index ->
            kinds.getOrNull(index) == null && methods.map { parameterOf(it, arguments, index)?.kind }.distinct().size > 1
        }

    /** The parameter of [method] the actual at [index] of [arguments] is for, by its label or its position. */
    private fun parameterOf(method: ObjectTypeMembers.Method, arguments: List<WrittenArgument>, index: Int): ObjectTypeMembers.Parameter? {
        val label = arguments[index].label?.let { normalizeIdentifier(it) }
        return if (label == null) method.parameters.getOrNull(index) else method.parameters.firstOrNull { it.name == label }
    }

    /** Whether [arguments] fit [method]'s parameters: no more positional ones, labels it has, and each parameter without default given. */
    private fun applies(method: ObjectTypeMembers.Method, arguments: List<WrittenArgument>): Boolean {
        val parameters = method.parameters.map { it.name }
        val positional = arguments.takeWhile { it.label == null }.size
        if (positional > parameters.size) return false
        val labels = arguments.drop(positional).map { normalizeIdentifier(it.label ?: return false) }
        if (labels.any { label -> parameters.indexOf(label) < positional }) return false
        return method.parameters.withIndex().all { (index, parameter) -> index < positional || parameter.name in labels || parameter.hasDefault }
    }

    /**
     * Whether each actual of a known kind of [actuals] is for a parameter of [method] that takes it as it is: a string,
     * number, boolean or date for a parameter written of that kind, a number of a type not told for a parameter of either
     * number kind, a record, collection or object for one of another type.
     */
    private fun takesActuals(method: ObjectTypeMembers.Method, arguments: List<WrittenArgument>, actuals: List<ActualKind?>): Boolean =
        arguments.indices.all { index ->
            val actual = actuals.getOrNull(index) ?: return@all true
            val parameter = parameterOf(method, arguments, index) ?: return@all false
            when (actual) {
                ActualKind.COMPOSITE -> parameter.kind == null
                ActualKind.NUMERIC -> parameter.kind == ActualKind.NUMBER || parameter.kind == ActualKind.BINARY_NUMBER
                else -> parameter.kind == actual
            }
        }

    /** Whether [node] is in a static method of a type body. */
    private fun isInStaticMethod(node: AstNode): Boolean =
        node.getFirstAncestorOrNull(PlSqlGrammar.TYPE_SUBPROGRAM)?.hasDirectChildren(PlSqlKeyword.STATIC) == true
}

/**
 * What an actual or a parameter is, as far as choosing among overloads: a string; a `NUMBER` (a numeric literal, a
 * `NUMBER` or one of its subtypes, an integer type), which Oracle passes to a `NUMBER` parameter before a
 * `BINARY_DOUBLE` one; a `BINARY_FLOAT` or `BINARY_DOUBLE`; a boolean; a date or timestamp; or, for an actual only, a
 * number of a type not told, or a record, collection or object, which a parameter of no such kind takes.
 */
enum class ActualKind {
    STRING, NUMBER, BINARY_NUMBER, NUMERIC, BOOLEAN, DATE, COMPOSITE;

    companion object {
        /** The kind of the actual [expression]: its literal's, else the category of the value it names ([category]). */
        fun of(expression: AstNode, literal: ValueKind, category: (AstNode) -> ValueCategory): ActualKind? = when (literal) {
            ValueKind.STRING -> STRING
            ValueKind.NUMBER -> NUMBER
            ValueKind.BOOLEAN -> BOOLEAN
            ValueKind.NAME, ValueKind.FIELD -> when (val value = category(ExpressionValues.nameNode(expression))) {
                is ValueCategory.Scalar -> when (value.family) {
                    ScalarFamily.CHARACTER -> STRING
                    ScalarFamily.NUMERIC -> NUMERIC
                    ScalarFamily.BOOLEAN -> BOOLEAN
                    ScalarFamily.DATETIME -> DATE
                    else -> null
                }
                is ValueCategory.Record, is ValueCategory.Collection, ValueCategory.ObjectInstance -> COMPOSITE
                else -> null
            }
            else -> null
        }
    }
}
