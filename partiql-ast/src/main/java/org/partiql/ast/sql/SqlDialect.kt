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

import org.partiql.ast.Ast.exprVarRef
import org.partiql.ast.AstNode
import org.partiql.ast.AstVisitor
import org.partiql.ast.DataType
import org.partiql.ast.Exclude
import org.partiql.ast.ExcludePath
import org.partiql.ast.ExcludeStep
import org.partiql.ast.From
import org.partiql.ast.FromExpr
import org.partiql.ast.FromJoin
import org.partiql.ast.FromType
import org.partiql.ast.GroupBy
import org.partiql.ast.GroupByStrategy
import org.partiql.ast.Identifier
import org.partiql.ast.Identifier.Simple
import org.partiql.ast.Identifier.regular
import org.partiql.ast.IntervalQualifier
import org.partiql.ast.JoinType
import org.partiql.ast.Let
import org.partiql.ast.Literal
import org.partiql.ast.Nulls
import org.partiql.ast.Order
import org.partiql.ast.OrderBy
import org.partiql.ast.Query
import org.partiql.ast.QueryBody
import org.partiql.ast.SelectItem
import org.partiql.ast.SelectList
import org.partiql.ast.SelectPivot
import org.partiql.ast.SelectStar
import org.partiql.ast.SelectValue
import org.partiql.ast.SetOp
import org.partiql.ast.SetOpType
import org.partiql.ast.SetQuantifier
import org.partiql.ast.Sort
import org.partiql.ast.WindowClause
import org.partiql.ast.WindowFunctionNullTreatment
import org.partiql.ast.WindowFunctionType
import org.partiql.ast.WindowPartition
import org.partiql.ast.WindowSpecification
import org.partiql.ast.With
import org.partiql.ast.WithListElement
import org.partiql.ast.ddl.CreateTable
import org.partiql.ast.dml.Delete
import org.partiql.ast.dml.Insert
import org.partiql.ast.dml.Replace
import org.partiql.ast.dml.Update
import org.partiql.ast.dml.Upsert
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
import org.partiql.ast.expr.ExprWindowFunction
import org.partiql.ast.expr.JsonBehavior
import org.partiql.ast.expr.JsonPassing
import org.partiql.ast.expr.JsonQuotes
import org.partiql.ast.expr.JsonWrapper
import org.partiql.ast.expr.PathStep
import org.partiql.ast.expr.TruthValue

/**
 * SqlDialect represents the base behavior for transforming an [AstNode] tree into a [SqlBlock] tree.
 */
public abstract class SqlDialect : AstVisitor<SqlBlock, SqlBlock>() {

    public companion object {

        /**
         * Standard [AstNode] conversion with default parameters.
         */
        @JvmStatic
        public val STANDARD: SqlDialect = object : SqlDialect() {}
    }

    /**
     * Default entry-point, can also be us.
     */
    public fun transform(node: AstNode): SqlBlock {
        val head = SqlBlock.none()
        node.accept(this, head)
        return head
    }

    override fun defaultReturn(node: AstNode, tail: SqlBlock): SqlBlock =
        throw UnsupportedOperationException("Cannot print $node")

    // STATEMENTS

    override fun visitQuery(node: Query, tail: SqlBlock): SqlBlock = visitExpr(node.expr, tail)

    // IDENTIFIERS & PATHS

    /**
     * Prints [node] where it is nested inside another expression or clause.
     *
     * A query expression ([ExprQuerySet]) and a table value constructor ([ExprValues]) are always wrapped in
     * parentheses, because neither has a closing token of its own. When [operator] is true, an [ExprOperator] is
     * wrapped too. An operand that needs more grouping because of operator precedence is wrapped before this function
     * is called.
     *
     * A subclass that overrides this function controls how these nodes print in every nested position.
     *
     * @param node the nested expression.
     * @param tail the block to append to.
     * @param operator true if [node] is an operand of an [ExprOperator].
     */
    public open fun visitExprWrapped(node: Expr, tail: SqlBlock, operator: Boolean = false): SqlBlock = when {
        node is ExprQuerySet || node is ExprValues -> {
            var t = tail
            t = t concat "("
            t = visit(node, t)
            t = t concat ")"
            t
        }
        node is ExprOperator && operator -> {
            var t = tail
            t = t concat "("
            t = visit(node, t)
            t = t concat ")"
            t
        }
        else -> visitExpr(node, tail)
    }

    /**
     * Prints [node] as an operand whose grammar position requires a precedence of at least [min], and wraps it in
     * parentheses when it binds less tightly. See [Precedence].
     */
    private fun visitOperand(node: Expr, tail: SqlBlock, min: Int, operator: Boolean = false): SqlBlock {
        if (precedence(node) >= min || node is ExprQuerySet || node is ExprValues || (operator && node is ExprOperator)) {
            return visitExprWrapped(node, tail, operator)
        }
        var t = tail concat "("
        t = visitExprWrapped(node, t)
        return t concat ")"
    }

    override fun visitIdentifierSimple(node: Simple, tail: SqlBlock): SqlBlock = tail concat node.sql()

    override fun visitIdentifier(node: Identifier, tail: SqlBlock): SqlBlock {
        val path = when (node.hasQualifier()) {
            true -> {
                val qualifier = node.qualifier.fold("") { acc, part -> acc + "${part.sql()}." }
                qualifier + node.identifier.sql()
            }
            false -> node.identifier.sql()
        }
        return tail concat path
    }

    override fun visitExclude(node: Exclude, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat " EXCLUDE "
        t = t concat list(start = null, end = null) { node.excludePaths }
        return t
    }

    override fun visitExcludePath(node: ExcludePath, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprVarRef(node.root, t)
        t = t concat list(delimiter = null, start = null, end = null) { node.excludeSteps }
        return t
    }

    override fun visitExcludeStepCollIndex(node: ExcludeStep.CollIndex, tail: SqlBlock): SqlBlock {
        return tail concat "[${node.index}]"
    }

    override fun visitExcludeStepStructWildcard(node: ExcludeStep.StructWildcard, tail: SqlBlock): SqlBlock {
        return tail concat ".*"
    }

    override fun visitExcludeStepStructField(node: ExcludeStep.StructField, tail: SqlBlock): SqlBlock {
        var t = tail concat "."
        t = visitIdentifierSimple(node.symbol, t)
        return t
    }

    override fun visitExcludeStepCollWildcard(node: ExcludeStep.CollWildcard, tail: SqlBlock): SqlBlock {
        return tail concat "[*]"
    }

    // Window Function Methods
    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitExprWindowFunction(node: ExprWindowFunction, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitWindowFunctionType(node.functionType, t)
        t = t concat " OVER "
        t = visitWindowSpecification(node.windowSpecification, t)
        return t
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionType(node: WindowFunctionType, tail: SqlBlock): SqlBlock {
        return node.accept(this, tail)
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeRank(node: WindowFunctionType.Rank, tail: SqlBlock): SqlBlock {
        return tail concat "RANK()"
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeDenseRank(node: WindowFunctionType.DenseRank, tail: SqlBlock): SqlBlock {
        return tail concat "DENSE_RANK()"
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypePercentRank(node: WindowFunctionType.PercentRank, tail: SqlBlock): SqlBlock {
        return tail concat "PERCENT_RANK()"
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeCumeDist(node: WindowFunctionType.CumeDist, tail: SqlBlock): SqlBlock {
        return tail concat "CUME_DIST()"
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeRowNumber(node: WindowFunctionType.RowNumber, tail: SqlBlock): SqlBlock {
        return tail concat "ROW_NUMBER()"
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeLead(node: WindowFunctionType.Lead, tail: SqlBlock): SqlBlock {
        return visitWindowFunctionTypeLeadOrLag("LEAD(", node.extent, node.offset, node.defaultValue, node.nullTreatment, tail)
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeAggregate(node: WindowFunctionType.Aggregate, tail: SqlBlock): SqlBlock {
        val f = node.function
        val name = f.identifier.text.lowercase()
        // The grammar only accepts the aggregate keywords for a window aggregate, so print a regular, unqualified
        // COUNT/SUM/AVG/MIN/MAX as the keyword; print any other name as an identifier (quoted if delimited).
        val isKeyword = !f.hasQualifier() && f.identifier.isRegular && name in setOf("count", "sum", "avg", "min", "max")
        var t = when (isKeyword) {
            true -> tail concat name.uppercase()
            false -> visitIdentifier(f, tail)
        }
        // COUNT(*) is represented by `count` with no arguments
        if (isKeyword && name == "count" && node.args.isEmpty()) {
            return t concat "(*)"
        }
        val setq = node.setq
        val start = if (setq != null) "(${setq.name()} " else "("
        t = t concat list(start) { node.args }
        return t
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowFunctionTypeLag(node: WindowFunctionType.Lag, tail: SqlBlock): SqlBlock {
        return visitWindowFunctionTypeLeadOrLag("LAG(", node.extent, node.offset, node.defaultValue, node.nullTreatment, tail)
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowPartition(node: WindowPartition, tail: SqlBlock): SqlBlock {
        return visitIdentifier(node.columnReference, tail)
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowSpecification(node: WindowSpecification, tail: SqlBlock): SqlBlock {
        val hasPartition = !node.partitionClause.isNullOrEmpty()
        val hasOrder = node.orderClause != null
        // A bare reference to a named window, e.g. `OVER w`
        if (node.existingName != null && !hasPartition && !hasOrder) {
            return visitIdentifierSimple(node.existingName!!, tail)
        }
        var t = tail concat "("
        // Existing window name refined by further clauses, e.g. `OVER (w ORDER BY y)`
        node.existingName?.let { existingName ->
            t = visitIdentifierSimple(existingName, t) concat " "
        }

        // PARTITION BY clause
        if (hasPartition) {
            t = t concat "PARTITION BY "
            t = t concat list(start = null, end = null) { node.partitionClause!! }
            if (hasOrder) {
                t = t concat " "
            }
        }

        // ORDER BY clause
        node.orderClause?.let { orderClause ->
            t = visitOrderBy(orderClause, t)
        }
        return t concat ")"
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowClause(node: WindowClause, tail: SqlBlock): SqlBlock {
        var t = tail concat "WINDOW "
        t = t concat list(start = null, end = null) { node.definitions }
        return t
    }

    @Deprecated("This feature is experimental and is subject to change.")
    override fun visitWindowDefinition(node: WindowClause.Definition, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitIdentifierSimple(node.name, t)
        t = t concat " AS "
        val spec = node.specification
        // A window definition must be parenthesized, even when it only references another window, e.g. `w2 AS (w1)`.
        if (spec.existingName != null && spec.partitionClause.isNullOrEmpty() && spec.orderClause == null) {
            t = t concat "("
            t = visitIdentifierSimple(spec.existingName!!, t)
            return t concat ")"
        }
        t = visitWindowSpecification(spec, t)
        return t
    }

    // TYPES
    override fun visitDataType(node: DataType, tail: SqlBlock): SqlBlock {
        return when (node.code()) {
            // <character string type>
            //   no params
            DataType.STRING, DataType.SYMBOL -> tail concat node.name()
            //   with params
            DataType.CHARACTER, DataType.CHAR, DataType.VARCHAR, DataType.CLOB -> tail concat type(node.name(), node.length)
            DataType.CHARACTER_VARYING -> tail concat type("CHARACTER VARYING", node.length)
            DataType.CHAR_VARYING -> tail concat type("CHAR VARYING", node.length)
            DataType.CHARACTER_LARGE_OBJECT -> tail concat type("CHARACTER LARGE OBJECT", node.length)
            DataType.CHAR_LARGE_OBJECT -> tail concat type("CHAR LARGE OBJECT", node.length)
            // <binary large object string type>
            DataType.BLOB -> tail concat type(node.name(), node.length)
            DataType.BINARY_LARGE_OBJECT -> tail concat type("BINARY LARGE OBJECT", node.length)
            // <bit string type>
            DataType.BIT -> tail concat type(node.name(), node.length)
            DataType.BIT_VARYING -> tail concat type("BIT VARYING", node.length)
            // <numeric type> - <exact numeric type>
            //   no params
            DataType.BIGINT, DataType.INT8, DataType.INTEGER8, DataType.INT4, DataType.INTEGER4, DataType.INTEGER,
            DataType.INT, DataType.INT2, DataType.INTEGER2, DataType.SMALLINT, DataType.TINYINT -> tail concat node.name()
            //   with params
            DataType.NUMERIC, DataType.DECIMAL, DataType.DEC -> tail concat type(node.name(), node.precision, node.scale)
            // <numeric type> - <approximate numeric type>
            DataType.FLOAT, DataType.REAL -> tail concat node.name()
            DataType.DOUBLE_PRECISION -> tail concat "DOUBLE PRECISION"
            // <boolean type>
            DataType.BOOLEAN, DataType.BOOL -> tail concat node.name()
            // <datetime type>
            //   no params
            DataType.DATE -> tail concat node.name()
            //   with params
            DataType.TIME, DataType.TIMESTAMP -> tail concat type(node.name(), node.precision, gap = true)
            DataType.TIME_WITH_TIME_ZONE -> tail concat type("TIME", node.precision, gap = true) concat(" WITH TIME ZONE")
            DataType.TIMESTAMP_WITH_TIME_ZONE -> tail concat type("TIMESTAMP", node.precision, gap = true) concat(" WITH TIME ZONE")
            // <interval type>
            DataType.INTERVAL -> visit(node.intervalQualifier, tail concat "INTERVAL ")
            // <container type>
            DataType.STRUCT, DataType.TUPLE -> tail concat node.name()
            DataType.MAP -> {
                var t = tail concat "MAP<"
                t = visitDataType(node.keyType, t)
                t = t concat ", "
                t = visitDataType(node.elementType, t)
                t = t concat ">"
                t
            }
            // <collection type>
            DataType.LIST, DataType.BAG, DataType.SEXP -> tail concat node.name()
            // <user defined type>
            DataType.USER_DEFINED -> visitIdentifier(node.name, tail)
            else -> defaultReturn(node, tail)
        }
    }

    // Expressions

    override fun visitExprLit(node: ExprLit, tail: SqlBlock): SqlBlock {
        val lit = node.lit
        var t = tail
        when (lit.code()) {
            Literal.NULL -> t = t concat "NULL"
            Literal.MISSING -> t = t concat "MISSING"
            Literal.BOOL -> t = t concat lit.booleanValue().toString()
            Literal.APPROX_NUM, Literal.EXACT_NUM, Literal.INT_NUM -> t = t concat lit.numberValue()
            Literal.STRING -> t = t concat "'${lit.stringValue().replace("'", "''")}'"
            Literal.TYPED_STRING -> {
                val dataType = lit.dataType()
                when (dataType.code()) {
                    DataType.INTERVAL -> {
                        t = t concat "INTERVAL '${lit.stringValue()}' "
                        t = visit(dataType.intervalQualifier, t)
                    }
                    else -> {
                        t = visitDataType(lit.dataType(), t)
                        t = t concat String.format(" '%s'", lit.stringValue())
                    }
                }
            }
            else -> error("Unsupported literal type $lit")
        }
        return t
    }

    override fun visitIntervalQualifierSingle(node: IntervalQualifier.Single, tail: SqlBlock): SqlBlock {
        var singleField = node.field.name()
        if (node.precision != null) {
            singleField += if (node.fractionalPrecision != null) {
                " (${node.precision}, ${node.fractionalPrecision})"
            } else {
                " (${node.precision})"
            }
        }
        return tail concat singleField
    }

    override fun visitIntervalQualifierRange(node: IntervalQualifier.Range, tail: SqlBlock): SqlBlock {
        val startField = node.startField
        val endField = node.endField
        var datetimeField = startField.name()
        if (node.startFieldPrecision != null) {
            datetimeField += " (${node.startFieldPrecision})"
        }
        datetimeField += " TO ${endField.name()}"
        if (node.endFieldFractionalPrecision != null) {
            datetimeField += " (${node.endFieldFractionalPrecision})"
        }
        return tail concat datetimeField
    }

    override fun visitExprVariant(node: ExprVariant, tail: SqlBlock): SqlBlock {
        if (node.encoding != "ion") {
            error("Unsupported encoding ${node.encoding}")
        }
        val value = node.value
        return tail concat "`$value`"
    }

    override fun visitExprOperator(node: ExprOperator, tail: SqlBlock): SqlBlock {
        val lhs = node.lhs
        val level = precedence(node)
        return if (lhs != null) {
            var t = tail
            t = visitOperand(lhs, t, level, operator = true)
            t = t concat " ${node.symbol} "
            t = visitOperand(node.rhs, t, level + 1, operator = true)
            t
        } else {
            var t = tail
            t = t concat node.symbol
            // A signed operand is wrapped, so `-(-1)` doesn't print as the comment `--1`.
            val min = if (level == Precedence.SIGN) Precedence.PRIMARY else Precedence.ADDITIVE
            t = visitOperand(node.rhs, t, min, operator = true)
            return t
        }
    }

    override fun visitExprAnd(node: ExprAnd, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.lhs, t, Precedence.AND)
        t = t concat " AND "
        t = visitOperand(node.rhs, t, Precedence.NOT)
        return t
    }

    override fun visitExprOr(node: ExprOr, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.lhs, t, Precedence.OR)
        t = t concat " OR "
        t = visitOperand(node.rhs, t, Precedence.AND)
        return t
    }

    override fun visitExprNot(node: ExprNot, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "NOT ("
        t = visitExprWrapped(node.value, t)
        t = t concat ")"
        return t
    }

    override fun visitExprVarRef(node: ExprVarRef, tail: SqlBlock): SqlBlock {
        var t = tail
        // Prepend @
        if (node.isQualified) {
            t = t concat "@"
        }
        t = visitIdentifier(node.identifier, t)
        return t
    }

    override fun visitExprSessionAttribute(node: ExprSessionAttribute, tail: SqlBlock): SqlBlock =
        tail concat node.sessionAttribute.name()

    override fun visitExprPath(node: ExprPath, tail: SqlBlock): SqlBlock {
        var t = visitOperand(node.root, tail, Precedence.PRIMARY)
        t = t concat list(delimiter = null, start = null, end = null) { node.steps }
        return t
    }

    override fun visitPathStepField(node: PathStep.Field, tail: SqlBlock): SqlBlock =
        tail concat ".${node.field.sql()}"

    override fun visitPathStepElement(node: PathStep.Element, tail: SqlBlock): SqlBlock {
        var t = tail
        val key = node.element
        // use [ ] syntax
        t = t concat "["
        t = visitExprWrapped(key, t)
        t = t concat "]"
        return t
    }

    override fun visitPathStepAllElements(node: PathStep.AllElements, tail: SqlBlock): SqlBlock = tail concat "[*]"

    override fun visitPathStepAllFields(node: PathStep.AllFields, tail: SqlBlock): SqlBlock = tail concat ".*"

    override fun visitExprCall(node: ExprCall, tail: SqlBlock): SqlBlock {
        var t = tail
        val f = node.function
        // Special case -- COUNT() maps to COUNT(*)
        if (!f.hasQualifier() && f.identifier.text.uppercase() == "COUNT" && node.args.isEmpty()) {
            return t concat "COUNT(*)"
        }
        // Special case -- a regular, unqualified one-argument `json(x)` now reads back as the JSON(...) operator, so a
        // call of a function named json prints with a delimited name, "json"(x), and keeps its meaning.
        if (!f.hasQualifier() && f.identifier.isRegular && f.identifier.text.lowercase() == "json" &&
            node.args.size == 1 && node.setq == null
        ) {
            t = visitIdentifier(Identifier.delimited("json"), t)
            t = t concat list("(") { node.args }
            return t
        }
        // Special case -- DATE_ADD('<datetime_field>', <lhs>, <rhs>) -> DATE_ADD(<datetime_field>, <lhs>, <rhs>)
        // Special case -- DATE_DIFF('<datetime_field>', <lhs>, <rhs>) -> DATE_DIFF(<datetime_field>, <lhs>, <rhs>)
        if (!f.hasQualifier() &&
            (f.identifier.text.uppercase() == "DATE_ADD" || f.identifier.text.uppercase() == "DATE_DIFF") &&
            node.args.size == 3
        ) {
            val dtField = (node.args[0] as ExprLit).lit.stringValue()
            // Represent as an `ExprVarRef` to mimic a literal symbol.
            // TODO consider some other representation for unquoted strings
            val newArgs = listOf(exprVarRef(regular(dtField), isQualified = false)) + node.args.drop(1)
            t = visitIdentifier(f, t)
            t = t concat list { newArgs }
            return t
        }
        // Special case -- the parser reads DATE_ADD(<field>, <lhs>, <rhs>) as a call of a hidden function named
        // `\uFDEFdate_add_<field>` (DATE_DIFF likewise), whose name has no source form.
        val datetime = datetimeFunction(f)
        if (datetime != null && node.args.size == 2 && node.setq == null) {
            val (name, field) = datetime
            t = t concat "$name($field, "
            t = t concat list(start = null) { node.args }
            return t
        }
        val setq = node.setq
        val start = if (setq != null) "(${setq.name()} " else "("
        t = visitIdentifier(f, t)
        t = t concat list(start) { node.args }
        return t
    }

    override fun visitExprParameter(node: ExprParameter, tail: SqlBlock): SqlBlock = tail concat "?"

    override fun visitExprValues(node: ExprValues, tail: SqlBlock): SqlBlock =
        tail concat list(start = "VALUES ", end = "") { node.rows }

    override fun visitExprRowValue(node: ExprRowValue, tail: SqlBlock): SqlBlock =
        tail concat list(if (node.isExplicit) "ROW(" else "(") { node.values }

    override fun visitExprBag(node: ExprBag, tail: SqlBlock): SqlBlock {
        return tail concat list("<<", ">>") { node.values }
    }

    override fun visitExprArray(node: ExprArray, tail: SqlBlock): SqlBlock {
        return tail concat list("[", "]") { node.values }
    }

    override fun visitExprStruct(node: ExprStruct, tail: SqlBlock): SqlBlock =
        tail concat list("{", "}") { node.fields }

    override fun visitExprStructField(node: ExprStruct.Field, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.name, t)
        t = t concat ": "
        t = visitExprWrapped(node.value, t)
        return t
    }

    @Suppress("DEPRECATION")
    override fun visitExprMap(node: ExprMap, tail: SqlBlock): SqlBlock =
        tail concat list("MAP {", "}") { node.entries }

    @Suppress("DEPRECATION")
    override fun visitExprMapEntry(node: ExprMap.Entry, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.key, t)
        t = t concat ": "
        t = visitExprWrapped(node.value, t)
        return t
    }

    override fun visitExprLike(node: ExprLike, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.value, t, Precedence.PREDICATE)
        t = t concat if (node.isNot) " NOT LIKE " else " LIKE "
        t = visitOperand(node.pattern, t, Precedence.OTHER)
        val escape = node.escape
        if (escape != null) {
            t = t concat " ESCAPE "
            t = visitExprWrapped(escape, t)
        }
        return t
    }

    override fun visitExprBetween(node: ExprBetween, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.value, t, Precedence.PREDICATE)
        t = t concat if (node.isNot) " NOT BETWEEN " else " BETWEEN "
        t = visitOperand(node.from, t, Precedence.OTHER)
        t = t concat " AND "
        t = visitOperand(node.to, t, Precedence.OTHER)
        return t
    }

    override fun visitExprInCollection(node: ExprInCollection, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.lhs, t, Precedence.PREDICATE)
        t = t concat if (node.isNot) " NOT IN " else " IN "
        t = visitOperand(node.rhs, t, Precedence.OTHER)
        return t
    }

    override fun visitExprNullPredicate(node: ExprNullPredicate, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.value, t, Precedence.PREDICATE)
        t = t concat if (node.isNot) " IS NOT NULL" else " IS NULL"
        return t
    }

    override fun visitExprMissingPredicate(node: ExprMissingPredicate, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.value, t, Precedence.PREDICATE)
        t = t concat if (node.isNot) " IS NOT MISSING" else " IS MISSING"
        return t
    }

    override fun visitExprBoolTest(node: ExprBoolTest, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.value, t, Precedence.BOOL_TEST)
        t = t concat if (node.isNot) " IS NOT " else " IS "
        t = t concat when (node.truthValue.code()) {
            TruthValue.TRUE -> "TRUE"
            TruthValue.FALSE -> "FALSE"
            TruthValue.UNKNOWN -> "UNKNOWN"
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        return t
    }

    override fun visitExprIsType(node: ExprIsType, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.value, t, Precedence.PREDICATE)
        t = t concat if (node.isNot) " IS NOT " else " IS "
        t = visitDataType(node.type, t)
        return t
    }

    override fun visitExprCase(node: ExprCase, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "CASE"
        t = when (val expr = node.expr) {
            null -> t
            else -> visitExprWrapped(expr, t concat " ")
        }
        // WHEN(s)
        t = node.branches.fold(t) { acc, branch -> visitExprCaseBranch(branch, acc) }
        // ELSE
        t = when (val defaultExpr = node.defaultExpr) {
            null -> t
            else -> {
                t = t concat " ELSE "
                visitExprWrapped(defaultExpr, t)
            }
        }
        t = t concat " END"
        return t
    }

    override fun visitExprCaseBranch(node: ExprCase.Branch, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat " WHEN "
        t = visitExprWrapped(node.condition, t)
        t = t concat " THEN "
        t = visitExprWrapped(node.expr, t)
        return t
    }

    override fun visitExprCoalesce(node: ExprCoalesce, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "COALESCE"
        t = t concat list { node.args }
        return t
    }

    override fun visitExprNullIf(node: ExprNullIf, tail: SqlBlock): SqlBlock {
        val args = listOf(node.v1, node.v2)
        var t = tail
        t = t concat "NULLIF"
        t = t concat list { args }
        return t
    }

    override fun visitExprSubstring(node: ExprSubstring, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "SUBSTRING("
        t = visitExprWrapped(node.value, t)
        val start = node.start
        if (start != null) {
            t = t concat " FROM "
            t = visitExprWrapped(start, t)
        }
        val length = node.length
        if (length != null) {
            t = t concat " FOR "
            t = visitExprWrapped(length, t)
        }
        t = t concat ")"
        return t
    }

    override fun visitExprPosition(node: ExprPosition, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "POSITION("
        t = visitExprWrapped(node.lhs, t)
        t = t concat " IN "
        t = visitExprWrapped(node.rhs, t)
        t = t concat ")"
        return t
    }

    /**
     * `JSON(value)`, or `JSON(value WITH UNIQUE KEYS)`. `FORMAT JSON` is the default and only format, so it is not
     * printed.
     */
    @Suppress("DEPRECATION")
    override fun visitExprJsonParse(node: ExprJsonParse, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "JSON("
        t = visitExprWrapped(node.value, t)
        if (node.isUniqueKeys) {
            t = t concat " WITH UNIQUE KEYS"
        }
        t = t concat ")"
        return t
    }

    /** `input, 'path' [PASSING v [FORMAT JSON] AS name, ...]`, the `<JSON API common syntax>`. */
    @Suppress("DEPRECATION")
    private fun jsonApiCommon(input: Expr, path: String, passing: List<JsonPassing>, tail: SqlBlock): SqlBlock {
        var t = visitExprWrapped(input, tail)
        t = t concat ", '${path.replace("'", "''")}'"
        passing.forEachIndexed { i, p ->
            t = t concat (if (i == 0) " PASSING " else ", ")
            t = visitExprWrapped(p.value, t)
            if (p.isFormatJson) t = t concat " FORMAT JSON"
            t = t concat " AS "
            t = visitIdentifierSimple(p.name, t)
        }
        return t
    }

    /** An `ON EMPTY` or `ON ERROR` behavior, such as `DEFAULT 0 ON EMPTY` or `EMPTY ARRAY ON ERROR`. */
    @Suppress("DEPRECATION")
    private fun jsonBehavior(behavior: JsonBehavior?, on: String, tail: SqlBlock): SqlBlock {
        if (behavior == null) return tail
        val t = when (behavior.code()) {
            JsonBehavior.DEFAULT -> visitExprWrapped(requireNotNull(behavior.value) { "DEFAULT has a value" }, tail concat " DEFAULT ")
            JsonBehavior.EMPTY_ARRAY -> tail concat " EMPTY ARRAY"
            JsonBehavior.EMPTY_OBJECT -> tail concat " EMPTY OBJECT"
            JsonBehavior.ERROR, JsonBehavior.NULL, JsonBehavior.TRUE, JsonBehavior.FALSE, JsonBehavior.UNKNOWN ->
                tail concat " ${behavior.name()}"
            else -> error("Unknown JsonBehavior code ${behavior.code()}")
        }
        return t concat " ON $on"
    }

    @Suppress("DEPRECATION")
    override fun visitExprJsonValue(node: ExprJsonValue, tail: SqlBlock): SqlBlock {
        var t = jsonApiCommon(node.input, node.path, node.passing, tail concat "JSON_VALUE(")
        node.returning?.let { t = visitDataType(it, t concat " RETURNING ") }
        t = jsonBehavior(node.onEmpty, "EMPTY", t)
        t = jsonBehavior(node.onError, "ERROR", t)
        return t concat ")"
    }

    @Suppress("DEPRECATION")
    override fun visitExprJsonQuery(node: ExprJsonQuery, tail: SqlBlock): SqlBlock {
        var t = jsonApiCommon(node.input, node.path, node.passing, tail concat "JSON_QUERY(")
        node.returning?.let { t = visitDataType(it, t concat " RETURNING ") }
        node.wrapper?.let {
            t = t concat when (it.code()) {
                JsonWrapper.WITHOUT -> " WITHOUT ARRAY WRAPPER"
                JsonWrapper.CONDITIONAL -> " WITH CONDITIONAL ARRAY WRAPPER"
                JsonWrapper.UNCONDITIONAL -> " WITH UNCONDITIONAL ARRAY WRAPPER"
                else -> error("Unknown JsonWrapper code ${it.code()}")
            }
        }
        node.quotes?.let {
            t = t concat when (it.code()) {
                JsonQuotes.OMIT -> " OMIT QUOTES"
                JsonQuotes.KEEP -> " KEEP QUOTES"
                else -> error("Unknown JsonQuotes code ${it.code()}")
            }
        }
        t = jsonBehavior(node.onEmpty, "EMPTY", t)
        t = jsonBehavior(node.onError, "ERROR", t)
        return t concat ")"
    }

    @Suppress("DEPRECATION")
    override fun visitExprJsonExists(node: ExprJsonExists, tail: SqlBlock): SqlBlock {
        var t = jsonApiCommon(node.input, node.path, node.passing, tail concat "JSON_EXISTS(")
        t = jsonBehavior(node.onError, "ERROR", t)
        return t concat ")"
    }

    override fun visitExprTrim(node: ExprTrim, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "TRIM("
        // [LEADING|TRAILING|BOTH]
        val trimSpec = node.trimSpec
        val chars = node.chars
        when {
            trimSpec != null && chars != null -> {
                t = t concat trimSpec.name()
                t = t concat " "
                t = visitExprWrapped(chars, t)
                t = t concat " FROM "
            }
            trimSpec != null -> {
                t = t concat trimSpec.name()
                t = t concat " FROM "
            }
            chars != null -> {
                t = visitExprWrapped(chars, t)
                t = t concat " FROM "
            }
        }
        t = visitExprWrapped(node.value, t)
        t = t concat ")"
        return t
    }

    override fun visitExprOverlay(node: ExprOverlay, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "OVERLAY("
        t = visitExprWrapped(node.value, t)
        t = t concat " PLACING "
        t = visitExprWrapped(node.placing, t)
        t = t concat " FROM "
        t = visitExprWrapped(node.from, t)
        val forLength = node.forLength
        if (forLength != null) {
            t = t concat " FOR "
            t = visitExprWrapped(forLength, t)
        }
        t = t concat ")"
        return t
    }

    override fun visitExprExtract(node: ExprExtract, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "EXTRACT("
        t = t concat node.field.name()
        t = t concat " FROM "
        t = visitExprWrapped(node.source, t)
        t = t concat ")"
        return t
    }

    override fun visitExprCast(node: ExprCast, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "CAST("
        t = visitExprWrapped(node.value, t)
        t = t concat " AS "
        t = visitDataType(node.asType, t)
        t = t concat ")"
        return t
    }

    override fun visitExprOverlaps(node: ExprOverlaps, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitOperand(node.lhs, t, Precedence.PREDICATE)
        t = t concat " OVERLAPS "
        t = visitOperand(node.rhs, t, Precedence.OTHER)
        return t
    }

    override fun visitExprQuerySet(node: ExprQuerySet, tail: SqlBlock): SqlBlock {
        var t = tail
        t = if (node.with != null) visitWith(node.with!!, t) else t
        // visit body (SFW or other SQL set op)
        t = visit(node.body, t)
        // ORDER BY
        val orderBy = node.orderBy
        t = if (orderBy != null) visitOrderBy(orderBy, t concat " ") else t
        // LIMIT
        val limit = node.limit
        t = if (limit != null) visitExprWrapped(limit, t concat " LIMIT ") else t
        // OFFSET
        val offset = node.offset
        t = if (offset != null) visitExprWrapped(offset, t concat " OFFSET ") else t
        return t
    }

    override fun visitWith(node: With, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "WITH "
        t = if (node.isRecursive) {
            t concat "RECURSIVE "
        } else {
            t
        }
        t = t concat list("", " ") { node.elements }
        return t
    }

    override fun visitWithListElement(node: WithListElement, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visit(node.queryName, t)
        t = node.columnList?.let { columns -> t concat list(" (", ")") { columns } } ?: t
        t = t concat " AS "
        t = visitExprWrapped(node.asQuery, t)
        return t
    }

    // SELECT-FROM-WHERE

    override fun visitQueryBodySFW(node: QueryBody.SFW, tail: SqlBlock): SqlBlock {
        var t = tail
        // SELECT
        t = visit(node.select, t)
        // EXCLUDE
        t = node.exclude?.let { visit(it, t) } ?: t
        // FROM
        t = visitFrom(node.from, t concat " FROM ")
        // LET
        val let = node.let
        t = if (let != null) visitLet(let, t concat " ") else t
        // WHERE
        val where = node.where
        t = if (where != null) visitExprWrapped(where, t concat " WHERE ") else t
        // GROUP BY
        val groupBy = node.groupBy
        t = if (groupBy != null) visitGroupBy(groupBy, t concat " ") else t
        // HAVING
        val having = node.having
        t = if (having != null) visitExprWrapped(having, t concat " HAVING ") else t
        // WINDOW
        val window = node.window
        t = if (window != null) visitWindowClause(window, t concat " ") else t
        return t
    }

    override fun visitQueryBodySetOp(node: QueryBody.SetOp, tail: SqlBlock): SqlBlock {
        val op = mutableListOf<String>()
        when (node.isOuter) {
            true -> op.add("OUTER")
            else -> {}
        }
        when (node.type.setOpType.code()) {
            SetOpType.UNION -> op.add("UNION")
            SetOpType.INTERSECT -> op.add("INTERSECT")
            SetOpType.EXCEPT -> op.add("EXCEPT")
            else -> defaultReturn(node, tail)
        }
        when (node.type.setq?.code()) {
            SetQuantifier.ALL -> op.add("ALL")
            SetQuantifier.DISTINCT -> op.add("DISTINCT")
            null -> {}
            else -> defaultReturn(node, tail)
        }
        var t = tail
        t = visitExprWrapped(node.lhs, t)
        t = t concat " ${op.joinToString(" ")} "
        t = visitExprWrapped(node.rhs, t)
        return t
    }

    // SELECT

    override fun visitSelectStar(node: SelectStar, tail: SqlBlock): SqlBlock {
        val select = when (node.setq?.code()) {
            SetQuantifier.ALL -> "SELECT ALL *"
            SetQuantifier.DISTINCT -> "SELECT DISTINCT *"
            null -> "SELECT *"
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        return tail concat select
    }

    override fun visitSelectList(node: SelectList, tail: SqlBlock): SqlBlock {
        val select = when (node.setq?.code()) {
            SetQuantifier.ALL -> "SELECT ALL "
            SetQuantifier.DISTINCT -> "SELECT DISTINCT "
            null -> "SELECT "
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        return tail concat list(select, "") { node.items }
    }

    override fun visitSelectItemStar(node: SelectItem.Star, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.expr, t)
        t = t concat ".*"
        return t
    }

    override fun visitSelectItemExpr(node: SelectItem.Expr, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.expr, t)
        val asAlias = node.asAlias
        t = if (asAlias != null) t concat " AS ${asAlias.sql()}" else t
        return t
    }

    override fun visitSelectPivot(node: SelectPivot, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat "PIVOT "
        t = visitExprWrapped(node.key, t)
        t = t concat " AT "
        t = visitExprWrapped(node.value, t)
        return t
    }

    override fun visitSelectValue(node: SelectValue, tail: SqlBlock): SqlBlock {
        val select = when (node.setq?.code()) {
            SetQuantifier.ALL -> "SELECT ALL VALUE "
            SetQuantifier.DISTINCT -> "SELECT DISTINCT VALUE "
            null -> "SELECT VALUE "
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        var t = tail
        t = t concat select
        t = visitExprWrapped(node.constructor, t)
        return t
    }

    // FROM
    override fun visitFrom(node: From, tail: SqlBlock): SqlBlock {
        return tail concat list("", "") { node.tableRefs }
    }

    override fun visitFromExpr(node: FromExpr, tail: SqlBlock): SqlBlock {
        var t = tail
        t = when (node.fromType.code()) {
            FromType.SCAN -> t
            FromType.UNPIVOT -> t concat "UNPIVOT "
            else -> defaultReturn(node, tail)
        }
        t = visitExprWrapped(node.expr, t)
        val asAlias = node.asAlias
        t = if (asAlias != null) t concat " AS ${asAlias.sql()}" else t
        val atAlias = node.atAlias
        t = if (atAlias != null) t concat " AT ${atAlias.sql()}" else t
        return t
    }

    override fun visitFromJoin(node: FromJoin, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitFromTableRef(node.lhs, t)
        t = t concat when (node.joinType?.code()) {
            JoinType.INNER -> " INNER JOIN "
            JoinType.LEFT -> " LEFT JOIN "
            JoinType.LEFT_OUTER -> " LEFT OUTER JOIN "
            JoinType.RIGHT -> " RIGHT JOIN "
            JoinType.RIGHT_OUTER -> " RIGHT OUTER JOIN "
            JoinType.FULL -> " FULL JOIN "
            JoinType.FULL_OUTER -> " FULL OUTER JOIN "
            JoinType.CROSS -> " CROSS JOIN "
            JoinType.LEFT_CROSS -> " LEFT CROSS JOIN "
            null -> " JOIN "
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        t = visitFromTableRef(node.rhs, t)
        t = node.condition?.let { visitExprWrapped(it, t concat " ON ") } ?: t
        return t
    }

    // LET

    override fun visitLet(node: Let, tail: SqlBlock): SqlBlock = tail concat list("LET ", "") { node.bindings }

    override fun visitLetBinding(node: Let.Binding, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.expr, t)
        t = t concat " AS ${node.asAlias.sql()}"
        return t
    }

    // GROUP BY

    override fun visitGroupBy(node: GroupBy, tail: SqlBlock): SqlBlock {
        var t = tail
        t = t concat when (node.strategy.code()) {
            GroupByStrategy.FULL -> "GROUP BY "
            GroupByStrategy.PARTIAL -> "GROUP PARTIAL BY "
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        t = t concat list("", "") { node.keys }
        val asAlias = node.asAlias
        t = if (asAlias != null) t concat " GROUP AS ${asAlias.sql()}" else t
        return t
    }

    override fun visitGroupByKey(node: GroupBy.Key, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.expr, t)
        val asAlias = node.asAlias
        t = if (asAlias != null) t concat " AS ${asAlias.sql()}" else t
        return t
    }

    // SET OPERATORS

    override fun visitSetOp(node: SetOp, tail: SqlBlock): SqlBlock {
        val op = when (val setq = node.setq) {
            null -> node.setOpType.name()
            else -> "${node.setOpType.name()} ${setq.name()}"
        }
        return tail concat op
    }

    // ORDER BY

    override fun visitOrderBy(node: OrderBy, tail: SqlBlock): SqlBlock =
        tail concat list("ORDER BY ", "") { node.sorts }

    override fun visitSort(node: Sort, tail: SqlBlock): SqlBlock {
        var t = tail
        t = visitExprWrapped(node.expr, t)
        t = when (node.order?.code()) {
            Order.ASC -> t concat " ASC"
            Order.DESC -> t concat " DESC"
            null -> t
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        t = when (node.nulls?.code()) {
            Nulls.FIRST -> t concat " NULLS FIRST"
            Nulls.LAST -> t concat " NULLS LAST"
            null -> t
            else -> throw UnsupportedOperationException("Cannot print $node")
        }
        return t
    }

    // TODO: DDL
    override fun visitCreateTable(node: CreateTable, ctx: SqlBlock): SqlBlock {
        throw UnsupportedOperationException("CREATE TABLE has not been supported yet in SqlDialect")
    }

    override fun visitInsert(node: Insert?, ctx: SqlBlock?): SqlBlock {
        throw UnsupportedOperationException("INSERT has not been supported yet in SqlDialect")
    }

    override fun visitDelete(node: Delete?, ctx: SqlBlock?): SqlBlock {
        throw UnsupportedOperationException("DELETE has not been supported yet in SqlDialect")
    }

    override fun visitUpsert(node: Upsert?, ctx: SqlBlock?): SqlBlock {
        throw UnsupportedOperationException("UPSERT has not been supported yet in SqlDialect")
    }

    override fun visitReplace(node: Replace?, ctx: SqlBlock?): SqlBlock {
        throw UnsupportedOperationException("REPLACE has not been supported yet in SqlDialect")
    }

    override fun visitUpdate(node: Update?, ctx: SqlBlock?): SqlBlock {
        throw UnsupportedOperationException("UPDATE has not been supported yet in SqlDialect")
    }

    // --- Block Constructor Helpers

    private infix fun SqlBlock.concat(rhs: String): SqlBlock {
        next = SqlBlock.Text(rhs)
        return next!!
    }

    private infix fun SqlBlock.concat(rhs: SqlBlock): SqlBlock {
        next = rhs
        return next!!
    }

    /**
     * Returns the source name and datetime field of a parsed DATE_ADD or DATE_DIFF call, or null for any other call.
     */
    private fun datetimeFunction(f: Identifier): Pair<String, String>? {
        if (f.hasQualifier() || !f.identifier.isRegular) return null
        val name = f.identifier.text
        for (fn in listOf("DATE_ADD", "DATE_DIFF")) {
            val prefix = "$HIDDEN_PREFIX${fn.lowercase()}_"
            if (name.startsWith(prefix) && name.length > prefix.length) {
                return fn to name.removePrefix(prefix).uppercase()
            }
        }
        return null
    }

    /**
     * Precedence levels of the expression grammar in PartiQLParser.g4, from loosest to tightest.
     */
    private object Precedence {
        const val ANY = 0
        const val OR = 1
        const val AND = 2
        const val NOT = 3
        const val BOOL_TEST = 4
        const val PREDICATE = 5
        const val OTHER = 6
        const val OTHER_UNARY = 7
        const val ADDITIVE = 8
        const val MULTIPLICATIVE = 9
        const val SIGN = 10
        const val PRIMARY = 11
    }

    private fun precedence(node: Expr): Int = when (node) {
        is ExprOr -> Precedence.OR
        is ExprAnd -> Precedence.AND
        is ExprNot -> Precedence.NOT
        is ExprBoolTest -> Precedence.BOOL_TEST
        // The ESCAPE expression has no closing token, so LIKE ... ESCAPE is wrapped in any operand position.
        is ExprLike -> if (node.escape != null) Precedence.ANY else Precedence.PREDICATE
        is ExprBetween, is ExprInCollection, is ExprNullPredicate, is ExprMissingPredicate, is ExprIsType,
        is ExprOverlaps -> Precedence.PREDICATE
        is ExprOperator -> {
            val unary = node.lhs == null
            when (node.symbol) {
                "=", "<>", "!=", "<", ">", "<=", ">=" -> Precedence.PREDICATE
                "+", "-" -> if (unary) Precedence.SIGN else Precedence.ADDITIVE
                "*", "/", "%" -> Precedence.MULTIPLICATIVE
                else -> if (unary) Precedence.OTHER_UNARY else Precedence.OTHER
            }
        }
        // The parser reads `-1` as a negative literal, which prints with its sign.
        is ExprLit -> if (isNegativeNumber(node.lit)) Precedence.SIGN else Precedence.PRIMARY
        else -> Precedence.PRIMARY
    }

    private fun isNegativeNumber(lit: Literal): Boolean = when (lit.code()) {
        Literal.INT_NUM, Literal.EXACT_NUM, Literal.APPROX_NUM -> lit.numberValue().startsWith("-")
        else -> false
    }

    private fun visitWindowFunctionTypeLeadOrLag(
        prefix: String,
        extent: Expr,
        offset: Long?,
        defaultValue: Expr?,
        nullTreatment: WindowFunctionNullTreatment?,
        tail: SqlBlock
    ): SqlBlock {
        var t = tail concat prefix
        t = visitExprWrapped(extent, t)
        offset?.let {
            t = t concat ", $it"
        }

        defaultValue?.let { defaultValue ->
            t = t concat ", "
            t = visitExprWrapped(defaultValue, t)
        }

        t = t concat ")"
        nullTreatment?.let { nullTreatment ->
            t = t concat " ${nullTreatment.name()}"
        }
        return t
    }

    private fun type(symbol: String, vararg args: Int?, gap: Boolean = false): SqlBlock {
        val p = args.filterNotNull()
        val t = when {
            p.isEmpty() -> symbol
            else -> {
                val a = p.joinToString(",")
                when (gap) {
                    true -> "$symbol ($a)"
                    else -> "$symbol($a)"
                }
            }
        }
        // types are modeled as text; as we don't way to reflow
        return SqlBlock.Text(t)
    }

    private fun list(
        start: String? = "(",
        end: String? = ")",
        delimiter: String? = ", ",
        children: () -> List<AstNode>,
    ): SqlBlock {
        val kids = children()
        val h = SqlBlock.none()
        var t = h
        kids.forEachIndexed { i, child ->
            // An expression element goes through visitExprWrapped, so a query expression or VALUES keeps its
            // parentheses as a function argument or a constructor element, as it does as an operator operand.
            t = if (child is Expr) visitExprWrapped(child, t) else child.accept(this, t)
            t = if (delimiter != null && (i + 1) < kids.size) t concat delimiter else t
        }
        return SqlBlock.Nest(
            prefix = start,
            postfix = end,
            child = h,
        )
    }

    private fun Simple.sql() = when (isRegular) {
        true -> text // verbatim ..
        false -> "\"$text\""
    }
}

/**
 * The prefix the parser adds to the name of a function that has no source form, such as DATE_ADD.
 */
private const val HIDDEN_PREFIX: String = "\uFDEF"
