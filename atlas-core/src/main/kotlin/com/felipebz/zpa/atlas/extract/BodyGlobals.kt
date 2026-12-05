//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlKeyword
import com.felipebz.zpa.api.semantics.DeclaredField
import com.felipebz.zpa.api.semantics.NameDeclarationKind
import com.felipebz.zpa.api.semantics.Uncertainty
import com.felipebz.zpa.api.semantics.UsageEvidence
import com.felipebz.zpa.atlas.model.*

/**
 * The variables and constants a package body declares in its own declare section, outside any subprogram: globals the
 * whole body shares for the session, private to it. Each is an entity of the kind of the spec's (`PACKAGE_VARIABLE`,
 * `PACKAGE_CONSTANT`), a child of its package, keyed `db:S.PKG.NAME@BODY`: the body suffix the index gives a body's
 * routines, so that a name the body redeclares from its spec (Oracle compiles it, and fails where the name is used)
 * keeps the spec's entity and adds the body's beside it. A second declaration of a name in the same body adds `#2`.
 *
 * Their uses are read from zpa's name binding ([BoundNames]): a name whose binding is the declaration of one of them
 * is a use of its entity, so a local of a subprogram that hides a global takes its own uses.
 *
 * The types the body declares there (record, collection, ref cursor, subtype) follow the same rule: a `TYPE` entity
 * `db:S.PKG.T@BODY`, a child of the package, whose datatype uses are read from zpa's name binding too. A record type's
 * fields are zpa's ([recordFields]): each a `RECORD_FIELD` entity `db:S.PKG.T@BODY.F`, a child of the type, found by
 * [fieldAt] where zpa's field binding places it.
 */
internal class BodyGlobals(
    /** The facts of the file being walked: the entities and relations the declarations add. */
    private val state: FileState,
    private val bound: BoundNames,
    private val recordFields: (AstNode) -> List<DeclaredField>?
) {
    /** One global: its entity, its declaration node and name, and the unit (the package body) it is declared in. */
    class Global(val key: String, val packageKey: String, val body: AstNode, val node: AstNode, val name: AstNode, val unitIndex: Int, val partial: Boolean)

    /** A body type or one of its fields, declared in the package body of [packageKey]. */
    class Member(val key: String, val packageKey: String, val node: AstNode, val name: AstNode, val unitIndex: Int, val partial: Boolean)

    val declared = ArrayList<Global>()

    /** The body types and their fields, each type before its fields. */
    val types = ArrayList<Member>()

    /**
     * A subprogram nested in a routine, or a method of a type body: its entity [key], its declaration [node] and [name],
     * and the [container] the occurrences around its declaration have (the routine, or the type).
     */
    class Subprogram(val key: String, val container: String, val node: AstNode, val name: AstNode, val unitIndex: Int, val partial: Boolean)

    /** The nested subprograms and methods registered, in the order of their declarations. */
    val subprograms = ArrayList<Subprogram>()

    /**
     * Registers [routine] (a method of a type body, a `PROCEDURE_DECLARATION`, `FUNCTION_DECLARATION` or
     * `TYPE_CONSTRUCTOR`) as the entity [key], a child of [typeKey], registered where its name is ([BoundNames.addSubprogram]).
     */
    fun declareMethod(routine: AstNode, key: String, typeKey: String, schema: String?, unitIndex: Int, partial: Boolean) {
        val name = routine.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME) ?: return
        register(Subprogram(key, typeKey, routine, name, unitIndex, partial), typeKey, schema)
    }

    /** Adds the entity of [subprogram], a child of [parentKey], registered where its name is. */
    private fun register(subprogram: Subprogram, parentKey: String, schema: String?) {
        val key = subprogram.key
        val kind = if (subprogram.node.type == PlSqlGrammar.PROCEDURE_DECLARATION) EntityKind.PROCEDURE else EntityKind.FUNCTION
        state.entities += EntityFact(key, kind, schema, normalizeIdentifier(subprogram.name.tokenOriginalValue), parentKey, displayOf(key), external = false,
            precedence = Precedence.DECLARED)
        state.relations += RelationFact(parentKey, RelationKind.CONTAINS, key)
        if (bound.addSubprogram(subprogram.name.token.line, subprogram.name.token.column, key)) subprograms += subprogram
    }

    private val fieldsByStart = HashMap<Pair<Int, Int>, String>()

    /** The field entity of a body record type whose name zpa places at [line] and [column] of this file, or null. */
    fun fieldAt(line: Int, column: Int): String? = fieldsByStart[line to column]

    /**
     * Registers the globals and types of [body] (a `CREATE_PACKAGE_BODY`) of the package [packageKey] in [schema]: their
     * entities and `CONTAINS` relations in the file's [state]. Exceptions declared like variables are left out. A package of a
     * Forms module, which zpa's project does not declare, registers its specification's the same way, with an empty
     * [suffix].
     */
    fun declare(body: AstNode, packageKey: String, schema: String?, unitIndex: Int, partial: Boolean, suffix: String = "@BODY") {
        val used = HashMap<String, Int>()
        fun entity(key: String, kind: EntityKind, name: String, parentKey: String) {
            state.entities += EntityFact(key, kind, schema, name, parentKey, displayOf(key), external = false, precedence = Precedence.DECLARED)
            state.relations += RelationFact(parentKey, RelationKind.CONTAINS, key)
        }
        for (item in body.getFirstChildOrNull(PlSqlGrammar.DECLARE_SECTION)?.children.orEmpty()) {
            val name = declaredName(item) ?: continue
            val type = item.type in TYPE_DECLARATIONS
            val normalized = normalizeIdentifier(name.tokenOriginalValue)
            val count = (used[normalized] ?: 0) + 1
            used[normalized] = count
            val key = "$packageKey.$normalized$suffix" + if (count > 1) "#$count" else ""
            if (type) {
                entity(key, EntityKind.TYPE, normalized, packageKey)
                types += Member(key, packageKey, item, name, unitIndex, partial)
                bound.add(NameDeclarationKind.TYPE, name.token.line, name.token.column, key)
                if (item.type == PlSqlGrammar.RECORD_DECLARATION) fields(item, key, packageKey, unitIndex, partial, ::entity)
                continue
            }
            val kind = if (item.hasDirectChildren(PlSqlKeyword.CONSTANT)) EntityKind.PACKAGE_CONSTANT else EntityKind.PACKAGE_VARIABLE
            entity(key, kind, normalized, packageKey)
            declared += Global(key, packageKey, body, item, name, unitIndex, partial)
            bound.add(NameDeclarationKind.VARIABLE, name.token.line, name.token.column, key)
        }
    }

    /**
     * Where the declarations of a routine go ([declareRoutine]): [container], the entity they are found in (the routine,
     * or for a method of a type body, the type), whose key their definitions have as container; [keyBase], the key their
     * keys start with (the routine's key, or the type's or package's key and the routine's name and [signature]); and
     * [owner], the entity the routine's own declarations are children of (the routine, the method, or a Forms package
     * for its routines, which are no entities).
     */
    class RoutineKeys(val container: String, val keyBase: String, val owner: String = container)

    /**
     * Registers the variables, constants, types and nested subprograms a routine declares: in its own declare section, in
     * its inner blocks and in its nested subprograms. [routine] is the routine's node and [keys] where its declarations
     * go. Each is keyed `keyBase.NAME`, as a parameter
     * is, with each nested subprogram it is in between, by name and [signature] (`keyBase.HELPER(P_A IN NUMBER).NAME`),
     * so overloads keep apart whatever their order; the same key again (an inner block), or a key [taken] already (a
     * parameter's), adds `#2`. A nested subprogram is a `PROCEDURE` or `FUNCTION` entity under that same key
     * (`keyBase.HELPER(P_A IN NUMBER)`), a child of the routine or subprogram it is nested in, and the declarations
     * inside it are its children. A variable or constant is a `LOCAL_VARIABLE` or `LOCAL_CONSTANT`, a type is a `TYPE`
     * entity with its fields, as for the body's own. Cursors and exceptions are left out. Their uses are read as the body
     * globals' are, and their gaps come from [routine] as a body global's come from its body.
     */
    fun declareRoutine(routine: AstNode, keys: RoutineKeys, schema: String?, unitIndex: Int, partial: Boolean, taken: (String) -> Boolean) {
        RoutineDeclarations(routine, keys.container, schema, unitIndex, partial, taken).visit(routine, keys.keyBase, keys.owner)
    }

    /** The declarations of one routine as [declareRoutine] registers them, with the keys given so far. */
    private inner class RoutineDeclarations(
        private val routine: AstNode, private val parentKey: String, private val schema: String?, private val unitIndex: Int,
        private val partial: Boolean, private val taken: (String) -> Boolean
    ) {
        private val used = HashSet<String>()

        /**
         * Registers every declare section under [node], an inner block's included, as children of [owner]; a nested
         * subprogram adds its name to [prefix] and is the owner of what it declares.
         */
        fun visit(node: AstNode, prefix: String, owner: String) {
            for (child in node.children) {
                when (child.type) {
                    PlSqlGrammar.DECLARE_SECTION -> {
                        section(child, prefix, owner)
                        visit(child, prefix, owner)
                    }
                    PlSqlGrammar.PROCEDURE_DECLARATION, PlSqlGrammar.FUNCTION_DECLARATION -> visitSubprogram(child, prefix, owner)
                    else -> visit(child, prefix, owner)
                }
            }
        }

        /**
         * Registers the nested subprogram [subprogram] under its name and signature after [prefix], then visits it; a
         * forward declaration (no body) is no entity of its own: a call zpa binds to it is a call of the definition, which
         * has the same key. Nothing when it has no name.
         */
        private fun visitSubprogram(subprogram: AstNode, prefix: String, owner: String) {
            val name = subprogram.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME) ?: return
            val key = "$prefix.${normalizeIdentifier(name.tokenOriginalValue)}${signature(subprogram)}"
            if (!isDefinition(subprogram)) {
                bound.addSubprogram(name.token.line, name.token.column, key)
                return
            }
            register(Subprogram(key, parentKey, subprogram, name, unitIndex, partial), owner, schema)
            visit(subprogram, key, key)
        }

        /** Registers the variables, constants and types of the declare section [section], keyed after [prefix], children of [owner]. */
        private fun section(section: AstNode, prefix: String, owner: String) {
            for (item in section.children) {
                val name = declaredName(item) ?: continue
                val type = item.type in TYPE_DECLARATIONS
                val normalized = normalizeIdentifier(name.tokenOriginalValue)
                val key = uniqueKey("$prefix.$normalized")
                used += key
                if (type) registerType(item, name, key, normalized, owner) else registerVariable(item, name, key, normalized, owner)
            }
        }

        /** [base], or with the first `#2` on that is neither used in this routine nor [taken]. */
        private fun uniqueKey(base: String): String {
            var count = 1
            while ((if (count == 1) base else "$base#$count").let { it in used || taken(it) }) count++
            return if (count == 1) base else "$base#$count"
        }

        /** Registers the type [item] named [name], a child of [owner], with a record type's fields. */
        private fun registerType(item: AstNode, name: AstNode, key: String, normalized: String, owner: String) {
            entity(key, EntityKind.TYPE, normalized, owner)
            types += Member(key, parentKey, item, name, unitIndex, partial)
            bound.add(NameDeclarationKind.TYPE, name.token.line, name.token.column, key)
            if (item.type == PlSqlGrammar.RECORD_DECLARATION) fields(item, key, parentKey, unitIndex, partial, ::entity)
        }

        /** Registers the variable or constant [item] named [name], a child of [owner]. */
        private fun registerVariable(item: AstNode, name: AstNode, key: String, normalized: String, owner: String) {
            val kind = if (item.hasDirectChildren(PlSqlKeyword.CONSTANT)) EntityKind.LOCAL_CONSTANT else EntityKind.LOCAL_VARIABLE
            entity(key, kind, normalized, owner)
            declared += Global(key, parentKey, routine, item, name, unitIndex, partial)
            bound.add(NameDeclarationKind.VARIABLE, name.token.line, name.token.column, key)
        }

        /** Adds the entity [key] and its `CONTAINS` relation from [parentKey]. */
        private fun entity(key: String, kind: EntityKind, name: String, parentKey: String) {
            state.entities += EntityFact(key, kind, schema, name, parentKey, displayOf(key), external = false, precedence = Precedence.DECLARED)
            state.relations += RelationFact(parentKey, RelationKind.CONTAINS, key)
        }
    }

    /** The fields zpa gives the record type [record] (whose entity is [typeKey]), each at its written declaration. */
    private fun fields(record: AstNode, typeKey: String, packageKey: String, unitIndex: Int, partial: Boolean, entity: (String, EntityKind, String, String) -> Unit) {
        val name = record.getFirstChild(PlSqlGrammar.IDENTIFIER_NAME)
        val written = record.getChildren(PlSqlGrammar.RECORD_FIELD_DECLARATION).associateBy { it.token.line to it.token.column }
        for (field in recordFields(name).orEmpty()) {
            val at = field.declaration.line to field.declaration.column
            val node = written[at] ?: continue
            val fieldName = normalizeIdentifier(field.name)
            val key = "$typeKey.$fieldName"
            if (fieldsByStart.putIfAbsent(at, key) != null) continue
            entity(key, EntityKind.RECORD_FIELD, fieldName, typeKey)
            types += Member(key, packageKey, node, node.getFirstChild(PlSqlGrammar.IDENTIFIER_NAME), unitIndex, partial)
        }
    }

    /**
     * The globals whose recorded uses may be incomplete, with what may hold the others, from zpa alone: the reasons of
     * the global's [UsageEvidence.Unknown] (no use zpa is sure of, and a name or region it could not decide), and what
     * [regionUncertainty] says the analysis cannot see in the package body, the global's whole scope (a `$IF`, a
     * substitution, recovered or discarded text: names there may be uses zpa left undecided).
     *
     * Left out: a name in SQL that may be a column (the index records it, `UNVERIFIED`), and visibility outside the file
     * (a body global has none). A global zpa proves unused, or whose uses it decided in a complete body, has no gap.
     */
    fun gaps(usageEvidence: (AstNode) -> UsageEvidence, regionUncertainty: (AstNode) -> Set<Uncertainty>?): List<UsesGapFact> {
        val bodies = HashMap<AstNode, Set<Uncertainty>>()
        return declared.mapNotNull { global ->
            val reasons = sortedSetOf<Uncertainty>()
            (usageEvidence(global.node) as? UsageEvidence.Unknown)?.let { reasons += it.reasons }
            reasons += bodies.getOrPut(global.body) { regionUncertainty(global.body).orEmpty() }
            reasons -= NOT_GAPS
            if (reasons.isEmpty()) null else UsesGapFact(global.key, reasons.map { it.name })
        }
    }

    companion object {
        /**
         * The written signature of a subprogram or method [node] (a `PROCEDURE_DECLARATION`, `FUNCTION_DECLARATION` or
         * `TYPE_CONSTRUCTOR`), as a key segment after its name: its parameters as a subprogram key writes them,
         * `(P_A IN NUMBER,P_B OUT VARCHAR2)`, and a function's ` RETURN` type. Overloads differ in it, so their
         * declarations get keys of their own whatever their order in the file. [withoutSelf] leaves a method's `SELF`
         * parameter out, which its specification and its body may write or not.
         */
        fun signature(node: AstNode, withoutSelf: Boolean = false): String {
            val parameters = (node.getFirstChildOrNull(PlSqlGrammar.PARAMETER_DECLARATIONS) ?: node).getChildren(PlSqlGrammar.PARAMETER_DECLARATION)
                .filter { !withoutSelf || normalizeIdentifier(it.getFirstChild(PlSqlGrammar.IDENTIFIER_NAME).tokenOriginalValue) != "SELF" }
            val list = parameters.joinToString(",", "(", ")") { parameter ->
                val name = normalizeIdentifier(parameter.getFirstChild(PlSqlGrammar.IDENTIFIER_NAME).tokenOriginalValue)
                val mode = when {
                    !parameter.hasDirectChildren(PlSqlKeyword.OUT) -> "IN"
                    parameter.hasDirectChildren(PlSqlKeyword.IN) -> "IN OUT"
                    else -> "OUT"
                }
                "$name $mode ${parameter.getFirstChildOrNull(PlSqlGrammar.DATATYPE)?.let(::typeText).orEmpty()}"
            }
            val returns = if (node.type == PlSqlGrammar.FUNCTION_DECLARATION) node.getFirstChildOrNull(PlSqlGrammar.DATATYPE)?.let { " RETURN ${typeText(it)}" }.orEmpty() else ""
            return list + returns
        }

        /**
         * The name of the variable, constant or type the declare section's [item] declares, which is an entity; null for
         * any other item (an exception declared like a variable, a cursor, a subprogram).
         */
        fun declaredName(item: AstNode): AstNode? {
            if (item.type !in TYPE_DECLARATIONS && (item.type != PlSqlGrammar.VARIABLE_DECLARATION || item.hasDirectChildren(PlSqlKeyword.EXCEPTION))) return null
            return item.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME)
        }

        /** A datatype as written, upper-cased, a space only between two words (`VARCHAR2(10)`, `PKG.T%TYPE`, `REF T`). */
        private fun typeText(datatype: AstNode): String {
            val text = StringBuilder()
            for (token in datatype.tokens) {
                val value = token.originalValue.uppercase()
                if (text.isNotEmpty() && text.last().isLetterOrDigit() && value.first().isLetterOrDigit()) text.append(' ')
                text.append(value)
            }
            return text.toString()
        }

        /** What the index records anyway, or what cannot apply to a name of the file: never a gap. */
        val NOT_GAPS = setOf(Uncertainty.SQL_NAME_MAY_BE_COLUMN, Uncertainty.VISIBLE_OUTSIDE_FILE)

        /** Whether the subprogram declaration [node] has a body: not a forward declaration. */
        fun isDefinition(node: AstNode): Boolean = node.hasDirectChildren(PlSqlKeyword.IS) || node.hasDirectChildren(PlSqlKeyword.AS)

        /** The declarations of a type in a declare section. */
        private val TYPE_DECLARATIONS = setOf(
            PlSqlGrammar.RECORD_DECLARATION, PlSqlGrammar.TABLE_OF_DECLARATION, PlSqlGrammar.VARRAY_DECLARATION,
            PlSqlGrammar.REF_CURSOR_DECLARATION, PlSqlGrammar.CUSTOM_SUBTYPE
        )
    }
}
