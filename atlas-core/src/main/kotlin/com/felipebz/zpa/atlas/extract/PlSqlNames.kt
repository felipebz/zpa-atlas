//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.flr.api.Token
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlPunctuator
import com.felipebz.zpa.api.project.ProjectCallKind
import com.felipebz.zpa.api.project.ProjectMethodCallResolution
import com.felipebz.zpa.api.project.SequenceReferenceResolution
import com.felipebz.zpa.api.semantics.CallBinding
import com.felipebz.zpa.api.semantics.NameDeclarationKind
import com.felipebz.zpa.api.semantics.ValueCategory
import com.felipebz.zpa.atlas.model.*

/**
 * PL/SQL names: calls, value references (package values, sequences, functions called without parentheses), the names
 * of conditional compilation conditions, and the names of an enclosing unit or of the object itself that the project
 * can only guess.
 */
internal class PlSqlNames(
    private val state: FileState,
    private val scopes: SqlScopes,
    catalog: DeclarationCatalog,
    private val calls: CallResolver,
    values: PackageValues,
    synonyms: SynonymResolver,
    typeMembers: ObjectTypeMembers,
    runSchemas: Set<String>,
    private val jsonBuiltIn: Boolean,
    /** The body globals and parameters, whose uses zpa's name binding finds. */
    private val bound: BoundNames,
    /** The record fields the chains read here name, asked when the file is left. */
    private val fields: FieldUses,
    /** The names of a Forms module's own program units and the Forms built-ins; null outside a Forms module. */
    private val forms: FormsNames?,
    /** The names a Forms module's code gives its own objects; null outside a Forms module. */
    private val formsReferences: FormsReferences?,
    /** The category of the value a name denotes, as zpa's local analysis decides it. */
    private val valueCategory: (AstNode) -> ValueCategory,
    /** What zpa's project analysis says of a name that may be a sequence pseudocolumn. */
    sequenceResolution: (AstNode) -> SequenceReferenceResolution,
    /** What zpa's local analysis decided for the call whose callee is the name. */
    private val callEvidence: (AstNode) -> CallEvidence
) {
    private val ownNames = OwnNames(typeMembers)
    private val nested = NestedCalls(bound, typeMembers, catalog)
    private val segmentValues = SegmentValues(calls, values, state, catalog, runSchemas)
    private val roles = NameRoles(state)
    private val remoteNames = RemoteNames(state, scopes, roles)
    private val sequenceNames = SequenceNames(state, scopes, values, synonyms, runSchemas, sequenceResolution)
    private val conditionNameReads = ConditionNameReads(state, segmentValues)

    /** The segments of a plain dotted name as written, or null for anything else (a host variable, `f(x).g`, `c%rowcount`). */
    fun nameSegments(callee: AstNode): List<String>? {
        val parts = when (callee.type) {
            PlSqlGrammar.VARIABLE_NAME -> listOf(callee)
            PlSqlGrammar.MEMBER_EXPRESSION -> callee.children.filter { it.type != PlSqlPunctuator.DOT }
            else -> return null
        }
        if (parts.any { it.type is PlSqlPunctuator || tokensOf(it).size != 1 }) return null
        return parts.map { it.tokenOriginalValue }
    }

    /**
     * One `CALL` occurrence for a `METHOD_CALL` or a `CALL_STATEMENT` without arguments ([node] is then the name).
     * Names zpa binds to a local value or type are not calls; a call of a nested subprogram or a
     * method ([NestedCalls]) not resolved is `LOCAL_SUBPROGRAM`.
     */
    fun callSite(node: AstNode, context: Context, statementId: Int?, methodColumn: ((AstNode, List<String>) -> Boolean)? = null) {
        val isMethodCall = node.type == PlSqlGrammar.METHOD_CALL
        // `v(1).l.exists(1)`, `t_val('x').path(null)`: a method of the value before the dot, not a schema-level name.
        // The calls in its arguments are separate METHOD_CALL nodes, visited on their own.
        if (isMethodCall && node.previousSiblingOrNull?.type == PlSqlPunctuator.DOT) return
        val callee = if (isMethodCall) node.firstChild else node
        if (context.hasHoles(callee)) return
        fields.chain(callee, nameSegments(callee).orEmpty(), context, statementId)
        val kind = if (!isMethodCall || node.parent.type == PlSqlGrammar.CALL_STATEMENT) ProjectCallKind.PROCEDURE else ProjectCallKind.FUNCTION
        val actuals = if (isMethodCall) node.getFirstChildOrNull(PlSqlGrammar.ARGUMENTS)?.getChildren(PlSqlGrammar.ARGUMENT).orEmpty() else emptyList()
        remoteName(callee)?.takeIf { it.segments.size in 1..3 }?.let {
            remoteNames.remoteCall(callee, it, kind, actuals, context, statementId)
            return
        }
        val segments = nameSegments(callee) ?: run {
            state.coverage += CoverageFact("CALL_NOT_A_NAME", "Call at line ${callee.tokenLine} has a callee that is not a plain name")
            return
        }
        // From version 21 on a call written `json(...)` is Oracle's built-in JSON function, never a user type's constructor.
        if (jsonBuiltIn && segments.size == 1 && normalizeIdentifier(segments[0]) == "JSON") return
        // `g_tab(i)`, `pkg.g_tab(i)`, `p_rows(i)`: an element of a body global or a parameter, read or written; in SQL,
        // not a qualifier of the statement.
        bound.of(callee, context)?.let { key ->
            if (statementId != null && scopes.isSqlQualified(callee, segments)) return
            state.valueOccurrence(spanOf(callee), writtenText(callee), context, statementId, Status.RESOLVED, key, null, emptyList(), roles.valueRoles(callee, segments))
            return
        }
        namedCall(WrittenCall(callee, segments, kind, actuals.map(::labelAndExpression), context, statementId), methodColumn)
    }

    /** A call whose callee is a plain name; [arguments] are the label (named notation) and the expression of each actual. */
    private class WrittenCall(
        val callee: AstNode, val segments: List<String>, val kind: ProjectCallKind, val arguments: List<Pair<String?, AstNode>>,
        val context: Context, val statementId: Int?
    ) {
        val written = arguments.map { WrittenArgument(it.first) }
    }

    /** What the file had when a name began to be read: a name resolved may add external entities a later reading takes back. */
    private inner class Mark {
        private val entities = state.entities.size
        private val relations = state.relations.size

        fun rollBack() = state.rollBack(entities, relations)

        /** Takes back only what was added before [end]. */
        fun rollBackTo(end: Mark) = state.rollBack(entities, relations, end.entities, end.relations)
    }

    private fun namedCall(call: WrittenCall, methodColumn: ((AstNode, List<String>) -> Boolean)?) {
        val context = call.context
        val own = OwnCall(call.callee, call.segments, call.kind, call.written, context) {
            call.arguments.map { ActualKind.of(it.second, ExpressionValues.of(it.second, context::hasHoles).kind, valueCategory) }
        }
        // A method of an SQL value takes back the external entities its name added.
        val mark = Mark()
        val evidence = callEvidence(call.callee)
        val method = (evidence.binding as? CallBinding.Method)?.resolution
        // Resolve `self.m(...)` before testing whether the first segment is a parameter.
        val selfCall = if (method == null) own.throughSelf() else null
        val declaration = bound.declarations.first(call.callee, evidence.binding, context)
        val resolved = selfCall ?: resolvedCall(call, own, declaration, evidence) ?: return
        if (method?.receiver == ProjectMethodCallResolution.Receiver.VALUE && resolved !is CallOutcome.Value) {
            mark.rollBack()
            return
        }
        val outcome = (if (method == null) unlessOwn(call, own, resolved, mark) else resolved) ?: return
        if (outcome is CallOutcome.Value) {
            memberValue(call, outcome)
            return
        }
        if (outcome !is CallOutcome.Call || (method == null && declaration?.kind in VALUE_OR_CURSOR)) return
        if (method == null && methodColumn != null && isColumnMethod(call, outcome, mark, methodColumn)) return
        recordCall(call, outcome)
    }

    /** What the call reaches; null for a name that is no call, or one a Forms module already recorded. */
    private fun resolvedCall(call: WrittenCall, own: OwnCall, declaration: FileDeclaration?, evidence: CallEvidence): CallOutcome? {
        val method = (evidence.binding as? CallBinding.Method)?.resolution
        return when {
            method != null && method.receiver != ProjectMethodCallResolution.Receiver.VALUE -> nested.method(method)
            // A type of the package specification is a constructor; local values, cursors and types are not calls, a
            // variable or cursor of the package specification (in its own file) is a member.
            declaration?.local == true && declaration.kind in NOT_CALLABLE -> null
            declaration?.local == true && declaration.subprogram -> own.outcome()
            // In a Forms module, after the code's own declarations: its program units, then the Forms built-ins (nothing).
            forms != null && formsCall(forms, call.callee, call.segments, call.arguments, call.context, call.statementId) -> null
            else -> calls.resolve(call.segments, call.kind, call.written, call.context.schema, call.context.enclosingPackage, evidence = evidence)
        }
    }

    /** [resolved], or the code's own subprogram when it is only a guess of the project; null when the name is the code's own value. */
    private fun unlessOwn(call: WrittenCall, own: OwnCall, resolved: CallOutcome, mark: Mark): CallOutcome? {
        if (!isExternalGuess(resolved)) return resolved
        val outcome = when (ownNames.ownName(call.callee, call.segments, call.context)) {
            OwnName.VALUE -> null
            OwnName.SUBPROGRAM -> own.outcome()
            null -> own.static() ?: return resolved
        }
        mark.rollBack()
        return outcome
    }

    /**
     * `pkg.g_tab(i)`, `pkg.g_tab.exists(i)`, `pkg.g_tab.delete`, `pkg.c_pending(1)`: a package member; in SQL, not when
     * the first segment is a qualifier of the statement.
     */
    private fun memberValue(call: WrittenCall, outcome: CallOutcome.Value) {
        val callee = call.callee
        if (call.statementId != null && scopes.isSqlQualified(callee, call.segments)) return
        state.valueOccurrence(spanOf(callee), writtenText(callee), call.context, call.statementId, outcome.status, outcome.entityKey, outcome.reason,
            outcome.candidateKeys, roles.memberRoles(callee, call.segments, outcome.kind))
    }

    /**
     * In SQL, `alias.col.method()`, `alias.method()` or `schema.t.col.method()` whose qualifier names a source of the
     * statement is a method of a column or row value: no call, no entity, the column read. A call the project knows
     * still wins: Oracle runs `pk.f()` even with an alias `pk`.
     */
    private fun isColumnMethod(call: WrittenCall, outcome: CallOutcome.Call, mark: Mark, methodColumn: (AstNode, List<String>) -> Boolean): Boolean {
        if (call.segments.size < 2 || outcome.status != Status.UNRESOLVED) return false
        val resolved = Mark()
        if (!methodColumn(call.callee, call.segments)) return false
        // Only what the call resolution added; the column read's own entities stay.
        mark.rollBackTo(resolved)
        return true
    }

    private fun recordCall(call: WrittenCall, outcome: CallOutcome.Call) {
        val context = call.context
        val resolved = outcome.status == Status.RESOLVED
        if (resolved) {
            call.arguments.forEachIndexed { index, (_, expression) -> outcome.modes[index + 1]?.let { state.argumentModes[expression] = it } }
        }
        val argumentFacts = call.arguments.mapIndexed { index, (label, expression) ->
            val value = ExpressionValues.of(expression, context::hasHoles)
            state.nameValue(expression, value, context)
            CallArgumentFact(index + 1, label?.let { normalizeIdentifier(it) },
                if (resolved) outcome.bindings[index + 1] else null, spanOf(expression), value.kind, value.value)
        }
        // A name the project does not have that is Oracle's own says so: no code of the sources is missing there.
        val reason = if (outcome.status == Status.UNRESOLVED && outcome.reason == Reason.NOT_IN_PROJECT.name &&
            OracleBuiltins.isOracleOwn(call.segments.map { normalizeIdentifier(it) })) Reason.ORACLE_BUILT_IN.name else outcome.reason
        state.occurrences += OccurrenceFact(context.unitIndex, context.container, call.statementId, spanOf(call.callee), writtenText(call.callee), outcome.entityKey,
            setOf(Role.CALL), status(outcome.status, context.partial), context.origin, reason, outcome.candidateKeys, argumentFacts)
    }

    /**
     * Whether [node] is the outermost plain name of an expression: not a segment of a longer name, not the callee of a
     * call (handled by [callSite]), not the member after a call (`pkg.g_tab(i).f`).
     */
    fun isValueName(node: AstNode): Boolean {
        val parent = node.parentOrNull ?: return false
        if (parent.type == PlSqlGrammar.MEMBER_EXPRESSION || parent.type == PlSqlGrammar.CALL_STATEMENT) return false
        if (parent.type == PlSqlGrammar.METHOD_CALL && parent.firstChild === node) return false
        return node.previousSiblingOrNull?.type != PlSqlPunctuator.DOT
    }

    /** A host variable naming an object of the Forms module ([FormsReferences.hostName]): its use recorded, true. */
    fun formsHostName(name: AstNode, context: Context, statementId: Int?): Boolean = formsReferences?.hostName(name, context, statementId) ?: false

    /**
     * A value reference: a sequence pseudocolumn; else, unless zpa binds the first segment locally,
     * a package value, exception or cursor, a project function called without parentheses, or a missing
     * member of a project package, or, with [missingMembers], a member of a package nothing declares (a use of that
     * external package). A cursor attribute (`pkg.c%isopen`) is a reference to the name before `%`. In SQL ([sql]) only
     * qualified names whose first segment is not an SQL qualifier are read.
     */
    fun valueReference(name: AstNode, context: Context, statementId: Int?, sql: Boolean, missingMembers: Boolean = true) {
        if (context.hasHoles(name)) return
        remoteName(name)?.let {
            remoteNames.remoteValue(name, it, context, statementId)
            return
        }
        val attribute = name.type == PlSqlGrammar.MEMBER_EXPRESSION && name.hasDirectChildren(PlSqlPunctuator.MOD)
        val parts = if (attribute) name.children.takeWhile { it.type != PlSqlPunctuator.MOD } else listOf(name)
        val segments = (if (attribute) attributeName(name, parts) else nameSegments(name)) ?: return
        if (!attribute) fields.chain(name, segments, context, statementId)
        if (!attribute && isSequencePseudocolumn(name, segments)) {
            sequenceNames.sequenceReference(name, segments, context, statementId)
            return
        }
        if (sql && (segments.size == 1 || scopes.isSqlQualified(name, segments))) return
        val read = ValueName(name, parts, segments, attribute, context, statementId)
        if (!boundValue(read)) unboundValue(read, missingMembers)
    }

    private fun isSequencePseudocolumn(name: AstNode, segments: List<String>): Boolean =
        name.type == PlSqlGrammar.MEMBER_EXPRESSION && segments.size in 2..3 && normalizeIdentifier(segments.last()) in PSEUDOCOLUMNS

    /** A name read as a value: [parts] and [segments] are what is before `%` for a cursor [attribute], else the whole [name]. */
    private inner class ValueName(
        val name: AstNode, val parts: List<AstNode>, val segments: List<String>, val attribute: Boolean, val context: Context, val statementId: Int?
    ) {
        val span = spanOf(parts.first(), parts.last())
        val text = parts.joinToString("") { writtenText(it) }

        fun value(status: Status, entityKey: String?, reason: String?, candidates: List<String>, roles: Set<Role>) =
            state.valueOccurrence(span, text, context, statementId, status, entityKey, reason, candidates, roles)

        fun call(outcome: CallOutcome.Call) = callOccurrence(name, context, statementId, outcome)
    }

    /** Records a body global or a parameter, as zpa binds it; false when the name is neither. */
    private fun boundValue(read: ValueName): Boolean {
        // `p_cursor%notfound`: a cursor attribute reads the cursor variable before `%` (`%TYPE` never comes here).
        // In SQL the caller already let a column take the name first.
        val key = (if (read.attribute) bound.ofSegments(read.parts, read.context) else bound.of(read.name, read.context)) ?: return false
        read.value(Status.RESOLVED, key, null, emptyList(), if (read.attribute) setOf(Role.READ) else roles.valueRoles(read.name, read.segments))
        return true
    }

    /** A name that is no body global or parameter: a method, a local subprogram, a Forms module's own name, else the project's. */
    private fun unboundValue(read: ValueName, missingMembers: Boolean) {
        val name = read.name
        val segments = read.segments
        val context = read.context
        val binding = if (read.attribute) null else callEvidence(name).binding
        val method = (binding as? CallBinding.Method)?.resolution
        if (method != null && method.receiver != ProjectMethodCallResolution.Receiver.VALUE) {
            read.call(nested.method(method))
            return
        }
        val declaration = bound.declarations.first(name, binding, context)
        if (declaration?.local == true && declaration.kind != NameDeclarationKind.OTHER) {
            if (declaration.subprogram && segments.size == 1) read.call(ownValue(name, segments, context).outcome())
            return
        }
        if (forms != null && formsValue(forms, read)) return
        if (!isOwnBodyMember(segments, context)) projectValue(read, method, declaration, missingMembers)
    }

    /** Records a name of the Forms module's own; true for one, or for a Forms built-in, which gives nothing. */
    private fun formsValue(forms: FormsNames, read: ValueName): Boolean {
        val target = forms.own(read.name, read.segments) ?: return !read.attribute && forms.isBuiltIn(read.segments)
        if (!target.known) {
            read.value(Status.UNRESOLVED, null, "UNKNOWN_MEMBER", emptyList(), setOf(Role.READ))
        } else if (target.subprogram == true && !read.attribute) {
            read.call(CallOutcome.Call(Status.RESOLVED, target.key, null))
        } else {
            read.value(Status.RESOLVED, target.key, null, emptyList(), if (read.attribute) setOf(Role.READ) else roles.valueRoles(read.name, read.segments))
            target.member?.let { state.formsMembers[read.span] = it }
        }
        return true
    }

    private fun projectValue(read: ValueName, method: ProjectMethodCallResolution?, declaration: FileDeclaration?, missingMembers: Boolean) {
        val segments = read.segments
        val packageName = read.context.enclosingPackage?.let { qualifiedName(it) }
        val valueReadable = segments.size >= 2 || (packageName != null && (declaration == null || declaration.specification))
        val callable = segments.size >= 2 || declaration == null || declaration.subprogram
        val mark = Mark()
        // A name before `%` is never a call.
        val value = segmentValues.segmentValue(segments, read.context, packageName, valueReadable, callable, callAllowed = !read.attribute)
        if (mayBeOwn(value, read.context) && isOwnValue(read, value, mark)) return
        when (value) {
            is SegmentValue.Member -> read.value(value.status, value.entityKey, value.reason, value.candidates,
                if (read.attribute || value.kind == null) setOf(Role.READ) else roles.memberRoles(read.name, segments, value.kind))
            is SegmentValue.Call -> read.call(method?.let(nested::method) ?: value.outcome)
            SegmentValue.NotInProject -> if (missingMembers) missingMember(read, declaration)
            null -> Unit
        }
    }

    /** Whether the name is the code's own, whose call is recorded, instead of the project's [value], which is taken back. */
    private fun isOwnValue(read: ValueName, value: SegmentValue?, mark: Mark): Boolean {
        val name = read.name
        val segments = read.segments
        val context = read.context
        val call = when (ownNames.ownName(name, segments, context)) {
            OwnName.VALUE -> null
            // Only a guess of the project's package was ever a call; a name nothing declares stays out.
            OwnName.SUBPROGRAM -> ownValueCall(name, segments, context, read.attribute, value is SegmentValue.Member)
            null -> ownValue(name, segments, context).takeUnless { read.attribute }?.static() ?: return false
        }
        mark.rollBack()
        call?.let { read.call(it) }
        return true
    }

    /**
     * A member of a package no source declares, read or written as a value: a use of its external package, as a
     * condition name is. A name zpa binds to a local declaration never comes here; in SQL, a name whose first segment is
     * a relation or alias anywhere in the statement is a column's, not a package's.
     */
    private fun missingMember(read: ValueName, declaration: FileDeclaration?) {
        val context = read.context
        if (read.attribute || declaration?.packageName == false) return
        if (read.statementId != null && scopes.isStatementQualifier(read.name, read.segments)) return
        // Where code only part-parses zpa binds no alias, record or parameter: only Oracle's packages are sure.
        if (context.partial && !OracleBuiltins.isOracleOwn(read.segments.map { normalizeIdentifier(it) })) return
        segmentValues.externalOwner(read.segments, context)?.let {
            state.missingMembers += OccurrenceFact(context.unitIndex, context.container, read.statementId, read.span, read.text, it,
                roles.valueRoles(read.name, read.segments), status(Status.UNRESOLVED, context.partial), context.origin, "NOT_IN_PROJECT")
        }
    }

    /**
     * A call in a Forms module whose name is the module's own ([FormsNames.own]): one `CALL` of the program unit (a
     * package's member has no entity of its own: its call is the package's), each actual bound to the parameter of the
     * routine it decides ([FormsNames.bindings]), with that parameter's mode; true when the name is one of the module or a
     * Forms built-in, which gives nothing itself: only the object its first argument names ([FormsReferences.builtInCall]).
     * An element of a variable of a package's specification (`pks.g_tab(1)`) is no call: a use of the package, read or
     * written as the variable is, as a database package's variable is.
     */
    private fun formsCall(
        forms: FormsNames, callee: AstNode, segments: List<String>, arguments: List<Pair<String?, AstNode>>, context: Context, statementId: Int?
    ): Boolean {
        val target = forms.own(callee, segments) ?: return forms.isBuiltIn(segments).also { builtIn ->
            if (builtIn && segments.size == 1) formsReferences?.builtInCall(normalizeIdentifier(segments[0]), arguments.map { it.second }, context, statementId)
        }
        if (!target.known) {
            state.callOccurrence(callee, context, statementId, CallOutcome.Call(Status.UNRESOLVED, null, "UNKNOWN_MEMBER"))
            return true
        }
        // What the member holds is its declaration's: `pks.g_tab(1).code` is a field of the element of the package's variable.
        target.member?.let { state.formsMembers[spanOf(callee)] = it }
        if (target.member?.declaration?.type == PlSqlGrammar.VARIABLE_DECLARATION) {
            state.valueOccurrence(spanOf(callee), writtenText(callee), context, statementId, Status.RESOLVED, target.key, null, emptyList(),
                roles.valueRoles(callee, segments))
            return true
        }
        val labels = arguments.map { (label, _) -> label?.let { normalizeIdentifier(it) } }
        val bindings = forms.bindings(target, labels)
        val argumentFacts = arguments.mapIndexed { index, (_, expression) ->
            bindings[index + 1]?.let { (_, mode) -> state.argumentModes[expression] = mode }
            val value = ExpressionValues.of(expression, context::hasHoles)
            state.nameValue(expression, value, context)
            CallArgumentFact(index + 1, labels[index], bindings[index + 1]?.first, spanOf(expression), value.kind, value.value)
        }
        state.occurrences += OccurrenceFact(context.unitIndex, context.container, statementId, spanOf(callee), writtenText(callee), target.key,
            setOf(Role.CALL), status(Status.RESOLVED, context.partial), context.origin, null, emptyList(), argumentFacts)
        return true
    }

    /** Whether a call outcome is a guess: an external name or a missing member, not a declaration the project found. */
    private fun isExternalGuess(outcome: CallOutcome): Boolean = when (outcome) {
        is CallOutcome.Call -> outcome.status == Status.UNRESOLVED && outcome.reason in GUESSED_REASONS
        is CallOutcome.Value -> outcome.status == Status.UNRESOLVED && outcome.reason in GUESSED_REASONS
        is CallOutcome.ExternalMember -> true
        CallOutcome.NotACall -> false
    }

    /**
     * The names written in the conditional compilation conditions Oracle evaluated, from the skipped-text trivia of
     * [token] ([ConditionNames]): one `READ` per name, resolved by [SegmentValues.segmentValue], at the name's own position, without
     * statement. A condition name is always a package constant, never a local value: one the project and the
     * synonyms do not know is a read of its external package. Closing texts and `$ERROR` give
     * nothing; a text that cannot be read gives a `CONDITION_UNREADABLE` note.
     */
    fun conditionNames(token: Token, context: Context) = conditionNameReads.conditionNames(token, context)

    /** The segments of the name before `%` of a cursor attribute (`c%isopen`, `pkg.c%rowcount`), or null. */
    private fun attributeName(name: AstNode, parts: List<AstNode>): List<String>? {
        val attribute = name.children.lastOrNull()?.takeIf { name.children.indexOf(it) == parts.size + 1 } ?: return null
        if (normalizeIdentifier(attribute.tokenOriginalValue) !in CURSOR_ATTRIBUTES) return null
        val segments = parts.filter { it.type != PlSqlPunctuator.DOT }
        if (segments.isEmpty() || segments.any { it.type is PlSqlPunctuator || tokensOf(it).size != 1 }) return null
        return segments.map { it.tokenOriginalValue }
    }

    /** `pkg.v` or `s.pkg.v` inside the body of `pkg`, where `v` is declared in the body: captured lexically. */
    private fun isOwnBodyMember(segments: List<String>, context: Context): Boolean {
        val enclosing = context.enclosingPackage ?: return false
        if (context.bodyNames.isEmpty() || segments.size < 2) return false
        val names = segments.map { normalizeIdentifier(it) }
        val name = normalizeIdentifier(enclosing.last())
        val member = when {
            names[0] == name -> 1
            names.size >= 3 && names[1] == name && names[0] == context.schema -> 2
            else -> return false
        }
        return names[member] in context.bodyNames
    }

    /** A function called without parentheses: a `CALL` occurrence without actuals. */
    fun callOccurrence(name: AstNode, context: Context, statementId: Int?, outcome: CallOutcome.Call) = state.callOccurrence(name, context, statementId, outcome)

    /**
     * A call of a subprogram the code declares itself ([NestedCalls]): [callee] written as [segments], of [kind], with
     * [arguments] whose kinds [actuals] gives when asked; a name without parentheses (no [evidence]) is a function's.
     */
    private inner class OwnCall(
        private val callee: AstNode, private val segments: List<String>, private val kind: ProjectCallKind, private val arguments: List<WrittenArgument>,
        private val context: Context, private val withEvidence: Boolean = true, private val actuals: () -> List<ActualKind?>
    ) {
        /** The nested subprogram or method called, or null. */
        fun resolved(): CallOutcome.Call? = nested.call(callee, segments, kind, arguments, actuals, if (withEvidence) callEvidence(callee) else null, context)

        /** The method called through `SELF` (`self.m`), or null for a call written otherwise or that reaches none. */
        fun throughSelf(): CallOutcome.Call? = if (segments.size == 2 && normalizeIdentifier(segments[0]) == "SELF") resolved() else null

        /** The nested subprogram or method called, else a `LOCAL_SUBPROGRAM` call. */
        fun outcome(): CallOutcome.Call = resolved() ?: LOCAL_SUBPROGRAM_CALL

        /** The static method of an object type called through the type, or null. */
        fun static(): CallOutcome.Call? = nested.staticCall(segments, kind, arguments, actuals, context)
    }

    /** The call [name] of a function written without arguments, the code's own ([OwnCall]). */
    private fun ownValue(name: AstNode, segments: List<String>, context: Context) =
        OwnCall(name, segments, ProjectCallKind.FUNCTION, emptyList(), context, withEvidence = false) { emptyList() }

    /**
     * The call [name] makes of a subprogram the code declares itself, written without arguments and not before `%`
     * ([attribute]): the one [NestedCalls] finds, else, when the project's answer was only a [guessed] member of its
     * package, a `LOCAL_SUBPROGRAM` call; null for none.
     */
    private fun ownValueCall(name: AstNode, segments: List<String>, context: Context, attribute: Boolean, guessed: Boolean): CallOutcome.Call? =
        ownValue(name, segments, context).takeUnless { attribute }?.resolved() ?: LOCAL_SUBPROGRAM_CALL.takeIf { guessed }

    /**
     * Whether the name whose project value is [value] may be the code's own: a guess of the project, nothing, or, in a
     * type body, no answer at all (a method of the type, called without arguments).
     */
    private fun mayBeOwn(value: SegmentValue?, context: Context): Boolean =
        (value is SegmentValue.Member && value.status == Status.UNRESOLVED && value.reason in GUESSED_REASONS) || value == SegmentValue.NotInProject ||
            (value == null && context.objectType != null)

    /**
     * The roles of a value: `WRITE` for an assignment target, an `INTO` target, an actual bound to an `OUT`
     * formal of a resolved call or a modifying collection method; `READ` and `WRITE` for an `IN OUT` formal; else `READ`.
     */
    fun valueRoles(name: AstNode, segments: List<String>): Set<Role> = roles.valueRoles(name, segments)

    /**
     * The sequence [written] names, as `seq.nextval` finds it: the project sequence (`RESOLVED`), else an external
     * `SEQUENCE` entity, `db:S.SEQ` when `S` is a schema of the run and `db:~.…` otherwise (`UNVERIFIED`). With
     * [followSynonym], a one-segment name the project does not declare may be a synonym of the sequence; a DDL
     * statement names the sequence itself.
     */
    fun sequenceEntity(written: List<String>, schema: String?, followSynonym: Boolean): Pair<String, Status> =
        sequenceNames.sequenceEntity(written, schema, followSynonym)
}

private fun labelAndExpression(argument: AstNode): Pair<String?, AstNode> {
    val children = argument.children
    val named = children.size >= 3 && children[1].tokenValue == "=>"
    return if (named) children[0].tokenOriginalValue to children.last() else null to argument
}

private val VALUE_OR_CURSOR = setOf(NameDeclarationKind.VARIABLE, NameDeclarationKind.CURSOR, NameDeclarationKind.LOOP_INDEX)
private val NOT_CALLABLE = VALUE_OR_CURSOR + NameDeclarationKind.PARAMETER + NameDeclarationKind.TYPE

private val CURSOR_ATTRIBUTES = setOf("ISOPEN", "FOUND", "NOTFOUND", "ROWCOUNT", "BULK_ROWCOUNT", "BULK_EXCEPTIONS")

private val LOCAL_SUBPROGRAM_CALL = CallOutcome.Call(Status.UNRESOLVED, null, "LOCAL_SUBPROGRAM")

/** The reasons of a name the project did not find: an external guess or a missing member of a project package. */
private val GUESSED_REASONS = setOf("NOT_IN_PROJECT", "UNKNOWN_MEMBER")
