//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlKeyword
import com.felipebz.zpa.api.PlSqlVisitorContext
import com.felipebz.zpa.api.semantics.*
import com.felipebz.zpa.api.squid.SemanticAstNode

internal class FileDeclaration(val kind: NameDeclarationKind, val node: AstNode?) {
    private val owner = node?.parentOrNull?.let { if (it.type == PlSqlGrammar.DECLARE_SECTION) it.parentOrNull else it }
    val specification = owner?.type == PlSqlGrammar.CREATE_PACKAGE
    val subprogram = kind == NameDeclarationKind.PROCEDURE || kind == NameDeclarationKind.FUNCTION
    val local = when {
        specification || owner?.type == PlSqlGrammar.COMPILATION_UNIT || node?.type in FILE_UNITS -> false
        subprogram -> node?.type != PlSqlGrammar.TYPE_CONSTRUCTOR && owner?.type != PlSqlGrammar.CREATE_PACKAGE_BODY
        else -> true
    }
    val packageName = node?.type == PlSqlGrammar.CREATE_PACKAGE || node?.type == PlSqlGrammar.CREATE_PACKAGE_BODY
}

/** Positions are local to a tree. Declarations in a different file go through the project, never this map. */
internal class FileDeclarations(private val visitor: PlSqlVisitorContext, private val root: AstNode) {
    private val nodes by lazy(LazyThreadSafetyMode.NONE) {
        val result = HashMap<Long, AstNode>()
        for (node in root.getDescendants(*DECLARATIONS)) {
            val name = node.getFirstChildOrNull(PlSqlGrammar.IDENTIFIER_NAME, PlSqlGrammar.UNIT_NAME) ?: continue
            val start = name.lastToken
            result.putIfAbsent(position(start.line, start.column), node)
        }
        result
    }

    fun at(line: Int, column: Int): AstNode? = nodes[position(line, column)]

    private fun position(line: Int, column: Int) = (line.toLong() shl 32) or column.toLong()

    private fun here(declaration: NameDeclaration, dynamic: Boolean = false): FileDeclaration? {
        if (declaration.fileId != null) return null
        return FileDeclaration(declaration.kind, if (dynamic) null else at(declaration.line, declaration.column))
    }

    fun first(name: AstNode, call: CallBinding?, context: Context): FileDeclaration? {
        val dynamic = context.dynamic != null
        val parent = name.parent
        if (parent.type == PlSqlGrammar.RAISE_STATEMENT || parent.type == PlSqlGrammar.EXCEPTION_HANDLER) {
            return exception(name, dynamic)
        }
        // A cursor qualified by the routine or block that declares it (`OPEN p_load.lines`, `FOR r IN p_load.lines(1)`).
        if (name.type == PlSqlGrammar.MEMBER_EXPRESSION) {
            val cursor = visitor.cursorBinding(name)
            if (cursor is CursorBinding.Local) here(cursor.declaration, dynamic)?.takeIf { it.local }?.let { return it }
        }
        if (name.type == PlSqlGrammar.VARIABLE_NAME && call is CallBinding.Local) {
            (call.selected ?: call.candidates.firstOrNull())?.let { return here(it, dynamic) }
        }
        val first = if (name.type == PlSqlGrammar.VARIABLE_NAME) name else name.firstChild
        return when (val binding = visitor.nameBinding(first)) {
            is NameBinding.Local -> here(binding.declaration, dynamic)
            is NameBinding.ColumnOrLocal -> here(binding.declaration, dynamic)
            is NameBinding.NothingLocal -> null
            is NameBinding.Unknown, is NameBinding.Unavailable ->
                if (call is CallBinding.Project || call is CallBinding.Method) null else attached(first)
        }
    }

    private fun exception(name: AstNode, dynamic: Boolean): FileDeclaration? {
        return when (val binding = visitor.exceptionBinding(name)) {
            is ExceptionBinding.Declared -> {
                val line = binding.exception.line ?: return null
                val column = binding.exception.column ?: return null
                FileDeclaration(NameDeclarationKind.EXCEPTION, if (dynamic) null else at(line, column))
            }
            is ExceptionBinding.Unknown, is ExceptionBinding.Unavailable ->
                attached(if (name.type == PlSqlGrammar.VARIABLE_NAME) name else name.firstChild)
            is ExceptionBinding.Predefined, ExceptionBinding.NotLocal, ExceptionBinding.Invalid -> null
        }
    }

    fun datatype(name: AstNode): FileDeclaration? {
        if (name.parent.type != PlSqlGrammar.ANCHORED_DATATYPE) {
            return when (val binding = visitor.typeBinding(name)) {
                is NameBinding.Local -> here(binding.declaration)
                // The specification and body can both declare the type. Do not pick the specification by default.
                is NameBinding.Unknown -> attached(name)?.takeIf { it.kind == NameDeclarationKind.TYPE }
                else -> null
            }
        }
        if (name.parent.lastChild.type == PlSqlKeyword.ROWTYPE) {
            when (val cursor = visitor.cursorBinding(name)) {
                is CursorBinding.Local -> return here(cursor.declaration)
                is CursorBinding.Project -> return null
                else -> Unit
            }
        }
        // declaredType follows an anchor to its final type, not the variable that the first segment names.
        val first = if (name.type == PlSqlGrammar.VARIABLE_NAME) name else name.firstChild
        val declaration = attached(first) ?: return null
        return declaration.takeUnless { declared -> generateSequence(name.parent) { it.parentOrNull }.any { it === declared.node } }
    }

    /**
     * The declaration attached by the parser when zpa's read queries do not identify it: the first segment of a
     * `%TYPE` or `%ROWTYPE` anchor, a cursor variable in `OPEN … FOR`, `FETCH` or `CLOSE`, the exception in
     * `PRAGMA EXCEPTION_INIT`, or a name in code zpa cannot see in full.
     */
    private fun attached(first: AstNode): FileDeclaration? {
        if (first !is SemanticAstNode) return null
        val node = first.symbol?.node?.parentOrNull ?: return null
        val kind = when (node.type) {
            PlSqlGrammar.PARAMETER_DECLARATION, PlSqlGrammar.CURSOR_PARAMETER_DECLARATION -> NameDeclarationKind.PARAMETER
            PlSqlGrammar.VARIABLE_DECLARATION, PlSqlGrammar.ITERAND_DECLARATION -> NameDeclarationKind.VARIABLE
            PlSqlGrammar.CURSOR_DECLARATION -> NameDeclarationKind.CURSOR
            PlSqlGrammar.RECORD_DECLARATION, PlSqlGrammar.TABLE_OF_DECLARATION, PlSqlGrammar.VARRAY_DECLARATION, PlSqlGrammar.CUSTOM_SUBTYPE -> NameDeclarationKind.TYPE
            PlSqlGrammar.EXCEPTION_DECLARATION -> NameDeclarationKind.EXCEPTION
            PlSqlGrammar.FUNCTION_DECLARATION -> NameDeclarationKind.FUNCTION
            PlSqlGrammar.PROCEDURE_DECLARATION -> NameDeclarationKind.PROCEDURE
            else -> return null
        }
        return FileDeclaration(kind, node)
    }
}

private val FILE_UNITS = setOf(
    PlSqlGrammar.CREATE_PROCEDURE, PlSqlGrammar.CREATE_FUNCTION, PlSqlGrammar.CREATE_PACKAGE, PlSqlGrammar.CREATE_PACKAGE_BODY,
    PlSqlGrammar.CREATE_TYPE, PlSqlGrammar.CREATE_TYPE_BODY, PlSqlGrammar.CREATE_TRIGGER
)

private val DECLARATIONS = TypeShapes.DECLARATIONS + FILE_UNITS + arrayOf(
    PlSqlGrammar.PROCEDURE_DECLARATION, PlSqlGrammar.FUNCTION_DECLARATION, PlSqlGrammar.TYPE_CONSTRUCTOR,
    PlSqlGrammar.EXCEPTION_DECLARATION, PlSqlGrammar.ITERAND_DECLARATION
)
