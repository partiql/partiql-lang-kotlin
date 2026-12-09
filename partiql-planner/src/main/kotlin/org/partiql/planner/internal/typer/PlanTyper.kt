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

package org.partiql.planner.internal.typer

import org.partiql.planner.internal.AggregateRoutineResolution
import org.partiql.planner.internal.CoercionFamily
import org.partiql.planner.internal.Env
import org.partiql.planner.internal.PErrors
import org.partiql.planner.internal.PlannerFlag
import org.partiql.planner.internal.RoutineCallShape
import org.partiql.planner.internal.ScalarRoutineResolution
import org.partiql.planner.internal.exclude.ExcludeRepr
import org.partiql.planner.internal.ir.PlanNode
import org.partiql.planner.internal.ir.Rel
import org.partiql.planner.internal.ir.Rex
import org.partiql.planner.internal.ir.Statement
import org.partiql.planner.internal.ir.rel
import org.partiql.planner.internal.ir.relOpAggregate
import org.partiql.planner.internal.ir.relOpDistinct
import org.partiql.planner.internal.ir.relOpErr
import org.partiql.planner.internal.ir.relOpExclude
import org.partiql.planner.internal.ir.relOpExcludePath
import org.partiql.planner.internal.ir.relOpFilter
import org.partiql.planner.internal.ir.relOpJoin
import org.partiql.planner.internal.ir.relOpLimit
import org.partiql.planner.internal.ir.relOpOffset
import org.partiql.planner.internal.ir.relOpProject
import org.partiql.planner.internal.ir.relOpScan
import org.partiql.planner.internal.ir.relOpScanIndexed
import org.partiql.planner.internal.ir.relOpSort
import org.partiql.planner.internal.ir.relOpUnpivot
import org.partiql.planner.internal.ir.relOpWindow
import org.partiql.planner.internal.ir.relOpWindowWindowFunction
import org.partiql.planner.internal.ir.relOpWithWithListElement
import org.partiql.planner.internal.ir.relType
import org.partiql.planner.internal.ir.rex
import org.partiql.planner.internal.ir.rexOpCoalesce
import org.partiql.planner.internal.ir.rexOpCollection
import org.partiql.planner.internal.ir.rexOpErr
import org.partiql.planner.internal.ir.rexOpLit
import org.partiql.planner.internal.ir.rexOpMap
import org.partiql.planner.internal.ir.rexOpMapEntry
import org.partiql.planner.internal.ir.rexOpNullif
import org.partiql.planner.internal.ir.rexOpPathIndex
import org.partiql.planner.internal.ir.rexOpPathKey
import org.partiql.planner.internal.ir.rexOpPivot
import org.partiql.planner.internal.ir.rexOpSelect
import org.partiql.planner.internal.ir.rexOpStruct
import org.partiql.planner.internal.ir.rexOpStructField
import org.partiql.planner.internal.ir.rexOpSubquery
import org.partiql.planner.internal.ir.rexOpVarLocal
import org.partiql.planner.internal.ir.rexOpWorkingTable
import org.partiql.planner.internal.ir.statementQuery
import org.partiql.planner.internal.ir.util.PlanRewriter
import org.partiql.planner.internal.typer.DynamicTyper.Companion.getCommonSuperType
import org.partiql.planner.internal.util.FunctionUtils
import org.partiql.planner.internal.util.TypeUtils.exclude
import org.partiql.spi.Context
import org.partiql.spi.catalog.Identifier
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PErrorListener
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.errors.Severity
import org.partiql.spi.function.FnOverload
import org.partiql.spi.types.PType
import org.partiql.spi.types.PTypeField
import org.partiql.spi.value.Datum
import java.util.IdentityHashMap
import kotlin.math.max

/**
 * Rewrites an untyped algebraic translation of the query to be both typed and have resolved variables.
 *
 * @property env
 */
internal class PlanTyper(private val env: Env, config: Context, private val flags: Set<PlannerFlag>) {

    private val _listener = config.errorListener

    /**
     * For each typed group aggregation, whether each of its calls contains an outer reference or a query expression. A
     * window over the aggregation checks the calls it references (SQL:2023 Subclause 9.23, Syntax Rule 3).
     */
    private val invalidGroupAggregates = IdentityHashMap<Rel.Op.Aggregate, List<Boolean>>()

    /**
     * Records whether typing found an outer reference, i.e. a variable of an enclosing scope other than a common table
     * expression. Typing records it before a call that fails to type becomes an error, which keeps only the problem.
     */
    private class OuterReferenceTracker {
        var found: Boolean = false
    }

    private sealed interface TypedAggregateResolution {
        data class Success(
            val call: Rel.Op.Aggregate.Call.Resolved,
            val type: CompilerType,
        ) : TypedAggregateResolution

        data class Failure(val problem: PError) : TypedAggregateResolution
    }

    /**
     * Rewrite the statement with inferred types and resolved variables
     */
    fun resolve(statement: Statement): Statement {
        if (statement !is Statement.Query) {
            throw IllegalArgumentException("PartiQLPlanner only supports Query statements")
        }
        // root TypeEnv has no bindings
        val root = statement.root.type(emptyList(), emptyList(), Strategy.GLOBAL)
        return statementQuery(root)
    }
    internal companion object {

        /**
         * A path step (`.key`, `['key']`, `[n]`, `[*]`, `.*`) on a value of type JSON is SQL:2023's simplified accessor
         * (§6.36, the JSON type RFC's "Reading JSON with path steps"), which isn't implemented yet. A root typed JSON is a
         * compile error, not a result the RFC doesn't give; the JSON query operators read members until then. The RFC
         * leaves `[*]` and `.*` open even after the accessor's first steps (T860). A root whose type is only known at
         * runtime is checked by the eval path-step operators, and for `[*]` and `.*` by the hidden
         * `path_wildcard_check` (see `guardPathWildcard`). The same name is in eval's `JsonValues` and in spi's
         * `FnPathWildcardCheck`; a test checks that all three match.
         */
        internal const val JSON_PATH_STEP = "a path step on a value of type JSON (the simplified accessor)"

        /** `UNPIVOT` of a value of type JSON: the JSON type RFC doesn't specify it. */
        internal const val JSON_UNPIVOT = "UNPIVOT of a value of type JSON"

        /** `SELECT x.*` where `x` is typed JSON: the JSON type RFC leaves `.*` on JSON open. */
        internal const val JSON_SELECT_STAR = "x.* in a SELECT list on a value of type JSON"

        /**
         * The aggregates that may be used as window functions; the parser only produces these.
         */
        private val WINDOW_AGGREGATES = setOf("count", "sum", "avg", "min", "max")

        /**
         * [PErrors.invalidWindowFunction] reason for SQL:2023 Subclause 9.23, Syntax Rule 8d.
         */
        private const val REASON_WINDOW_DISTINCT_WITH_ORDER =
            "does not allow DISTINCT when its OVER specification has an ORDER BY clause. Remove DISTINCT or the window ORDER BY"

        /**
         * [PErrors.invalidWindowFunction] reason for SQL:2023 Subclause 9.23, Syntax Rule 3.
         */
        private const val REASON_WINDOW_OUTER_REFERENCE_OR_SUBQUERY =
            "must not contain an outer reference or a subquery in its arguments or OVER specification. " +
                "Move it out of the window function, e.g. into the select list or the WHERE clause"

        /**
         * [PErrors.invalidWindowDefinition] reason for SQL:2023 Subclause 7.15, Syntax Rule 4, for a WINDOW clause
         * definition that no window function uses.
         */
        private const val REASON_WINDOW_DEFINITION_OUTER_REFERENCE_OR_SUBQUERY =
            "must not contain an outer reference or a subquery in its PARTITION BY or ORDER BY clause. " +
                "Move it out of the window, e.g. into the select list or the WHERE clause"

        /**
         * The unsupported features of inlined WITH list elements (see `PartiQLPlannerBuilder.forceInlineWithClause`).
         */
        internal const val INLINED_LATERAL_JOIN = "WITH list element containing a lateral (correlated) join"
        internal const val INLINED_OUTER_REFERENCE =
            "WITH list element referencing a variable of an enclosing query, referenced other than as a FROM source of the query of its WITH clause"

        fun PType.static(): CompilerType = CompilerType(this)

        fun anyOf(types: Collection<PType>): PType? {
            val unique = types.toSet()
            return when (unique.size) {
                0 -> null
                1 -> unique.first()
                else -> PType.dynamic()
            }
        }

        /**
         * This is specifically to collapse literals.
         *
         * TODO: Can this be merged with [anyOf]? Should we even allow this?
         */
        fun anyOfLiterals(types: Collection<CompilerType>): PType? {
            // Grab unique
            var unique: Collection<PType> = types.map { it.getDelegate() }.toSet()
            if (unique.isEmpty()) {
                return null
            } else if (unique.size == 1) {
                return unique.first()
            }

            // Filter out UNKNOWN
            unique = unique.filter { it.code() != PType.UNKNOWN }
            if (unique.isEmpty()) {
                return PType.unknown()
            } else if (unique.size == 1) {
                return unique.first()
            }

            // Collapse Collections
            if (unique.all { it.code() == PType.ARRAY } ||
                unique.all { it.code() == PType.BAG }
            ) {
                return collapseCollection(unique, unique.first().code())
            }
            // Collapse Structs
            if (unique.all { it.code() == PType.ROW }) {
                return collapseRows(unique)
            }
            return PType.dynamic()
        }

        private fun collapseCollection(collections: Iterable<PType>, type: Int): PType {
            val typeParam = anyOfLiterals(collections.map { it.typeParameter.toCType() })!!
            return when (type) {
                PType.ARRAY -> PType.array(typeParam)
                PType.BAG -> PType.array(typeParam)
                else -> error("This shouldn't have happened.")
            }
        }

        private fun collapseRows(rows: Iterable<PType>): PType {
            val firstFields = rows.first().fields
            val fieldNames = firstFields.map { it.name }
            val fieldTypes = firstFields.map { mutableListOf(it.type.toCType()) }
            rows.map { struct ->
                val fields = struct.fields
                if (fields.map { it.name } != fieldNames) {
                    return PType.struct()
                }
                fields.forEachIndexed { index, field -> fieldTypes[index].add(field.type.toCType()) }
            }
            val newFields = fieldTypes.mapIndexed { i, types -> PTypeField.of(fieldNames[i], anyOfLiterals(types)!!) }
            return PType.row(newFields)
        }

        fun anyOf(vararg types: PType): PType? {
            val unique = types.toSet()
            return anyOf(unique)
        }

        fun PType.toCType(): CompilerType = when (this) {
            is CompilerType -> this
            else -> CompilerType(this)
        }

        fun List<PType>.toCType(): List<CompilerType> = this.map { it.toCType() }

        /**
         * Reports the [problem]]
         * @return an error node
         */
        fun errorRexAndReport(listener: PErrorListener, problem: PError): Rex {
            return errorRexAndReport(listener, problem, PType.dynamic())
        }

        /**
         * Reports the [problem]]
         * @return an error node
         */
        fun errorRexAndReport(listener: PErrorListener, problem: PError, type: PType): Rex {
            listener.report(problem)
            return rex(CompilerType(type, isMissingValue = true), rexOpErr(problem))
        }

        /**
         * A call that matches no overload is a warning, so the query still plans and gives MISSING or an error at
         * runtime. `JSON(...)` with an argument whose type is known and isn't a string is a compile error instead, as
         * the JSON type RFC (partiql/partiql-lang#107, "Parsing JSON text") says. It is reported as TYPE_UNEXPECTED,
         * with the string types `JSON(...)` accepts, because the user wrote `JSON(...)`, not a call of a function.
         */
        fun typeMismatch(id: Identifier, argTypes: List<PType>, candidates: List<FnOverload>?): PError {
            val name = if (id.hasQualifier()) null else id.getIdentifier().getText()
            return if (name in FunctionUtils.JSON_PARSE_FUNCTIONS) {
                PErrors.typeUnexpected(null, argTypes.firstOrNull(), JSON_TEXT_TYPES, Severity.ERROR())
            } else if (name in FunctionUtils.JSON_QUERY_FUNCTIONS) {
                // JSON_VALUE, JSON_QUERY and JSON_EXISTS take a string or a value of type JSON (SQL:2023 10.14 SR 1).
                PErrors.typeUnexpected(null, argTypes.firstOrNull(), JSON_TEXT_TYPES + PType.json(), Severity.ERROR())
            } else {
                PErrors.functionTypeMismatch(null, id, argTypes, candidates)
            }
        }

        /**
         * `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` parse as operators only when the path is a character string
         * literal (SQL:2023 Subclause 9.46, `<JSON path specification>`). Any other path, such as `'lax ' || '$.a'` or a
         * column, parses as an ordinary call; with no function of that name, the error says what the operator needs
         * instead of that a function the user didn't mean to call is missing.
         */
        fun notFound(id: Identifier, argTypes: List<PType>): PError {
            // A quoted name never parses as the operator, so only a regular identifier gets the hint.
            if (!id.hasQualifier() && id.getIdentifier().isRegular()) {
                val operator = JSON_OPERATOR_NAMES.firstOrNull { id.getIdentifier().matches(it) }
                if (operator != null) {
                    return PErrors.invalidJsonPath("the path of ${operator.uppercase()} must be a character string literal")
                }
            }
            return PErrors.functionNotFound(null, id, argTypes)
        }

        /** The names of the SQL/JSON query operators, as a user writes them. */
        private val JSON_OPERATOR_NAMES = listOf("json_value", "json_query", "json_exists")

        /** True for `JSON_QUERY` without `RETURNING`, with `OMIT QUOTES`, of an input declared `JSON`. */
        fun isOmitQuotesOfJson(id: Identifier, args: List<Rex>): Boolean {
            if (id.hasQualifier() || id.getIdentifier().getText() != FunctionUtils.OP_JSON_QUERY) return false
            val quotes = (args.getOrNull(6)?.op as? Rex.Op.Lit)?.value ?: return false
            return args[0].type.code() == PType.JSON && quotes.type.code() == PType.STRING && quotes.string == "OMIT"
        }

        /** The types `JSON(...)` accepts for its text. */
        private val JSON_TEXT_TYPES: List<PType> = listOf(PType.character(), PType.varchar(), PType.clob(), PType.string())
    }

    /**
     * Returns true if [node] contains any Rex.Op.Var.Local that references the join's LHS scope.
     *
     * We want to be able to assert on whether a variable introduced in LHS is referenced in RHS.
     * For example:
     *  1. Direct path reference: `FROM t, t.items`.
     *  2. Subquery `FROM t INNER JOIN (SELECT ... FROM ... WHERE t.n > ...)
     *
     * Recall that RelTyper has a `List<Scope>` field, representing all scopes visible from enclosing contexts.
     * We call the RelType's `List<Scope>` field `outer`.
     *
     * Now consider `FROM LHS, RHS`, LHS introduce a new Scope, `Scope(lhs.type.schema, outer)`,
     * and when resolving the RHS, the environment we used are `outer + lhsScope`.
     *
     * It is entirely possible that RHS itself introduces additional scope (i.e, Subquery).
     * To measure the scope introduced between the RHS root and node v, we defined a function `nesting`,
     * nesting(v): For a node v in the typed RHS tree, defined recursively:
     *  - nesting(RHS root) = 0
     *  - nesting(v) = nesting(parent) + 1, if parent introduced an additional scope.
     *  - nesting(v) = nesting(parent) otherwise.
     *
     * We claim: A Rex.Op.Var.Local(depth, ref) at node v in the RHS references the LHS scope
     * iff depth == nesting(v) + 1.
     *
     * More formally: Let P(n) be the statement: "For any Rex.Op.Var.Local(depth, ref) at a node v with
     * nesting(v) = n, the variable references lhsScope iff depth = n + 1.
     *
     * Base case (nesting=0):
     * At nesting 0, the variable lives directly in the RHS scan's rex.
     * The RHS scan types its rex by creating Scope(schema=[], outer=outer_rhs), that is: |outer_rhs| = |outer_lhs| + 1.
     * Scope.matchRoot resolves at depth=d by accessing outer[|outer_rhs| - d].
     * lhsScope is at index |outer_lhs| = |outer_rhs| - 1.
     * So depth to reach lhsScope: |outer_rhs| - d = |outer_lhs| → d = |outer_rhs| - |outer_lhs| = 1.
     * Therefore, depth = 1 === 0 + 1 (nesting + 1). P(0) holds true.
     *
     * Inductive step: Assume P(n) holds. We prove P(n + 1).
     *
     * A node v with nesting(v) = n + 1
     * means v is inside a scope-introducing boundary (SELECT, Subquery, Pivot) whose parent has nesting n.
     *
     * This means upon resolving the node v, outer = previous_outer + [ previous_scope ].
     *
     * The new scope used for resolution has outer list size S_new = S_previous + 1.
     * lhsScope is still at index |outer_lhs|.
     *
     * Depth to reach lhsScope = S_new - |outer_lhs| = (S_old + 1) - |outer_lhs| = (S_old - |outer_lhs|) + 1.
     * Since S_old - |outer_lhs| was the previous depth (nesting_old + 1), we get:
     * depth = nesting_old + 1 + 1 === nesting_new + 1.
     *
     * Depth to reach lhsScope from the new scope: S_new - |outer_lhs|.
     *
     * From P(n), we know S_previous - |outer_lhs| = n + 1. Therefore:
     *  S_new - |outer_lhs| = (S_previous + 1) - |outer_lhs| = (S_previous - |outer_lhs|) + 1 = (n + 1) + 1 = n + 2.
     */
    private fun hasOuterReference(node: PlanNode, nesting: Int = 0): Boolean {
        if (node is Rex && node.op is Rex.Op.Var.Local) {
            return node.op.depth == nesting + 1
        }
        if (node is Rex && (node.op is Rex.Op.Select || node.op is Rex.Op.Subquery || node.op is Rex.Op.Pivot)) {
            return node.children.any { hasOuterReference(it, nesting + 1) }
        }
        return node.children.any { hasOuterReference(it, nesting) }
    }

    /**
     * Types the relational operators of a query expression.
     *
     * @property outer represents the outer variable scopes of a query expression — only used by scan variable resolution.
     * @property strategy
     */
    private inner class RelTyper(
        private val outer: List<Scope>,
        private val strategy: Strategy,
    ) : PlanRewriter<Rel.Type?>() {

        override fun visitRel(node: Rel, ctx: Rel.Type?): Rel {
            if (Thread.interrupted()) throw PRuntimeException(PError(PError.INTERRUPTED, Severity.ERROR(), PErrorKind.SEMANTIC(), null, emptyMap()))
            return visitRelOp(node.op, node.type) as Rel
        }

        /**
         * The scan and unpivot that a `[*]` or `.*` step is rewritten into are plain ones in the public plan, so when the
         * root's type is only known at runtime, the root is wrapped in the hidden `path_wildcard_check`, which raises
         * FEATURE_NOT_SUPPORTED for a value of type JSON (see [JSON_PATH_STEP]) and returns any other value unchanged.
         * A root typed JSON is rejected at compile time instead, and any other root type is left as it is.
         *
         * So the public plan of such a query has one more call than before, even when no value is JSON at runtime; a
         * plan consumer sees `path_wildcard_check(x)` as the scan's or unpivot's input. A public marker on the scan and
         * the unpivot would let the evaluator do this check instead, but it would add public plan API.
         */
        private fun guardPathWildcard(rex: Rex, isPathWildcard: Boolean): Rex {
            if (!isPathWildcard || rex.type.code() != PType.DYNAMIC) return rex
            val id = Identifier.regular(FunctionUtils.OP_PATH_WILDCARD_CHECK)
            val call = when (val resolution = env.resolveFn(id, listOf(rex))) {
                is ScalarRoutineResolution.Success -> resolution.rex
                else -> error("The built-in ${FunctionUtils.OP_PATH_WILDCARD_CHECK} did not resolve: $resolution")
            }
            return call.type(emptyList(), outer, Strategy.GLOBAL)
        }

        /**
         * The output schema of a `rel.op.scan` is the single value binding.
         */
        override fun visitRelOpScan(node: Rel.Op.Scan, ctx: Rel.Type?): Rel {
            // descend, with GLOBAL resolution strategy
            val rex = node.rex.type(emptyList(), outer, Strategy.GLOBAL)
            // compute rel type
            // `[*]` on a value of type JSON is the simplified accessor's wildcard step, not an iteration.
            // The scan keeps an error rex, as a path step does, so a listener that doesn't throw still gets this error
            // at runtime in strict mode.
            if (node.isPathWildcard && rex.type.code() == PType.JSON) {
                val err = errorRexAndReport(_listener, PErrors.featureNotSupported(JSON_PATH_STEP))
                return rel(ctx!!.copyWithSchema(listOf(err.type)), relOpScan(err, node.isPathWildcard))
            }
            val input = guardPathWildcard(rex, node.isPathWildcard)
            val valueT = getElementTypeForFromSource(input.type)
            val type = ctx!!.copyWithSchema(listOf(valueT))
            // rewrite
            val op = relOpScan(input, node.isPathWildcard)
            return rel(type, op)
        }

        /**
         * The output schema of a `rel.op.scan_index` is the value binding and index binding.
         */
        override fun visitRelOpScanIndexed(node: Rel.Op.ScanIndexed, ctx: Rel.Type?): Rel {
            // descend, with GLOBAL resolution strategy
            val rex = node.rex.type(emptyList(), outer, Strategy.GLOBAL)
            // compute rel type
            val valueT = getElementTypeForFromSource(rex.type)
            val indexT = PType.bigint()
            val type = ctx!!.copyWithSchema(listOf(valueT, indexT).toCType())
            // rewrite
            val op = relOpScanIndexed(rex)
            return rel(type, op)
        }

        override fun visitRelOpWindow(node: Rel.Op.Window, ctx: Rel.Type?): Rel {
            env.listener.report(PErrors.experimental("Window Clause"))
            val input = visitRel(node.input, ctx)
            val hasOrder = node.sorts.isNotEmpty()
            // SQL:2023 Subclause 9.23, Syntax Rule 3: a window function, including its window specification, shall not
            // contain an outer reference or a query expression. For a WINDOW clause definition, Subclause 7.15, Syntax
            // Rule 4 requires each column reference in its PARTITION BY and ORDER BY to reference a column of the query's
            // own table, which excludes an outer reference (and a query expression that references its own columns).
            val groupAggregates = groupAggregatesWithOuterReferenceOrSubquery(input)
            val specOuterReferences = OuterReferenceTracker()
            val partitions = node.partitions.map { it.type(input.type.schema, outer, outerReferences = specOuterReferences) }
            val sorts = node.sorts.map {
                val rex = it.rex.type(input.type.schema, outer, outerReferences = specOuterReferences)
                it.copy(rex = rex)
            }
            val specExpressions = partitions + sorts.map { it.rex }
            val isInvalidSpec = specOuterReferences.found ||
                containsSubquery(node.partitions + node.sorts.map { it.rex }) ||
                referencesAny(specExpressions, groupAggregates)
            if (node.functions.isEmpty()) {
                // A WINDOW clause definition that no window function uses. It has no effect, so it is not planned.
                if (isInvalidSpec) {
                    _listener.report(
                        PErrors.invalidWindowDefinition(node.name ?: "", REASON_WINDOW_DEFINITION_OUTER_REFERENCE_OR_SUBQUERY, Severity.ERROR())
                    )
                }
                return input
            }
            // The first error reported for each window function, if any.
            val errors = arrayOfNulls<PError>(node.functions.size)
            val functions = node.functions.mapIndexed { i, function ->
                val outerReferences = OuterReferenceTracker()
                val report: (PError) -> Unit = { error ->
                    _listener.report(error)
                    if (errors[i] == null) errors[i] = error
                }
                val typed = when (val call = function.aggregate) {
                    null -> typeWindowFunction(function, input.type, outerReferences, report)
                    else -> typeAggregateWindowFunction(function, call, input.type, hasOrder, outerReferences, report)
                }
                val untypedArgs = function.args + ((function.aggregate as? Rel.Op.Aggregate.Call.Unresolved)?.args ?: emptyList())
                val isInvalid = isInvalidSpec ||
                    outerReferences.found ||
                    containsSubquery(untypedArgs) ||
                    (typed != null && referencesAny(typed.expressions(), groupAggregates))
                if (isInvalid) {
                    report(PErrors.invalidWindowFunction(function.name.uppercase(), REASON_WINDOW_OUTER_REFERENCE_OR_SUBQUERY, Severity.ERROR()))
                }
                typed ?: function
            }
            val firstError = errors.firstOrNull { it != null }
            if (firstError != null) {
                return windowErrorRel(input, requireNotNull(ctx), errors.map { it ?: firstError })
            }
            val schema = ctx!!.copyWithSchema(input.type.schema.map { it.type } + functions.map { it.returnType!! })
            val window = relOpWindow(node.name, input, functions, partitions, sorts)
            return rel(schema, window)
        }

        /**
         * Builds the relation for a window whose functions are invalid; the [errors] have already been reported to the
         * listener. As group aggregation does, it does not build an executable window. Instead, it keeps the typed input
         * bindings, so the rest of the query is typed against them (rather than the untyped schema, which would report
         * spurious warnings), and each window function is an error that keeps the problem reported for it. Strict mode then
         * raises that problem, and permissive mode returns MISSING, as for any expression the planner proved will fail.
         * @param errors the problem for each window function, in order.
         */
        private fun windowErrorRel(input: Rel, ctx: Rel.Type, errors: List<PError>): Rel {
            val bindings = input.type.schema.mapIndexed { i, binding -> rex(binding.type, rexOpVarLocal(0, i)) }
            val functions = errors.map { rex(CompilerType(PType.dynamic()), rexOpErr(it)) }
            val schema = ctx.copyWithSchema(input.type.schema.map { it.type } + functions.map { it.type })
            return rel(schema, relOpProject(input, bindings + functions))
        }

        /**
         * @return the indexes of the [input] bindings that are group aggregates whose arguments contain an outer reference
         * or a query expression. A window over a grouped query refers to its aggregates, e.g. `MAX(t.x + o.k)` in
         * `SUM(MAX(t.x + o.k)) OVER ()`, by these bindings; the aggregates are still contained in the window function.
         */
        private fun groupAggregatesWithOuterReferenceOrSubquery(input: Rel): Set<Int> {
            var rel = input
            while (true) {
                rel = when (val op = rel.op) {
                    // HAVING
                    is Rel.Op.Filter -> op.input
                    is Rel.Op.Aggregate -> break
                    else -> return emptySet()
                }
            }
            val invalid = invalidGroupAggregates[rel.op] ?: return emptySet()
            return invalid.indices.filter { invalid[it] }.toSet()
        }

        /**
         * @return true if [nodes] (before typing) contain a query expression. A common table expression used as a value
         * is not a query expression, but a query name; it is still a variable before typing, even with WITH inlining.
         */
        private fun containsSubquery(nodes: List<PlanNode>): Boolean {
            fun visit(node: PlanNode): Boolean = when (node) {
                is Rex.Op.Select, is Rex.Op.Subquery, is Rex.Op.Pivot -> true
                else -> node.children.any { visit(it) }
            }
            return nodes.any { visit(it) }
        }

        /**
         * @return true if the typed [nodes] reference one of the input [bindings] (depth 0).
         */
        private fun referencesAny(nodes: List<PlanNode>, bindings: Set<Int>): Boolean {
            if (bindings.isEmpty()) {
                return false
            }
            fun visit(node: PlanNode): Boolean = when (node) {
                is Rex.Op.Var.Local -> node.depth == 0 && node.ref in bindings
                // A query expression has its own scope (and is invalid in a window function anyway).
                is Rex.Op.Select, is Rex.Op.Subquery, is Rex.Op.Pivot -> false
                else -> node.children.any { visit(it) }
            }
            return nodes.any { visit(it) }
        }

        /**
         * @return the typed expressions of this window function: its arguments, or the arguments of its aggregate.
         */
        private fun Rel.Op.Window.WindowFunction.expressions(): List<Rex> = when (val call = aggregate) {
            is Rel.Op.Aggregate.Call.Resolved -> args + call.args
            is Rel.Op.Aggregate.Call.Unresolved -> args + call.args
            null -> args
        }

        /**
         * Types an aggregate window function (e.g. `SUM(x) OVER (...)`) by resolving its aggregate call exactly as a
         * GROUP BY aggregate call is resolved (see [visitRelOpAggregate]), so that both share typing and errors.
         * @return null if the aggregate could not be resolved; the error has been passed to [report].
         */
        private fun typeAggregateWindowFunction(
            node: Rel.Op.Window.WindowFunction,
            call: Rel.Op.Aggregate.Call,
            input: Rel.Type,
            hasOrder: Boolean,
            outerReferences: OuterReferenceTracker,
            report: (PError) -> Unit,
        ): Rel.Op.Window.WindowFunction? {
            val unresolved = when (call) {
                is Rel.Op.Aggregate.Call.Resolved -> return node
                is Rel.Op.Aggregate.Call.Unresolved -> call
            }
            val builtin = validateAggregateWindowCall(unresolved, hasOrder, report) ?: return null
            val typer = RexTyper(TypeEnv(env, Scope(input.schema, outer)), Strategy.LOCAL, outerReferences)
            return when (val resolution = typer.resolveAgg(builtin)) {
                is TypedAggregateResolution.Success -> {
                    val resolved = resolution.call
                    val parameterTypes = resolved.args.map { it.type }
                    relOpWindowWindowFunction(node.name, emptyList(), false, parameterTypes, resolution.type, resolved)
                }
                is TypedAggregateResolution.Failure -> {
                    report(resolution.problem)
                    null
                }
            }
        }

        /**
         * Validates an aggregate window function call, and qualifies it so that it resolves to the built-in aggregate.
         *
         * - Only the built-in COUNT, SUM, AVG, MIN, and MAX may be used as window functions (the parser only produces
         *   these). As for a function call, a regular name matches case-insensitively and a delimited name exactly.
         * - SQL:2023 Subclause 9.23, Syntax Rule 8d: with a window ordering (or framing) clause, an aggregate window
         *   function shall not specify DISTINCT, unless it is COUNT. COUNT(DISTINCT) with a window ordering clause
         *   requires the optional Feature T627, "Window framed COUNT DISTINCT" (Subclause 6.10, Conformance Rule 11),
         *   which is not supported.
         * - The call resolves to the built-in aggregate, even if a catalog on the session path defines an aggregate with
         *   the same name (unlike GROUP BY), because a running aggregate calls `Accumulator.value()` between rows, which
         *   only the built-ins are known to support. If the session does not include the default system catalog (a host
         *   replaced it), the call resolves through the session path instead.
         *
         * @return the qualified call, or null if the call is invalid; the error has been passed to [report].
         */
        private fun validateAggregateWindowCall(
            call: Rel.Op.Aggregate.Call.Unresolved,
            hasOrder: Boolean,
            report: (PError) -> Unit,
        ): Rel.Op.Aggregate.Call.Unresolved? {
            val identifier = call.identifier
            val part = identifier.getIdentifier()
            val name = if (part.isRegular()) part.getText().lowercase() else part.getText()
            if (identifier.hasQualifier() || name !in WINDOW_AGGREGATES) {
                report(PErrors.featureNotSupported("Aggregate $identifier as a window function"))
                return null
            }
            if (hasOrder && call.setq == org.partiql.planner.internal.ir.SetQuantifier.DISTINCT) {
                val error = when (name) {
                    "count" -> PErrors.featureNotSupported("COUNT(DISTINCT) with a window ORDER BY clause")
                    else -> PErrors.invalidWindowFunction(name.uppercase(), REASON_WINDOW_DISTINCT_WITH_ORDER, Severity.ERROR())
                }
                report(error)
                return null
            }
            val builtins = env.builtinCatalogName ?: return call
            return call.copy(identifier = Identifier.of(Identifier.Simple.delimited(builtins), part))
        }

        /**
         * TODO: _Maybe_ we want to eventually create a dedicated PError for WINDOW_FUNCTION_NOT_FOUND, however, until this
         *  is a request, we will reuse the [PError.FUNCTION_NOT_FOUND] error code.
         */
        override fun visitRelOpWindowWindowFunction(node: Rel.Op.Window.WindowFunction, ctx: Rel.Type?): Rel.Op.Window.WindowFunction =
            typeWindowFunction(node, ctx!!, null) { _listener.report(it) } ?: node

        /**
         * @return null if the window function could not be resolved; the error has been passed to [report].
         */
        private fun typeWindowFunction(
            node: Rel.Op.Window.WindowFunction,
            input: Rel.Type,
            outerReferences: OuterReferenceTracker?,
            report: (PError) -> Unit,
        ): Rel.Op.Window.WindowFunction? {
            val args = node.args.map { it.type(input.schema, outer, outerReferences = outerReferences) }
            val windowFunction = env.resolveWindowFn(node.name, args, node.isIgnoreNulls)
            if (windowFunction == null) {
                val fnId = Identifier.regular(node.name)
                val argTypes = args.map { it.type }
                report(PErrors.functionNotFound(null, fnId, argTypes))
                return null
            }
            return windowFunction
        }

        /**
         * TODO handle NULL|STRUCT type
         */
        override fun visitRelOpUnpivot(node: Rel.Op.Unpivot, ctx: Rel.Type?): Rel {
            val rex = node.rex.type(emptyList(), outer, Strategy.GLOBAL)
            if (rex.type.code() == PType.JSON) {
                // `.*` on a value of type JSON is the simplified accessor's wildcard step; an explicit `UNPIVOT` of
                // one isn't specified by the JSON type RFC. Both are compile errors, not a result the RFC doesn't give.
                // The unpivot keeps an error rex, as a path step does, so a listener that doesn't throw still gets this
                // error at runtime in strict mode.
                val err = errorRexAndReport(_listener, PErrors.featureNotSupported(if (node.isPathWildcard) JSON_PATH_STEP else JSON_UNPIVOT))
                return rel(ctx!!.copyWithSchema(listOf(PType.dynamic(), PType.dynamic()).toCType()), relOpUnpivot(err, node.isPathWildcard))
            }
            val op = relOpUnpivot(guardPathWildcard(rex, node.isPathWildcard), node.isPathWildcard)
            val kType = PType.dynamic()

            // Check Root (Dynamic)
            if (rex.type.code() == PType.DYNAMIC || rex.type.code() == PType.VARIANT) {
                val type = ctx!!.copyWithSchema(listOf(kType, PType.dynamic()).toCType())
                return rel(type, op)
            }

            val resolvedKeyType = when (rex.type.code()) {
                PType.MAP -> rex.type.keyType
                else -> PType.string()
            }
            val vType = when (rex.type.code()) {
                PType.ROW -> anyOf(rex.type.fields.map { it.type }) ?: PType.dynamic()
                PType.STRUCT -> PType.dynamic()
                PType.MAP -> rex.type.valueType
                else -> rex.type
            }

            // rewrite
            val type = ctx!!.copyWithSchema(listOf(resolvedKeyType, vType).toCType())
            return rel(type, op)
        }

        override fun visitRelOpErr(node: Rel.Op.Err, ctx: Rel.Type?): Rel {
            val type = ctx ?: relType(emptyList(), emptySet())
            return rel(type, node)
        }

        override fun visitRelOpDistinct(node: Rel.Op.Distinct, ctx: Rel.Type?): Rel {
            val input = visitRel(node.input, ctx)
            return rel(input.type, relOpDistinct(input))
        }

        override fun visitRelOpFilter(node: Rel.Op.Filter, ctx: Rel.Type?): Rel {
            // compute input schema
            val input = visitRel(node.input, ctx)
            // type sub-nodes
            val predicate = node.predicate.type(input.type.schema, outer)
            // compute output schema
            val type = input.type
            // rewrite
            val op = relOpFilter(input, predicate)
            return rel(type, op)
        }

        override fun visitRelOpSort(node: Rel.Op.Sort, ctx: Rel.Type?): Rel {
            // compute input schema
            val input = visitRel(node.input, ctx)
            // type sub-nodes
            val specs = node.specs.map {
                val rex = it.rex.type(input.type.schema, outer)
                it.copy(rex = rex)
            }
            // output schema of a sort is the same as the input
            val type = input.type.copy(props = setOf(Rel.Prop.ORDERED))
            // rewrite
            val op = relOpSort(input, specs)
            return rel(type, op)
        }

        override fun visitRelOpWith(node: Rel.Op.With, ctx: Rel.Type?): Rel {
            // Include the WITH elements iff the `flags` contains the `FORCE_INLINE_WITH_CLAUSE` planner flag.
            val rewriteWith = flags.contains(PlannerFlag.FORCE_INLINE_WITH_CLAUSE)
            // Type each element against the already-typed prior siblings; since an element is added only
            // after typing, self- and forward-references stay unresolved.
            // When inlining (`rewriteWith`), expose siblings via `withElements` so Scope.matchRoot inlines them;
            // otherwise expose them as named bindings, preserving the CTE name for consumers that keep the WITH clause).
            val elements = mutableListOf<Rel.Op.With.WithListElement>()
            // The names of the inlined non-recursive elements that reference a variable of an enclosing scope.
            val outerReferencing = mutableSetOf<String>()
            node.elements.forEach { element ->
                val boundary = Scope.Boundary()
                val scope = if (rewriteWith) {
                    Scope(
                        schema = emptyList(),
                        outer = outer,
                        withElements = elements.toList(),
                        boundary = boundary,
                        outerReferencing = outerReferencing.toSet(),
                    )
                } else {
                    Scope(
                        schema = elements.map { Rel.Binding(it.name, it.representation.type) },
                        outer = outer,
                        withElements = emptyList(),
                        isWith = true,
                    )
                }
                val typed = typeWithListElement(element, scope)
                // The variables of an inlined element resolve relative to the scope of its definition; see Scope.Boundary.
                val recursive = (typed.op as? Rex.Op.Select)?.rel?.op is Rel.Op.RecursiveUnion
                val problem = when {
                    !rewriteWith || typed.op is Rex.Op.Err -> null
                    recursive -> inliningProblem(typed, boundary)
                    typed.containsCorrelate() -> PErrors.featureNotSupported(INLINED_LATERAL_JOIN)
                    else -> null
                }
                // An outer reference of a non-recursive element is checked where it is referenced; see Scope.outerReferencing.
                if (rewriteWith && !recursive && problem == null && boundary.outerReference) {
                    outerReferencing.add(element.name)
                }
                val representation = when (problem) {
                    null -> typed
                    else -> errorRexAndReport(_listener, problem)
                }
                elements.add(element.copy(representation = representation))
            }
            val withElements = if (rewriteWith) {
                elements
            } else {
                emptyList()
            }
            // Build the scope used to type the WITH's input (the main query body). All CTEs are now fully
            // typed, so every element is exposed as a named local binding. When inlining, `withElements` is
            // also carried so references in the body can be substituted/inlined; otherwise it is empty and
            // references resolve to the named bindings, preserving the CTE names.
            val newStack = outer + Scope(
                elements.map { element ->
                    Rel.Binding(element.name, element.representation.type)
                },
                outer,
                withElements,
                isWith = true,
                outerReferencing = outerReferencing.toSet(),
            )
            val input = RelTyper(newStack, Strategy.LOCAL).visitRel(node.input, node.input.type)
            val type = input.type
            return Rel(type, node.copy(elements = elements, input = input))
        }

        /**
         * Returns the problem, if any, of inlining the typed [representation] of a WITH list element: the representation
         * is re-typed where the element is referenced, where a resolved variable of an enclosing scope (an outer
         * reference), or a lateral (correlated) join, of the representation does not refer to the same scope.
         */
        private fun inliningProblem(representation: Rex, boundary: Scope.Boundary): PError? = when {
            representation.op is Rex.Op.Err -> null
            boundary.outerReference -> PErrors.featureNotSupported("WITH list element referencing a variable of an enclosing query")
            representation.containsCorrelate() -> PErrors.featureNotSupported(INLINED_LATERAL_JOIN)
            else -> null
        }

        private fun PlanNode.containsCorrelate(): Boolean =
            (this is Rel && op is Rel.Op.Correlate) || children.any { it.containsCorrelate() }

        /**
         * Types the representation of a WITH list element in [scope], then renames its columns per the column list.
         */
        private fun typeWithListElement(element: Rel.Op.With.WithListElement, scope: Scope): Rex {
            val recursion = (element.representation.op as? Rex.Op.Select)?.rel?.op as? Rel.Op.RecursiveUnion
            if (recursion == null) {
                val representation = element.representation.type(TypeEnv(env, scope))
                return when (element.representation.op) {
                    // The element is invalid, and the problem has been reported.
                    is Rex.Op.Err -> representation
                    else -> renameColumns(representation, element)
                }
            }
            return typeRecursiveElement(element, recursion, scope)
        }

        /**
         * Types a recursive WITH list element, `seed UNION [ALL] recursive`.
         *
         * Every column has the type of the seed: the working table, and the recursive operand within which it is
         * referenced, are typed once, with the seed type. The rows of the recursive operand are cast to the seed type,
         * as specified for a recursively derived column (SQL:2023 Part 2, Subclause 7.17, Syntax Rule 19.b.ii.2.C and
         * General Rule 3.b), provided that the seed type is the common supertype of both types (or that the recursive
         * type is dynamic). Otherwise, the query is reported as not supported, rather than casting a value to a
         * narrower type (e.g. truncating a string), or widening the type of a column that is not recursively derived
         * (Syntax Rule 19.b.ii.2.B); both would require the type of the working table to depend on the recursive
         * operand. Therefore, an accepted query has the result specified by SQL:2023.
         */
        private fun typeRecursiveElement(element: Rel.Op.With.WithListElement, recursion: Rel.Op.RecursiveUnion, scope: Scope): Rex {
            val seed = recursion.seed.type(scope.outer + listOf(scope))
            val seedRow = seed.type.schema.single().type
            val columns = element.columns
            val seedProblem = if (columns != null) columnProblem(element, seedRow) else null
            if (columns == null || seedProblem != null) {
                // The columns cannot be renamed, nor cast. The problem has been reported, except for this one.
                seedProblem?.let { _listener.report(it) }
                val recursive = typeRecursiveOperand(element, recursion, scope, seedRow)
                validateWorkingTableReferences(element, recursive)
                return recursiveUnion(recursion, seed, recursive, seedRow)
            }
            val types = seedRow.fields.map { it.type }
            val rowType = rowOf(columns, types)
            val recursive = typeRecursiveOperand(element, recursion, scope, rowType)
            validateWorkingTableReferences(element, recursive)
            val renamedSeed = renameColumns(seed, columns, types)
            val recursiveRow = recursive.type.schema.single().type
            val recursiveProblem = columnProblem(element, recursiveRow)
            if (recursiveProblem != null) {
                // The recursive rows cannot be renamed, nor cast.
                _listener.report(recursiveProblem)
                return recursiveUnion(recursion, renamedSeed, recursive, rowType)
            }
            recursiveRow.fields.forEachIndexed { i, field ->
                if (!coercible(field.type, types[i])) {
                    val problem = PErrors.featureNotSupported(
                        "recursive operand column '${columns[i]}' of type ${field.type}, which is not the type of the " +
                            "non-recursive operand (${types[i]}) or narrower; cast the non-recursive operand column to the wider type"
                    )
                    return errorRexAndReport(_listener, problem)
                }
            }
            return recursiveUnion(recursion, renamedSeed, renameColumns(recursive, columns, types), rowType)
        }

        /**
         * Returns true if the values of type [operand] are cast to [target]: if [target] is the common supertype of both,
         * the cast does not lose information. If [operand] is dynamic, the values are cast at evaluation, which may round
         * (e.g. 2.5 to an INTEGER) or fail (e.g. a value out of the range of the target type: an error in STRICT mode,
         * and MISSING in PERMISSIVE mode).
         */
        private fun coercible(operand: CompilerType, target: CompilerType): Boolean = when {
            operand == target || target.code() == PType.DYNAMIC || operand.code() == PType.DYNAMIC -> true
            else -> getCommonSuperType(target, operand)?.let { it == target } ?: false
        }

        /**
         * Types the recursive operand of [recursion], where the element name refers to a working table of [rowType].
         */
        private fun typeRecursiveOperand(element: Rel.Op.With.WithListElement, recursion: Rel.Op.RecursiveUnion, scope: Scope, rowType: CompilerType): Rel {
            val workingTable = rex(CompilerType(PType.bag(rowType)), rexOpWorkingTable(recursion.id, recursion.name))
            val self = relOpWithWithListElement(element.name, workingTable, null)
            val recursiveScope = scope.copy(withElements = scope.withElements + self)
            return recursion.recursive.type(scope.outer + listOf(recursiveScope))
        }

        private fun rowOf(columns: List<String>, types: List<CompilerType>): CompilerType =
            CompilerType(PType.row(columns.zip(types).map { (column, type) -> CompilerType.PTypeField(column, type) }))

        private fun recursiveUnion(recursion: Rel.Op.RecursiveUnion, seed: Rel, recursive: Rel, rowType: CompilerType): Rex {
            val type = Rel.Type(listOf(Rel.Binding("_0", rowType)), props = emptySet())
            val rel = rel(type, recursion.copy(seed = seed, recursive = recursive))
            val constructor = rex(rowType, rexOpVarLocal(0, 0))
            return rex(CompilerType(PType.bag(rowType)), rexOpSelect(constructor, rel))
        }

        /**
         * Validates the resolved references to the working table in the (typed) recursive operand. This complements the
         * syntactic checks of [RecursiveWith], which only consider FROM sources, as an element name may also be
         * referenced elsewhere, e.g. `x IS NULL`.
         *
         * The recursive operand must reference the working table at most once (linear recursion; SQL:2023 Part 2,
         * Subclause 7.17, Syntax Rules 3.j.ix.2 and 3.j.x).
         */
        private fun validateWorkingTableReferences(element: Rel.Op.With.WithListElement, recursive: Rel) {
            if (countWorkingTables(recursive) > 1) {
                val problem = "the recursive reference must appear at most once in a recursive operand (linear recursion)"
                _listener.report(PErrors.invalidRecursiveQuery(element.name, problem))
            }
        }

        private fun countWorkingTables(node: PlanNode): Int = when {
            node is Rex && node.op is Rex.Op.WorkingTable -> 1
            else -> node.children.sumOf { countWorkingTables(it) }
        }

        /**
         * Renames the columns of a typed WITH list element representation (a collection of rows) per its column list.
         */
        private fun renameColumns(rex: Rex, element: Rel.Op.With.WithListElement): Rex {
            if (element.columns == null) {
                return rex
            }
            val input = rel(Rel.Type(listOf(Rel.Binding("_0", getElementTypeForFromSource(rex.type))), props = emptySet()), relOpScan(rex, isPathWildcard = false))
            val renamed = renameColumns(input, element)
            val rowType = renamed.type.schema.single().type
            val constructor = rex(rowType, rexOpVarLocal(0, 0))
            return rex(CompilerType(PType.bag(rowType)), rexOpSelect(constructor, renamed))
        }

        /**
         * Renames the columns of the rows produced by [input] (a relation with a single binding) per the column list of
         * [element], i.e. the i-th column of each row is renamed to the i-th column name.
         *
         * This requires the columns to be statically known, i.e. the rows must be of type ROW.
         */
        private fun renameColumns(input: Rel, element: Rel.Op.With.WithListElement): Rel {
            val columns = element.columns ?: return input
            val rowType = input.type.schema.single().type
            val problem = columnProblem(element, rowType)
            if (problem != null) {
                _listener.report(problem)
                return input
            }
            return renameColumns(input, columns, rowType.fields.map { it.type })
        }

        /**
         * Returns the problem, if any, of renaming the columns of rows of [rowType] per the column list of [element]
         * (SQL:2023 Part 2, Subclause 7.17, Syntax Rule 3.d.ii). Duplicate names in the column list are reported by
         * RelConverter. Renaming requires statically known columns, with distinct names.
         */
        private fun columnProblem(element: Rel.Op.With.WithListElement, rowType: CompilerType): PError? {
            val columns = element.columns ?: return null
            return when {
                rowType.code() != PType.ROW ->
                    PErrors.featureNotSupported("WITH column list for a query whose columns are not statically known ($rowType)")
                rowType.fields.size != columns.size ->
                    PErrors.invalidRecursiveQuery(element.name, "the column list has ${columns.size} column(s), but the query produces ${rowType.fields.size}")
                rowType.fields.map { it.name }.toSet().size != columns.size ->
                    PErrors.featureNotSupported("WITH column list for a query producing duplicate column names")
                else -> null
            }
        }

        /**
         * Renames the i-th column of the rows produced by [input] (a relation with a single binding of type ROW) to
         * the i-th of [columns], and casts it to the i-th of [types] (SQL:2023 Part 2, Subclause 7.17, General Rule 3.b).
         */
        private fun renameColumns(input: Rel, columns: List<String>, types: List<CompilerType>): Rel {
            val rowType = input.type.schema.single().type
            val row = rex(rowType, rexOpVarLocal(0, 0))
            val fields = rowType.fields.toList().mapIndexed { i, field ->
                val key = rex(CompilerType(PType.string()), rexOpLit(Datum.string(columns[i])))
                val path = rex(field.type, rexOpPathKey(row, rex(CompilerType(PType.string()), rexOpLit(Datum.string(field.name)))))
                rexOpStructField(key, cast(path, types[i]))
            }
            val newRowType = rowOf(columns, types)
            val projection = rex(newRowType, rexOpStruct(fields))
            val type = Rel.Type(listOf(Rel.Binding("_0", newRowType)), props = emptySet())
            return rel(type, relOpProject(input, listOf(projection)))
        }

        private fun cast(rex: Rex, target: CompilerType): Rex {
            if (rex.type == target || target.code() == PType.DYNAMIC) {
                return rex
            }
            // Unreachable: the declared types are only those the rows can be cast to (see [coercible]).
            val cast = env.resolveCast(rex, target) ?: error("Cannot cast the column of type ${rex.type} to the column type $target")
            return rex(target, cast)
        }

        override fun visitRelOpRecursiveUnion(node: Rel.Op.RecursiveUnion, ctx: Rel.Type?): Rel {
            // The (re-)typing of an already typed recursive union, e.g. when a WITH list element is inlined.
            // The working table type has been determined when typing the WITH clause, see [typeWithListElement].
            val seed = visitRel(node.seed, node.seed.type)
            val recursive = visitRel(node.recursive, node.recursive.type)
            return rel(ctx!!, node.copy(seed = seed, recursive = recursive))
        }

        override fun visitRelOpExcept(node: Rel.Op.Except, ctx: Rel.Type?): Rel {
            val lhs = visitRel(node.lhs, node.lhs.type)
            val rhs = visitRel(node.rhs, node.rhs.type)
            // Check for Compatibility
            if (!node.isOuter && !setOpSchemaSizesMatch(lhs, rhs)) {
                return createRelErrForSetOpMismatchSizes()
            }
            if (!node.isOuter && !setOpSchemaTypesMatch(lhs, rhs)) {
                return createRelErrForSetOpMismatchTypes()
            }
            // Compute Schema
            if (!node.isOuter) {
                return computeSetOpSchema(lhs, rhs) { l, r -> node.copy(lhs = l, rhs = r) }
            } else {
                val type = Rel.Type(lhs.type.schema, props = emptySet())
                return Rel(type, node.copy(lhs = lhs, rhs = rhs))
            }
        }

        override fun visitRelOpIntersect(node: Rel.Op.Intersect, ctx: Rel.Type?): Rel {
            val lhs = visitRel(node.lhs, node.lhs.type)
            val rhs = visitRel(node.rhs, node.rhs.type)
            // Check for Compatibility
            if (!node.isOuter && !setOpSchemaSizesMatch(lhs, rhs)) {
                return createRelErrForSetOpMismatchSizes()
            }
            if (!node.isOuter && !setOpSchemaTypesMatch(lhs, rhs)) {
                return createRelErrForSetOpMismatchTypes()
            }

            // Compute Schema
            if (!node.isOuter) {
                return computeSetOpSchema(lhs, rhs) { l, r -> node.copy(lhs = l, rhs = r) }
            } else {
                val type = Rel.Type(lhs.type.schema, props = emptySet())
                return Rel(type, node.copy(lhs = lhs, rhs = rhs))
            }
        }

        override fun visitRelOpUnion(node: Rel.Op.Union, ctx: Rel.Type?): Rel {
            val lhs = visitRel(node.lhs, node.lhs.type)
            val rhs = visitRel(node.rhs, node.rhs.type)
            // Check for Compatibility
            if (!node.isOuter && !setOpSchemaSizesMatch(lhs, rhs)) {
                return createRelErrForSetOpMismatchSizes()
            }
            if (!node.isOuter && !setOpSchemaTypesMatch(lhs, rhs)) {
                return createRelErrForSetOpMismatchTypes()
            }
            // Compute Schema
            if (!node.isOuter) {
                return computeSetOpSchema(lhs, rhs) { l, r -> node.copy(lhs = l, rhs = r) }
            } else {
                val size = max(lhs.type.schema.size, rhs.type.schema.size)
                val schema = List(size) {
                    val lhsBinding = lhs.type.schema.getOrNull(it) ?: Rel.Binding(
                        "_$it",
                        CompilerType(PType.dynamic(), isMissingValue = true)
                    )
                    val rhsBinding = rhs.type.schema.getOrNull(it) ?: Rel.Binding(
                        "_$it",
                        CompilerType(PType.dynamic(), isMissingValue = true)
                    )
                    val bindingName = when (lhsBinding.name == rhsBinding.name) {
                        true -> lhsBinding.name
                        false -> "_$it"
                    }
                    Rel.Binding(bindingName, CompilerType(anyOf(lhsBinding.type, rhsBinding.type)!!))
                }
                val type = Rel.Type(schema, props = emptySet())
                return Rel(type, node.copy(lhs = lhs, rhs = rhs))
            }
        }

        /**
         * Returns true if [lType] and [rType] have a common super type.
         */
        private fun isCompatible(lType: CompilerType, rType: CompilerType): Boolean {
            val superType = getCommonSuperType(lType, rType)
            if (superType == null || containsDynamic(superType)) {
                return false
            }

            return true
        }

        /**
         * For set operations (UNION, INTERSECT, EXCEPT), compute the common supertype for each
         * column pair and apply casts to the lhs/rhs operands where needed.
         */
        private fun computeSetOpSchema(
            lhs: Rel,
            rhs: Rel,
            copyOp: (Rel, Rel) -> Rel.Op,
        ): Rel {
            assert(lhs.type.schema.size == rhs.type.schema.size) {
                "LHS and RHS of SET OP do not have the same number of columns."
            }
            val size = lhs.type.schema.size
            val commonTypes = mutableListOf<CompilerType>()
            val bindingNames = mutableListOf<String>()
            for (i in 0 until size) {
                val lhsBinding = lhs.type.schema.getOrNull(i)!!
                val rhsBinding = rhs.type.schema.getOrNull(i)!!
                val lhsType = lhsBinding.type
                val rhsType = rhsBinding.type
                val superType = DynamicTyper.getCommonSuperType(lhsType, rhsType)

                // We cannot validate dynamic schema type in UNION
                if (superType == null || containsDynamic(superType)) {
                    return createRelErrForSetOpMismatchTypes()
                }

                commonTypes.add(superType.toCType())
                bindingNames.add(lhsBinding.name)
            }

            // Apply coercions to each column when needed
            val newLhs = applyCoercionsToRel(lhs, commonTypes)
            val newRhs = applyCoercionsToRel(rhs, commonTypes)
            val schema = List(size) { i ->
                Rel.Binding(bindingNames[i], commonTypes[i])
            }
            val type = Rel.Type(schema, props = emptySet())
            return Rel(type, copyOp(newLhs, newRhs))
        }

        /**
         * Applies casts to each column of a [Rel] to match the [targetTypes].
         * If the operand is a [Rel.Op.Project] or [Rel.Op.Scan], wraps each Rex with a CAST when the type differs.
         */
        private fun applyCoercionsToRel(rel: Rel, targetTypes: List<CompilerType>): Rel {
            val op = rel.op
            return when (op) {
                is Rel.Op.Project -> {
                    val newProjections = op.projections.mapIndexed { i, rex ->
                        coerceRex(rex, targetTypes.getOrNull(i))
                    }
                    val newOp = op.copy(projections = newProjections)
                    val schema = newProjections.mapIndexed { i, rex ->
                        val binding = rel.type.schema.getOrNull(i)
                        Rel.Binding(binding?.name ?: "_$i", rex.type)
                    }
                    Rel(Rel.Type(schema, rel.type.props), newOp)
                }
                is Rel.Op.Scan -> {
                    val newRexScan = coerceRex(op.rex, targetTypes.getOrNull(0))
                    val scanOp = relOpScan(newRexScan, op.isPathWildcard)
                    val schema = listOf(
                        Rel.Binding(rel.type.schema.getOrNull(0)?.name ?: "_$0", newRexScan.type)
                    )
                    Rel(Rel.Type(schema, rel.type.props), scanOp)
                }
                is Rel.Op.Union -> applyCoercionsToSetOp(rel, op, targetTypes) { lhs, rhs -> op.copy(lhs = lhs, rhs = rhs) }
                is Rel.Op.Intersect -> applyCoercionsToSetOp(rel, op, targetTypes) { lhs, rhs -> op.copy(lhs = lhs, rhs = rhs) }
                is Rel.Op.Except -> applyCoercionsToSetOp(rel, op, targetTypes) { lhs, rhs -> op.copy(lhs = lhs, rhs = rhs) }
                is Rel.Op.Distinct -> {
                    val inner = applyCoercionsToRel(op.input, targetTypes)
                    val distinctOp = op.copy(inner)
                    Rel(Rel.Type(inner.type.schema, inner.type.props), distinctOp)
                }
                else -> {
                    _listener.report(PErrors.notImplemented("Set operation: coercion not implemented for rel op Type ${op.javaClass.simpleName}"))
                    rel
                }
            }
        }

        /**
         * Helper method to apply coercions to set operations (Union, Intersect, Except).
         */
        private fun applyCoercionsToSetOp(
            rel: Rel,
            op: Rel.Op,
            targetTypes: List<CompilerType>,
            copyOp: (Rel, Rel) -> Rel.Op
        ): Rel {
            val (lhs, rhs) = when (op) {
                is Rel.Op.Union -> op.lhs to op.rhs
                is Rel.Op.Intersect -> op.lhs to op.rhs
                is Rel.Op.Except -> op.lhs to op.rhs
                else -> error("Unsupported set operation type")
            }
            val newLhs = applyCoercionsToRel(lhs, targetTypes)
            val newRhs = applyCoercionsToRel(rhs, targetTypes)
            val newOp = copyOp(newLhs, newRhs)

            val schema = targetTypes.mapIndexed { i, type ->
                Rel.Binding(rel.type.schema.getOrNull(i)?.name ?: "_$i", type)
            }
            return Rel(Rel.Type(schema, rel.type.props), newOp)
        }

        /**
         * Wraps a [Rex] with a CAST to [targetType] if the types differ. Returns the original [Rex] if
         * no coercion is needed or if the cast cannot be resolved.
         */
        private fun coerceRex(rex: Rex, targetType: CompilerType?): Rex {
            if (targetType == null || rex.type == targetType) return rex

            val cast = env.resolveCast(rex, targetType) ?: return rex

            // Handle ROW → ROW coercion by decomposing into per-field casts
            if (rex.type.code() == PType.ROW && targetType.code() == PType.ROW) {
                return coerceRow(rex, targetType)
            }
            return Rex(targetType, cast)
        }

        /**
         * Coerces a ROW-typed [rex] to [targetType] by extracting each field, casting it, and
         * reconstructing the struct.
         */
        private fun coerceRow(rex: Rex, targetType: CompilerType): Rex {
            val sourceFields = rex.type.fields.toList()
            val targetFields = targetType.fields.toList()
            if (sourceFields.size != targetFields.size) return rex
            val structFields = targetFields.mapIndexed { i, targetField ->
                val sourceField = sourceFields[i]
                val key = Rex(CompilerType(PType.string()), Rex.Op.Lit(Datum.string(targetField.name)))
                val extracted = extractRowMember(i, sourceField, targetField, rex)
                val coerced = coerceRex(extracted, targetField.type.toCType())
                rexOpStructField(key, coerced)
            }
            return Rex(targetType, rexOpStruct(structFields))
        }

        /**
         * Extract the [Rex] representing member at [index] from ROW-typed [sourceRow]. For simple ROWs where op is a
         * [Rex.Op.Struct], the [Rex] is extracted directly from the struct. In other cases, a [Rex.Op.Path.Key] is
         * created that resolves to the member.
         */
        private fun extractRowMember(index: Int, sourceField: CompilerType.PTypeField, targetField: CompilerType.PTypeField, sourceRow: Rex): Rex {
            if (sourceRow.op is Rex.Op.Struct) {
                return sourceRow.op.fields[index].v
            }

            val key = Rex(CompilerType(PType.string()), Rex.Op.Lit(Datum.string(targetField.name)))
            return Rex(CompilerType(sourceField.type), rexOpPathKey(sourceRow, key))
        }

        /**
         * @return whether each type of the [lhs] is equal to its counterpart on the [rhs]
         * @param lhs should be typed already
         * @param rhs should be typed already
         */
        private fun setOpSchemaTypesMatch(lhs: Rel, rhs: Rel): Boolean {
            for (i in 0..lhs.type.schema.lastIndex) {
                val lhsBindingType = lhs.type.schema[i].type
                val rhsBindingType = rhs.type.schema[i].type
                if (!isCompatible(lhsBindingType, rhsBindingType)) {
                    return false
                }
            }
            return true
        }

        /**
         * @return whether the [lhs] and [rhs] schemas are of equal size
         * @param lhs should be typed already
         * @param rhs should be typed already
         */
        private fun setOpSchemaSizesMatch(lhs: Rel, rhs: Rel): Boolean {
            return lhs.type.schema.size == rhs.type.schema.size
        }

        private fun createRelErrForSetOpMismatchSizes(): Rel {
            val msg = "LHS and RHS of SET OP do not have the same number of columns."
            _listener.report(PErrors.setOpSchemaIncompatible(msg))
            return Rel(Rel.Type(emptyList(), emptySet()), Rel.Op.Err(msg))
        }

        private fun createRelErrForSetOpMismatchTypes(): Rel {
            val msg = "LHS and RHS of SET OP do not have compatible types."
            _listener.report(PErrors.setOpSchemaIncompatible(msg))
            return Rel(Rel.Type(emptyList(), emptySet()), Rel.Op.Err(msg))
        }

        /**
         * Recursively checks whether a [PType] contains DYNAMIC anywhere in its structure
         * (e.g. ARRAY<DYNAMIC>, BAG<DYNAMIC>, ROW<DYNAMIC, INT>).
         */
        private fun containsDynamic(type: PType): Boolean {
            return when (type.code()) {
                PType.DYNAMIC -> true
                PType.ARRAY, PType.BAG -> containsDynamic(type.typeParameter)
                PType.ROW -> type.fields.any { containsDynamic(it.type) }
                PType.STRUCT -> type.fields.any { containsDynamic(it.type) }
                else -> false
            }
        }

        override fun visitRelOpLimit(node: Rel.Op.Limit, ctx: Rel.Type?): Rel {
            // compute input schema
            val input = visitRel(node.input, ctx)
            // type limit expression using outer scope with global resolution
            // TODO: Assert expression doesn't contain locals or upvalues.
            val limit = node.limit.type(input.type.schema, outer, Strategy.GLOBAL)
            // check types
            if (limit.type.isNumeric().not()) {
                val problem = PErrors.typeUnexpected(null, limit.type, listOf(PType.numeric(38, 0)))
                val err = errorRexAndReport(_listener, problem)
                return rel(input.type, relOpLimit(input, err))
            }
            // rewrite
            val type = input.type
            val op = relOpLimit(input, limit)
            return rel(type, op)
        }

        override fun visitRelOpOffset(node: Rel.Op.Offset, ctx: Rel.Type?): Rel {
            // compute input schema
            val input = visitRel(node.input, ctx)
            // type offset expression using outer scope with global resolution
            // TODO: Assert expression doesn't contain locals or upvalues.
            val offset = node.offset.type(input.type.schema, outer, Strategy.GLOBAL)
            // check types
            if (offset.type.isNumeric().not()) {
                val problem = PErrors.typeUnexpected(null, offset.type, listOf(PType.numeric(38, 0)))
                val err = errorRexAndReport(_listener, problem)
                return rel(input.type, relOpOffset(input, err))
            }
            // rewrite
            val type = input.type
            val op = relOpOffset(input, offset)
            return rel(type, op)
        }

        override fun visitRelOpProject(node: Rel.Op.Project, ctx: Rel.Type?): Rel {
            // compute input schema
            val input = visitRel(node.input, ctx)
            // type sub-nodes
            val projections = node.projections.map {
                it.type(input.type.schema, outer)
            }
            // compute output schema
            val schema = projections.map { it.type }
            val type = ctx!!.copyWithSchema(schema)
            // rewrite
            val op = relOpProject(input, projections)
            return rel(type, op)
        }

        override fun visitRelOpJoin(node: Rel.Op.Join, ctx: Rel.Type?): Rel {
            // Rewrite LHS and RHS
            val lhs = visitRel(node.lhs, ctx)
            val stack = when (node.type) {
                Rel.Op.Join.Type.INNER, Rel.Op.Join.Type.LEFT -> outer + listOf(Scope(lhs.type.schema, outer))
                Rel.Op.Join.Type.FULL, Rel.Op.Join.Type.RIGHT -> outer
            }
            val rhs = RelTyper(stack, Strategy.GLOBAL).visitRel(node.rhs, ctx)

            // Detect correlation: does the RHS reference the LHS scope?
            val isLateral = hasOuterReference(rhs)

            // Calculate output schema given JOIN type
            val schema = lhs.type.schema + rhs.type.schema
            val type = relType(schema, ctx!!.props)

            val op = if (isLateral) {
                val correlateType = when (node.type) {
                    Rel.Op.Join.Type.INNER -> Rel.Op.Correlate.Type.INNER
                    Rel.Op.Join.Type.LEFT -> Rel.Op.Correlate.Type.LEFT
                    else -> error("Correlated RIGHT/FULL join should not occur")
                }
                // Type condition in the RHS scope (LHS at depth=1, RHS at depth=0)
                val rhsTypeEnv = TypeEnv(env, Scope(rhs.type.schema, stack))
                val condition = node.rex.type(rhsTypeEnv)
                // Wrap condition as filter on RHS
                val finalRhs = rel(rhs.type, relOpFilter(rhs, condition))
                Rel.Op.Correlate(lhs, finalRhs, correlateType)
            } else {
                // Type condition on the combined output schema
                val typeEnv = TypeEnv(env, Scope(type.schema, outer))
                val condition = node.rex.type(typeEnv)
                relOpJoin(lhs, rhs, condition, node.type)
            }
            return rel(type, op)
        }

        /**
         * Initial implementation of `EXCLUDE` schema inference. Until an RFC is finalized for `EXCLUDE`
         * (https://github.com/partiql/partiql-spec/issues/39),
         *
         * This behavior is considered experimental and subject to change.
         *
         * This implementation includes
         *  - Excluding tuple bindings (e.g. t.a.b.c)
         *  - Excluding tuple wildcards (e.g. t.a.*.b)
         *  - Excluding collection indexes (e.g. t.a[0].b -- behavior subject to change; see below discussion)
         *  - Excluding collection wildcards (e.g. t.a[*].b)
         *
         * There are still discussion points regarding the following edge cases:
         *  - EXCLUDE on a tuple attribute that has duplicates -- give an error/warning? exclude one? exclude both?
         *      - currently excludes both w/ no error
         *  - EXCLUDE on a collection index as the last step -- mark element type as optional?
         *      - currently element type as-is
         *  - EXCLUDE on a collection index w/ remaining path steps -- mark last step's type as optional?
         *      - currently marks last step's type as optional
         *  - EXCLUDE on a binding tuple variable (e.g. SELECT ... EXCLUDE t FROM t) -- error?
         *      - currently a parser error
         *  - EXCLUDE on a union type -- give an error/warning? no-op? exclude on each type in union?
         *      - currently exclude on each union type
         *  - If SELECT list includes an attribute that is excluded, we could consider giving an error in PlanTyper or
         * some other semantic pass
         *      - currently does not give an error
         */

        // TODO: better error reporting with exclude.
        override fun visitRelOpExclude(node: Rel.Op.Exclude, ctx: Rel.Type?): Rel {
            // compute input schema
            val input = visitRel(node.input, ctx)

            // apply exclusions to the input schema
            val initBindings = input.type.schema.map { it.copy() }
            ExcludeUtils.checkForInvalidExcludePaths(initBindings, node.paths, _listener)
            val schema = node.paths.fold((initBindings)) { bindings, item -> excludeBindings(bindings, item) }

            // rewrite
            val type = ctx!!.copy(schema = schema)

            // resolve exclude path roots
            val newPaths = node.paths.map { path ->
                val resolvedRoot = when (val root = path.root) {
                    is Rex.Op.Var.Unresolved -> {
                        // resolve `root` to local binding
                        val locals = Scope(input.type.schema, outer)
                        val typeEnv = TypeEnv(env, locals)
                        val resolved = typeEnv.resolve(root.identifier)
                        if (resolved == null) {
                            val problem = when (root.identifier.hasQualifier()) {
                                true -> PErrors.alwaysMissing(null)
                                false -> {
                                    val localBindings = locals.schema.map { it.name }
                                    PErrors.varRefNotFound(null, root.identifier, localBindings)
                                }
                            }
                            val rex = errorRexAndReport(_listener, problem)
                            rex.op
                        } else {
                            // root of exclude is always a symbol
                            resolved.op as Rex.Op.Var
                        }
                    }
                    is Rex.Op.Var.Local, is Rex.Op.Var.Global -> root
                    else -> error("Expect exclude path root to be Rex.Op.Var")
                }
                relOpExcludePath(resolvedRoot, path.steps)
            }

            val subsumedPaths = newPaths
                .groupBy(
                    keySelector = { it.root },
                    valueTransform = { it.steps }
                ) // combine exclude paths with the same resolved root before subsumption
                .map { (root, allSteps) ->
                    val nonRedundant = ExcludeRepr.toExcludeRepr(allSteps.flatten()).removeRedundantSteps()
                    relOpExcludePath(root, nonRedundant.toPlanRepr())
                }
            val op = relOpExclude(input, subsumedPaths)
            return rel(type, op)
        }

        override fun visitRelOpAggregate(node: Rel.Op.Aggregate, ctx: Rel.Type?): Rel {
            // TODO: Do we need to report aggregation call always returns MISSING?
            //  Currently aggregation is part of the rel op
            //  The rel op should produce a set of binding tuple, which missing should be allowed.
            // compute input schema
            val input = visitRel(node.input, ctx)

            // type the calls and groups
            val typeEnv = TypeEnv(env, Scope(input.type.schema, outer))
            val typer = RexTyper(typeEnv, Strategy.LOCAL)

            // typing of aggregate calls is slightly more complicated because they are not expressions.
            val type = requireNotNull(ctx)
            val invalidCalls = BooleanArray(node.calls.size)
            val resolutions = node.calls.mapIndexed { i, call ->
                when (call) {
                    is Rel.Op.Aggregate.Call.Resolved ->
                        TypedAggregateResolution.Success(call, type.schema[i].type)
                    is Rel.Op.Aggregate.Call.Unresolved -> {
                        // Record whether the call would make a window function that contains it invalid.
                        val outerReferences = OuterReferenceTracker()
                        val resolution = RexTyper(typeEnv, Strategy.LOCAL, outerReferences).resolveAgg(call)
                        invalidCalls[i] = outerReferences.found || containsSubquery(call.args)
                        resolution
                    }
                }
            }
            val failures = resolutions.filterIsInstance<TypedAggregateResolution.Failure>()
            if (failures.isNotEmpty()) {
                failures.forEach { _listener.report(it.problem) }
                return rel(type, relOpErr("Aggregate routine resolution failed"))
            }

            val calls = resolutions.filterIsInstance<TypedAggregateResolution.Success>()
            val groups = node.groups.map { typer.visitRex(it, null) }
            // Compute schema using order (calls...groups...)
            val schema = mutableListOf<CompilerType>()
            schema += calls.map { it.type }
            schema += groups.map { it.type }

            // rewrite with typed calls and groups
            val resolvedType = type.copyWithSchema(schema)
            val op = relOpAggregate(
                input = input,
                strategy = node.strategy,
                calls = calls.map { it.call },
                groups = groups,
            )
            invalidGroupAggregates[op] = invalidCalls.toList()
            return rel(resolvedType, op)
        }
    }

    /**
     * Types a PartiQL expression tree. For now, we ignore the pre-existing type. We assume all existing types
     * are simply the `any`, so we keep the new type. Ideally we can programmatically calculate the most specific type.
     *
     * We should consider making the PType? parameter non-nullable.
     *
     * @property typeEnv TypeEnv in which this rex tree is evaluated.
     */
    private inner class RexTyper(
        private val typeEnv: TypeEnv,
        private val strategy: Strategy,
        private val outerReferences: OuterReferenceTracker? = null,
    ) : PlanRewriter<CompilerType?>() {

        override fun visitRex(node: Rex, ctx: CompilerType?): Rex {
            if (Thread.interrupted()) throw PRuntimeException(PError(PError.INTERRUPTED, Severity.ERROR(), PErrorKind.SEMANTIC(), null, emptyMap()))
            val rex = visitRexOp(node.op, node.type) as Rex
            return rex
        }

        override fun visitRexOpLit(node: Rex.Op.Lit, ctx: CompilerType?): Rex {
            // type comes from RexConverter
            return rex(ctx!!, node)
        }

        override fun visitRexOpVarLocal(node: Rex.Op.Var.Local, ctx: CompilerType?): Rex {
            val scope = typeEnv.locals.getScope(node.depth)
            assert(node.ref < scope.schema.size) {
                "Invalid resolved variable (var ${node.ref}, stack frame ${node.depth}) in env: $typeEnv"
            }
            val type = scope.schema.getOrNull(node.ref)?.type ?: error("Can't find locals value.")
            // A variable of an enclosing scope is an outer reference, unless it is a common table expression.
            if (outerReferences != null && node.depth >= 1 && !scope.isWith) {
                outerReferences.found = true
            }
            return rex(type, node)
        }

        override fun visitRexOpVarUnresolved(node: Rex.Op.Var.Unresolved, ctx: CompilerType?): Rex {
            val strategy = when (node.scope) {
                Rex.Op.Var.Scope.DEFAULT -> strategy
                Rex.Op.Var.Scope.LOCAL -> Strategy.LOCAL
            }
            // An inlined WITH list element with an outer reference resolves its variables in the scopes of its definition,
            // which are only those of the reference for a FROM source of the query of its WITH clause (the element is then
            // in the scope that encloses the FROM source's), and not within the definition of another element.
            val reference = typeEnv.locals.outerReferencingElement(node.identifier.first())
            val global = strategy == Strategy.GLOBAL && env.resolveTable(node.identifier) != null
            if (reference != null && (reference.depth != 1 || reference.inDefinition) && !global) {
                return errorRexAndReport(_listener, PErrors.featureNotSupported(INLINED_OUTER_REFERENCE))
            }
            val resolvedVar = typeEnv.resolve(node.identifier, strategy)
            if (resolvedVar == null) {
                val inScopeVariables = typeEnv.locals.schema.map {
                    when (it.qualifier) {
                        null -> it.name
                        else -> "${it.qualifier.joinToString(".") { q -> q.getText() }}.${it.name}"
                    }
                }.toSet()
                val problem = PErrors.varRefNotFound(null, node.identifier, inScopeVariables.toList())
                return errorRexAndReport(_listener, problem, PType.unknown())
            }
            return visitRex(resolvedVar, null)
        }

        override fun visitRexOpVarGlobal(node: Rex.Op.Var.Global, ctx: CompilerType?): Rex = rex(node.ref.type, node)

        // The working table type is assigned when typing the WITH clause, see [RelTyper.typeWithListElement].
        override fun visitRexOpWorkingTable(node: Rex.Op.WorkingTable, ctx: CompilerType?): Rex = rex(ctx!!, node)

        /**
         * TODO: Create a function signature for the Rex.Op.Path.Index to get automatic coercions.
         */
        override fun visitRexOpPathIndex(node: Rex.Op.Path.Index, ctx: CompilerType?): Rex {
            val root = visitRex(node.root, node.root.type)
            val key = visitRex(node.key, node.key.type)

            if (root.type.code() == PType.JSON) return errorRexAndReport(_listener, PErrors.featureNotSupported(JSON_PATH_STEP))

            // If the root is DYNAMIC, we can't know at compile time whether it's a MAP or ARRAY; defer to runtime.
            if (root.type.code() == PType.DYNAMIC || root.type.code() == PType.VARIANT) {
                return Rex(CompilerType(PType.dynamic()), Rex.Op.Path.Index(root, key))
            }

            // MAP index access — return the value type, cast key to map's key type if needed
            if (root.type.code() == PType.MAP) {
                val mapKeyType = CompilerType(root.type.keyType)
                val valueType = CompilerType(root.type.valueType)
                val castKey = if (key.type != mapKeyType) {
                    val cast = env.resolveCast(key, mapKeyType)
                    if (cast != null) rex(mapKeyType, cast) else key
                } else {
                    key
                }
                return rex(valueType, rexOpPathIndex(root, castKey))
            }

            // Check Key Type (INT or coercible to INT). TODO: Allow coercions to INT
            // A DYNAMIC or VARIANT key may hold an integer, so it is checked at runtime.
            if (key.type.code() !in setOf(PType.TINYINT, PType.SMALLINT, PType.INTEGER, PType.BIGINT, PType.NUMERIC, PType.DYNAMIC, PType.VARIANT)) {
                val problem = PErrors.pathIndexNeverSucceeds(null)
                return errorRexAndReport(_listener, problem)
            }

            // Check Root Type LIST
            if (root.type.code() != PType.ARRAY) {
                return errorRexAndReport(_listener, PErrors.pathIndexNeverSucceeds(null))
            }

            // Check that root is not literal missing
            if (root.isLiteralMissing()) {
                return errorRexAndReport(_listener, PErrors.pathIndexNeverSucceeds(null))
            }

            return rex(root.type.typeParameter, rexOpPathIndex(root, key))
        }

        private fun Rex.isLiteralMissing(): Boolean = this.op is Rex.Op.Lit && this.op.value.isMissing

        override fun visitRexOpPathKey(node: Rex.Op.Path.Key, ctx: CompilerType?): Rex {
            val root = visitRex(node.root, node.root.type)
            val key = visitRex(node.key, node.key.type)

            if (root.type.code() == PType.JSON) return errorRexAndReport(_listener, PErrors.featureNotSupported(JSON_PATH_STEP))

            // If the root is DYNAMIC, we can't know at compile time whether it's a MAP or STRUCT; defer to runtime.
            if (root.type.code() == PType.DYNAMIC || root.type.code() == PType.VARIANT) {
                return Rex(CompilerType(PType.dynamic()), Rex.Op.Path.Key(root, key))
            }

            // MAP key access — return the value type, cast key to map's key type if needed
            if (root.type.code() == PType.MAP) {
                val mapKeyType = CompilerType(root.type.keyType)
                val valueType = CompilerType(root.type.valueType)
                val castKey = if (key.type != mapKeyType) {
                    if (!CoercionFamily.canCoerce(key.type, mapKeyType)) {
                        return errorRexAndReport(_listener, PErrors.mapKeyTypeMismatch(null, key.type, mapKeyType))
                    }
                    val cast = env.resolveCast(key, mapKeyType)
                    if (cast != null) rex(mapKeyType, cast) else key
                } else {
                    key
                }
                return rex(valueType, rexOpPathKey(root, castKey))
            }

            // Check Key Type (STRING). TODO: Allow coercions to STRING
            if (key.type.code() != PType.STRING) {
                return errorRexAndReport(_listener, PErrors.pathKeyNeverSucceeds(null))
            }

            // Check Root Type (STRUCT)
            if (root.type.code() != PType.STRUCT && root.type.code() != PType.ROW) {
                return errorRexAndReport(_listener, PErrors.pathKeyNeverSucceeds(null), PType.unknown())
            }

            // Get Literal Key
            val keyOp = key.op
            val keyLiteral = when (keyOp is Rex.Op.Lit && keyOp.value.isTextValue() && !keyOp.value.isNull) {
                true -> keyOp.value.string
                false -> return rex(CompilerType(PType.dynamic()), rexOpPathKey(root, key))
            }

            // Find Type
            val elementType = root.type.getField(keyLiteral, false) ?: run {
                return errorRexAndReport(_listener, PErrors.pathKeyNeverSucceeds(null), PType.unknown())
            }

            return rex(elementType, rexOpPathKey(root, key))
        }

        private fun Datum.isTextValue(): Boolean {
            return this.type.code() in setOf(PType.STRING, PType.CHAR, PType.VARCHAR)
        }

        override fun visitRexOpPathSymbol(node: Rex.Op.Path.Symbol, ctx: CompilerType?): Rex {
            val root = visitRex(node.root, node.root.type)

            if (root.type.code() == PType.JSON) return errorRexAndReport(_listener, PErrors.featureNotSupported(JSON_PATH_STEP))

            // Check if Root is DYNAMIC
            if (root.type.code() == PType.DYNAMIC || root.type.code() == PType.VARIANT) {
                return Rex(CompilerType(PType.dynamic()), Rex.Op.Path.Symbol(root, node.key))
            }

            // Check Root Type (STRUCT)
            if (root.type.code() != PType.STRUCT && root.type.code() != PType.ROW) {
                return errorRexAndReport(_listener, PErrors.pathSymbolNeverSucceeds(null))
            }

            // Check that root is not literal missing
            if (root.isLiteralMissing()) {
                return errorRexAndReport(_listener, PErrors.pathSymbolNeverSucceeds(null))
            }

            // Find Type
            val field = root.type.getSymbol(node.key) ?: run {
                val inScopeVariables = typeEnv.locals.schema.map { it.name }
                val problem = PErrors.varRefNotFound(null, Identifier.regular(node.key), inScopeVariables)
                return errorRexAndReport(_listener, problem)
            }
            return when (field.first.isRegular()) {
                true -> Rex(field.second, Rex.Op.Path.Symbol(root, node.key))
                else -> Rex(field.second, Rex.Op.Path.Key(root, rexString(field.first.getText())))
            }
        }

        /**
         * Assumes that the type is either a struct of row.
         * @return null when the field definitely does not exist; dynamic when the type cannot be determined
         */
        private fun CompilerType.getField(field: String, ignoreCase: Boolean): CompilerType? {
            if (this.code() == PType.STRUCT) {
                return CompilerType(PType.dynamic())
            }
            val fields = this.fields.filter { it.name.equals(field, ignoreCase) }.map { it.type }.toSet()
            return when (fields.size) {
                0 -> return null
                1 -> fields.first()
                else -> CompilerType(PType.dynamic())
            }
        }

        private fun rexString(str: String) = rex(CompilerType(PType.string()), Rex.Op.Lit(Datum.string(str)))

        override fun visitRexOpCastUnresolved(node: Rex.Op.Cast.Unresolved, ctx: CompilerType?): Rex {
            val arg = visitRex(node.arg, null)
            val cast = env.resolveCast(arg, node.target) ?: run {
                val problem = PErrors.castUndefined(null, arg.type, node.target)
                return errorRexAndReport(_listener, problem)
            }
            return visitRexOpCastResolved(cast, null)
        }

        override fun visitRexOpCastResolved(node: Rex.Op.Cast.Resolved, ctx: CompilerType?): Rex {
            return rex(node.cast.target, node)
        }

        override fun visitRexOpCallUnresolved(node: Rex.Op.Call.Unresolved, ctx: CompilerType?): Rex {
            // Type the arguments
            val args = node.args.map { visitRex(it, null) }
            val argTypes = args.map { it.type }
            if (isOmitQuotesOfJson(node.identifier, args)) {
                // §6.35 SR 3: OMIT QUOTES needs a string result, and without RETURNING a JSON input gives JSON (SR 1).
                return errorRexAndReport(_listener, PErrors.typeUnexpected(null, argTypes[0], JSON_TEXT_TYPES, Severity.ERROR()))
            }
            return when (val resolution = env.resolveFn(node.identifier, args)) {
                is ScalarRoutineResolution.Success -> visitRex(resolution.rex, null)
                ScalarRoutineResolution.NotFound -> errorRexAndReport(_listener, notFound(node.identifier, argTypes))
                is ScalarRoutineResolution.TypeMismatch -> errorRexAndReport(
                    _listener,
                    typeMismatch(node.identifier, argTypes, resolution.candidates),
                )
                is ScalarRoutineResolution.Ambiguous -> errorRexAndReport(
                    _listener,
                    PErrors.functionAmbiguous(null, node.identifier, resolution.candidates),
                )
            }
        }

        /**
         * Resolve and type scalar function calls.
         *
         * @param node
         * @param ctx
         * @return
         */
        override fun visitRexOpCallStatic(node: Rex.Op.Call.Static, ctx: CompilerType?): Rex {
            // Apply the coercions as explicit casts
            val args: List<Rex> = node.args.map {
                // Type the coercions
                when (val op = it.op) {
                    is Rex.Op.Cast.Resolved -> visitRexOpCastResolved(op, null)
                    else -> it
                }
            }
            val instance = node.fn
            val returnType: PType = instance.signature.returns

            // Check if any arg is always missing
            val argIsAlwaysMissing = args.any { it.type.isMissingValue }

            if (argIsAlwaysMissing && instance.signature.isMissingCall) {
                _listener.report(PErrors.alwaysMissing(null))
                return rex(CompilerType(returnType), Rex.Op.Call.Static(node.fn, args, node.routine))
            }

            // Infer fn return type
            return rex(CompilerType(returnType), Rex.Op.Call.Static(node.fn, args, node.routine))
        }

        /**
         * Typing of a dynamic function call.
         *
         * @param node
         * @param ctx
         * @return
         */
        override fun visitRexOpCallDynamic(node: Rex.Op.Call.Dynamic, ctx: CompilerType?): Rex {
            return Rex(type = CompilerType(PType.dynamic()), op = node)
        }

        override fun visitRexOpCase(node: Rex.Op.Case, ctx: CompilerType?): Rex {
            // Rewrite CASE-WHEN branches
            val oldBranches = node.branches.toTypedArray()
            val newBranches = mutableListOf<Rex.Op.Case.Branch>()
            val typer = DynamicTyper()
            for (i in oldBranches.indices) {

                // Type the branch
                var branch = oldBranches[i]
                branch = visitRexOpCaseBranch(branch, branch.rex.type)

                // Emit typing error if a branch condition is never a boolean (prune)
                if (!canBeBoolean(branch.condition.type)) {
                    // prune, always false
                    // TODO: Error probably
                    continue
                }

                // Accumulate typing information, but skip if literal NULL or MISSING
                typer.accumulate(branch.rex)
                newBranches.add(branch)
            }

            // Rewrite ELSE branch
            var newDefault = visitRex(node.default, null)
            typer.accumulate(newDefault)

            // Compute the CASE-WHEN type from the accumulator
            val (type, mapping) = typer.mapping()

            // Rewrite branches if we have coercions.
            if (mapping != null) {
                val msize = mapping.size
                val bsize = newBranches.size + 1
                assert(msize == bsize) { "Coercion mappings `len $msize` did not match the number of CASE-WHEN branches `len $bsize`" }
                // Rewrite branches
                for (i in newBranches.indices) {
                    when (val function = mapping[i]) {
                        null -> continue
                        else -> newBranches[i] = newBranches[i].copy(rex = replaceCaseBranch(newBranches[i].rex, type, function))
                    }
                }
                // Rewrite default
                val function = mapping.last()
                if (function != null) {
                    newDefault = replaceCaseBranch(newDefault, type, function)
                }
            }

            // TODO constant folding in planner which also means branch pruning
            // This is added for backwards compatibility, we return the first branch if it's true
            if (boolOrNull(newBranches[0].condition.op) == true) {
                return newBranches[0].rex
            }

            val op = Rex.Op.Case(newBranches, newDefault)
            return rex(type, op)
        }

        private fun replaceCaseBranch(originalRex: Rex, outputType: CompilerType, function: DynamicTyper.Mapping): Rex {
            return when (function) {
                is DynamicTyper.Mapping.Coercion -> {
                    if (originalRex.type == function.target) {
                        originalRex
                    } else {
                        val cast = env.resolveCast(originalRex, function.target)!!
                        Rex(outputType, cast)
                    }
                }
                is DynamicTyper.Mapping.Replacement -> {
                    function.replacement
                }
            }
        }

        // COALESCE(v1, v2,..., vN)
        // ==
        // CASE
        //     WHEN v1 IS NOT NULL THEN v1  -- WHEN branch always a boolean
        //     WHEN v2 IS NOT NULL THEN v2  -- WHEN branch always a boolean
        //     ... -- similarly for v3..vN-1
        //     ELSE vN
        // END
        // --> minimal common supertype of(<type v1>, <type v2>, ..., <type v3>)
        override fun visitRexOpCoalesce(node: Rex.Op.Coalesce, ctx: CompilerType?): Rex {
            val args = node.args.map { visitRex(it, it.type) }.toMutableList()
            val typer = DynamicTyper()
            args.forEach { v -> typer.accumulate(v) }
            val (type, mapping) = typer.mapping()
            if (mapping != null) {
                assert(mapping.size == args.size) { "Coercion mappings `len ${mapping.size}` did not match the number of COALESCE arguments `len ${args.size}`" }
                for (i in args.indices) {
                    when (val function = mapping[i]) {
                        null -> continue
                        else -> args[i] = replaceCaseBranch(args[i], type, function)
                    }
                }
            }
            val op = rexOpCoalesce(args)
            return rex(type, op)
        }

        // NULLIF(v1, v2)
        // ==
        // CASE
        //     WHEN v1 = v2 THEN NULL -- WHEN branch always a boolean
        //     ELSE v1
        // END
        // --> minimal common supertype of (NULL, <type v1>)
        override fun visitRexOpNullif(node: Rex.Op.Nullif, ctx: CompilerType?): Rex {
            val value = visitRex(node.value, node.value.type)
            val nullifier = visitRex(node.nullifier, node.nullifier.type)
            val typer = DynamicTyper()

            // Accumulate typing information
            typer.accumulate(value)
            val (type, _) = typer.mapping()
            val op = rexOpNullif(value, nullifier)
            return rex(type, op)
        }

        /**
         * In this context, Boolean means PType Bool, which can be nullable.
         * Hence, we permit Static Type BOOL, Static Type NULL, Static Type Missing here.
         */
        private fun canBeBoolean(type: CompilerType): Boolean {
            return type.code() == PType.DYNAMIC || type.code() == PType.VARIANT || type.code() == PType.BOOL
        }

        /**
         * Returns the boolean value of the expression. For now, only handle literals.
         */
        private fun boolOrNull(op: Rex.Op): Boolean? {
            return if (op is Rex.Op.Lit && op.value.type.code() == PType.BOOL) op.value.boolean else null
        }

        /**
         * We need special handling for:
         * ```
         * CASE
         *   WHEN a IS STRUCT THEN a
         *   ELSE { 'a': a }
         * END
         * ```
         * When we type the above, if we know that `a` can be many different types (one of them being a struct),
         * then when we see the top-level `a IS STRUCT`, then we can assume that the `a` on the RHS is definitely a
         * struct.
         */
        override fun visitRexOpCaseBranch(node: Rex.Op.Case.Branch, ctx: CompilerType?): Rex.Op.Case.Branch {
            val visitedCondition = visitRex(node.condition, node.condition.type)
            val visitedReturn = visitRex(node.rex, node.rex.type)
            return Rex.Op.Case.Branch(visitedCondition, visitedReturn)
        }

        override fun visitRexOpCollection(node: Rex.Op.Collection, ctx: CompilerType?): Rex {
            if (ctx!!.code() !in setOf(PType.ARRAY, PType.BAG)) {
                val problem = PErrors.typeUnexpected(null, ctx, listOf(PType.array(), PType.bag()))
                return errorRexAndReport(_listener, problem)
            }
            val values = node.values.map { visitRex(it, it.type) }
            val t = when (values.size) {
                0 -> PType.dynamic()
                else -> anyOfLiterals(values.map { it.type })!!
            }
            val type = when (ctx.code()) {
                PType.BAG -> PType.bag(t)
                PType.ARRAY -> PType.array(t)
                else -> error("This is impossible.")
            }
            return rex(CompilerType(type), rexOpCollection(values))
        }

        override fun visitRexOpStruct(node: Rex.Op.Struct, ctx: CompilerType?): Rex {
            val fields = node.fields.map {
                val k = visitRex(it.k, it.k.type)
                val v = visitRex(it.v, it.v.type)
                rexOpStructField(k, v)
            }
            var structIsClosed = true
            val structTypeFields = mutableListOf<CompilerType.PTypeField>()
            for (field in fields) {
                val keyOp = field.k.op
                // TODO: Check key type
                if (keyOp !is Rex.Op.Lit || !keyOp.value.isTextValue()) {
                    structIsClosed = false
                    continue
                }
                structTypeFields.add(CompilerType.PTypeField(keyOp.value.string, field.v.type))
            }
            val type = when (structIsClosed) {
                true -> CompilerType(PType.row(structTypeFields as Collection<PTypeField>))
                false -> CompilerType(PType.struct())
            }
            return rex(type, rexOpStruct(fields))
        }

        override fun visitRexOpMap(node: Rex.Op.Map, ctx: CompilerType?): Rex {
            _listener.report(PErrors.experimental("MAP type"))
            val typedEntries = node.entries.map {
                val k = visitRex(it.k, it.k.type)
                val v = visitRex(it.v, it.v.type)
                rexOpMapEntry(k, v)
            }
            val keyType = if (typedEntries.isNotEmpty()) {
                typedEntries.map { it.k.type }.reduce { acc, t ->
                    (getCommonSuperType(acc, t) ?: error("Incompatible MAP key types: $acc and $t")).toCType()
                }.toCType()
            } else {
                CompilerType(PType.string())
            }
            val valueType = if (typedEntries.isNotEmpty()) {
                typedEntries.map { it.v.type }.reduce { acc, t ->
                    (getCommonSuperType(acc, t) ?: PType.dynamic()).toCType()
                }
            } else {
                PType.dynamic()
            }

            // Dynamic Key type is not allowed. However during plan typing phase,
            // Key may be resolved as DYNAMIC for certain expr, defer to eval to error
            if (keyType.code() == PType.DYNAMIC) {
                val type = CompilerType(PType.dynamic())
                return rex(type, rexOpMap(typedEntries))
            }

            val entries = typedEntries.map { entry ->
                val k = if (entry.k.type != keyType) {
                    val cast = env.resolveCast(entry.k, keyType)
                    if (cast != null) rex(keyType, cast) else entry.k
                } else {
                    entry.k
                }
                val v = if (entry.v.type != valueType) {
                    val cast = env.resolveCast(entry.v, valueType.toCType())
                    if (cast != null) rex(valueType.toCType(), cast) else entry.v
                } else {
                    entry.v
                }
                rexOpMapEntry(k, v)
            }
            val type = CompilerType(PType.map(keyType, valueType))
            return rex(type, rexOpMap(entries))
        }

        override fun visitRexOpPivot(node: Rex.Op.Pivot, ctx: CompilerType?): Rex {
            val stack = typeEnv.locals.outer + listOf(typeEnv.locals)
            val rel = node.rel.type(stack)
            val scope = Scope(rel.type.schema, stack)
            val typeEnv = TypeEnv(env, scope)
            val typer = RexTyper(typeEnv, Strategy.LOCAL)
            val key = typer.visitRex(node.key, null)
            val value = typer.visitRex(node.value, null)
            val op = rexOpPivot(key, value, rel)
            return rex(CompilerType(PType.struct()), op)
        }

        override fun visitRexOpSubquery(node: Rex.Op.Subquery, ctx: CompilerType?): Rex {
            val rel = node.rel.type(typeEnv.locals.outer + listOf(typeEnv.locals))
            val newScope = Scope(schema = rel.type.schema, outer = typeEnv.locals.outer + listOf(typeEnv.locals))
            val typeEnv = TypeEnv(env, newScope)
            val constructor = node.constructor.type(typeEnv)
            val subquery = rexOpSubquery(constructor, rel, node.coercion)
            return when (node.coercion) {
                Rex.Op.Subquery.Coercion.SCALAR -> visitRexOpSubqueryScalar(subquery, constructor.type)
                Rex.Op.Subquery.Coercion.ROW -> visitRexOpSubqueryRow(subquery, constructor.type)
            }
        }

        /**
         * Calculate output type of a row-value subquery.
         */
        private fun visitRexOpSubqueryRow(subquery: Rex.Op.Subquery, cons: CompilerType): Rex {
            if (cons.code() != PType.ROW) {
                error("Subquery with non-SQL SELECT cannot be coerced to a row-value expression. Found constructor type: $cons")
            }
            // Do a simple cardinality check for the moment.
            // TODO we can only check cardinality if we know we are in a a comparison operator.
            // val n = coercion.columns.size
            // val m = cons.fields.size
            // if (n != m) {
            //     return rexErr("Cannot coercion subquery with $m attributes to a row-value-expression with $n attributes")
            // }
            // If we made it this far, then we can coerce this subquery to the desired complex value
            val type = CompilerType(PType.array())
            return rex(type, subquery)
        }

        /**
         * Calculate output type of a scalar subquery.
         */
        private fun visitRexOpSubqueryScalar(subquery: Rex.Op.Subquery, cons: CompilerType): Rex {
            if (cons.code() == PType.DYNAMIC || cons.code() == PType.VARIANT) {
                return Rex(PType.dynamic().toCType(), subquery)
            }
            if (cons.code() != PType.ROW) {
                error("Subquery with non-SQL SELECT cannot be coerced to a scalar. Found constructor type: $cons")
            }
            val n = cons.fields.size
            if (n != 1) {
                env.listener.report(PErrors.degreeViolationScalarSubquery(n))
            }
            // If we made it this far, then we can coerce this subquery to a scalar
            val type = cons.fields.firstOrNull()?.type ?: PType.dynamic().toCType()
            return Rex(type, subquery)
        }

        // TODO: Should we support the ROW type?
        override fun visitRexOpSelect(node: Rex.Op.Select, ctx: CompilerType?): Rex {
            val rel = node.rel.type(typeEnv.locals.outer + listOf(typeEnv.locals))
            val newScope = Scope(schema = rel.type.schema, outer = typeEnv.locals.outer + listOf(typeEnv.locals))
            val typeEnv = TypeEnv(env, newScope)
            val constructor = node.constructor.type(typeEnv)
            val type = when (rel.isOrdered()) {
                true -> PType.array(constructor.type)
                false -> PType.bag(constructor.type)
            }
            return Rex(CompilerType(type), Rex.Op.Select(constructor, rel))
        }

        override fun visitRexOpTupleUnion(node: Rex.Op.TupleUnion, ctx: CompilerType?): Rex {
            val args = node.args.map { visitRex(it, ctx) }
            if (args.any { isSelectStarOfJson(it) }) return errorRexAndReport(_listener, PErrors.featureNotSupported(JSON_SELECT_STAR))
            val result = Rex.Op.TupleUnion(args)

            // Replace Generated Tuple Union if Schema Present
            // This should occur before typing, however, we don't type on the AST or have an appropriate IR
            replaceGeneratedTupleUnion(result)?.let {
                return it
            }

            // Calculate Type
            val type = when (args.size) {
                0 -> CompilerType(PType.row(emptyList()))
                else -> {
                    val argTypes = args.map { it.type }
                    calculateTupleUnionOutputType(argTypes) ?: run {
                        val problem = PErrors.functionTypeMismatch(null, Identifier.regular("TUPLEUNION"), argTypes, emptyList())
                        return errorRexAndReport(_listener, problem)
                    }
                }
            }
            return Rex(type, result)
        }

        /**
         * This is a hack to replace the generated "TUPLEUNION" that is the result of a SELECT *. In my
         * opinion, this should actually occur prior to PlanTyper. That being said, we currently don't type on the AST,
         * and we don't have an appropriate IR to type on.
         *
         * @return null if the [node] is NOT a generated tuple union; return the replacement if the [node] is a tuple union
         * and there is sufficient schema to replace the tuple union
         */
        private fun replaceGeneratedTupleUnion(node: Rex.Op.TupleUnion): Rex? {
            val args = node.args.map { replaceGeneratedTupleUnionArg(it) }
            if (args.any { it == null }) {
                return null
            }
            // Infer Type
            val type = PType.row(args.flatMap { it!!.type.fields })
            val fields = args.flatMap { arg ->
                val op = arg!!.op
                when (op is Rex.Op.Struct) {
                    true -> op.fields
                    false -> {
                        arg.type.fields.map {
                            Rex.Op.Struct.Field(
                                rexString(it.name),
                                Rex(it.type, Rex.Op.Path.Key(arg, rexString(it.name)))
                            )
                        }
                    }
                }
            }
            // Create struct
            return Rex(type.toCType(), Rex.Op.Struct(fields))
        }

        /**
         * True for the argument a `SELECT x.*` item is normalized into, `CASE WHEN x IS STRUCT THEN x ELSE {'_1': x} END`
         * (see `NormalizeSelect`), when `x` is typed JSON. The JSON type RFC leaves `.*` on a value of type JSON open,
         * so it is FEATURE_NOT_SUPPORTED rather than PartiQL's `{'_1': x}` for a value that isn't a tuple. A value of
         * type JSON whose type is only known at runtime still gets `{'_1': x}`
         * (https://github.com/partiql/partiql-lang-kotlin/issues/2053).
         */
        private fun isSelectStarOfJson(node: Rex): Boolean {
            val case = node.op as? Rex.Op.Case ?: return false
            val condition = case.branches.singleOrNull()?.condition?.op as? Rex.Op.Call.Static ?: return false
            if (!condition.fn.signature.name.equals(FunctionUtils.OP_IS_STRUCT, ignoreCase = true)) return false
            // IS STRUCT takes DYNAMIC, so its argument is an implicit cast of `x`.
            val arg = condition.args.singleOrNull() ?: return false
            val operand = (arg.op as? Rex.Op.Cast.Resolved)?.arg ?: arg
            return operand.type.code() == PType.JSON
        }

        private fun replaceGeneratedTupleUnionArg(node: Rex): Rex? {
            if (node.op is Rex.Op.Struct && node.type.code() == PType.ROW) {
                return node
            }
            val case = node.op as? Rex.Op.Case ?: return null
            if (case.branches.size != 1) {
                return null
            }
            val firstBranch = case.branches.first()
            val firstBranchCondition = case.branches.first().condition.op
            if (firstBranchCondition !is Rex.Op.Call.Static) {
                return null
            }
            if (!firstBranchCondition.fn.signature.name.equals(FunctionUtils.OP_IS_STRUCT, ignoreCase = true)) {
                return null
            }
            val firstBranchResultType = firstBranch.rex.type
            if (firstBranchResultType.code() != PType.ROW) {
                return null
            }
            return Rex(firstBranchResultType, firstBranch.rex.op)
        }

        override fun visitRexOpErr(node: Rex.Op.Err, ctx: CompilerType?): PlanNode {
            val type = ctx ?: CompilerType(PType.dynamic())
            return rex(type, node)
        }

        // Helpers

        /**
         * Given a list of [args], this calculates the output type of `TUPLEUNION(args)`. NOTE: This does NOT handle union
         * types intentionally. This function expects that all arguments be flattened, and, if need be, that you invoke
         * this function multiple times based on the permutations of arguments.
         *
         * The signature of TUPLEUNION is: (LIST<STRUCT>) -> STRUCT.
         *
         * If any of the arguments are not a struct, we return null.
         *
         * Now, assuming all the other arguments are STRUCT, then we compute the output based on a number of factors:
         * - closed content
         * - ordering
         * - unique attributes
         *
         * If all arguments are closed content, then the output is closed content.
         * If all arguments are ordered, then the output is ordered.
         * If all arguments contain unique attributes AND all arguments are closed AND no fields clash, the output has
         *  unique attributes.
         */
        private fun calculateTupleUnionOutputType(args: List<CompilerType>): CompilerType? {
            val fields = mutableListOf<CompilerType.PTypeField>()
            var structIsOpen = false
            var containsDynamic = false
            var containsNonStruct = false
            args.forEach { arg ->
                if (arg.code() == PType.UNKNOWN) {
                    return@forEach
                }
                when (arg.code()) {
                    PType.ROW -> fields.addAll(arg.fields)
                    PType.STRUCT -> structIsOpen = true
                    PType.DYNAMIC, PType.VARIANT -> containsDynamic = true
                    PType.UNKNOWN -> structIsOpen = true
                    else -> containsNonStruct = true
                }
            }
            return when {
                containsNonStruct -> null
                containsDynamic -> CompilerType(PType.dynamic())
                structIsOpen -> CompilerType(PType.struct())
                else -> CompilerType(PType.row(fields as Collection<PTypeField>))
            }
        }

        // Helpers

        /**
         * Resolution and typing of aggregation function calls.
         *
         * I've chosen to place this in RexTyper because all arguments will be typed using the same locals.
         * There's no need to create new RexTyper instances for each argument. There is no reason to limit aggregations
         * to a single argument (covar, corr, pct, etc.) but in practice we typically only have single <value expression>.
         *
         * This method is _very_ similar to scalar function resolution, so it is temping to DRY these two out; but the
         * separation is cleaner as the typing of NULLS is subtly different.
         *
         * SQL-99 6.16 General Rules on <set function specification>
         *     Let TX be the single-column table that is the result of applying the <value expression>
         *     to each row of T and eliminating null values <--- all NULL values are eliminated as inputs
         */

        fun resolveAgg(node: Rel.Op.Aggregate.Call.Unresolved): TypedAggregateResolution {
            // Type the arguments
            val typedArgs = node.args.map { visitRex(it, null) }
            val shape = RoutineCallShape.from(node.identifier, typedArgs.size)
            val args = when {
                shape.aggregateArity != typedArgs.size ->
                    listOf(rex(CompilerType(PType.integer()), Rex.Op.Lit(Datum.integer(1))))
                else -> typedArgs
            }
            val argTypes = typedArgs.map { it.type }
            return when (val resolution = env.resolveAgg(node.identifier, shape, node.setq, args)) {
                is AggregateRoutineResolution.Success -> {
                    val returnType = resolution.call.agg.signature.signature.returns
                    TypedAggregateResolution.Success(resolution.call, CompilerType(returnType))
                }
                AggregateRoutineResolution.NotFound -> TypedAggregateResolution.Failure(
                    PErrors.functionNotFound(null, node.identifier, argTypes),
                )
                AggregateRoutineResolution.TypeMismatch -> TypedAggregateResolution.Failure(
                    PErrors.functionTypeMismatch(null, node.identifier, argTypes, null),
                )
                is AggregateRoutineResolution.Ambiguous -> TypedAggregateResolution.Failure(
                    PErrors.functionAmbiguous(null, node.identifier, resolution.candidates),
                )
            }
        }
    }

    // HELPERS

    private fun Rel.type(stack: List<Scope>, strategy: Strategy = Strategy.LOCAL): Rel =
        RelTyper(stack, strategy).visitRel(this, null)

    /**
     * This types the [Rex] given the input record ([input]) and [stack] of [Scope] (representing the outer scopes).
     */
    private fun Rex.type(
        input: List<Rel.Binding>,
        stack: List<Scope>,
        strategy: Strategy = Strategy.LOCAL,
        outerReferences: OuterReferenceTracker? = null,
    ) = RexTyper(TypeEnv(env, Scope(input, stack)), strategy, outerReferences).visitRex(this, this.type)

    /**
     * This types the [Rex] given a [Scope]. We use the [Scope.schema] as the input schema and the [Scope.outer]
     * as the outer scopes/
     */
    private fun Rex.type(typeEnv: TypeEnv, strategy: Strategy = Strategy.LOCAL) =
        RexTyper(typeEnv, strategy).visitRex(this, this.type)

    /**
     * I found decorating the tree with the binding names (for resolution) was easier than associating introduced
     * bindings with a node via an id->list<string> map. ONLY because right now I don't think we have a good way
     * of managing ids when trees are rewritten.
     *
     * We need a good answer for these questions before going for it:
     * - If you copy, should the id should come along for the ride?
     * - If someone writes their own pass and forgets to copy the id, then resolution could break.
     *
     * We may be able to eliminate this issue by keeping everything internal and running the typing pass first.
     * This is simple enough for now.
     */
    private fun Rel.Type.copyWithSchema(types: List<CompilerType>): Rel.Type {
        assert(types.size == schema.size) { "Illegal copy, types size does not matching bindings list size" }
        return this.copy(schema = schema.mapIndexed { i, binding -> binding.copy(type = types[i]) })
    }

    private fun Rel.isOrdered(): Boolean = type.props.contains(Rel.Prop.ORDERED)

    private fun getElementTypeForFromSource(fromSourceType: CompilerType): CompilerType = when (fromSourceType.code()) {
        PType.DYNAMIC -> CompilerType(PType.dynamic())
        PType.BAG, PType.ARRAY -> fromSourceType.typeParameter
        // Each element of an SQL/JSON array is a value of type JSON, and a JSON value that isn't an array is its own
        // single row, so both are JSON (JSON type RFC, "FROM: iterating an SQL/JSON array").
        PType.JSON -> fromSourceType
        // TODO: Should we emit a warning?
        else -> fromSourceType
    }

    private fun excludeBindings(input: List<Rel.Binding>, item: Rel.Op.Exclude.Path): List<Rel.Binding> {
        val output = input.map {
            when (val root = item.root) {
                is Rex.Op.Var.Unresolved -> {
                    when (root.identifier.hasQualifier()) {
                        true -> {
                            if (root.identifier.first().matches(it.name)) {
                                // recompute the StaticType of this binding after apply the exclusions
                                val type = it.type.exclude(item.steps, false)
                                it.copy(type = type)
                            } else {
                                it
                            }
                        }
                        else -> {
                            if (root.identifier.matches(it.name)) {
                                // recompute the PType of this binding after applying the exclusions
                                val type = it.type.exclude(item.steps, lastStepOptional = false)
                                it.copy(type = type)
                            } else {
                                it
                            }
                        }
                    }
                }
                is Rex.Op.Var.Local, is Rex.Op.Var.Global -> it
                else -> it
            }
        }
        return output
    }
}
