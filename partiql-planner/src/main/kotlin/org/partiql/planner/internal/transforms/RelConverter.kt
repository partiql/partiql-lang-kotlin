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
import org.partiql.ast.Exclude
import org.partiql.ast.ExcludeStep
import org.partiql.ast.From
import org.partiql.ast.FromExpr
import org.partiql.ast.FromJoin
import org.partiql.ast.FromType
import org.partiql.ast.GroupByStrategy
import org.partiql.ast.JoinType
import org.partiql.ast.Let
import org.partiql.ast.Let.Binding
import org.partiql.ast.Nulls
import org.partiql.ast.Order
import org.partiql.ast.OrderBy
import org.partiql.ast.QueryBody
import org.partiql.ast.SelectItem
import org.partiql.ast.SelectList
import org.partiql.ast.SelectPivot
import org.partiql.ast.SelectStar
import org.partiql.ast.SelectValue
import org.partiql.ast.SetOpType
import org.partiql.ast.SetQuantifier
import org.partiql.ast.Sort
import org.partiql.ast.WindowFunctionNullTreatment
import org.partiql.ast.WindowFunctionType
import org.partiql.ast.WindowFunctionType.Lag
import org.partiql.ast.WindowFunctionType.Lead
import org.partiql.ast.WindowSpecification
import org.partiql.ast.With
import org.partiql.ast.WithListElement
import org.partiql.ast.expr.Expr
import org.partiql.ast.expr.ExprPath
import org.partiql.ast.expr.ExprQuerySet
import org.partiql.ast.expr.ExprVarRef
import org.partiql.ast.expr.ExprWindowFunction
import org.partiql.ast.expr.PathStep
import org.partiql.planner.internal.Env
import org.partiql.planner.internal.PErrors
import org.partiql.planner.internal.ir.Rel
import org.partiql.planner.internal.ir.Rex
import org.partiql.planner.internal.ir.rel
import org.partiql.planner.internal.ir.relBinding
import org.partiql.planner.internal.ir.relOpAggregate
import org.partiql.planner.internal.ir.relOpAggregateCallUnresolved
import org.partiql.planner.internal.ir.relOpDistinct
import org.partiql.planner.internal.ir.relOpErr
import org.partiql.planner.internal.ir.relOpExclude
import org.partiql.planner.internal.ir.relOpExcludePath
import org.partiql.planner.internal.ir.relOpExcludeStep
import org.partiql.planner.internal.ir.relOpExcludeTypeCollIndex
import org.partiql.planner.internal.ir.relOpExcludeTypeCollWildcard
import org.partiql.planner.internal.ir.relOpExcludeTypeStructKey
import org.partiql.planner.internal.ir.relOpExcludeTypeStructSymbol
import org.partiql.planner.internal.ir.relOpExcludeTypeStructWildcard
import org.partiql.planner.internal.ir.relOpFilter
import org.partiql.planner.internal.ir.relOpJoin
import org.partiql.planner.internal.ir.relOpLimit
import org.partiql.planner.internal.ir.relOpOffset
import org.partiql.planner.internal.ir.relOpProject
import org.partiql.planner.internal.ir.relOpScan
import org.partiql.planner.internal.ir.relOpScanIndexed
import org.partiql.planner.internal.ir.relOpSort
import org.partiql.planner.internal.ir.relOpSortSpec
import org.partiql.planner.internal.ir.relOpUnpivot
import org.partiql.planner.internal.ir.relOpWindow
import org.partiql.planner.internal.ir.relOpWindowWindowFunction
import org.partiql.planner.internal.ir.relOpWith
import org.partiql.planner.internal.ir.relOpWithWithListElement
import org.partiql.planner.internal.ir.relType
import org.partiql.planner.internal.ir.rex
import org.partiql.planner.internal.ir.rexOpErr
import org.partiql.planner.internal.ir.rexOpLit
import org.partiql.planner.internal.ir.rexOpPivot
import org.partiql.planner.internal.ir.rexOpSelect
import org.partiql.planner.internal.ir.rexOpStruct
import org.partiql.planner.internal.ir.rexOpStructField
import org.partiql.planner.internal.ir.rexOpVarLocal
import org.partiql.planner.internal.ir.rexOpVarUnresolved
import org.partiql.planner.internal.transforms.AggregationTransform.syntheticAgg
import org.partiql.planner.internal.typer.CompilerType
import org.partiql.planner.internal.typer.PlanTyper.Companion.toCType
import org.partiql.planner.internal.util.BinderUtils.toBinder
import org.partiql.spi.catalog.Identifier
import org.partiql.spi.catalog.Identifier.Simple
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.Severity
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum

/**
 * Lexically scoped state for use in translating an individual SELECT statement.
 */
internal object RelConverter {

    /**
     * [PErrors.invalidWindowFunction] reason for SQL:2023 Subclause 9.23, Syntax Rule 5a.
     */
    private const val REASON_WINDOW_ORDER_REQUIRED =
        "requires an ORDER BY clause in its OVER specification. Without one, its result is the same for every row or depends on the order in which rows are read. Add an ORDER BY to the window"

    // IGNORE — so we don't have to non-null assert on operator inputs
    internal val nil = rel(relType(emptyList(), emptySet()), relOpErr("nil"))

    /**
     * Here we convert an SFW to composed [Rel]s, then apply the appropriate relation-value projection to get a [Rex].
     */
    internal fun apply(qSet: ExprQuerySet, env: Env): Rex {
        val newQSet = NormalizeSelect.normalize(qSet)
        val rex = when (val body = newQSet.body) {
            is QueryBody.SFW -> {
                val rel = newQSet.accept(ToRel(env), nil)
                when (val projection = body.select) {
                    // PIVOT ... FROM
                    is SelectPivot -> {
                        val key = projection.key.toRex(env)
                        val value = projection.value.toRex(env)
                        val type = (STRUCT)
                        val op = rexOpPivot(key, value, rel)
                        rex(type, op)
                    }
                    // SELECT VALUE ... FROM
                    is SelectValue -> {
                        assert(rel.type.schema.size == 1) {
                            "Expected SELECT VALUE's input to have a single binding. " +
                                "However, it contained: ${rel.type.schema.map { it.name }}."
                        }
                        val constructor = rex(ANY, rexOpVarLocal(0, 0))
                        val op = rexOpSelect(constructor, rel)
                        val type = when (rel.type.props.contains(Rel.Prop.ORDERED)) {
                            true -> (LIST)
                            else -> (BAG)
                        }
                        rex(type, op)
                    }
                    // SELECT * FROM
                    is SelectStar -> {
                        throw IllegalArgumentException("AST not normalized")
                    }
                    // SELECT ... FROM
                    is SelectList -> {
                        throw IllegalArgumentException("AST not normalized")
                    }
                    else -> error("Unexpected Select type: $projection")
                }
            }
            is QueryBody.SetOp -> {
                val rel = newQSet.accept(ToRel(env), nil)
                val constructor = rex(ANY, rexOpVarLocal(0, 0))
                val op = rexOpSelect(constructor, rel)
                val type = when (rel.type.props.contains(Rel.Prop.ORDERED)) {
                    true -> (LIST)
                    else -> (BAG)
                }
                rex(type, op)
            }
            else -> error("Unexpected QueryBody type: ${newQSet.body}")
        }
        return rex
    }

    /**
     * Syntax sugar for converting an [Expr] tree to a [Rex] tree.
     */
    private fun Expr.toRex(env: Env): Rex = RexConverter.apply(this, env)

    @Suppress("LocalVariableName")
    internal class ToRel(private val env: Env) : AstVisitor<Rel, Rel>() {

        override fun defaultReturn(node: AstNode, input: Rel): Rel =
            throw IllegalArgumentException("unsupported rel $node")

        /**
         * Translate SFW AST node to a pipeline of [Rel] operators; skip any SELECT VALUE or PIVOT projection.
         */

        override fun visitExprQuerySet(node: ExprQuerySet, ctx: Rel): Rel {
            val body = node.body
            val orderBy = node.orderBy
            val limit = node.limit
            val offset = node.offset
            val with = node.with
            when (body) {
                is QueryBody.SFW -> {
                    var sel = body
                    var rel = visitFrom(sel.from, nil)
                    rel = convertWhere(rel, sel.where)
                    // kotlin does not have destructuring reassignment
                    val (_transformed, _rel) = convertAgg(rel, sel, orderBy, env)
                    sel = _transformed.body
                    rel = _rel
                    // Plan.create (possibly rewritten) sel node
                    rel = convertHaving(rel, sel.having)
                    val (windowSel, windowRel) = convertWindow(rel, sel)
                    rel = windowRel
                    sel = windowSel
                    rel = convertOrderBy(rel, _transformed.orderBy)
                    // offset should precede limit
                    rel = convertOffset(rel, offset)
                    rel = convertLimit(rel, limit)
                    rel = convertExclude(rel, sel.exclude)
                    rel = convertLet(rel, sel.let)
                    // append SQL projection if present
                    rel = when (val projection = sel.select) {
                        is SelectValue -> {
                            val project = visitSelectValue(projection, rel)
                            visitSetQuantifier(projection.setq, project)
                        }
                        is SelectStar, is SelectList -> {
                            error("AST not normalized, found ${projection.javaClass.simpleName}")
                        }
                        is SelectPivot -> rel // Skip PIVOT
                        else -> error("Unexpected Select type: $projection")
                    }
                    rel = convertWith(rel, with)
                    return rel
                }
                is QueryBody.SetOp -> {
                    var rel = convertSetOp(body)
                    rel = convertOrderBy(rel, orderBy)
                    // offset should precede limit
                    rel = convertOffset(rel, offset)
                    rel = convertLimit(rel, limit)
                    rel = convertWith(rel, node.with)
                    return rel
                }
                else -> error("Unexpected QueryBody type: $body")
            }
        }

        /**
         * Given a [setQuantifier], this will return a [Rel] of [Rel.Op.Distinct] wrapping the [input].
         * If [setQuantifier] is null or ALL, this will return the [input].
         */
        private fun visitSetQuantifier(setQuantifier: SetQuantifier?, input: Rel): Rel {
            return when (setQuantifier?.code()) {
                SetQuantifier.DISTINCT -> rel(input.type, relOpDistinct(input))
                SetQuantifier.ALL, null -> input
                else -> error("Unexpected SetQuantifier type: $setQuantifier")
            }
        }

        override fun visitSelectList(node: SelectList, input: Rel): Rel {
            // this ignores aggregations
            val schema = mutableListOf<Rel.Binding>()
            val props = input.type.props
            val projections = mutableListOf<Rex>()
            node.items.forEach {
                val (binding, projection) = convertSelectItem(it)
                schema.add(binding)
                projections.add(projection)
            }
            val type = relType(schema, props)
            val op = relOpProject(input, projections)
            return rel(type, op)
        }

        override fun visitSelectValue(node: SelectValue, input: Rel): Rel {
            val name = node.constructor.toBinder(1).text
            val rex = RexConverter.apply(node.constructor, env)
            val schema = listOf(relBinding(name, rex.type, null))
            val props = input.type.props
            val type = relType(schema, props)
            val op = relOpProject(input, projections = listOf(rex))
            return rel(type, op)
        }

        override fun visitFrom(node: From, ctx: Rel): Rel {
            val tableRefs = node.tableRefs.map { visitFromTableRef(it, ctx) }
            return tableRefs.drop(1).fold(tableRefs.first()) { acc, tRef ->
                val joinType = Rel.Op.Join.Type.INNER
                val condition = rex(BOOL, rexOpLit(Datum.bool(true)))
                val schema = acc.type.schema + tRef.type.schema
                val props = emptySet<Rel.Prop>()
                val type = relType(schema, props)
                val op = relOpJoin(acc, tRef, condition, joinType)
                rel(type, op)
            }
        }

        override fun visitFromExpr(node: FromExpr, nil: Rel): Rel {
            val rex = RexConverter.applyRel(node.expr, env)
            val binding = when (val a = node.asAlias) {
                null -> error("AST not normalized, missing AS alias on $node")
                else -> relBinding(
                    name = a.text,
                    type = rex.type,
                    qualifier = null
                )
            }
            return when (node.fromType.code()) {
                FromType.SCAN -> {
                    when (val i = node.atAlias) {
                        null -> convertScan(rex, binding)
                        else -> {
                            val index = relBinding(
                                name = i.text,
                                type = (INT),
                                qualifier = null
                            )
                            convertScanIndexed(rex, binding, index)
                        }
                    }
                }
                FromType.UNPIVOT -> {
                    val atAlias = when (val at = node.atAlias) {
                        null -> error("AST not normalized, missing AT alias on UNPIVOT $node")
                        else -> relBinding(
                            name = at.text,
                            type = (STRING),
                            qualifier = null
                        )
                    }
                    convertUnpivot(rex, k = atAlias, v = binding)
                }
                else -> error("Unexpected FromType type: ${node.fromType}")
            }
        }

        /**
         * Appends [Rel.Op.Join] where the left and right sides are converted FROM sources
         *
         * TODO compute basic schema
         */
        override fun visitFromJoin(node: FromJoin, nil: Rel): Rel {
            val lhs = visitFromTableRef(node.lhs, nil)
            val rhs = visitFromTableRef(node.rhs, nil)
            val schema = lhs.type.schema + rhs.type.schema // Note: This gets more specific in PlanTyper. It is only used to find binding names here.
            val props = emptySet<Rel.Prop>()
            val condition = node.condition?.let { RexConverter.apply(it, env) } ?: rex(BOOL, rexOpLit(Datum.bool(true)))
            val joinType = when (node.joinType?.code()) {
                JoinType.LEFT_OUTER, JoinType.LEFT, JoinType.LEFT_CROSS -> Rel.Op.Join.Type.LEFT
                JoinType.RIGHT_OUTER, JoinType.RIGHT -> Rel.Op.Join.Type.RIGHT
                JoinType.FULL_OUTER, JoinType.FULL -> Rel.Op.Join.Type.FULL
                JoinType.INNER,
                JoinType.CROSS -> Rel.Op.Join.Type.INNER // Cross Joins are just INNER JOIN ON TRUE
                null -> Rel.Op.Join.Type.INNER // a JOIN b ON a.id = b.id <--> a INNER JOIN b ON a.id = b.id
                else -> error("Unexpected JoinType type: ${node.joinType}")
            }
            val type = relType(schema, props)
            val op = relOpJoin(lhs, rhs, condition, joinType)
            return rel(type, op)
        }

        // Helpers
        private fun convertScan(rex: Rex, binding: Rel.Binding): Rel {
            val schema = listOf(binding)
            val props = emptySet<Rel.Prop>()
            val type = relType(schema, props)
            val op = relOpScan(rex, isPathWildcard = false)
            return rel(type, op)
        }

        private fun convertScanIndexed(rex: Rex, binding: Rel.Binding, index: Rel.Binding): Rel {
            val schema = listOf(binding, index)
            val props = emptySet<Rel.Prop>()
            val type = relType(schema, props)
            val op = relOpScanIndexed(rex)
            return rel(type, op)
        }

        /**
         * Output schema of an UNPIVOT is < k, v >
         *
         * @param rex
         * @param k
         * @param v
         */
        private fun convertUnpivot(rex: Rex, k: Rel.Binding, v: Rel.Binding): Rel {
            val schema = listOf(k, v)
            val props = emptySet<Rel.Prop>()
            val type = relType(schema, props)
            val op = relOpUnpivot(rex, isPathWildcard = false)
            return rel(type, op)
        }

        private fun convertSelectItem(item: SelectItem) = when (item) {
            is SelectItem.Star -> convertSelectItemStar(item)
            is SelectItem.Expr -> convertSelectItemExpr(item)
            else -> error("Unexpected SelectItem type: $item")
        }

        private fun convertSelectItemStar(item: SelectItem.Star): Pair<Rel.Binding, Rex> {
            throw IllegalArgumentException("AST not normalized")
        }

        private fun convertSelectItemExpr(item: SelectItem.Expr): Pair<Rel.Binding, Rex> {
            val name = when (val a = item.asAlias) {
                null -> error("AST not normalized, missing AS alias on select item $item")
                else -> a.text
            }
            val rex = RexConverter.apply(item.expr, env)
            val binding = relBinding(name, rex.type, null)
            return binding to rex
        }

        private fun convertLetBinding(binding: Binding): Pair<Rel.Binding, Rex> {
            val name = binding.asAlias.text
            val rex = RexConverter.apply(binding.expr, env)
            val newBinding = relBinding(name, rex.type, null)
            return newBinding to rex
        }

        /**
         * Append [Rel.Op.Filter] only if a WHERE condition exists
         */
        private fun convertWhere(input: Rel, expr: Expr?): Rel {
            if (expr == null) {
                return input
            }
            val type = input.type
            val predicate = expr.toRex(env)
            val op = relOpFilter(input, predicate)
            return rel(type, op)
        }

        /**
         * Append [Rel.Op.Aggregate] only if SELECT/HAVING/ORDER BY contains aggregate expressions.
         *
         * TODO Set quantifiers
         * TODO Group As
         *
         * @return Pair<Ast.Expr.SFW, Rel> is returned where
         *         1. AggregationTransform.Result has every Ast.Expr.CallAgg replaced by a synthetic Ast.Expr.Var
         *         2. Rel which has the appropriate Rex.Agg calls and groups
         */
        private fun convertAgg(input: Rel, body: QueryBody.SFW, orderBy: OrderBy?, env: Env): Pair<AggregationTransform.Result, Rel> {
            val groupBy = body.groupBy

            // Rewrite and extract all aggregations in the SFW Body(SELECT/HAVING) and ORDER BY clause
            val transformResult = AggregationTransform.apply(body, orderBy, env)
            val aggregations = transformResult.aggregations

            // No aggregation planning required for GROUP BY
            if (aggregations.isEmpty() && groupBy == null) {
                return Pair(transformResult, input)
            }

            // Build the schema -> (calls... groups...)
            val schema = mutableListOf<Rel.Binding>()
            val props = emptySet<Rel.Prop>()

            // Build the rel operator
            var strategy = Rel.Op.Aggregate.Strategy.FULL
            // Extract table qualifier from GROUP BY expressions or infer from FROM clause
            val tableQualifier = groupBy?.keys?.firstOrNull()?.let { extractQualifier(it.expr) }
                ?: inferTableQualifierFromInput(input)
            val calls = aggregations.mapIndexed { i, expr ->
                val binding = relBinding(
                    name = syntheticAgg(i),
                    type = (ANY),
                    qualifier = tableQualifier
                )
                schema.add(binding)
                val args = expr.args.map { arg -> arg.toRex(env) }
                val id = AstToPlan.convert(expr.function)
                val setq = when (expr.setq?.code()) {
                    null -> org.partiql.planner.internal.ir.SetQuantifier.ALL
                    SetQuantifier.ALL -> org.partiql.planner.internal.ir.SetQuantifier.ALL
                    SetQuantifier.DISTINCT -> org.partiql.planner.internal.ir.SetQuantifier.DISTINCT
                    else -> error("Unexpected SetQuantifier type: ${expr.setq}")
                }
                relOpAggregateCallUnresolved(id, setq, args)
            }.toMutableList()

            // Add GROUP_AS aggregation
            groupBy?.let { gb ->
                gb.asAlias?.let { groupAs ->
                    val binding = relBinding(groupAs.text, ANY, null)
                    schema.add(binding)
                    val fields = input.type.schema.mapIndexed { bindingIndex, currBinding ->
                        rexOpStructField(
                            k = rex(STRING, rexOpLit(Datum.string(currBinding.name))),
                            v = rex(ANY, rexOpVarLocal(0, bindingIndex))
                        )
                    }
                    val arg = listOf(rex(ANY, rexOpStruct(fields)))
                    calls.add(
                        relOpAggregateCallUnresolved(
                            Identifier.regular("group_as"),
                            org.partiql.planner.internal.ir.SetQuantifier.ALL,
                            arg,
                        ),
                    )
                }
            }
            var groups = emptyList<Rex>()
            if (groupBy != null) {
                groups = groupBy.keys.map { it ->
                    if (it.asAlias == null) {
                        error("not normalized, group key $it missing unique name")
                    }
                    val binding = relBinding(
                        name = it.asAlias!!.text,
                        type = (ANY),
                        qualifier = tableQualifier
                    )
                    schema.add(binding)
                    it.expr.toRex(env)
                }
                strategy = when (groupBy.strategy.code()) {
                    GroupByStrategy.FULL -> Rel.Op.Aggregate.Strategy.FULL
                    GroupByStrategy.PARTIAL -> Rel.Op.Aggregate.Strategy.PARTIAL
                    else -> error("Unexpected GroupByStrategy type: ${groupBy.strategy}")
                }
            }
            val type = relType(schema, props)
            val op = relOpAggregate(input, strategy, calls, groups)
            val rel = rel(type, op)
            return Pair(transformResult, rel)
        }

        /**
         * Append [Rel.Op.Window] only if SELECT & ORDER BY contains window functions and/or if the WINDOW clause exists.
         * A WINDOW clause definition that no window function uses has no output, but is still planned, so that the typer
         * checks it (SQL:2023 Subclause 7.15, Syntax Rule 4); the typer then drops it.
         */
        private fun convertWindow(input: Rel, select: QueryBody.SFW): Pair<QueryBody.SFW, Rel> {
            // Rewrite and extract all window functions in the SELECT clause
            val (sel, windowFunctions) = WindowTransform.apply(select)
            if (windowFunctions.isEmpty() && select.window == null) {
                return Pair(select, input)
            }

            // Grab window definitions and add to internal data structure
            val windows = InternalWindowDefinitions(env)
            select.window?.definitions?.map {
                val error = it.specification.existingName?.let { reportWindowReferencingOtherWindow() }
                windows.addWindowDef(it.name.text, it.specification, error)
            }

            // Loop through functions and add to internal data structure
            windowFunctions.forEach { (bindingName, function) ->
                val spec = function.windowSpecification
                // We currently don't support creating windows from windows.
                // If an existing name exists, we need to make sure that we aren't partitioning/sorting against it.
                if (spec.existingName != null) {
                    val refinesWindow = spec.orderClause != null || spec.partitionClause != null
                    val error = if (refinesWindow) reportWindowReferencingOtherWindow() else null
                    windows.addFunctionWithWindowRef(spec.existingName!!.text, function, bindingName, error)
                } else {
                    windows.addFunctionWithInLineWindowSpec(spec, function, bindingName)
                }
            }

            // Convert window definitions to plan nodes. Fold to each be their own window nodes, and return.
            // Schema = (input bindings... functions...)
            val rel = windows.getAll().foldRight(input) { window, current ->
                val functionBindings = window.functionBindings.map { relBinding(it, PType.dynamic().toCType(), null) }
                val newSchema = current.type.schema + functionBindings
                val type = relType(newSchema, emptySet())
                warnIfWindowOrderMissing(window)
                val orderBy = window.spec.orderClause?.sorts?.map { convertSort(it) } ?: emptyList()
                val partitions = window.spec.partitionClause?.map {
                    val op = rexOpVarUnresolved(AstToPlan.convert(it.columnReference), Rex.Op.Var.Scope.LOCAL)
                    rex(PType.dynamic().toCType(), op)
                } ?: emptyList()
                val functionNodes = window.functions.map { convertWindowFunction(it) }
                val op = relOpWindow(window.name, current, functionNodes, partitions, orderBy)
                rel(type, op)
            }
            return Pair(sel, convertUnsupportedWindowFunctions(rel, windows.getUnsupportedFunctions()))
        }

        private fun reportWindowReferencingOtherWindow(): PError {
            val error = PErrors.featureNotSupported("Window referencing other window")
            env.listener.report(error)
            return error
        }

        /**
         * Appends each window function whose window is not supported as an error that keeps the problem reported for it.
         * Planning it over the window it references instead would drop the refinement, e.g. the ORDER BY of
         * `OVER (w ORDER BY x)`, and change the result.
         * @param functions the binding name and the problem of each window function.
         */
        private fun convertUnsupportedWindowFunctions(input: Rel, functions: List<Pair<String, PError>>): Rel {
            if (functions.isEmpty()) {
                return input
            }
            val bindings = input.type.schema.indices.map { rex(ANY, rexOpVarLocal(0, it)) }
            val errors = functions.map { (_, error) -> rex(ANY, rexOpErr(error)) }
            val schema = input.type.schema + functions.map { (name, _) -> relBinding(name, ANY, null) }
            return rel(relType(schema, emptySet()), relOpProject(input, bindings + errors))
        }

        private class InternalWindowDefinitions(
            private val env: Env
        ) {
            private val definitions = mutableMapOf<String, InternalWindowDefinition>()
            private val inLineWindowDefs = mutableListOf<InternalWindowDefinition>()
            private val unsupportedFunctions = mutableListOf<Pair<String, PError>>()

            /**
             * @param error the problem reported for [spec] if it is not supported.
             */
            fun addWindowDef(name: String, spec: WindowSpecification, error: PError?) {
                assertKeyDoesNotExist(name)
                definitions[name] = InternalWindowDefinition(name, spec, mutableListOf(), mutableListOf(), error)
            }

            fun addFunctionWithInLineWindowSpec(spec: WindowSpecification, function: ExprWindowFunction, functionBinding: String) {
                val def = InternalWindowDefinition(null, spec, mutableListOf(), mutableListOf())
                def.functions.add(function)
                def.functionBindings.add(functionBinding)
                inLineWindowDefs.add(def)
            }

            /**
             * @param error the problem reported for the window specification of [function] if it is not supported.
             */
            fun addFunctionWithWindowRef(name: String, function: ExprWindowFunction, functionBinding: String, error: PError?) {
                val def = getStrict(name) ?: return
                val unsupported = error ?: def.error
                if (unsupported != null) {
                    unsupportedFunctions.add(functionBinding to unsupported)
                    return
                }
                def.functions.add(function)
                def.functionBindings.add(functionBinding)
            }

            fun getAll(): List<InternalWindowDefinition> {
                return definitions.values + inLineWindowDefs
            }

            /**
             * @return the binding name and the problem of each window function whose window is not supported.
             */
            fun getUnsupportedFunctions(): List<Pair<String, PError>> = unsupportedFunctions

            private fun assertKeyDoesNotExist(name: String) {
                if (definitions.containsKey(name)) {
                    val id = org.partiql.spi.catalog.Identifier.delimited(name)
                    env.listener.report(PErrors.varRefAmbiguous(null, id))
                    return
                }
            }

            private fun getStrict(name: String): InternalWindowDefinition? {
                return definitions[name] ?: run {
                    val id = org.partiql.spi.catalog.Identifier.delimited(name)
                    env.listener.report(PErrors.varRefNotFound(null, id, emptyList()))
                    return null
                }
            }
        }

        private class InternalWindowDefinition(
            val name: String? = null,
            val spec: WindowSpecification,
            val functions: MutableList<ExprWindowFunction>,
            val functionBindings: MutableList<String>,
            val error: PError? = null
        )

        private fun convertSort(it: Sort): Rel.Op.Sort.Spec {
            val rex = it.expr.toRex(env)
            val order = when (it.order?.code()) {
                Order.DESC -> when (it.nulls?.code()) {
                    Nulls.LAST -> Rel.Op.Sort.Order.DESC_NULLS_LAST
                    Nulls.FIRST, null -> Rel.Op.Sort.Order.DESC_NULLS_FIRST
                    else -> error("Unexpected Nulls type: ${it.nulls}")
                }
                else -> when (it.nulls?.code()) {
                    Nulls.FIRST -> Rel.Op.Sort.Order.ASC_NULLS_FIRST
                    Nulls.LAST, null -> Rel.Op.Sort.Order.ASC_NULLS_LAST
                    else -> error("Unexpected Nulls type: ${it.nulls}")
                }
            }
            return relOpSortSpec(rex, order)
        }

        /**
         * SQL:2023 Subclause 9.23, Syntax Rule 5a: if a <rank function type> (RANK, DENSE_RANK, PERCENT_RANK,
         * CUME_DIST), <ntile function>, or <lead or lag function> is specified, then the window ordering clause shall
         * be present. ROW_NUMBER is exempt.
         *
         * For backward compatibility, a violation is reported as a [PErrors.invalidWindowFunction] warning (one per
         * offending function in [window]) rather than an error, and the window is still planned: without an ordering,
         * every row of the partition is a peer, so e.g. RANK() is 1 for every row, and LEAD/LAG depend on input order.
         *
         * The window function examples in RFC 0035 omit the ORDER BY; see https://github.com/partiql/partiql-lang/issues/105.
         * TODO: Check NTILE once it is supported (https://github.com/partiql/partiql-lang-kotlin/issues/1997).
         */
        private fun warnIfWindowOrderMissing(window: InternalWindowDefinition) {
            if (window.spec.orderClause != null) {
                return
            }
            window.functions
                .mapNotNull { windowOrderRequiredName(it.functionType) }
                .forEach {
                    env.listener.report(
                        PErrors.invalidWindowFunction(it, REASON_WINDOW_ORDER_REQUIRED, Severity.WARNING())
                    )
                }
        }

        /**
         * @return the (lowercase) plan name of the built-in window function [type], or null if [type] is not a ranking or
         * navigation function.
         */
        private fun windowFunctionName(type: WindowFunctionType): String? = when (type) {
            is WindowFunctionType.Rank -> "rank"
            is WindowFunctionType.DenseRank -> "dense_rank"
            is WindowFunctionType.PercentRank -> "percent_rank"
            is WindowFunctionType.CumeDist -> "cume_dist"
            is WindowFunctionType.RowNumber -> "row_number"
            is Lag -> "lag"
            is Lead -> "lead"
            else -> null
        }

        /**
         * @return the (uppercase) name of [type] if it requires a window ordering clause per SQL:2023 Subclause 9.23,
         * Syntax Rule 5a (the rank functions and LEAD/LAG; NTILE once supported); null otherwise. The functions are
         * listed explicitly so that each new window function needs a decision.
         */
        private fun windowOrderRequiredName(type: WindowFunctionType): String? = when (type) {
            is WindowFunctionType.Rank, is WindowFunctionType.DenseRank, is WindowFunctionType.PercentRank,
            is WindowFunctionType.CumeDist, is Lead, is Lag -> windowFunctionName(type)?.uppercase()
            else -> null
        }

        private fun convertWindowFunction(node: ExprWindowFunction): Rel.Op.Window.WindowFunction {
            return when (val windowType = node.functionType) {
                // No args
                is WindowFunctionType.Rank, is WindowFunctionType.DenseRank, is WindowFunctionType.PercentRank,
                is WindowFunctionType.CumeDist, is WindowFunctionType.RowNumber -> {
                    val name = windowFunctionName(windowType) ?: run {
                        val cause = IllegalStateException("Unexpected WindowFunctionType type: $windowType")
                        env.listener.report(PErrors.internalError(cause))
                        "unknown"
                    }
                    relOpWindowWindowFunction(name, emptyList(), false, emptyList(), CompilerType(PType.dynamic()), null)
                }
                is WindowFunctionType.LeadOrLag -> {
                    val name = windowFunctionName(windowType)
                        ?: error("Unsupported Lead/Lag type: ${windowType.javaClass.simpleName}.")
                    val isIgnoreNulls = when (windowType.nullTreatment?.code()) {
                        WindowFunctionNullTreatment.RESPECT_NULLS, null -> false
                        WindowFunctionNullTreatment.IGNORE_NULLS -> true
                        else -> {
                            val cause = IllegalStateException("Unexpected WindowFunctionNullTreatment type: ${windowType.nullTreatment}")
                            env.listener.report(PErrors.internalError(cause))
                            false
                        }
                    }
                    val extent = windowType.extent.toRex(env)
                    val offset = windowType.offset?.let { rex(CompilerType(PType.bigint()), rexOpLit(Datum.bigint(it))) } ?: rex(CompilerType(PType.bigint()), rexOpLit(Datum.bigint(1)))
                    val default = windowType.defaultValue?.toRex(env) ?: rex(extent.type, rexOpLit(Datum.nullValue(extent.type)))
                    val args = listOf(extent, offset, default)
                    relOpWindowWindowFunction(name, args, isIgnoreNulls, null, null, null)
                }
                is WindowFunctionType.Aggregate -> convertAggregateWindowFunction(windowType)
                else -> {
                    val cause = IllegalStateException("Unexpected WindowFunctionType type: $windowType")
                    env.listener.report(PErrors.internalError(cause))
                    relOpWindowWindowFunction("unknown", emptyList(), false, emptyList(), CompilerType(PType.dynamic()), null)
                }
            }
        }

        /**
         * Converts an aggregate window function (e.g. `SUM(x) OVER (...)`) to a window function holding an unresolved
         * aggregate call with the aggregate name as written. The typer validates the call (only the built-in COUNT,
         * SUM, AVG, MIN, and MAX; SQL:2023 Subclause 9.23, Syntax Rule 8d for DISTINCT) and resolves it like a GROUP BY
         * aggregate call (see [Rel.Op.Aggregate.Call.Unresolved]), so window aggregates share the typing rules and
         * accumulators with group aggregation. `COUNT(*)` is represented (as for group aggregation) by a call to
         * `count` with no arguments.
         */
        private fun convertAggregateWindowFunction(node: WindowFunctionType.Aggregate): Rel.Op.Window.WindowFunction {
            val setq = when (node.setq?.code()) {
                SetQuantifier.DISTINCT -> org.partiql.planner.internal.ir.SetQuantifier.DISTINCT
                SetQuantifier.ALL, null -> org.partiql.planner.internal.ir.SetQuantifier.ALL
                else -> error("Unexpected SetQuantifier type: ${node.setq}")
            }
            val args = node.args.map { it.toRex(env) }
            val call = relOpAggregateCallUnresolved(AstToPlan.convert(node.function), setq, args)
            return relOpWindowWindowFunction(node.function.identifier.text.lowercase(), emptyList(), false, null, null, call)
        }

        /**
         * Append [Rel.Op.Filter] only if a HAVING condition exists
         *
         * Notes:
         *  - This currently does not support aggregation expressions in the WHERE condition
         */
        private fun convertHaving(input: Rel, expr: Expr?): Rel {
            if (expr == null) {
                return input
            }
            val type = input.type
            val predicate = expr.toRex(env)
            val op = relOpFilter(input, predicate)
            return rel(type, op)
        }

        private fun visitIfQuerySet(expr: Expr): Rel {
            return when (expr) {
                is ExprQuerySet -> visit(expr, nil)
                else -> {
                    val rex = RexConverter.applyRel(expr, env)
                    val op = relOpScan(rex, isPathWildcard = false)
                    val type = Rel.Type(listOf(Rel.Binding("_1", ANY, null)), props = emptySet())
                    return rel(type, op)
                }
            }
        }

        /**
         * Append SQL set operator if present
         */
        private fun convertSetOp(setExpr: QueryBody.SetOp): Rel {
            val lhs = visitIfQuerySet(setExpr.lhs)
            val rhs = visitIfQuerySet(setExpr.rhs)
            val type = Rel.Type(listOf(Rel.Binding("_0", ANY, null)), props = emptySet())
            val quantifier = when (setExpr.type.setq?.code()) {
                SetQuantifier.ALL -> org.partiql.planner.internal.ir.SetQuantifier.ALL
                null, SetQuantifier.DISTINCT -> org.partiql.planner.internal.ir.SetQuantifier.DISTINCT
                else -> error("Unexpected SetQuantifier type: ${setExpr.type.setq}")
            }
            val outer = setExpr.isOuter
            val op = when (setExpr.type.setOpType.code()) {
                SetOpType.UNION -> Rel.Op.Union(quantifier, outer, lhs, rhs)
                SetOpType.EXCEPT -> Rel.Op.Except(quantifier, outer, lhs, rhs)
                SetOpType.INTERSECT -> Rel.Op.Intersect(quantifier, outer, lhs, rhs)
                else -> error("Unexpected SetOpType type: ${setExpr.type.setOpType}")
            }
            return rel(type, op)
        }

        /**
         * Append [Rel.Op.Sort] only if an ORDER BY clause is present
         */
        private fun convertOrderBy(input: Rel, orderBy: OrderBy?): Rel {
            if (orderBy == null) {
                return input
            }
            val type = input.type.copy(props = setOf(Rel.Prop.ORDERED))
            val specs = orderBy.sorts.map {
                val rex = it.expr.toRex(env)
                val order = when (it.order?.code()) {
                    Order.DESC -> when (it.nulls?.code()) {
                        Nulls.LAST -> Rel.Op.Sort.Order.DESC_NULLS_LAST
                        Nulls.FIRST, null -> Rel.Op.Sort.Order.DESC_NULLS_FIRST
                        else -> error("Unexpected Nulls type: ${it.nulls}")
                    }
                    else -> when (it.nulls?.code()) {
                        Nulls.FIRST -> Rel.Op.Sort.Order.ASC_NULLS_FIRST
                        Nulls.LAST, null -> Rel.Op.Sort.Order.ASC_NULLS_LAST
                        else -> error("Unexpected Nulls type: ${it.nulls}")
                    }
                }
                relOpSortSpec(rex, order)
            }
            val op = relOpSort(input, specs)
            return rel(type, op)
        }

        /**
         * Append [Rel.Op.Limit] if there is a LIMIT
         */
        private fun convertLimit(input: Rel, limit: Expr?): Rel {
            if (limit == null) {
                return input
            }
            val type = input.type
            val rex = RexConverter.apply(limit, env)
            val op = relOpLimit(input, rex)
            return rel(type, op)
        }

        /**
         * Concatenate bindings in LET clause with existing env bindings from input
         */
        private fun convertLet(input: Rel, let: Let?): Rel {
            if (let == null) {
                return input
            }
            val schema = input.type.schema.toMutableList()
            val props = input.type.props
            val projections = mutableListOf<Rex>()
            repeat(input.type.schema.size) { index ->
                projections.add(rex(ANY, rexOpVarLocal(0, index)))
            }
            let.bindings.forEach {
                val (newBinding, projection) = convertLetBinding(it)
                schema.add(newBinding)
                projections.add(projection)
            }
            val type = relType(schema, props)
            val op = relOpProject(input, projections)
            return rel(type, op)
        }

        /**
         * Append [Rel.Op.Offset] if there is an OFFSET
         */
        private fun convertOffset(input: Rel, offset: Expr?): Rel {
            if (offset == null) {
                return input
            }
            val type = input.type
            val rex = RexConverter.apply(offset, env)
            val op = relOpOffset(input, rex)
            return rel(type, op)
        }

        /**
         * Append [Rel.Op.With] if there is a WITH clause
         */
        private fun convertWith(input: Rel, with: With?): Rel {
            if (with == null) {
                return input
            }
            if (with.isRecursive) {
                return convertWithRecursive(input, with)
            }
            val type = input.type
            val elements = with.elements.map { element ->
                if (element.columnList != null) {
                    env.listener.report(PErrors.featureNotSupported("WITH clause column list"))
                }
                val query = RexConverter.apply(element.asQuery, env)
                relOpWithWithListElement(element.queryName.text, query, null)
            }
            val op = relOpWith(input, elements)
            return rel(type, op)
        }

        /**
         * Append [Rel.Op.With] for a WITH RECURSIVE clause.
         *
         * Each element may reference any element of the list (SQL:2023 Part 2, Subclause 7.17, Syntax Rule 3.i), so the
         * elements are emitted in dependency order. An element referencing itself is recursive, and its body is
         * converted to a [Rel.Op.RecursiveUnion]. Mutually recursive elements are not yet supported.
         */
        private fun convertWithRecursive(input: Rel, with: With): Rel {
            val elements = with.elements
            // Elements containing a nested WITH RECURSIVE clause (Syntax Rule 3.h) are reported, and not converted.
            val nestedRecursive = mutableMapOf<Int, PError>()
            elements.forEachIndexed { i, element ->
                val name = element.queryName
                if (elements.subList(0, i).any { RecursiveWith.equivalent(it.queryName, name) }) {
                    env.listener.report(PErrors.invalidRecursiveQuery(name.text, "the query name is defined more than once in the WITH RECURSIVE clause"))
                }
                if (RecursiveWith.containsRecursiveWith(element.asQuery)) {
                    val problem = PErrors.invalidRecursiveQuery(name.text, "an element of a WITH RECURSIVE clause must not contain another WITH RECURSIVE clause")
                    env.listener.report(problem)
                    nestedRecursive[i] = problem
                }
            }
            val dependencies = elements.map { RecursiveWith.dependencies(it.asQuery, elements) }
            val converted = orderByDependencies(dependencies, elements.map { it.queryName.text }).map { i ->
                val element = elements[i]
                val name = element.queryName.text
                val columnList = element.columnList
                // Syntax Rule 3.d.ii.1; a regular (unquoted) column name is case-insensitive.
                val duplicate = columnList != null && columnList.indices.any { j ->
                    columnList.subList(0, j).any { RecursiveWith.equivalent(it, columnList[j]) }
                }
                val columns = when {
                    columnList == null -> {
                        env.listener.report(PErrors.invalidRecursiveQuery(name, "a column list is required for each element of a WITH RECURSIVE clause"))
                        null
                    }
                    duplicate -> {
                        env.listener.report(PErrors.invalidRecursiveQuery(name, "the column list must not contain duplicate names"))
                        null
                    }
                    else -> columnList.map { it.text }
                }
                val representation = when {
                    i in nestedRecursive -> rex(ANY, rexOpErr(nestedRecursive.getValue(i)))
                    dependencies[i].contains(i) -> convertRecursiveElement(element)
                    else -> RexConverter.apply(element.asQuery, env)
                }
                relOpWithWithListElement(name, representation, columns)
            }
            val op = relOpWith(input, converted)
            return rel(input.type, op)
        }

        /**
         * Returns the element indices in an order where each element follows the elements it depends on (excluding
         * itself). Ties keep the original order. Reports elements on a dependency cycle (mutual recursion).
         */
        private fun orderByDependencies(dependencies: List<Set<Int>>, names: List<String>): List<Int> {
            // Kahn's algorithm, ignoring an element's dependency on itself (its recursion). The ready element with the
            // smallest index is placed first, so that ties keep the original order.
            val n = dependencies.size
            val dependents = List(n) { mutableListOf<Int>() }
            val pending = IntArray(n)
            for (i in 0 until n) {
                for (j in dependencies[i]) {
                    if (j != i) {
                        dependents[j].add(i)
                        pending[i]++
                    }
                }
            }
            val ready = java.util.PriorityQueue<Int>()
            (0 until n).filterTo(ready) { pending[it] == 0 }
            val ordered = ArrayList<Int>(n)
            while (ready.isNotEmpty()) {
                val i = ready.poll()
                ordered.add(i)
                for (k in dependents[i]) {
                    if (--pending[k] == 0) {
                        ready.add(k)
                    }
                }
            }
            if (ordered.size < n) {
                // The remaining elements are on, or depend on, a dependency cycle; report those on a cycle.
                val placed = BooleanArray(n).also { flags -> ordered.forEach { flags[it] = true } }
                val remaining = (0 until n).filter { !placed[it] }
                val cycle = onCycle(dependencies).filter { !placed[it] }
                val named = cycle.ifEmpty { remaining }.joinToString(", ") { names[it] }
                env.listener.report(PErrors.featureNotSupported("mutually recursive WITH list elements ($named)"))
                ordered.addAll(remaining)
            }
            return ordered
        }

        /**
         * Returns the elements on a dependency cycle of more than one element, in index order, i.e. the members of the
         * strongly connected components of more than one element (Tarjan's algorithm, iterative).
         */
        private fun onCycle(dependencies: List<Set<Int>>): List<Int> {
            val n = dependencies.size
            val successors = dependencies.mapIndexed { i, set -> set.filter { it != i } }
            val index = IntArray(n) { -1 }
            val low = IntArray(n)
            val onStack = BooleanArray(n)
            val stack = ArrayDeque<Int>()
            val members = BooleanArray(n)
            var counter = 0
            for (start in 0 until n) {
                if (index[start] != -1) continue
                // Each frame is a node and the position of its next successor to visit.
                val frames = ArrayDeque<IntArray>()
                frames.addLast(intArrayOf(start, 0))
                index[start] = counter; low[start] = counter; counter++
                stack.addLast(start); onStack[start] = true
                while (frames.isNotEmpty()) {
                    val frame = frames.last()
                    val v = frame[0]
                    if (frame[1] < successors[v].size) {
                        val w = successors[v][frame[1]++]
                        if (index[w] == -1) {
                            index[w] = counter; low[w] = counter; counter++
                            stack.addLast(w); onStack[w] = true
                            frames.addLast(intArrayOf(w, 0))
                        } else if (onStack[w]) {
                            low[v] = minOf(low[v], index[w])
                        }
                        continue
                    }
                    frames.removeLast()
                    if (frames.isNotEmpty()) {
                        val parent = frames.last()[0]
                        low[parent] = minOf(low[parent], low[v])
                    }
                    if (low[v] == index[v]) {
                        val component = mutableListOf<Int>()
                        do {
                            val w = stack.removeLast()
                            onStack[w] = false
                            component.add(w)
                        } while (w != v)
                        if (component.size > 1) {
                            component.forEach { members[it] = true }
                        }
                    }
                }
            }
            return (0 until n).filter { members[it] }
        }

        /**
         * Converts the query of a recursive WITH list element, `seed UNION [ALL] recursive`, to
         * `SELECT VALUE _0 FROM RECURSIVE_UNION(seed, recursive)`.
         */
        private fun convertRecursiveElement(element: WithListElement): Rex {
            val name = element.queryName.text
            val operands = try {
                RecursiveWith.split(element)
            } catch (violation: RecursiveWith.Violation) {
                val problem = when (violation.unsupported) {
                    true -> PErrors.featureNotSupported(violation.message)
                    else -> PErrors.invalidRecursiveQuery(name, violation.message)
                }
                return errorRex(problem)
            }
            val seed = visitIfQuerySet(operands.seed)
            val recursive = visitIfQuerySet(operands.recursive)
            // Syntax Rule 3.j.ix.5.C: no aggregate (set function) or window function over the recursive reference.
            val aggregates = recursive.containsOp { (it is Rel.Op.Aggregate && it.calls.isNotEmpty()) || it is Rel.Op.Window }
            if (aggregates) {
                return errorRex(PErrors.invalidRecursiveQuery(name, "a recursive operand must not contain aggregate or window functions"))
            }
            // Otherwise, e.g. GROUP BY without aggregate functions, the query is valid, but not supported.
            val sfw = operands.recursive.body as QueryBody.SFW
            if (sfw.groupBy != null || sfw.having != null || sfw.window != null) {
                return errorRex(PErrors.featureNotSupported("GROUP BY, HAVING, or WINDOW clause in a recursive operand"))
            }
            val setq = when (operands.setq?.code()) {
                SetQuantifier.ALL -> org.partiql.planner.internal.ir.SetQuantifier.ALL
                else -> org.partiql.planner.internal.ir.SetQuantifier.DISTINCT
            }
            val type = Rel.Type(listOf(Rel.Binding("_0", ANY, null)), props = emptySet())
            val op = Rel.Op.RecursiveUnion(env.nextRecursionId(), name, setq, seed, recursive)
            val constructor = rex(ANY, rexOpVarLocal(0, 0))
            return rex(BAG, rexOpSelect(constructor, rel(type, op)))
        }

        /**
         * Reports [problem], and returns an error node for the representation of an invalid WITH list element.
         */
        private fun errorRex(problem: PError): Rex {
            env.listener.report(problem)
            return rex(ANY, rexOpErr(problem))
        }

        /**
         * Returns true if this relation, excluding any nested query expressions, contains an operator matching [predicate].
         */
        private fun Rel.containsOp(predicate: (Rel.Op) -> Boolean): Boolean =
            predicate(op) || op.children.filterIsInstance<Rel>().any { it.containsOp(predicate) }

        private fun convertExclude(input: Rel, exclude: Exclude?): Rel {
            if (exclude == null) {
                return input
            }
            val type = input.type // PlanTyper handles typing the exclusion and removing redundant exclude paths
            val paths = exclude.excludePaths
                .groupBy(keySelector = { it.root }, valueTransform = { it.excludeSteps })
                .map { (root, exclusions) ->
                    val rootVar = (root.toRex(env)).op as Rex.Op.Var
                    val steps = exclusionsToSteps(exclusions)
                    relOpExcludePath(rootVar, steps)
                }
            val op = relOpExclude(input, paths)
            return rel(type, op)
        }

        private fun exclusionsToSteps(exclusions: List<List<ExcludeStep>>): List<Rel.Op.Exclude.Step> {
            if (exclusions.any { it.isEmpty() }) {
                // if there exists a path with no further steps, can remove the longer paths
                // e.g. t.a.b, t.a.b.c, t.a.b.d[*].*.e -> can keep just t.a.b
                return emptyList()
            }
            return exclusions
                .groupBy(keySelector = { it.first() }, valueTransform = { it.drop(1) })
                .map { (head, steps) ->
                    val type = stepToExcludeType(head)
                    val substeps = exclusionsToSteps(steps)
                    relOpExcludeStep(type, substeps)
                }
        }

        private fun stepToExcludeType(step: ExcludeStep): Rel.Op.Exclude.Type {
            return when (step) {
                is ExcludeStep.StructField -> {
                    when (step.symbol.isRegular) {
                        true -> relOpExcludeTypeStructSymbol(step.symbol.text)
                        false -> relOpExcludeTypeStructKey(step.symbol.text)
                    }
                }
                is ExcludeStep.CollIndex -> relOpExcludeTypeCollIndex(step.index)
                is ExcludeStep.StructWildcard -> relOpExcludeTypeStructWildcard()
                is ExcludeStep.CollWildcard -> relOpExcludeTypeCollWildcard()
                else -> error("Unexpected ExcludeStep type: $step")
            }
        }

        // /**
        //  * Converts a GROUP AS X clause to a binding of the form:
        //  * ```
        //  * { 'X': group_as({ 'a_0': e_0, ..., 'a_n': e_n }) }
        //  * ```
        //  *
        //  * Notes:
        //  *  - This was included to be consistent with the existing PartiqlAst and PartiqlLogical representations,
        //  *    but perhaps we don't want to represent GROUP AS with an agg function.
        //  */
        // private fun convertGroupAs(name: String, from: From): Binding {
        //     val fields = from.bindings().map { n ->
        //         Plan.field(
        //             name = Plan.rexLit(ionString(n), STRING),
        //             value = Plan.rexId(n, Case.SENSITIVE, Rex.Id.Qualifier.UNQUALIFIED, type = STRUCT)
        //         )
        //     }
        //     return Plan.binding(
        //         name = name,
        //         value = Plan.rexAgg(
        //             id = "group_as",
        //             args = listOf(Plan.rexTuple(fields, STRUCT)),
        //             modifier = Rex.Agg.Modifier.ALL,
        //             type = STRUCT
        //         )
        //     )
        // }
    }

    /**
     * Infer table qualifier (alias from FROM clause) from input schema
     */
    private fun inferTableQualifierFromInput(input: Rel): List<Simple>? {
        return input.type.schema.firstOrNull()?.name?.let { listOf(Simple.regular(it)) }
    }

    /**
     * Extract the qualifier (except for the final column) from a qualified expression
     *
     * Examples:
     * - `t.c` -> ["t"]
     * - `t.c1.c2` -> ["t", "c1"]
     * - `t` -> null (no qualifier)
     */
    private fun extractQualifier(expr: Expr): List<Simple>? {
        return when (expr) {
            is ExprVarRef -> {
                expr.identifier.qualifier.takeIf { expr.identifier.hasQualifier() }
                    ?.map { Simple.regular(it.text) }
            }
            is ExprPath -> {
                val parts = mutableListOf<Simple>()
                when (val root = expr.root) {
                    is ExprVarRef -> parts.add(Simple.regular(root.identifier.identifier.text))
                }
                expr.steps.dropLast(1).forEach { step ->
                    when (step) {
                        is PathStep.Field -> parts.add(Simple.regular(step.field.text))
                    }
                }
                parts.takeIf { it.isNotEmpty() }
            }
            else -> null
        }
    }

    private val ANY: CompilerType = CompilerType(PType.dynamic())
    private val BOOL: CompilerType = CompilerType(PType.bool())
    private val STRING: CompilerType = CompilerType(PType.string())
    private val STRUCT: CompilerType = CompilerType(PType.struct())
    private val BAG: CompilerType = CompilerType(PType.bag())
    private val LIST: CompilerType = CompilerType(PType.array())
    private val INT: CompilerType = CompilerType(PType.numeric(38, 0))
}
