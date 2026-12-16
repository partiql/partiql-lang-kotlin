/*
 * Copyright Amazon.com, Inc. or its affiliates.  All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 *  You may not use this file except in compliance with the License.
 * A copy of the License is located at:
 *
 *      http://aws.amazon.com/apache2.0/
 *
 *  or in the "license" file accompanying this file. This file is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific
 *  language governing permissions and limitations under the License.
 */

package org.partiql.ast.sql

import org.partiql.ast.Literal
import org.partiql.ast.expr.Expr
import org.partiql.ast.expr.ExprAnd
import org.partiql.ast.expr.ExprArray
import org.partiql.ast.expr.ExprBag
import org.partiql.ast.expr.ExprBetween
import org.partiql.ast.expr.ExprBoolTest
import org.partiql.ast.expr.ExprCall
import org.partiql.ast.expr.ExprCase
import org.partiql.ast.expr.ExprCast
import org.partiql.ast.expr.ExprCoalesce
import org.partiql.ast.expr.ExprExtract
import org.partiql.ast.expr.ExprInCollection
import org.partiql.ast.expr.ExprIsType
import org.partiql.ast.expr.ExprJsonExists
import org.partiql.ast.expr.ExprJsonParse
import org.partiql.ast.expr.ExprJsonQuery
import org.partiql.ast.expr.ExprJsonValue
import org.partiql.ast.expr.ExprLike
import org.partiql.ast.expr.ExprLit
import org.partiql.ast.expr.ExprMap
import org.partiql.ast.expr.ExprMatch
import org.partiql.ast.expr.ExprMissingPredicate
import org.partiql.ast.expr.ExprNot
import org.partiql.ast.expr.ExprNullIf
import org.partiql.ast.expr.ExprNullPredicate
import org.partiql.ast.expr.ExprOperator
import org.partiql.ast.expr.ExprOr
import org.partiql.ast.expr.ExprOverlaps
import org.partiql.ast.expr.ExprOverlay
import org.partiql.ast.expr.ExprParameter
import org.partiql.ast.expr.ExprPath
import org.partiql.ast.expr.ExprPosition
import org.partiql.ast.expr.ExprQuerySet
import org.partiql.ast.expr.ExprRowValue
import org.partiql.ast.expr.ExprSessionAttribute
import org.partiql.ast.expr.ExprStruct
import org.partiql.ast.expr.ExprSubstring
import org.partiql.ast.expr.ExprTrim
import org.partiql.ast.expr.ExprValues
import org.partiql.ast.expr.ExprVarRef
import org.partiql.ast.expr.ExprVariant
import org.partiql.ast.expr.ExprWindow
import org.partiql.ast.expr.ExprWindowFunction

/**
 * Precedence levels of PartiQL expressions, for printers that need to know when an operand must be wrapped in
 * parentheses to parse back the same way.
 *
 * The levels follow the nesting of the expression rules in PartiQLParser.g4, from loosest to tightest: `exprOr`,
 * `exprAnd`, `exprNot`, `exprBoolTest`, `exprPredicate`, `mathOp00` to `mathOp03`, `valueExpr` and `exprPrimary`.
 * A printer wraps an operand when [of] the operand is less than the level its position requires.
 *
 * Only the relative order of the levels is stable. Their values may change when a level is added, so compare them
 * with each other and don't store them.
 *
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated("This feature is experimental and is subject to change.")
@Suppress("DEPRECATION") // ExprWindow is deprecated but still printable by subclasses.
public object SqlPrecedence {

    /** A position that takes any expression, such as a function argument. */
    @JvmField public val ANY: Int = 0
    @JvmField public val OR: Int = 1
    @JvmField public val AND: Int = 2
    @JvmField public val NOT: Int = 3

    /** `IS [NOT] TRUE`, `FALSE` or `UNKNOWN`. */
    @JvmField public val BOOL_TEST: Int = 4

    /** Comparisons, `IN`, `LIKE`, `BETWEEN`, `OVERLAPS`, `IS [NOT] NULL`, `IS [NOT] MISSING` and `IS <type>`. */
    @JvmField public val PREDICATE: Int = 5

    /** Infix operators other than arithmetic and comparison, such as `||`. */
    @JvmField public val OTHER_BINARY: Int = 6

    /** Prefix operators other than a sign. */
    @JvmField public val OTHER_PREFIX: Int = 7
    @JvmField public val ADDITIVE: Int = 8
    @JvmField public val MULTIPLICATIVE: Int = 9

    /** Unary `+` and `-`, and negative number literals. */
    @JvmField public val SIGN: Int = 10

    /** Literals, variables, paths, calls, constructors and other expressions with their own closing token. */
    @JvmField public val PRIMARY: Int = 11

    /**
     * Returns the precedence level of [node].
     *
     * A query expression and `VALUES` have no closing token of their own, so they return [ANY] and must be wrapped in
     * every nested position. So does `LIKE ... ESCAPE`, because its escape expression runs to the end of the input.
     *
     * An expression type this table doesn't know, such as a subclass of [Expr] outside this library, returns [ANY],
     * so printers always wrap it and its output still parses back the same way. A new built-in expression type should
     * be classified here so it doesn't get extra parentheses.
     */
    @JvmStatic
    public fun of(node: Expr): Int = when (node) {
        is ExprOr -> OR
        is ExprAnd -> AND
        is ExprNot -> NOT
        is ExprBoolTest -> BOOL_TEST
        is ExprLike -> if (node.escape != null) ANY else PREDICATE
        is ExprBetween, is ExprInCollection, is ExprNullPredicate, is ExprMissingPredicate, is ExprIsType,
        is ExprOverlaps -> PREDICATE
        is ExprOperator -> operator(node.symbol, unary = node.lhs == null)
        // The parser reads `-1` as a negative literal, which prints with its sign.
        is ExprLit -> if (isNegativeNumber(node.lit)) SIGN else PRIMARY
        is ExprQuerySet, is ExprValues -> ANY
        is ExprArray, is ExprBag, is ExprCall, is ExprCase, is ExprCast, is ExprCoalesce, is ExprExtract,
        is ExprJsonExists, is ExprJsonParse, is ExprJsonQuery, is ExprJsonValue, is ExprMap, is ExprMatch,
        is ExprNullIf, is ExprOverlay, is ExprParameter, is ExprPath, is ExprPosition, is ExprRowValue,
        is ExprSessionAttribute, is ExprStruct, is ExprSubstring, is ExprTrim, is ExprVarRef, is ExprVariant,
        is ExprWindowFunction, is ExprWindow -> PRIMARY
        else -> ANY
    }

    /**
     * Returns the lowest precedence the right operand of [node] can have without parentheses.
     *
     * A binary operator is left-associative, so its right operand must bind more tightly than it does. The operand of
     * a prefix operator must be primary: printers write the operator with no space after it, so `-(-1)` would
     * otherwise print as the comment `--1`, and `~(-1)` as the operator `~-` applied to `1`.
     */
    @JvmStatic
    public fun rhsMin(node: ExprOperator): Int = if (node.lhs != null) of(node) + 1 else PRIMARY

    private fun operator(symbol: String, unary: Boolean): Int = when (symbol) {
        "=", "<>", "!=", "<", ">", "<=", ">=" -> PREDICATE
        "+", "-" -> if (unary) SIGN else ADDITIVE
        "*", "/", "%" -> MULTIPLICATIVE
        else -> if (unary) OTHER_PREFIX else OTHER_BINARY
    }

    private fun isNegativeNumber(lit: Literal): Boolean = when (lit.code()) {
        Literal.INT_NUM, Literal.EXACT_NUM, Literal.APPROX_NUM -> lit.numberValue().startsWith("-")
        else -> false
    }
}
