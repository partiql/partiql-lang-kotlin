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

package org.partiql.cli.format

import org.partiql.ast.AstNode
import org.partiql.ast.AstVisitor
import org.partiql.ast.Exclude
import org.partiql.ast.From
import org.partiql.ast.FromExpr
import org.partiql.ast.FromJoin
import org.partiql.ast.FromTableRef
import org.partiql.ast.GroupBy
import org.partiql.ast.GroupByStrategy
import org.partiql.ast.JoinType
import org.partiql.ast.Let
import org.partiql.ast.OrderBy
import org.partiql.ast.Query
import org.partiql.ast.QueryBody
import org.partiql.ast.Select
import org.partiql.ast.SelectItem
import org.partiql.ast.SelectList
import org.partiql.ast.SelectPivot
import org.partiql.ast.SelectStar
import org.partiql.ast.SelectValue
import org.partiql.ast.SetOpType
import org.partiql.ast.SetQuantifier
import org.partiql.ast.WindowClause
import org.partiql.ast.With
import org.partiql.ast.expr.Expr
import org.partiql.ast.expr.ExprAnd
import org.partiql.ast.expr.ExprArray
import org.partiql.ast.expr.ExprBag
import org.partiql.ast.expr.ExprBetween
import org.partiql.ast.expr.ExprCall
import org.partiql.ast.expr.ExprCase
import org.partiql.ast.expr.ExprCast
import org.partiql.ast.expr.ExprCoalesce
import org.partiql.ast.expr.ExprInCollection
import org.partiql.ast.expr.ExprLike
import org.partiql.ast.expr.ExprMatch
import org.partiql.ast.expr.ExprNot
import org.partiql.ast.expr.ExprOperator
import org.partiql.ast.expr.ExprOr
import org.partiql.ast.expr.ExprQuerySet
import org.partiql.ast.expr.ExprStruct
import org.partiql.ast.expr.ExprValues
import org.partiql.ast.sql.SqlDialect
import org.partiql.ast.sql.SqlLayout
import org.partiql.ast.sql.SqlPrecedence
import org.partiql.ast.sql.sql

/**
 * Pretty-prints a PartiQL [AstNode] using Wadler's document algebra with full AST traversal.
 *
 * Walks the AST to produce a [Doc] tree, allowing width-aware line breaks at:
 * - Clause boundaries (SELECT, FROM, WHERE, GROUP BY, HAVING, ORDER BY, LIMIT, OFFSET, LET, EXCLUDE, WINDOW)
 * - Join boundaries (each JOIN on its own line)
 * - Boolean operators (AND/OR within WHERE/ON)
 * - Comma-separated lists (SELECT items, function args, GROUP BY keys)
 * - Subqueries and collection constructors in brackets
 */
internal fun AstNode.pretty(width: Int = 80): String {
    val doc = DocVisitor().visit(this, Unit)
    return render(doc, width)
}

// ============================================================================================
// AST-to-Doc Visitor
// ============================================================================================

@Suppress("DEPRECATION") // SqlPrecedence is experimental.
private class DocVisitor : AstVisitor<Doc, Unit>() {

    // --- A. Defaults ---

    override fun defaultReturn(node: AstNode, ctx: Unit): Doc {
        return text(node.sql(layout = SqlLayout.ONELINE, dialect = SqlDialect.STANDARD))
    }

    override fun defaultVisit(node: AstNode, ctx: Unit): Doc {
        return defaultReturn(node, ctx)
    }

    // --- B. Entry Point ---

    override fun visitQuery(node: Query, ctx: Unit): Doc {
        return visit(node.expr, ctx)
    }

    // --- C. Query-Level: ExprQuerySet ---

    override fun visitExprQuerySet(node: ExprQuerySet, ctx: Unit): Doc {
        val clauses = mutableListOf<Doc>()

        val w = node.with
        if (w != null) {
            clauses.add(visitWithClause(w))
        }

        when (val body = node.body) {
            is QueryBody.SFW -> appendSFWClauses(body, clauses)
            is QueryBody.SetOp -> clauses.add(visitSetOp(body))
            else -> clauses.add(defaultReturn(node, ctx))
        }

        val ob = node.orderBy
        if (ob != null) {
            clauses.add(visitOrderByClause(ob))
        }
        val lim = node.limit
        if (lim != null) {
            clauses.add(clause("LIMIT", operand(lim)))
        }
        val off = node.offset
        if (off != null) {
            clauses.add(clause("OFFSET", operand(off)))
        }

        return if (clauses.size <= 1) {
            clauses.firstOrNull() ?: Doc.Nil
        } else {
            group(join(clauses, Doc.Line))
        }
    }

    // --- D. SFW Clause Assembly ---

    private fun appendSFWClauses(sfw: QueryBody.SFW, clauses: MutableList<Doc>) {
        clauses.add(visitSelect(sfw.select))
        appendFromClauses(sfw.from, clauses)
        val let = sfw.let; if (let != null) clauses.add(visitLetClause(let))
        val where = sfw.where; if (where != null) clauses.add(visitWhereClause(where))
        val groupBy = sfw.groupBy; if (groupBy != null) clauses.add(visitGroupByClause(groupBy))
        val having = sfw.having; if (having != null) clauses.add(visitHavingClause(having))
        val window = sfw.window; if (window != null) clauses.add(visitWindowClause(window))
        val exclude = sfw.exclude; if (exclude != null) clauses.add(visitExcludeClause(exclude))
    }

    // --- E. SELECT Variants ---

    private fun visitSelect(select: Select): Doc {
        return when (select) {
            is SelectStar -> {
                val kw = when (select.setq?.code()) {
                    SetQuantifier.ALL -> "SELECT ALL *"
                    SetQuantifier.DISTINCT -> "SELECT DISTINCT *"
                    else -> "SELECT *"
                }
                text(kw)
            }
            is SelectList -> {
                val kw = when (select.setq?.code()) {
                    SetQuantifier.ALL -> "SELECT ALL"
                    SetQuantifier.DISTINCT -> "SELECT DISTINCT"
                    else -> "SELECT"
                }
                val items = select.items.map { visitSelectItem(it) }
                commaSeparated(kw, items)
            }
            is SelectValue -> {
                val kw = when (select.setq?.code()) {
                    SetQuantifier.ALL -> "SELECT ALL VALUE"
                    SetQuantifier.DISTINCT -> "SELECT DISTINCT VALUE"
                    else -> "SELECT VALUE"
                }
                clause(kw, operand(select.constructor))
            }
            is SelectPivot -> {
                clause("PIVOT", operand(select.key) cat text(" AT ") cat operand(select.value))
            }
            else -> defaultReturn(select, Unit)
        }
    }

    private fun visitSelectItem(item: SelectItem): Doc {
        return when (item) {
            is SelectItem.Expr -> {
                val base = operand(item.expr)
                val alias = item.asAlias
                if (alias != null) base cat text(" AS ${alias.sql()}") else base
            }
            is SelectItem.Star -> {
                operand(item.expr, SqlPrecedence.PRIMARY) cat text(".*")
            }
            else -> defaultReturn(item, Unit)
        }
    }

    // --- F. FROM / JOIN ---

    private fun appendFromClauses(from: From, clauses: MutableList<Doc>) {
        val refs = from.tableRefs
        if (refs.size == 1 && refs[0] is FromJoin) {
            flattenJoins(refs[0], clauses)
        } else {
            val refDocs = refs.map { leafExpr(it) }
            clauses.add(commaSeparated("FROM", refDocs))
        }
    }

    private fun flattenJoins(ref: FromTableRef, parts: MutableList<Doc>) {
        when (ref) {
            is FromJoin -> {
                flattenJoins(ref.lhs, parts)
                val joinKw = joinKeyword(ref.joinType)
                val rhsDoc = leafExpr(ref.rhs)
                val cond = ref.condition
                if (cond != null) {
                    val condDoc = visitBooleanExpr(cond)
                    parts.add(
                        group(
                            text(joinKw) cat
                                nest(4, Doc.Line cat rhsDoc) cat
                                nest(4, Doc.Line cat text("ON ") cat condDoc)
                        )
                    )
                } else {
                    parts.add(
                        group(text(joinKw) cat nest(4, Doc.Line cat rhsDoc))
                    )
                }
            }
            is FromExpr -> {
                parts.add(clause("FROM", leafExpr(ref)))
            }
            else -> {
                parts.add(clause("FROM", leafExpr(ref)))
            }
        }
    }

    private fun joinKeyword(joinType: JoinType?): String {
        return when (joinType?.code()) {
            JoinType.INNER -> "INNER JOIN"
            JoinType.LEFT -> "LEFT JOIN"
            JoinType.LEFT_OUTER -> "LEFT OUTER JOIN"
            JoinType.RIGHT -> "RIGHT JOIN"
            JoinType.RIGHT_OUTER -> "RIGHT OUTER JOIN"
            JoinType.FULL -> "FULL JOIN"
            JoinType.FULL_OUTER -> "FULL OUTER JOIN"
            JoinType.CROSS -> "CROSS JOIN"
            JoinType.LEFT_CROSS -> "LEFT CROSS JOIN"
            null -> "JOIN"
            else -> "JOIN"
        }
    }

    // --- G. Boolean Expressions (AND/OR/NOT) ---

    /**
     * Prints a condition, breaking lines at each top-level AND and OR.
     */
    private fun visitBooleanExpr(expr: Expr): Doc = booleanOperand(expr, SqlPrecedence.ANY)

    private fun booleanOperand(expr: Expr, min: Int): Doc {
        val doc = when (expr) {
            is ExprAnd -> booleanChain(flattenLeft(expr) { (it as? ExprAnd)?.let { e -> e.lhs to e.rhs } }, "AND ", SqlPrecedence.AND, SqlPrecedence.NOT)
            is ExprOr -> booleanChain(flattenLeft(expr) { (it as? ExprOr)?.let { e -> e.lhs to e.rhs } }, "OR ", SqlPrecedence.OR, SqlPrecedence.AND)
            is ExprNot -> text("NOT ") cat bracket("(", booleanOperand(expr.value, SqlPrecedence.ANY), ")")
            else -> return operand(expr, min)
        }
        return if (SqlPrecedence.of(expr) < min) bracket("(", doc, ")") else doc
    }

    /**
     * Joins the operands of a left-associative chain. The first operand may be another operator of the same
     * level; each later operand must bind more tightly, so `a AND (b AND c)` keeps its parentheses.
     */
    private fun booleanChain(operands: List<Expr>, keyword: String, first: Int, rest: Int): Doc {
        val docs = operands.mapIndexed { idx, e -> booleanOperand(e, if (idx == 0) first else rest) }
        return group(
            docs.reduceIndexed { idx, acc, doc ->
                if (idx > 0) acc cat Doc.Line cat text(keyword) cat doc else doc
            }
        )
    }

    /**
     * Returns the operands of a left-nested chain of one operator: `(a op b) op c` gives `[a, b, c]`. A right operand
     * that is the same operator is kept whole, because it was grouped in the source.
     */
    private fun flattenLeft(expr: Expr, split: (Expr) -> Pair<Expr, Expr>?): List<Expr> {
        val result = mutableListOf<Expr>()
        fun collect(e: Expr) {
            val parts = split(e)
            if (parts == null) {
                result.add(e)
            } else {
                collect(parts.first)
                result.add(parts.second)
            }
        }
        collect(expr)
        return result
    }

    /**
     * Prints [expr] where its position requires a precedence of at least [min], wrapping it in parentheses when it
     * binds less tightly. A query expression and VALUES are always wrapped.
     */
    private fun operand(expr: Expr, min: Int = SqlPrecedence.ANY): Doc {
        val doc = visit(expr, Unit)
        return if (SqlPrecedence.of(expr) < min || expr is ExprQuerySet || expr is ExprValues) bracket("(", doc, ")") else doc
    }

    // --- H. Expressions with Internal Breakpoints ---

    override fun visitExprCall(node: ExprCall, ctx: Unit): Doc {
        // COUNT(*) and calls with a hidden name, such as DATE_ADD, have their own source form.
        if (node.args.isEmpty() || node.function.identifier.text.startsWith(SYSTEM_PREFIX_INTERNAL)) {
            return leafExpr(node)
        }
        val funcName = node.function.sql(layout = SqlLayout.ONELINE, dialect = SqlDialect.STANDARD)
        val setq = when (node.setq?.code()) {
            SetQuantifier.ALL -> "ALL "
            SetQuantifier.DISTINCT -> "DISTINCT "
            else -> ""
        }
        val args = node.args.map { operand(it) }
        val argsDoc = if (setq.isNotEmpty()) {
            text(setq) cat commaJoin(args)
        } else {
            commaJoin(args)
        }
        return text(funcName) cat bracket("(", argsDoc, ")")
    }

    override fun visitExprCase(node: ExprCase, ctx: Unit): Doc {
        val parts = mutableListOf<Doc>()
        val caseKw = node.expr?.let { text("CASE ") cat operand(it) } ?: text("CASE")
        parts.add(caseKw)
        for (branch in node.branches) {
            parts.add(
                nest(
                    4,
                    Doc.HardLine cat text("WHEN ") cat operand(branch.condition) cat
                        text(" THEN ") cat operand(branch.expr)
                )
            )
        }
        node.defaultExpr?.let { parts.add(nest(4, Doc.HardLine cat text("ELSE ") cat operand(it))) }
        parts.add(Doc.HardLine cat text("END"))
        return parts.reduce { acc, doc -> acc cat doc }
    }

    override fun visitExprCoalesce(node: ExprCoalesce, ctx: Unit): Doc {
        val args = node.args.map { operand(it) }
        return text("COALESCE") cat bracket("(", commaJoin(args), ")")
    }

    override fun visitExprCast(node: ExprCast, ctx: Unit): Doc {
        val valueDoc = operand(node.value)
        val typeText = node.asType.sql(layout = SqlLayout.ONELINE, dialect = SqlDialect.STANDARD)
        return text("CAST") cat bracket("(", valueDoc cat text(" AS $typeText"), ")")
    }

    override fun visitExprBag(node: ExprBag, ctx: Unit): Doc {
        if (node.values.isEmpty()) return text("<<>>")
        val items = node.values.map { operand(it) }
        return bracket("<<", commaJoin(items), ">>")
    }

    override fun visitExprArray(node: ExprArray, ctx: Unit): Doc {
        if (node.values.isEmpty()) return text("[]")
        val items = node.values.map { operand(it) }
        return bracket("[", commaJoin(items), "]")
    }

    override fun visitExprStruct(node: ExprStruct, ctx: Unit): Doc {
        if (node.fields.isEmpty()) return text("{}")
        val fields = node.fields.map { f ->
            operand(f.name) cat text(": ") cat operand(f.value)
        }
        return bracket("{", commaJoin(fields), "}")
    }

    override fun visitExprOperator(node: ExprOperator, ctx: Unit): Doc {
        if (node.lhs == null) {
            return text(node.symbol) cat operand(node.rhs, SqlPrecedence.rhsMin(node))
        }
        val symbol = node.symbol
        val terms = flattenLeft(node) { e -> if (e is ExprOperator && e.symbol == symbol) e.lhs?.let { it to e.rhs } else null }
        val docs = terms.mapIndexed { idx, term ->
            if (idx == 0) operand(term, SqlPrecedence.of(node))
            else text(" $symbol ") cat operand(term, SqlPrecedence.rhsMin(node))
        }
        return group(docs.reduce { acc, doc -> acc cat doc })
    }

    override fun visitExprInCollection(node: ExprInCollection, ctx: Unit): Doc {
        val lhsDoc = operand(node.lhs, SqlPrecedence.PREDICATE)
        val notStr = if (node.isNot) " NOT IN " else " IN "
        val rhsDoc = operand(node.rhs, SqlPrecedence.OTHER_BINARY)
        return lhsDoc cat text(notStr) cat rhsDoc
    }

    override fun visitExprLike(node: ExprLike, ctx: Unit): Doc {
        val valueDoc = operand(node.value, SqlPrecedence.PREDICATE)
        val kw = if (node.isNot) " NOT LIKE " else " LIKE "
        val patternDoc = operand(node.pattern, SqlPrecedence.OTHER_BINARY)
        val escape = node.escape
        return if (escape != null) {
            valueDoc cat text(kw) cat patternDoc cat text(" ESCAPE ") cat operand(escape)
        } else {
            valueDoc cat text(kw) cat patternDoc
        }
    }

    override fun visitExprBetween(node: ExprBetween, ctx: Unit): Doc {
        val valueDoc = operand(node.value, SqlPrecedence.PREDICATE)
        val kw = if (node.isNot) " NOT BETWEEN " else " BETWEEN "
        val fromDoc = operand(node.from, SqlPrecedence.OTHER_BINARY)
        val toDoc = operand(node.to, SqlPrecedence.OTHER_BINARY)
        return group(
            valueDoc cat text(kw) cat fromDoc cat Doc.Line cat text("AND ") cat toDoc
        )
    }

    override fun visitExprMatch(node: ExprMatch, ctx: Unit): Doc {
        // The grammar only accepts MATCH in parentheses: `( exprPrimary MATCH gpmlPatternList )`.
        val exprDoc = operand(node.expr, SqlPrecedence.PRIMARY)
        val patternDoc = visit(node.pattern, ctx)
        return bracket("(", group(exprDoc cat Doc.Line cat text("MATCH ") cat patternDoc), ")")
    }

    override fun visitExprAnd(node: ExprAnd, ctx: Unit): Doc = visitBooleanExpr(node)
    override fun visitExprOr(node: ExprOr, ctx: Unit): Doc = visitBooleanExpr(node)
    override fun visitExprNot(node: ExprNot, ctx: Unit): Doc = visitBooleanExpr(node)

    // --- I. Set Operations ---

    private fun visitSetOp(setOp: QueryBody.SetOp): Doc {
        val level = setOpLevel(setOp)
        val lhsDoc = setOpOperand(setOp.lhs, level)
        val rhsDoc = setOpOperand(setOp.rhs, level + 1)
        val op = buildString {
            if (setOp.isOuter) append("OUTER ")
            when (setOp.type.setOpType.code()) {
                SetOpType.UNION -> append("UNION")
                SetOpType.INTERSECT -> append("INTERSECT")
                SetOpType.EXCEPT -> append("EXCEPT")
            }
            when (setOp.type.setq?.code()) {
                SetQuantifier.ALL -> append(" ALL")
                SetQuantifier.DISTINCT -> append(" DISTINCT")
            }
        }
        return group(lhsDoc cat Doc.Line cat text(op) cat Doc.Line cat rhsDoc)
    }

    /**
     * Prints an operand of a set operation. INTERSECT binds more tightly than UNION and EXCEPT, and all three are
     * left-associative, so an operand is wrapped when its set operation is below [min]. An operand with its own
     * WITH, ORDER BY, LIMIT or OFFSET is always wrapped.
     */
    private fun setOpOperand(expr: Expr, min: Int): Doc {
        if (expr !is ExprQuerySet) return operand(expr, SqlPrecedence.PRIMARY)
        val doc = visitExprQuerySet(expr, Unit)
        val body = expr.body
        val ownClauses = expr.with != null || expr.orderBy != null || expr.limit != null || expr.offset != null
        val loose = body is QueryBody.SetOp && setOpLevel(body) < min
        return if (ownClauses || loose) bracket("(", doc, ")") else doc
    }

    private fun setOpLevel(setOp: QueryBody.SetOp): Int =
        if (setOp.type.setOpType.code() == SetOpType.INTERSECT) INTERSECT_LEVEL else UNION_EXCEPT_LEVEL

    // --- J. Other Clauses ---

    private fun visitWhereClause(expr: Expr): Doc {
        return group(text("WHERE") cat nest(4, Doc.Line cat visitBooleanExpr(expr)))
    }

    private fun visitHavingClause(expr: Expr): Doc {
        return group(text("HAVING") cat nest(4, Doc.Line cat visitBooleanExpr(expr)))
    }

    private fun visitGroupByClause(groupBy: GroupBy): Doc {
        val kw = when (groupBy.strategy.code()) {
            GroupByStrategy.PARTIAL -> "GROUP PARTIAL BY"
            else -> "GROUP BY"
        }
        val keys = groupBy.keys.map { key ->
            val keyDoc = operand(key.expr)
            val alias = key.asAlias
            if (alias != null) keyDoc cat text(" AS ${alias.sql()}") else keyDoc
        }
        val base = commaSeparated(kw, keys)
        val groupAlias = groupBy.asAlias
        return if (groupAlias != null) {
            base cat text(" GROUP AS ${groupAlias.sql()}")
        } else {
            base
        }
    }

    private fun visitOrderByClause(orderBy: OrderBy): Doc {
        val sorts = orderBy.sorts.map { leafExpr(it) }
        return commaSeparated("ORDER BY", sorts)
    }

    private fun visitLetClause(let: Let): Doc {
        val bindings = let.bindings.map { b ->
            operand(b.expr) cat text(" AS ${b.asAlias.sql()}")
        }
        return commaSeparated("LET", bindings)
    }

    private fun visitExcludeClause(exclude: Exclude): Doc {
        val paths = exclude.excludePaths.map { leafExpr(it) }
        return commaSeparated("EXCLUDE", paths)
    }

    private fun visitWithClause(with: With): Doc {
        val kw = if (with.isRecursive) "WITH RECURSIVE" else "WITH"
        val elements = with.elements.map { elem ->
            val name = elem.queryName.sql()
            val cols = elem.columnList
            val colsPart = if (cols != null && cols.isNotEmpty()) {
                text("(${cols.joinToString(", ") { it.sql() }}) ")
            } else {
                Doc.Nil
            }
            text("$name ") cat colsPart cat text("AS ") cat
                bracket("(", visitExprQuerySet(elem.asQuery, Unit), ")")
        }
        return commaSeparated(kw, elements)
    }

    private fun visitWindowClause(window: WindowClause): Doc {
        val defs = window.definitions.map { leafExpr(it) }
        return commaSeparated("WINDOW", defs)
    }

    // --- K. Helpers ---

    private fun clause(kw: String, body: Doc): Doc {
        return group(text(kw) cat nest(4, Doc.Line cat body))
    }

    private fun commaSeparated(kw: String, items: List<Doc>): Doc {
        if (items.isEmpty()) return text(kw)
        return group(text(kw) cat nest(4, Doc.Line cat commaJoin(items)))
    }

    private fun leafExpr(node: AstNode): Doc {
        return text(node.sql(layout = SqlLayout.ONELINE, dialect = SqlDialect.STANDARD))
    }
}

/**
 * The prefix the parser adds to the name of a function that has no source form, such as DATE_ADD.
 */
internal const val SYSTEM_PREFIX_INTERNAL: String = "\uFDEF"

/**
 * Set-operation levels: INTERSECT binds more tightly than UNION and EXCEPT.
 */
private const val UNION_EXCEPT_LEVEL: Int = 1
private const val INTERSECT_LEVEL: Int = 2
