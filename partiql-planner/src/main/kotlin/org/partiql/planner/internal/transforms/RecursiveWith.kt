/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 *
 */

package org.partiql.planner.internal.transforms

import org.partiql.ast.AstNode
import org.partiql.ast.AstVisitor
import org.partiql.ast.FromExpr
import org.partiql.ast.FromJoin
import org.partiql.ast.Identifier
import org.partiql.ast.JoinType
import org.partiql.ast.QueryBody
import org.partiql.ast.SelectPivot
import org.partiql.ast.SetOpType
import org.partiql.ast.SetQuantifier
import org.partiql.ast.WithListElement
import org.partiql.ast.expr.Expr
import org.partiql.ast.expr.ExprPath
import org.partiql.ast.expr.ExprQuerySet
import org.partiql.ast.expr.ExprVarRef
import org.partiql.ast.expr.PathStep
import org.partiql.planner.internal.util.BinderUtils.toBinder

/**
 * Syntactic analysis of a `WITH RECURSIVE` clause (SQL:2023 Part 2, Subclause 7.17, Syntax Rule 3).
 *
 * A WITH list element (query) name is referenced when it is the root of a FROM source, e.g. `FROM x AS a` or
 * `FROM x.children AS c`. This mirrors how WITH list elements are resolved by the typer.
 *
 * A query violating the syntax rules is reported as invalid, whereas a valid query that is not (yet) supported is
 * reported as such; see [Violation]. As an exception, a recursive operand preceding the non-recursive one is reported
 * as invalid, as SQL engines require the non-recursive one first.
 */
internal object RecursiveWith {

    /**
     * A recursive WITH list element split into the non-recursive (seed) and recursive operands of its top-level UNION.
     */
    internal class Operands(
        val seed: Expr,
        val recursive: ExprQuerySet,
        val setq: SetQuantifier?,
    )

    /**
     * Thrown for a recursive query that cannot be planned.
     *
     * @property message describes the violated syntax rule, or the unsupported feature if [unsupported].
     * @property unsupported true if the query is valid, but uses a feature that is not supported.
     */
    internal class Violation(override val message: String, val unsupported: Boolean = false) : Exception(message)

    private fun invalid(message: String): Nothing = throw Violation(message)

    private fun unsupported(feature: String): Nothing = throw Violation(feature, unsupported = true)

    /**
     * Returns true if [name] (a WITH list element name) is referenced anywhere within [node].
     */
    internal fun references(node: AstNode, name: Identifier.Simple): Boolean = sites(node, name).isNotEmpty()

    /**
     * Returns true if the reference [identifier] matches the element (query) [name], as the typer resolves WITH list
     * elements (see Scope.matchRoot): a regular (unquoted) reference matches case-insensitively, and a delimited one
     * exactly. E.g. for an element `r`, the references `r`, `R`, and `"r"` match, but `"R"` does not.
     */
    private fun matches(identifier: Identifier.Simple, name: String): Boolean =
        identifier.text.equals(name, ignoreCase = identifier.isRegular)

    /**
     * Returns true if the query names [a] and [b] of two WITH list elements are equivalent (SQL:2023 Part 2, Subclause
     * 7.17, Syntax Rule 3.c); a regular (unquoted) name is case-insensitive. E.g. `r` and `"R"` are equivalent, as a
     * regular reference `r` would match both.
     *
     * This compares two element names. Whether a reference matches an element name is determined as by the typer, see
     * [matches].
     */
    internal fun equivalent(a: Identifier.Simple, b: Identifier.Simple): Boolean =
        a.text.equals(b.text, ignoreCase = a.isRegular || b.isRegular)

    /**
     * Returns true if [node] contains a WITH RECURSIVE clause (SQL:2023 Part 2, Subclause 7.17, Syntax Rule 3.h).
     */
    internal fun containsRecursiveWith(node: AstNode): Boolean {
        var found = false
        val visitor = object : AstVisitor<Unit, Unit>() {
            override fun defaultReturn(node: AstNode, ctx: Unit) = Unit
            override fun visitExprQuerySet(node: ExprQuerySet, ctx: Unit) {
                if (node.with?.isRecursive == true) {
                    found = true
                    return
                }
                defaultVisit(node, ctx)
            }
        }
        node.accept(visitor, Unit)
        return found
    }

    /**
     * Returns the indices of the elements (in [elements]) that are referenced from within [node].
     */
    internal fun dependencies(node: AstNode, elements: List<WithListElement>): Set<Int> {
        val roots = collect(node).map { it.first }
        return elements.indices.filter { i -> roots.any { matches(it, elements[i].queryName.text) } }.toSet()
    }

    /**
     * Splits the query of a recursive WITH list element into the non-recursive and recursive operands of its top-level
     * UNION [ALL].
     *
     * The supported form is `<non-recursive query> UNION [ALL] <recursive query>`, with one operand of each, in that
     * order, where the recursive operand is a SELECT query. The operands of nested UNIONs having the same set quantifier
     * are flattened (e.g. `a UNION ALL b UNION ALL c` has three operands) and validated, so that a query violating a
     * syntax rule is reported as invalid, before several operands are reported as unsupported. Other valid forms
     * (SQL:2023 Part 2, Subclause 7.17, Syntax Rule 3.j) are reported as unsupported.
     */
    internal fun split(element: WithListElement): Operands {
        val query = element.asQuery
        val name = element.queryName
        // Syntax Rule 3.j.ix.3; LIMIT is the PartiQL equivalent of <fetch first clause>.
        if (query.limit != null) {
            invalid("LIMIT is not allowed")
        }
        if (query.with != null) {
            unsupported("WITH clause within a recursive WITH list element")
        }
        if (query.orderBy != null) {
            unsupported("ORDER BY on a recursive WITH list element")
        }
        if (query.offset != null) {
            unsupported("OFFSET on a recursive WITH list element")
        }
        // Syntax Rule 3.j.vii: the query must contain a UNION having a non-recursive (anchor) operand.
        if (!hasAnchor(query.body, name)) {
            invalid("the query must be of the form <non-recursive query> UNION [ALL] <recursive query>")
        }
        val body = query.body as QueryBody.SetOp
        if (body.type.setOpType.code() != SetOpType.UNION || body.isOuter) {
            checkSetOps(query, name)
            unsupported("recursive query whose top-level set operator is not UNION")
        }
        val setq = body.type.setq
        val operands = mutableListOf<Expr>()
        flatten(body, setq?.code(), operands)
        val (recursives, seeds) = operands.partition { references(it, name) }
        if (seeds.isEmpty()) {
            // The anchor is a nested UNION, e.g. `(a UNION ALL b) UNION c` where `b` and `c` are recursive.
            operands.forEach { checkSetOps(it, name) }
            unsupported("recursive query whose non-recursive operand is within a nested set operation")
        }
        // The non-recursive query comes first, as SQL engines require (e.g. Spark: "The first child needs to be the
        // anchor term"), though SQL:2023 (Syntax Rule 3.j.vii) allows either order.
        if (references(operands.first(), name)) {
            invalid("the non-recursive query must come before the recursive query: <non-recursive query> UNION [ALL] <recursive query>")
        }
        for (operand in recursives) {
            if (operand is ExprQuerySet && operand.body is QueryBody.SFW) {
                validate(operand, name)
            } else {
                checkSetOps(operand, name)
                unsupported("recursive operand that is not a SELECT query")
            }
        }
        // SQL:2023 allows several of each, but engines differ (e.g. Redshift allows one of each, and Trino a single
        // recursive operand), so only the basic form, `seed UNION [ALL] recursive`, is supported.
        if (seeds.size > 1) {
            unsupported("several non-recursive operands in a recursive WITH list element")
        }
        if (recursives.size > 1) {
            unsupported("several recursive operands in a recursive WITH list element")
        }
        // A recursive operand is a SELECT query, see above.
        return Operands(seeds.single(), recursives.single() as ExprQuerySet, setq)
    }

    /**
     * Returns true if [body] is, or simply contains, a UNION having an operand that does not reference [name].
     */
    private fun hasAnchor(body: QueryBody, name: Identifier.Simple): Boolean {
        if (body !is QueryBody.SetOp) {
            return false
        }
        if (body.type.setOpType.code() == SetOpType.UNION && (!references(body.lhs, name) || !references(body.rhs, name))) {
            return true
        }
        return listOf(body.lhs, body.rhs).any { operand ->
            val nested = simplyContainedBody(operand)
            nested != null && hasAnchor(nested, name)
        }
    }

    /**
     * Returns the body of [operand] if it is a <query primary> (i.e. not a nested <query expression> with a WITH).
     */
    private fun simplyContainedBody(operand: Expr): QueryBody? =
        (operand as? ExprQuerySet)?.takeIf { it.with == null }?.body

    /**
     * Validates the set operations and SELECT queries that reference [name] within [expr] (SQL:2023 Part 2,
     * Subclause 7.17, Syntax Rules 3.j.ix.5.D and 3.j.ix.5.E).
     */
    private fun checkSetOps(expr: Expr, name: Identifier.Simple) {
        if (expr !is ExprQuerySet || !references(expr, name)) {
            return
        }
        when (val body = expr.body) {
            is QueryBody.SFW -> validate(expr, name)
            is QueryBody.SetOp -> {
                val type = body.type.setOpType.code()
                val all = body.type.setq?.code() == SetQuantifier.ALL
                if (all && (type == SetOpType.INTERSECT || type == SetOpType.EXCEPT)) {
                    invalid("the recursive reference must not appear within INTERSECT ALL or EXCEPT ALL")
                }
                if (type == SetOpType.EXCEPT && references(body.rhs, name)) {
                    invalid("the recursive reference must not appear in the right operand of EXCEPT")
                }
                checkSetOps(body.lhs, name)
                checkSetOps(body.rhs, name)
            }
            else -> Unit
        }
    }

    private fun flatten(body: QueryBody.SetOp, setq: Int?, operands: MutableList<Expr>) {
        val lhs = body.lhs
        val lhsBody = (lhs as? ExprQuerySet)?.body
        val flattenable = lhs is ExprQuerySet &&
            lhs.with == null && lhs.orderBy == null && lhs.limit == null && lhs.offset == null &&
            lhsBody is QueryBody.SetOp && !lhsBody.isOuter &&
            lhsBody.type.setOpType.code() == SetOpType.UNION &&
            lhsBody.type.setq?.code() == setq
        if (flattenable) {
            flatten(lhsBody as QueryBody.SetOp, setq, operands)
        } else {
            operands.add(lhs)
        }
        operands.add(body.rhs)
    }

    /**
     * Validates a SELECT query that references [name] (SQL:2023 Part 2, Subclause 7.17, Syntax Rules 3.j.ix and
     * 3.j.x). Aggregate and window functions are checked after the conversion to a plan, see RelConverter.
     */
    private fun validate(operand: ExprQuerySet, name: Identifier.Simple) {
        // A parenthesized operand having a WITH clause is a nested <query expression> (Syntax Rule 3.j.ix.5.B).
        if (operand.with != null) {
            invalid("the recursive reference must not appear within a subquery")
        }
        // Syntax Rule 3.j.ix.4.
        if (operand.limit != null) {
            invalid("the recursive reference must not appear in a query having a LIMIT")
        }
        if (operand.orderBy != null) {
            unsupported("ORDER BY on a recursive operand")
        }
        if (operand.offset != null) {
            unsupported("OFFSET on a recursive operand")
        }
        // PIVOT aggregates its input rows into a single tuple, like an aggregate function (Syntax Rule 3.j.ix.5.C).
        if ((operand.body as QueryBody.SFW).select is SelectPivot) {
            invalid("a recursive operand must not be a PIVOT query")
        }
        val sites = sites(operand, name)
        if (sites.size > 1) {
            invalid("the recursive reference must appear at most once in a recursive operand (linear recursion)")
        }
        val site = sites.single()
        // Syntax Rule 3.j.ix.4.
        if (site.limited) {
            invalid("the recursive reference must not appear in a query having a LIMIT")
        }
        if (site.nested) {
            invalid("the recursive reference must not appear within a subquery")
        }
        if (site.nullable) {
            invalid("the recursive reference must not appear on the null-producing side of an outer join")
        }
        if (site.derived) {
            unsupported("recursive reference within a derived table")
        }
        if (site.wildcard) {
            unsupported("path with wildcard steps over a recursive reference")
        }
    }

    /**
     * The position of a reference to a WITH list element.
     *
     * @property nested true if the reference is within a nested query expression (subquery), excluding [derived].
     * @property derived true if the reference is within a derived table of the FROM clause of the top-level query.
     * @property nullable true if the reference is on the null-producing side of an outer join.
     * @property wildcard true if the reference is the root of a path with wildcard steps, e.g. `FROM x[*].children[*]`.
     * @property limited true if the reference is within a nested query expression (or derived table) having a LIMIT.
     */
    private data class Site(
        val nested: Boolean,
        val derived: Boolean,
        val nullable: Boolean,
        val wildcard: Boolean = false,
        val limited: Boolean = false,
    )

    private fun sites(node: AstNode, name: Identifier.Simple): List<Site> =
        collect(node).filter { (root, _) -> matches(root, name.text) }.map { it.second }

    /**
     * Returns the root of each FROM source within [node] that may reference a WITH list element, with its position.
     */
    private fun collect(node: AstNode): List<Pair<Identifier.Simple, Site>> {
        val collector = SiteCollector()
        val ctx = Site(nested = false, derived = false, nullable = false)
        collector.scoped {
            when (node) {
                // The top-level query of the given node is not considered nested.
                is ExprQuerySet -> node.children.forEach { it.accept(collector, ctx) }
                else -> node.accept(collector, ctx)
            }
        }
        return collector.sites
    }

    /**
     * Collects the roots of the FROM sources that may reference a WITH list element: a FROM source whose root is a
     * variable, e.g. `FROM x AS a` or `FROM x.children AS c`, unless a FROM variable of the same or an enclosing query
     * shadows it, e.g. `r` in `FROM t AS r, r.kids AS k`, which the typer resolves to the local variable.
     */
    private class SiteCollector : AstVisitor<Unit, Site>() {

        val sites = mutableListOf<Pair<Identifier.Simple, Site>>()

        /**
         * The FROM variables bound so far, for each enclosing query (innermost last).
         */
        private val bound = ArrayDeque<MutableList<String>>()

        fun scoped(block: () -> Unit) {
            bound.addLast(mutableListOf())
            try {
                block()
            } finally {
                bound.removeLast()
            }
        }

        override fun defaultReturn(node: AstNode, ctx: Site) = Unit

        override fun visitExprQuerySet(node: ExprQuerySet, ctx: Site) = scoped {
            defaultVisit(node, ctx.copy(nested = true, limited = ctx.limited || node.limit != null))
        }

        // The FROM clause binds the variables of the other clauses, so it is visited first.
        override fun visitQueryBodySFW(node: QueryBody.SFW, ctx: Site) {
            node.from.accept(this, ctx)
            node.children.filter { it !== node.from }.forEach { it.accept(this, ctx) }
        }

        override fun visitFromJoin(node: FromJoin, ctx: Site) {
            val (lhsNullable, rhsNullable) = when (node.joinType?.code()) {
                JoinType.LEFT, JoinType.LEFT_OUTER, JoinType.LEFT_CROSS -> false to true
                JoinType.RIGHT, JoinType.RIGHT_OUTER, JoinType.RIGHT_CROSS -> true to false
                JoinType.FULL, JoinType.FULL_OUTER, JoinType.FULL_CROSS -> true to true
                else -> false to false
            }
            node.lhs.accept(this, ctx.copy(nullable = ctx.nullable || lhsNullable))
            node.rhs.accept(this, ctx.copy(nullable = ctx.nullable || rhsNullable))
            node.condition?.accept(this, ctx)
        }

        override fun visitFromExpr(node: FromExpr, ctx: Site) {
            val expr = node.expr
            val root = root(expr)
            if (root != null && !shadowed(root)) {
                sites.add(root to ctx.copy(wildcard = expr.hasWildcard()))
            }
            if (expr is ExprQuerySet && !ctx.nested && !ctx.derived) {
                // A derived table of the top-level query; its own query is not considered nested.
                scoped {
                    expr.children.forEach { it.accept(this, ctx.copy(derived = true, limited = ctx.limited || expr.limit != null)) }
                }
            } else {
                defaultVisit(node, ctx)
            }
            // The variables of this FROM source are visible to the following ones, and to the other clauses.
            val variables = bound.last()
            variables.add((node.asAlias ?: expr.toBinder(1)).text)
            node.atAlias?.let { variables.add(it.text) }
        }

        private fun shadowed(identifier: Identifier.Simple): Boolean =
            bound.any { variables -> variables.any { matches(identifier, it) } }

        private fun Expr.hasWildcard(): Boolean =
            this is ExprPath && (steps.any { it is PathStep.AllElements || it is PathStep.AllFields } || root.hasWildcard())

        private fun root(expr: Expr): Identifier.Simple? = when (expr) {
            is ExprVarRef -> expr.identifier.qualifier.firstOrNull() ?: expr.identifier.identifier
            is ExprPath -> root(expr.root)
            else -> null
        }
    }
}
