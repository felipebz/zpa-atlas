//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.PlSqlPunctuator

/*
 * Binary `+`, `-` and `||` have the same precedence and group from left to right: `a || b + c` is `(a || b) + c`. Once a
 * `||` appears, zpa keeps the rest of the run in one `CONCATENATION_EXPRESSION`, its operators in order. Each run of
 * `||`, or of `+` and `-`, takes the value of what precedes it as its first operand, and the last run decides what the
 * whole is: a number when it is `+` or `-`, a text when it is `||`.
 */

/** Whether [node] is a concatenation that also adds or subtracts (`a || b + c`). */
internal fun isMixedConcatenation(node: AstNode): Boolean =
    node.type == PlSqlGrammar.CONCATENATION_EXPRESSION && node.children.any(::isAdditiveOperator)

/** Whether [node] is a concatenation whose last run adds or subtracts (`a || b + c`): a number. */
internal fun isArithmeticConcatenation(node: AstNode): Boolean =
    node.type == PlSqlGrammar.CONCATENATION_EXPRESSION && node.numberOfChildren >= 3 && isAdditiveOperator(node.children[node.numberOfChildren - 2])

/**
 * The operands of the last run of `||` of the concatenation [node]: all its operands when it only concatenates; after
 * a `+` or `-`, the operands that follow the run's first operand, which is everything before the run
 * (`d` of `a || b + c || d`).
 */
internal fun concatenatedOperands(node: AstNode): List<AstNode> {
    val children = node.children
    val lastAdditive = children.indexOfLast(::isAdditiveOperator)
    return (if (lastAdditive < 0) children else children.drop(lastAdditive + 2)).filter { it.type != PlSqlGrammar.CONCATENATION_OPERATOR }
}

private fun isAdditiveOperator(node: AstNode) = node.type == PlSqlPunctuator.PLUS || node.type == PlSqlPunctuator.MINUS
