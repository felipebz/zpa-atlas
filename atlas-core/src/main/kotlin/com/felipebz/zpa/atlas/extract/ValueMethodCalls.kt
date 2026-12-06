//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlPunctuator
import com.felipebz.zpa.api.project.*
import com.felipebz.zpa.api.semantics.*
import com.felipebz.zpa.atlas.model.CallArgumentFact
import com.felipebz.zpa.atlas.model.OccurrenceFact
import com.felipebz.zpa.atlas.model.Origin
import com.felipebz.zpa.atlas.model.Role

/**
 * The calls of methods on values of object types the sources declare (`l_run.do_execute()`, `self.items(i).run`,
 * `n := l_box.size_of`): one `CALL` of the method at the method's own name, in PL/SQL code. The value's declared type
 * decides, as zpa gives it for a declaration of the file (a local, a parameter, a body global) or the snapshot for a
 * package variable, followed through attributes, record fields and collection elements; then the methods of that name
 * of the type and of its supertypes are chosen as for `SELF.m` ([NestedCalls.valueCall]). An overriding method of a
 * subtype the value may hold at run time is not what the index names: the declared type's method is.
 *
 * The chains are gathered during the walk ([note]) and read once the file is walked ([record]), after what the walk
 * decides from the calls it found (the places of column values), which these calls leave as they were. A chain whose
 * value zpa does not type (a function's result, a type not of the sources, a value of a dynamic text), and a call the
 * walk already wrote a `CALL` for, add nothing.
 */
internal class ValueMethodCalls(
    private val state: FileState,
    private val catalog: DeclarationCatalog,
    private val typeMembers: ObjectTypeMembers,
    private val nested: NestedCalls,
    private val nameBinding: (AstNode) -> NameBinding,
    private val declaredType: (AstNode) -> DeclaredType,
    private val valueCategory: (AstNode) -> ValueCategory,
    private val callBinding: (AstNode) -> CallBinding
) {
    private class Site(val root: AstNode, val context: Context)

    /** A step of a chain: a name, or a list of arguments (an element taken, or a method's actuals). */
    private sealed interface Step {
        class Name(val node: AstNode) : Step {
            val name: String = normalizeIdentifier(node.tokenOriginalValue)
        }

        class Arguments(val node: AstNode) : Step
    }

    /** What the chain reached so far: an object type, a written datatype, a declaration of the snapshot, a record or collection of the file. */
    private sealed interface Value {
        class Object(val key: String) : Value
        class Written(val datatype: AstNode) : Value
        class Declared(val view: ProjectTypeDeclarationView) : Value
        class Record(val fields: List<DeclaredField>) : Value
        class Collection(val element: AstNode?) : Value
    }

    private val sites = ArrayList<Site>()

    /** Gathers [node] when it starts a chain that may call a method on a value: a member expression, a call of one, an object reference. */
    fun note(node: AstNode, context: Context) {
        if (context.dynamic != null || context.hasHoles(node)) return
        val parent = node.parentOrNull ?: return
        if (parent.type == PlSqlGrammar.OBJECT_REFERENCE || parent.type == PlSqlGrammar.MEMBER_EXPRESSION) return
        when (node.type) {
            PlSqlGrammar.OBJECT_REFERENCE -> sites += Site(node, context)
            PlSqlGrammar.METHOD_CALL -> if (node.firstChild.type == PlSqlGrammar.MEMBER_EXPRESSION) sites += Site(node, context)
            PlSqlGrammar.MEMBER_EXPRESSION -> if (!(parent.type == PlSqlGrammar.METHOD_CALL && parent.firstChild === node) &&
                !node.hasDirectChildren(PlSqlPunctuator.MOD)) sites += Site(node, context)
        }
    }

    /** Writes the method calls of the chains gathered: call once the file is walked; [shapes] finds the file's declarations. */
    fun record(shapes: TypeShapes) {
        for (site in sites) {
            val steps = steps(site.root) ?: continue
            call(site, steps, shapes)
        }
    }

    private fun writeBoundMethods(site: Site, steps: List<Step>): Boolean {
        var boundMethod = false
        for (index in 1 until steps.size) {
            val node = (steps[index] as? Step.Name)?.node ?: continue
            val parent = node.parentOrNull
            val binding = if (parent?.type == PlSqlGrammar.MEMBER_EXPRESSION && parent.lastChild === node) {
                callBinding(parent) as? CallBinding.Method
            } else null
            val method = binding ?: callBinding(node) as? CallBinding.Method ?: continue
            boundMethod = true
            write(node, steps.getOrNull(index + 1) as? Step.Arguments, site.context) { nested.method(method.resolution) }
        }
        return boundMethod
    }

    private fun call(site: Site, steps: List<Step>, shapes: TypeShapes) {
        if (writeBoundMethods(site, steps)) return
        val (start, value) = root(steps, site.context, shapes) ?: return
        var current: Value = value
        var index = start + 1
        while (index < steps.size) {
            when (val step = steps[index]) {
                is Step.Arguments -> current = element(current) ?: return
                is Step.Name -> {
                    val type = objectOf(current)
                    if (type != null && typeMembers.reachable(type, step.name).isNotEmpty()) {
                        val arguments = steps.getOrNull(index + 1) as? Step.Arguments
                        val last = index == steps.lastIndex || (arguments != null && index + 1 == steps.lastIndex)
                        val kind = if (last && site.root.parentOrNull?.type == PlSqlGrammar.CALL_STATEMENT) ProjectCallKind.PROCEDURE else ProjectCallKind.FUNCTION
                        write(step.node, arguments, site.context) { actuals ->
                            nested.valueCall(type, step.name, kind, actuals.map { WrittenArgument(it.first) }) {
                                actuals.map { ActualKind.of(it.second, ExpressionValues.of(it.second, site.context::hasHoles).kind, valueCategory) }
                            }
                        }
                        // What the method returns is not followed.
                        return
                    }
                    current = member(current, step.name, shapes) ?: return
                }
            }
            index++
        }
    }

    /** The steps of the chain [node], or null for a chain of anything but names and argument lists. */
    private fun steps(node: AstNode): List<Step>? {
        val result = ArrayList<Step>()
        fun add(part: AstNode): Boolean = when (part.type) {
            PlSqlGrammar.OBJECT_REFERENCE, PlSqlGrammar.MEMBER_EXPRESSION -> part.children.filter { it.type != PlSqlPunctuator.DOT }.all(::add)
            PlSqlGrammar.METHOD_CALL -> add(part.firstChild) && part.getFirstChildOrNull(PlSqlGrammar.ARGUMENTS)?.let { result += Step.Arguments(it) } != null
            PlSqlGrammar.VARIABLE_NAME, PlSqlGrammar.IDENTIFIER_NAME -> tokensOf(part).size == 1 && result.add(Step.Name(part))
            else -> false
        }
        return result.takeIf { add(node) && it.size >= 2 }
    }

    /**
     * Where the value of [steps] starts: `SELF` in a type body, else the first name zpa binds to a variable, a constant, a
     * parameter or an attribute of the object (the names before it a schema or a package), else a package variable the
     * walk resolved the name to, else, in a type body, an attribute of the object the first name is when zpa binds it to
     * no declaration of the file (one of a supertype declared in another file), with what it is.
     */
    private fun root(steps: List<Step>, context: Context, shapes: TypeShapes): Pair<Int, Value>? =
        boundRoot(steps, context, shapes) ?: packageValueRoot(steps) ?: context.objectType?.let { type ->
            val first = steps.first() as? Step.Name ?: return null
            if (nameBinding(first.node) is NameBinding.Local) null else member(Value.Object(type), first.name, shapes)?.let { 0 to it }
        }

    /** A package variable or constant the walk resolved the name of the chain to (`pkg.g_obj` of another file), as the index of its name in [steps]. */
    private fun packageValueRoot(steps: List<Step>): Pair<Int, Value>? {
        val first = steps.first() as? Step.Name ?: return null
        val name = first.node.parentOrNull?.takeIf { it.type == PlSqlGrammar.MEMBER_EXPRESSION } ?: return null
        val value = state.occurrencesAt(spanOf(name)).firstNotNullOfOrNull { occurrence -> occurrence.entityKey?.let(catalog::packageValue) } ?: return null
        val local = normalizeIdentifier(value.localName.originalSpelling)
        val index = steps.take(3).indexOfFirst { it is Step.Name && it.name == local }.takeIf { it >= 0 } ?: return null
        return declared(value.typeRef, value.owner)?.let { index to it }
    }

    private fun boundRoot(steps: List<Step>, context: Context, shapes: TypeShapes): Pair<Int, Value>? {
        for ((index, step) in steps.withIndex()) {
            if (step !is Step.Name || index > 2) return null
            if (index == 0 && step.name == "SELF") return context.objectType?.let { index to Value.Object(it) }
            val declaration = (nameBinding(step.node) as? NameBinding.Local)?.declaration
            // A package or another unit before the value's name.
            if (declaration == null || declaration.kind == NameDeclarationKind.OTHER) continue
            val value = when (declaration.kind) {
                NameDeclarationKind.VARIABLE, NameDeclarationKind.PARAMETER -> valueOf(declaration, shapes)
                // A name of the type body that zpa binds to an attribute of the object: read through the implicit SELF.
                NameDeclarationKind.ATTRIBUTE -> context.objectType?.let { member(Value.Object(it), step.name, shapes) }
                else -> null
            }
            return value?.let { index to it }
        }
        return null
    }

    /** The type of the variable, constant or parameter [declaration]: of this file as written, of a package specification as the snapshot keeps it. */
    private fun valueOf(declaration: NameDeclaration, shapes: TypeShapes): Value? {
        val fileId = declaration.fileId ?: return shapes.localDeclaration(declaration.line, declaration.column)
            ?.getFirstChildOrNull(PlSqlGrammar.DATATYPE)?.let(Value::Written)
        return catalog.packageValueAt(fileId, declaration.line, declaration.column)?.let { declared(it.typeRef, it.owner) }
    }

    /** The object type [value] is, following a written datatype; null for any other. */
    private fun objectOf(value: Value): String? = (resolved(value) as? Value.Object)?.key

    /** [value] with a written datatype read as zpa declares it; null when zpa does not tell. */
    private fun resolved(value: Value): Value? = when (value) {
        is Value.Written -> when (val type = declaredType(value.datatype)) {
            is DeclaredType.Project -> declared(type.declaration)
            is DeclaredType.Record -> Value.Record(type.fields)
            is DeclaredType.Collection -> Value.Collection(type.element)
            else -> null
        }
        else -> value
    }

    /** An element of the collection [value]; null for a value that is no collection the index follows. */
    private fun element(value: Value): Value? = when (val current = resolved(value)) {
        is Value.Collection -> current.element?.let(Value::Written)
        is Value.Declared -> (current.view as? ProjectShapedTypeView)?.elementType?.orElse(null)?.let { declared(it, ownerOf(current.view)) }
        else -> null
    }

    /** The attribute or field [name] of [value]; null for a value without one the index follows. */
    private fun member(value: Value, name: String, shapes: TypeShapes): Value? = when (val current = resolved(value)) {
        is Value.Object -> attribute(current.key, name)
        is Value.Record -> current.fields.firstOrNull { normalizeIdentifier(it.name) == name }?.declaration
            ?.takeIf { it.fileId == null }?.let { shapes.localDeclaration(it.line, it.column) }
            ?.getFirstChildOrNull(PlSqlGrammar.DATATYPE)?.let(Value::Written)
        is Value.Declared -> (current.view as? ProjectPackageTypeView)?.recordFields
            ?.firstOrNull { normalizeIdentifier(it.name.originalSpelling) == name }?.let { declared(it.typeRef, current.view.owner) }
        else -> null
    }

    /** The attribute [name] of the object type [typeKey], declared there or by a supertype. */
    private fun attribute(typeKey: String, name: String): Value? {
        val seen = HashSet<String>()
        var key: String? = typeKey
        while (key != null && seen.add(key)) {
            val view = catalog.typeOf(key) as? ProjectStandaloneTypeView ?: return null
            view.attributes.firstOrNull { normalizeIdentifier(it.name.originalSpelling) == name }?.let { return declared(it.typeRef, null) }
            key = typeMembers.supertype(key)
        }
        return null
    }

    private fun declared(reference: ProjectTypeReference, owner: ProjectQualifiedName?): Value? = catalog.typeOf(reference, owner)?.let(::declared)

    /** A type declaration of the snapshot: an object type by its entity, any other as the declaration. */
    private fun declared(view: ProjectTypeDeclarationView): Value =
        if (view is ProjectStandaloneTypeView && view.shape.orElse(null) == ProjectTypeShape.OBJECT) Value.Object(catalog.keyOf(view.id))
        else Value.Declared(view)

    private fun ownerOf(view: ProjectTypeDeclarationView): ProjectQualifiedName? = (view as? ProjectPackageTypeView)?.owner

    private fun write(
        method: AstNode, arguments: Step.Arguments?, context: Context,
        resolve: (List<Pair<String?, AstNode>>) -> CallOutcome.Call?
    ) {
        val span = spanOf(method)
        // A call the walk resolved as written whole (`self.m`) is at the span of the whole name.
        val whole = method.parentOrNull?.takeIf { it.type == PlSqlGrammar.MEMBER_EXPRESSION }?.let(::spanOf)
        if (listOfNotNull(span, whole).any { at -> state.occurrencesAt(at).any { Role.CALL in it.roles } }) return
        val actuals = arguments?.node?.getChildren(PlSqlGrammar.ARGUMENT).orEmpty().map { argument ->
            val children = argument.children
            val named = children.size >= 3 && children[1].tokenValue == "=>"
            (if (named) children[0].tokenOriginalValue else null) to (if (named) children.last() else argument)
        }
        val outcome = resolve(actuals) ?: return
        val facts = actuals.mapIndexed { index, (label, expression) ->
            val value = ExpressionValues.of(expression, context::hasHoles)
            state.nameValue(expression, value, context)
            CallArgumentFact(index + 1, label?.let { normalizeIdentifier(it) }, null, spanOf(expression), value.kind, value.value)
        }
        state.occurrences += OccurrenceFact(context.unitIndex, context.container, null, span, writtenText(method), outcome.entityKey, setOf(Role.CALL),
            status(outcome.status, context.partial), Origin.STATIC, outcome.reason, outcome.candidateKeys, facts)
    }
}
