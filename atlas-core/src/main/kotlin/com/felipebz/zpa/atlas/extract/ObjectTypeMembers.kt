//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlKeyword
import com.felipebz.zpa.api.checks.PlSqlCheck
import com.felipebz.zpa.api.project.ProjectNamedTypeResolution
import java.util.concurrent.ConcurrentHashMap

/**
 * The attribute and method names of the object types the sources specify, by type key (`db:S.T`), with the members of
 * their supertypes, and the methods each declares, for the calls of them: a type body tells its own members from
 * external names, and a call of a method finds the method's entity.
 */
class ObjectTypeMembers {
    /**
     * A method a type specification declares: its entity [key] (the type's key, the method's name and signature, as
     * [BodyGlobals.signature] writes it), its [signature] without `SELF`, whether it is [static], a [function] or a
     * [constructor], and its [parameters] (`SELF` left out).
     */
    class Method(
        val name: String, val key: String, val signature: String, val static: Boolean, val function: Boolean, val constructor: Boolean,
        val parameters: List<Parameter>
    )

    /** A parameter of a [Method]: its [name], whether it has a default, and the [kind] of literal its datatype takes as is (null for others). */
    class Parameter(val name: String, val hasDefault: Boolean, val kind: ActualKind?)

    private class Spec(val attributes: Set<String>, val methods: Set<String>, val supertype: String?, val declared: List<Method>)

    private val specs = ConcurrentHashMap<String, Spec>()
    private val methodKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private data class MethodPosition(val file: String, val type: String, val line: Int, val column: Int)

    private val positionedMethods = HashMap<MethodPosition, String>()

    internal fun methodAt(file: String, type: String, line: Int, column: Int): String? =
        positionedMethods[MethodPosition(file, type, line, column)]

    /** Whether [key] is the entity of a method a type specification declares. */
    fun isMethod(key: String): Boolean = key in methodKeys

    /** Each specified type's own attributes and methods, as text, and its supertype key, by type key. */
    fun summaries(): Map<String, Pair<String, String?>> = specs.mapValues { (_, spec) ->
        val methods = spec.declared.map { (if (it.static) "STATIC " else "") + it.key }.sorted()
        "attributes ${spec.attributes.sorted()} methods $methods" to spec.supertype
    }

    /**
     * The key of the method of [typeKey]'s specification that [method] (a method's declaration in the type body)
     * defines, which may write `SELF` where the body does not, or the other way round; null when none matches.
     */
    fun specifiedKey(typeKey: String, method: AstNode): String? {
        val name = normalizeIdentifier(method.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME)?.tokenOriginalValue ?: return null)
        val signature = BodyGlobals.signature(method, withoutSelf = true)
        return specs[typeKey]?.declared?.singleOrNull { it.name == name && it.signature == signature }?.key
    }

    /** The methods named [name] that [typeKey] itself declares; empty for a type no source specifies. */
    fun declared(typeKey: String, name: String): List<Method> = specs[typeKey]?.declared?.filter { it.name == name }.orEmpty()

    /**
     * The methods named [name] that a call through a value or through the type reaches from [typeKey], by type, nearest
     * first: those [typeKey] declares, then each supertype's, but one a nearer type declares again with the same
     * parameters (an override). Types that declare none are left out.
     */
    fun reachable(typeKey: String, name: String): List<List<Method>> {
        val levels = ArrayList<List<Method>>()
        val seen = HashSet<String>()
        var key: String? = typeKey
        while (key != null && seen.add(key)) {
            val spec = specs[key] ?: break
            val nearer = levels.flatten()
            spec.declared.filter { method -> method.name == name && nearer.none { it.signature == method.signature } }.takeIf { it.isNotEmpty() }?.let(levels::add)
            key = spec.supertype
        }
        return levels
    }

    /** The supertype of [typeKey] (`UNDER`), or null for a type without one or that no source specifies. */
    fun supertype(typeKey: String): String? = specs[typeKey]?.supertype

    /** Every attribute and method name of [typeKey] and its supertypes; empty for a type no source specifies. */
    fun of(typeKey: String): Set<String> = collect(typeKey) { it.attributes + it.methods }

    /** The method names of [typeKey] and its supertypes. */
    fun methods(typeKey: String): Set<String> = collect(typeKey) { it.methods }

    private fun collect(typeKey: String, part: (Spec) -> Set<String>): Set<String> {
        val result = HashSet<String>()
        val seen = HashSet<String>()
        var key: String? = typeKey
        while (key != null && seen.add(key)) {
            val spec = specs[key] ?: break
            result += part(spec)
            key = spec.supertype
        }
        return result
    }

    /**
     * Reads the object type specifications of the file [fileId]; [schemas] gives the schema of names written without one.
     * A supertype is the type zpa resolves `UNDER` to, which may compile in another schema than the subtype.
     */
    fun collector(fileId: String, schemas: FileSchemas): PlSqlCheck = object : PlSqlCheck() {
        override fun visitFile(node: AstNode) {
            val defaultSchema = schemas.of(fileId)
            val held = HeldCreations.of(projectAnalysis().snapshot, fileId)
            for (create in node.getDescendants(PlSqlGrammar.CREATE_TYPE)) {
                if (held.dropped(create)) continue
                val definition = create.getFirstChildOrNull(PlSqlGrammar.OBJECT_TYPE_DEFINITION) ?: continue
                val key = typeKey(create.getFirstChildOrNull(PlSqlGrammar.UNIT_NAME), defaultSchema) ?: continue
                val attributes = definition.getChildren(PlSqlGrammar.TYPE_ATTRIBUTE)
                    .mapNotNull { it.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME) }.map { normalizeIdentifier(it.tokenOriginalValue) }.toSet()
                val methods = definition.getDescendants(PlSqlGrammar.TYPE_SUBPROGRAM)
                    .mapNotNull { it.getFirstChildOrNull(PlSqlGrammar.PROCEDURE_DECLARATION, PlSqlGrammar.FUNCTION_DECLARATION) }
                    .mapNotNull { it.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME) }.map { normalizeIdentifier(it.tokenOriginalValue) }.toSet()
                val supertype = definition.takeIf { it.firstChild.type == PlSqlKeyword.UNDER }
                    ?.getFirstChildOrNull(PlSqlGrammar.UNIT_NAME)
                    ?.let { resolvedSupertype(it, schemas) ?: typeKey(it, defaultSchema) }
                val declared = declaredMethods(definition, key, fileId)
                specs[key] = Spec(attributes, methods, supertype, declared.map { it.second })
                declared.mapTo(methodKeys) { it.second.key }
                for ((position, method) in declared) positionedMethods[position] = method.key
            }
        }

        /** The key of the project type zpa resolves [unitName] to, keyed as the catalog keys it; null when none is resolved. */
        private fun resolvedSupertype(unitName: AstNode, schemas: FileSchemas): String? {
            val written = unitName.getChildren(PlSqlGrammar.IDENTIFIER_NAME).map { it.tokenOriginalValue }.ifEmpty { return null }
            val resolution = projectAnalysis().snapshot.resolveNamedType(qualifiedName(written))
            if (resolution.status != ProjectNamedTypeResolution.Status.RESOLVED) return null
            val declaration = resolution.declaration.get()
            val names = declaration.qualifiedName.segments.map { normalizeIdentifier(it.originalSpelling) }
            val schema = if (names.size >= 2) names[names.size - 2] else schemas.of(declaration.fileId) ?: UNKNOWN_SCHEMA
            return dbKey(schema, names.last())
        }
    }

    companion object {
        /** The methods [definition] (an `OBJECT_TYPE_DEFINITION` of the type [typeKey]) declares, constructors included. */
        private fun declaredMethods(definition: AstNode, typeKey: String, fileId: String): List<Pair<MethodPosition, Method>> =
            definition.getDescendants(PlSqlGrammar.TYPE_SUBPROGRAM, PlSqlGrammar.MAP_ORDER_FUNCTION, PlSqlGrammar.TYPE_CONSTRUCTOR).mapNotNull { member ->
                val method = methodOf(member) ?: return@mapNotNull null
                val name = normalizeIdentifier(method.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME)?.tokenOriginalValue ?: return@mapNotNull null)
                val parameters = (method.getFirstChildOrNull(PlSqlGrammar.PARAMETER_DECLARATIONS) ?: method)
                    .getChildren(PlSqlGrammar.PARAMETER_DECLARATION).mapNotNull { parameter ->
                        val parameterName = parameter.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME) ?: return@mapNotNull null
                        val written = parameter.getFirstChildOrNull(PlSqlGrammar.DATATYPE)?.firstChild
                        val kind = when (written?.type) {
                            PlSqlGrammar.NUMERIC_DATATYPE ->
                                if (written.firstChild.type in BINARY_NUMBERS) ActualKind.BINARY_NUMBER else ActualKind.NUMBER
                            PlSqlGrammar.CHARACTER_DATAYPE -> ActualKind.STRING
                            PlSqlGrammar.BOOLEAN_DATATYPE -> ActualKind.BOOLEAN
                            PlSqlGrammar.DATE_DATATYPE -> ActualKind.DATE.takeUnless { written.hasDirectChildren(PlSqlKeyword.INTERVAL) }
                            else -> null
                        }
                        Parameter(normalizeIdentifier(parameterName.tokenOriginalValue), parameter.hasDirectChildren(PlSqlGrammar.DEFAULT_VALUE_ASSIGNMENT), kind)
                    }.filter { it.name != "SELF" }
                val start = member.getFirstAncestorOrNull(PlSqlGrammar.TYPE_ELEMENT_SPEC) ?: member
                MethodPosition(fileId, typeKey, start.tokenLine, start.token.column) to
                    Method(name, "$typeKey.$name${BodyGlobals.signature(method)}", BodyGlobals.signature(method, withoutSelf = true),
                        member.hasDirectChildren(PlSqlKeyword.STATIC), method.type != PlSqlGrammar.PROCEDURE_DECLARATION,
                        member.type == PlSqlGrammar.TYPE_CONSTRUCTOR, parameters)
            }

        /**
         * The declaration of the method [member] of a type specification or body (a `TYPE_SUBPROGRAM`, a
         * `MAP_ORDER_FUNCTION` or a `TYPE_CONSTRUCTOR`): its `PROCEDURE_DECLARATION`, `FUNCTION_DECLARATION`, or the
         * constructor itself; null for any other node.
         */
        fun methodOf(member: AstNode): AstNode? = when (member.type) {
            PlSqlGrammar.TYPE_SUBPROGRAM, PlSqlGrammar.MAP_ORDER_FUNCTION ->
                member.children.firstOrNull { it.type == PlSqlGrammar.PROCEDURE_DECLARATION || it.type == PlSqlGrammar.FUNCTION_DECLARATION }
            PlSqlGrammar.TYPE_CONSTRUCTOR -> member
            else -> null
        }

        /**
         * The key of a type named by [unitName]: `db:S.T`, with [defaultSchema] when no schema is written, else the
         * placeholder schema, as the entity keys: a type body without a known schema still knows its own type.
         */
        fun typeKey(unitName: AstNode?, defaultSchema: String?): String? {
            val written = unitName?.getChildren(PlSqlGrammar.IDENTIFIER_NAME)?.map { normalizeIdentifier(it.tokenOriginalValue) }.orEmpty()
            if (written.isEmpty()) return null
            val schema = if (written.size >= 2) written[written.size - 2] else defaultSchema ?: UNKNOWN_SCHEMA
            return dbKey(schema, written.last())
        }

        /** Source text that may specify an object type: worth the extra parse. */
        val MAY_SPECIFY_OBJECT = Regex("(?is)\\bcreate\\b.{0,80}?\\btype\\b.{0,200}?\\b(object|under)\\b")
    }
}

private val BINARY_NUMBERS = setOf(PlSqlKeyword.BINARY_FLOAT, PlSqlKeyword.BINARY_DOUBLE)
