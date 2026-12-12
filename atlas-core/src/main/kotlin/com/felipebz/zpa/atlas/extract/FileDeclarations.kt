//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlVisitorContext
import com.felipebz.zpa.api.semantics.*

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
        if (parent.type == PlSqlGrammar.RAISE_STATEMENT || parent.type == PlSqlGrammar.EXCEPTION_HANDLER || isPragmaTarget(name)) {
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
        val binding = visitor.nameBinding(first)
        return declaration(binding, dynamic)
    }

    /** The first argument of `PRAGMA EXCEPTION_INIT`, not its error code. */
    private fun isPragmaTarget(name: AstNode): Boolean {
        val parent = name.parentOrNull ?: return false
        return parent.type == PlSqlGrammar.EXCEPTION_INIT_PRAGMA &&
            parent.getFirstChildOrNull(PlSqlGrammar.VARIABLE_NAME, PlSqlGrammar.MEMBER_EXPRESSION) === name
    }

    /** A declaration of this file that [binding] names, or the one it only suggests; null when none of this file. */
    private fun declaration(binding: NameBinding, dynamic: Boolean = false): FileDeclaration? = when (binding) {
        is NameBinding.Local -> here(binding.declaration, dynamic)
        is NameBinding.ColumnOrLocal -> here(binding.declaration, dynamic)
        is NameBinding.Unknown -> binding.candidate?.let { here(it, dynamic) }
        is NameBinding.NothingLocal, is NameBinding.Unavailable -> null
    }

    private fun exception(name: AstNode, dynamic: Boolean): FileDeclaration? {
        val declared = when (val binding = visitor.exceptionBinding(name)) {
            is ExceptionBinding.Declared -> binding.exception
            is ExceptionBinding.Unknown -> binding.candidate
            else -> null
        } ?: return null
        val line = declared.line ?: return null
        val column = declared.column ?: return null
        return FileDeclaration(NameDeclarationKind.EXCEPTION, if (dynamic) null else at(line, column))
    }

    fun datatype(name: AstNode): FileDeclaration? {
        if (name.parent.type != PlSqlGrammar.ANCHORED_DATATYPE) return declaration(visitor.typeBinding(name))
        // declaredType follows an anchor to its final type, not the variable that the first segment names.
        return declaration(visitor.nameBinding(if (name.type == PlSqlGrammar.VARIABLE_NAME) name else name.firstChild))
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
