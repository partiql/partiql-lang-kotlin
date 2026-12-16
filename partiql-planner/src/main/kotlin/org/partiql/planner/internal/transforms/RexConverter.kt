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
import org.partiql.ast.DataType
import org.partiql.ast.DatetimeField
import org.partiql.ast.IntervalQualifier
import org.partiql.ast.Literal
import org.partiql.ast.QueryBody
import org.partiql.ast.SelectList
import org.partiql.ast.SelectStar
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
import org.partiql.ast.expr.ExprError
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
import org.partiql.ast.expr.JsonBehavior
import org.partiql.ast.expr.JsonPassing
import org.partiql.ast.expr.JsonQuotes
import org.partiql.ast.expr.JsonWrapper
import org.partiql.ast.expr.PathStep
import org.partiql.ast.expr.SessionAttribute
import org.partiql.ast.expr.TrimSpec
import org.partiql.ast.expr.TruthValue
import org.partiql.planner.internal.Env
import org.partiql.planner.internal.PErrors
import org.partiql.planner.internal.ScalarRoutineResolution
import org.partiql.planner.internal.ir.Rel
import org.partiql.planner.internal.ir.Rex
import org.partiql.planner.internal.ir.builder.plan
import org.partiql.planner.internal.ir.rel
import org.partiql.planner.internal.ir.relBinding
import org.partiql.planner.internal.ir.relOpJoin
import org.partiql.planner.internal.ir.relOpScan
import org.partiql.planner.internal.ir.relOpUnpivot
import org.partiql.planner.internal.ir.relType
import org.partiql.planner.internal.ir.rex
import org.partiql.planner.internal.ir.rexOpCallUnresolved
import org.partiql.planner.internal.ir.rexOpCastUnresolved
import org.partiql.planner.internal.ir.rexOpCoalesce
import org.partiql.planner.internal.ir.rexOpCollection
import org.partiql.planner.internal.ir.rexOpErr
import org.partiql.planner.internal.ir.rexOpLit
import org.partiql.planner.internal.ir.rexOpMap
import org.partiql.planner.internal.ir.rexOpMapEntry
import org.partiql.planner.internal.ir.rexOpNullif
import org.partiql.planner.internal.ir.rexOpPathIndex
import org.partiql.planner.internal.ir.rexOpPathKey
import org.partiql.planner.internal.ir.rexOpPathSymbol
import org.partiql.planner.internal.ir.rexOpSelect
import org.partiql.planner.internal.ir.rexOpStruct
import org.partiql.planner.internal.ir.rexOpStructField
import org.partiql.planner.internal.ir.rexOpSubquery
import org.partiql.planner.internal.ir.rexOpTupleUnion
import org.partiql.planner.internal.ir.rexOpVarLocal
import org.partiql.planner.internal.ir.rexOpVarUnresolved
import org.partiql.planner.internal.typer.CompilerType
import org.partiql.planner.internal.typer.PlanTyper.Companion.toCType
import org.partiql.planner.internal.util.DateTimeUtils
import org.partiql.planner.internal.util.FunctionUtils
import org.partiql.planner.internal.util.IntervalUtils
import org.partiql.spi.catalog.Identifier
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.errors.Severity
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import java.math.BigDecimal
import java.math.BigInteger
import org.partiql.ast.SetQuantifier as AstSetQuantifier

/**
 * Converts an AST expression node to a Plan Rex node; ignoring any typing.
 */
internal object RexConverter {

    private const val INTERVAL_DEFAULT_PRECISON = 2
    private const val INTERVAL_DEFAULT_FRACTIONAL_PRECISION = 6

    private const val UNSPECIFIED_LENGTH = "UNSPECIFIED_LENGTH"
    private const val UNSPECIFIED_PRECISION = "UNSPECIFIED_PRECISION"
    private const val UNSPECIFIED_SCALE = "UNSPECIFIED_SCALE"
    private const val UNSPECIFIED_FRACTIONAL_PRECISION = "UNSPECIFIED_FRACTIONAL_PRECISION"

    private fun PType.setUnspecifiedLengthMeta() {
        this.metas[UNSPECIFIED_LENGTH] = true
    }

    internal fun PType.setUnspecifiedPrecisionMeta() {
        this.metas[UNSPECIFIED_PRECISION] = true
    }

    private fun PType.setUnspecifiedScaleMeta() {
        this.metas[UNSPECIFIED_SCALE] = true
    }

    internal fun PType.setUnspecifiedFractionalPrecisionMeta() {
        this.metas[UNSPECIFIED_FRACTIONAL_PRECISION] = true
    }

    internal fun apply(expr: Expr, context: Env): Rex = ToRex.visitExprCoerce(expr, context)

    internal fun applyRel(expr: Expr, context: Env): Rex = expr.accept(ToRex, context)

    private object ToRex : AstVisitor<Rex, Env>() {

        private val COLL_AGG_NAMES = setOf(
            "coll_any",
            "coll_avg",
            "coll_count",
            "coll_every",
            "coll_max",
            "coll_min",
            "coll_some",
            "coll_sum",
        )

        override fun defaultReturn(node: AstNode, context: Env): Rex =
            throw IllegalArgumentException("unsupported rex $node")

        override fun visitExprError(node: ExprError, ctx: Env): Rex {
            // Emit error for downstream
            val cause = IllegalStateException("ExprError node encountered: ${node.text}")
            val error = PErrors.internalError(cause)
            ctx.listener.report(error)

            val type = CompilerType(PType.dynamic())
            return rex(type, rexOpErr(error))
        }

        override fun visitExprRowValue(node: ExprRowValue, ctx: Env): Rex {
            val values = node.values.map { visitExprCoerce(it, ctx) }
            val op = rexOpCollection(values)
            return rex(LIST, op) // TODO: We only do this for legacy reasons. This should return a rexOpRow!
        }

        override fun visitExprLit(node: ExprLit, context: Env): Rex {
            val datum = node.lit.toDatum()
            val type = datum.type
            val cType = CompilerType(
                _delegate = type,
                isNullValue = node.lit.code() == Literal.NULL,
                isMissingValue = node.lit.code() == Literal.MISSING
            )
            val op = rexOpLit(datum)
            return rex(cType, op)
        }

        private fun Literal.toDatum(): Datum {
            val lit = this
            return when (lit.code()) {
                Literal.NULL -> Datum.nullValue()
                Literal.MISSING -> Datum.missing()
                Literal.STRING -> Datum.string(lit.stringValue())
                Literal.BOOL -> Datum.bool(lit.booleanValue())
                Literal.EXACT_NUM -> {
                    // An exact literal keeps every digit, also past DECIMAL's default precision of 38: SQL:2023 §5.3
                    // Syntax Rule 29 requires an exact numeric literal to be represented exactly.
                    // java.math.BigDecimal may report a scale above its precision (0.001 -> (1, 3)) or a negative
                    // scale (1E+3 -> (1, -3)), so derive the smallest well-formed DECIMAL(precision, scale).
                    val dec = lit.bigDecimalValue()
                    val scale = maxOf(dec.scale(), 0)
                    val precision = maxOf(maxOf(dec.precision() - dec.scale(), 0) + scale, 1)
                    Datum.decimal(dec, precision, scale)
                }
                Literal.INT_NUM -> {
                    val n = lit.numberValue()
                    // 1st, try parse as int
                    try {
                        val v = n.toInt(10)
                        return Datum.integer(v)
                    } catch (ex: NumberFormatException) {
                        // ignore
                    }

                    // 2nd, try parse as long
                    try {
                        val v = n.toLong(10)
                        return Datum.bigint(v)
                    } catch (ex: NumberFormatException) {
                        // ignore
                    }

                    // 3rd, try parse as BigInteger
                    try {
                        val v = BigInteger(n)
                        val vDecimal = BigDecimal(v)
                        return Datum.decimal(vDecimal, vDecimal.precision(), 0)
                    } catch (ex: NumberFormatException) {
                        throw ex
                    }
                }
                Literal.APPROX_NUM -> {
                    return Datum.doublePrecision(lit.numberValue().toDouble())
                }
                Literal.TYPED_STRING -> {
                    val type = this.dataType()
                    val typedString = this.stringValue()
                    when (type.code()) {
                        DataType.DATE -> {
                            val date = DateTimeUtils.parseDate(typedString)
                            return Datum.date(date)
                        }
                        DataType.TIME, DataType.TIME_WITHOUT_TIME_ZONE -> {
                            val time = DateTimeUtils.parseTime(typedString)
                            val precision = type.precision ?: 6
                            return Datum.time(time, precision)
                        }
                        DataType.TIME_WITH_TIME_ZONE -> {
                            val time = DateTimeUtils.parseTimez(typedString)
                            val precision = type.precision ?: 6
                            return Datum.timez(time, precision)
                        }
                        DataType.TIMESTAMP, DataType.TIMESTAMP_WITHOUT_TIME_ZONE -> {
                            val timestamp = DateTimeUtils.parseTimestamp(typedString)
                            val precision = type.precision ?: 6
                            return Datum.timestamp(timestamp, precision)
                        }
                        DataType.TIMESTAMP_WITH_TIME_ZONE -> {
                            val timestamp = DateTimeUtils.parseTimestampz(typedString)
                            val precision = type.precision ?: 6
                            return Datum.timestampz(timestamp, precision)
                        }
                        DataType.INTERVAL -> {
                            val qualifier = type.intervalQualifier ?: error("This interval should have a qualifier.")
                            return IntervalUtils.parseInterval(typedString, qualifier)
                        }
                        else -> error("Unsupported typed literal string: $this")
                    }
                }
                else -> error("Unsupported literal: $this")
            }
        }

        override fun visitExprVariant(node: ExprVariant, ctx: Env): Rex {
            if (node.encoding != "ion") {
                throw IllegalArgumentException("unsupported encoding ${node.encoding}")
            }
            val datum = Datum.ion(node.value)
            val type = CompilerType(datum.type)
            return rex(type, rexOpLit(datum))
        }

        /**
         * !! IMPORTANT !!
         *
         * This is the top-level visit for handling subquery coercion. The default behavior is to coerce to a scalar.
         * In some situations, ie comparison to complex types we may make assertions on the desired type.
         *
         * It is recommended that every method (except for the exceptional cases) recurse the tree from visitExprCoerce.
         *
         *  - RHS of comparison when LHS is an array or collection expression; and visa-versa
         *  - It is the collection expression of a FROM clause or JOIN
         *  - It is the RHS of an IN predicate
         *  - It is an argument of an OUTER set operator.
         *
         * @param node
         * @param ctx
         * @return
         */
        fun visitExprCoerce(
            node: Expr,
            ctx: Env,
            coercion: Rex.Op.Subquery.Coercion = Rex.Op.Subquery.Coercion.SCALAR,
        ): Rex {
            val rex = node.accept(this, ctx)
            return when (isSqlSelect(node)) {
                true -> {
                    val select = rex.op as Rex.Op.Select
                    rex(
                        CompilerType(PType.dynamic()),
                        rexOpSubquery(
                            constructor = select.constructor,
                            rel = select.rel,
                            coercion = coercion
                        )
                    )
                }
                false -> rex
            }
        }

        override fun visitExprVarRef(node: ExprVarRef, context: Env): Rex {
            val type = (ANY)
            val identifier = AstToPlan.convert(node.identifier)
            val isQualified = when (node.isQualified) {
                false -> Rex.Op.Var.Scope.DEFAULT
                true -> Rex.Op.Var.Scope.LOCAL
            }
            val op = rexOpVarUnresolved(identifier, isQualified)
            return rex(type, op)
        }

        private fun resolveUnaryOp(symbol: String, rhs: Expr, context: Env): Rex {
            val type = (ANY)
            // Args
            val arg = visitExprCoerce(rhs, context)
            val args = listOf(arg)
            // Fn
            val name = FunctionUtils.getUnaryOp(symbol) ?: error("unsupported unary op $symbol")
            val id = Identifier.delimited(name)
            val op = rexOpCallUnresolved(id, args)
            return rex(type, op)
        }

        private fun resolveBinaryOp(lhs: Expr, symbol: String, rhs: Expr, context: Env): Rex {
            val type = (ANY)
            val args = when (symbol) {
                "<", ">",
                "<=", ">=",
                "=", "<>", "!=",
                -> {
                    when {
                        // Example: [1, 2] < (SELECT a, b FROM t)
                        isLiteralArray(lhs) && isSqlSelect(rhs) -> {
                            val l = visitExprCoerce(lhs, context)
                            val r = visitExprCoerce(rhs, context, Rex.Op.Subquery.Coercion.ROW)
                            listOf(l, r)
                        }
                        // Example: (SELECT a, b FROM t) < [1, 2]
                        isSqlSelect(lhs) && isLiteralArray(rhs) -> {
                            val l = visitExprCoerce(lhs, context, Rex.Op.Subquery.Coercion.ROW)
                            val r = visitExprCoerce(rhs, context)
                            listOf(l, r)
                        }
                        // Example: 1 < 2
                        else -> {
                            val l = visitExprCoerce(lhs, context)
                            val r = visitExprCoerce(rhs, context)
                            listOf(l, r)
                        }
                    }
                }
                // Example: 1 + 2
                else -> {
                    val l = visitExprCoerce(lhs, context)
                    val r = visitExprCoerce(rhs, context)
                    listOf(l, r)
                }
            }
            // Wrap if a NOT, if necessary
            return when (symbol) {
                "<>", "!=" -> {
                    val op = negate(call(FunctionUtils.OP_EQ, *args.toTypedArray()))
                    rex(type, op)
                }
                else -> {
                    val name = FunctionUtils.getBinaryOp(symbol) ?: error("unsupported binary op $symbol")
                    val id = Identifier.delimited(name)
                    val op = rexOpCallUnresolved(id, args)
                    rex(type, op)
                }
            }
        }

        override fun visitExprOperator(node: ExprOperator, ctx: Env): Rex {
            val lhs = node.lhs
            return if (lhs != null) {
                resolveBinaryOp(lhs, node.symbol, node.rhs, ctx)
            } else {
                resolveUnaryOp(node.symbol, node.rhs, ctx)
            }
        }

        override fun visitExprBoolTest(node: ExprBoolTest, ctx: Env): Rex {
            val value = visitExprCoerce(node.value, ctx)
            var call = when (node.truthValue.code()) {
                TruthValue.TRUE -> call(FunctionUtils.OP_IS_TRUE, value)
                TruthValue.FALSE -> call(FunctionUtils.OP_IS_FALSE, value)
                TruthValue.UNKNOWN -> call(FunctionUtils.OP_IS_UNKNOWN, value)
                else -> error("Unexpected TruthValue: ${node.truthValue}")
            }
            // See SQL99 6.30 pg 216 Rule 2 for equivalence
            // > IF NOT is specified in a <boolean test>, then let BP be the contained <boolean primary> and let
            // > TV be the contained <truth value>. The <boolean test> is equivalent to:
            // >   ( NOT ( BP IS TV ) )
            if (node.isNot) {
                call = negate(call)
            }
            return rex(BOOL, call)
        }

        override fun visitExprNot(node: ExprNot, ctx: Env): Rex {
            val type = (ANY)
            // Args
            val arg = visitExprCoerce(node.value, ctx)
            val args = listOf(arg)
            // Fn
            val id = Identifier.delimited(FunctionUtils.OP_NOT)
            val op = rexOpCallUnresolved(id, args)
            return rex(type, op)
        }

        override fun visitExprAnd(node: ExprAnd, ctx: Env): Rex {
            val type = (ANY)
            val l = visitExprCoerce(node.lhs, ctx)
            val r = visitExprCoerce(node.rhs, ctx)
            val args = listOf(l, r)

            // Wrap if a NOT, if necessary
            val id = Identifier.delimited(FunctionUtils.OP_AND)
            val op = rexOpCallUnresolved(id, args)
            return rex(type, op)
        }

        override fun visitExprOr(node: ExprOr, ctx: Env): Rex {
            val type = (ANY)
            val l = visitExprCoerce(node.lhs, ctx)
            val r = visitExprCoerce(node.rhs, ctx)
            val args = listOf(l, r)

            // Wrap if a NOT, if necessary
            val id = Identifier.delimited(FunctionUtils.OP_OR)
            val op = rexOpCallUnresolved(id, args)
            return rex(type, op)
        }

        private fun isLiteralArray(node: Expr): Boolean = node is ExprArray

        private fun isSqlSelect(node: Expr): Boolean {
            return if (node is ExprQuerySet) {
                val body = node.body
                body is QueryBody.SFW && (body.select is SelectList || body.select is SelectStar)
            } else {
                false
            }
        }

        override fun visitExprPath(node: ExprPath, context: Env): Rex {
            // Args
            // If the path contains wildcard steps ([*] or .*), don't apply scalar subquery coercion
            // to the root — we need the collection to remain iterable.
            val hasWildcardStep = node.steps.any { it is PathStep.AllElements || it is PathStep.AllFields }
            val root = if (hasWildcardStep) {
                node.root.accept(this, context)
            } else {
                visitExprCoerce(node.root, context)
            }

            // Attempt to create qualified identifier
            val (newRoot, newSteps) = when (val op = root.op) {
                is Rex.Op.Var.Unresolved -> {
                    // convert consecutive symbol path steps to the root identifier
                    var i = 0
                    val parts = mutableListOf<Identifier.Simple>()
                    parts.addAll(op.identifier.getParts())
                    for (step in node.steps) {
                        if (step !is PathStep.Field) {
                            break
                        }
                        parts.add(AstToPlan.part(step.field))
                        i += 1
                    }
                    val newRoot = rex(ANY, rexOpVarUnresolved(Identifier.of(parts), op.scope))
                    val newSteps = node.steps.subList(i, node.steps.size)
                    newRoot to newSteps
                }
                else -> root to node.steps
            }

            if (newSteps.isEmpty()) {
                return newRoot
            }

            val fromList = mutableListOf<Rel>()

            var varRefIndex = 0 // tracking var ref index

            val pathNavi = newSteps.fold(newRoot) { current, step ->
                val path = when (step) {
                    is PathStep.Element -> {
                        val key = visitExprCoerce(step.element, context)
                        val op = when (val astKey = step.element) {
                            is ExprLit -> when (astKey.lit.code()) {
                                Literal.STRING -> rexOpPathKey(current, key)
                                else -> rexOpPathIndex(current, key)
                            }
                            is ExprCast -> when (astKey.asType.code() == DataType.STRING) {
                                true -> rexOpPathKey(current, key)
                                false -> rexOpPathIndex(current, key)
                            }

                            else -> rexOpPathIndex(current, key)
                        }
                        op
                    }
                    is PathStep.Field -> {
                        when (step.field.isRegular) {
                            true -> {
                                // case-insensitive path step becomes a symbol lookup
                                rexOpPathSymbol(current, step.field.text)
                            }
                            false -> {
                                // case-sensitive path step becomes a key lookup
                                rexOpPathKey(current, rexString(step.field.text))
                            }
                        }
                    }

                    // Unpivot and Wildcard steps trigger the rewrite
                    // According to spec Section 4.3
                    // ew1p1...wnpn
                    // rewrite to:
                    //  SELECT VALUE v_n.p_n
                    //  FROM
                    //       u_1 e as v_1
                    //       u_2 @v_1.p_1 as v_2
                    //       ...
                    //       u_n @v_(n-1).p_(n-1) as v_n
                    //  The From clause needs to be rewritten to
                    //                     Join <------------------- schema: [(k_1), v_1, (k_2), v_2, ..., (k_(n-1)) v_(n-1)]
                    //                  /       \
                    //               ...     un @v_(n-1).p_(n-1) <-- stack: [global, typeEnv: [outer: [global], schema: [(k_1), v_1, (k_2), v_2, ..., (k_(n-1)) v_(n-1)]]]
                    //                Join  <----------------------- schema: [(k_1), v_1, (k_2), v_2, (k_3), v_3]
                    //              /    \
                    //                   u_2 @v_1.p_1 as v2 <------- stack: [global, typeEnv: [outer: [global], schema: [(k_1), v_1, (k_2), v_2]]]
                    //          JOIN   <---------------------------- schema: [(k_1), v_1, (k_2), v_2]
                    //          /          \
                    //   u_1 e as v_1 < ----\----------------------- stack: [global]
                    //                    u_2 @v_1.p_1 as v2 <------ stack: [global, typeEnv: [outer: [global], schema: [(k_1), v_1]]]
                    //   while doing the traversal, instead of passing the stack,
                    //   each join will produce its own schema and pass the schema as a type Env.
                    // The (k_i) indicate the possible key binding produced by unpivot.
                    // We calculate the var ref on the fly.
                    is PathStep.AllFields -> {
                        // Unpivot produces two binding, in this context we want the value,
                        // which always going to be the second binding
                        val op = rexOpVarLocal(1, varRefIndex + 1)
                        varRefIndex += 2
                        val index = fromList.size
                        fromList.add(relFromUnpivot(current, index))
                        op
                    }
                    is PathStep.AllElements -> {
                        // Scan produce only one binding
                        val op = rexOpVarLocal(1, varRefIndex)
                        varRefIndex += 1
                        val index = fromList.size
                        fromList.add(relFromDefault(current, index))
                        op
                    }
                    else -> error("Unexpected PathStep type: $step")
                }
                rex(ANY, path)
            }

            if (fromList.size == 0) return pathNavi
            val fromNode = fromList.reduce { acc, scan ->
                val schema = acc.type.schema + scan.type.schema
                val props = emptySet<Rel.Prop>()
                val type = relType(schema, props)
                rel(type, relOpJoin(acc, scan, rex(BOOL, rexOpLit(Datum.bool(true))), Rel.Op.Join.Type.INNER))
            }

            // compute the ref used by select construct
            // always going to be the last binding
            val selectRef = fromNode.type.schema.size - 1

            val constructor = when (val op = pathNavi.op) {
                is Rex.Op.Path.Index -> rex(pathNavi.type, rexOpPathIndex(rex(op.root.type, rexOpVarLocal(0, selectRef)), op.key))
                is Rex.Op.Path.Key -> rex(pathNavi.type, rexOpPathKey(rex(op.root.type, rexOpVarLocal(0, selectRef)), op.key))
                is Rex.Op.Path.Symbol -> rex(pathNavi.type, rexOpPathSymbol(rex(op.root.type, rexOpVarLocal(0, selectRef)), op.key))
                is Rex.Op.Var.Local -> rex(pathNavi.type, rexOpVarLocal(0, selectRef))
                else -> throw IllegalStateException()
            }
            val op = rexOpSelect(constructor, fromNode)
            return rex(ANY, op)
        }

        override fun visitExprValues(node: ExprValues, ctx: Env): Rex {
            val rows = node.rows.map { visitExprCoerce(it, ctx) }
            return rex(BAG, rexOpCollection(rows))
        }

        /**
         * Construct Rel(Scan([path])).
         *
         * The constructed rel would produce one binding: _v$[index]
         */
        private fun relFromDefault(path: Rex, index: Int): Rel {
            val schema = listOf(
                relBinding(
                    name = "_v$index", // fresh variable
                    type = path.type,
                    qualifier = null
                )
            )
            val props = emptySet<Rel.Prop>()
            val relType = relType(schema, props)
            return rel(relType, relOpScan(path, isPathWildcard = true))
        }

        /**
         * Construct Rel(Unpivot([path])).
         *
         * The constructed rel would produce two bindings: _k$[index] and _v$[index]
         */
        private fun relFromUnpivot(path: Rex, index: Int): Rel {
            val schema = listOf(
                relBinding(
                    name = "_k$index", // fresh variable
                    type = STRING,
                    qualifier = null
                ),
                relBinding(
                    name = "_v$index", // fresh variable
                    type = path.type,
                    qualifier = null
                )
            )
            val props = emptySet<Rel.Prop>()
            val relType = relType(schema, props)
            return rel(relType, relOpUnpivot(path, isPathWildcard = true))
        }

        private fun rexString(str: String) = rex(STRING, rexOpLit(Datum.string(str)))

        override fun visitExprCall(node: ExprCall, context: Env): Rex {
            val type = (ANY)
            // Fn
            val id = AstToPlan.convert(node.function)
            if (!id.hasQualifier() && id.matches("TUPLEUNION")) {
                return visitExprCallTupleUnion(node, context)
            }
            if (id.getIdentifier().matches("EXISTS")) {
                return visitExprCallExists(node, context)
            }
            // Args
            // SIZE() function should receive collections, not scalars - don't apply scalar coercion
            val args = if (id.getIdentifier().matches("SIZE")) {
                node.args.map { arg -> arg.accept(this, context) }
            } else {
                node.args.map { visitExprCoerce(it, context) }
            }

            // Check if function is actually coll_<agg>
            if (isCollAgg(node)) {
                return callToCollAgg(id, node.setq, args)
            }

            if (node.setq != null) {
                error("Currently, only COLL_<AGG> may use set quantifiers.")
            }
            val op = rexOpCallUnresolved(id, args)
            return rex(type, op)
        }

        /**
         * @return whether call is `COLL_<AGG>`.
         */
        private fun isCollAgg(node: ExprCall): Boolean {
            val fn = node.function
            val id = if (!fn.hasQualifier()) {
                // is not a qualified identifier chain
                node.function.identifier
            } else {
                return false
            }
            return COLL_AGG_NAMES.contains(id.text.lowercase())
        }

        /**
         * Converts COLL_<AGG> to the relevant function calls. For example:
         * - `COLL_SUM(x)` becomes `coll_sum_all(x)`
         * - `COLL_SUM(ALL x)` becomes `coll_sum_all(x)`
         * - `COLL_SUM(DISTINCT x)` becomes `coll_sum_distinct(x)`
         *
         * It is assumed that the [id] has already been vetted by [isCollAgg].
         */
        private fun callToCollAgg(id: Identifier, setQuantifier: AstSetQuantifier?, args: List<Rex>): Rex {
            if (id.hasQualifier()) {
                error("Qualified function calls are not currently supported.")
            }
            if (args.size != 1) {
                error("Aggregate calls currently only support single arguments. Received ${args.size} arguments.")
            }
            val postfix = when (setQuantifier?.code()) {
                AstSetQuantifier.DISTINCT -> "_distinct"
                AstSetQuantifier.ALL -> "_all"
                null -> "_all"
                else -> error("Unexpected SetQuantifier type: $setQuantifier")
            }
            val newId = Identifier.regular(FunctionUtils.hide(id.getIdentifier().getText() + postfix))
            val op = Rex.Op.Call.Unresolved(newId, listOf(args[0]))
            return Rex(ANY, op)
        }

        private fun visitExprCallTupleUnion(node: ExprCall, context: Env): Rex {
            val type = (STRUCT)
            val args = node.args.map { visitExprCoerce(it, context) }.toMutableList()
            val op = rexOpTupleUnion(args)
            return rex(type, op)
        }

        /**
         * Assume that the node's identifier refers to EXISTS.
         * TODO: This could be better suited as a dedicated node in the future.
         */
        private fun visitExprCallExists(node: ExprCall, context: Env): Rex {
            val type = (BOOL)
            if (node.args.size != 1) {
                error("EXISTS requires a single argument.")
            }
            val arg = visitExpr(node.args[0], context)
            val op = rexOpCallUnresolved(AstToPlan.convert(node.function), listOf(arg))
            return rex(type, op)
        }

        override fun visitExprCase(node: ExprCase, context: Env) = plan {
            val type = (ANY)
            val rex = when (node.expr) {
                null -> null
                else -> visitExprCoerce(node.expr!!, context) // match `rex
            }

            // Converts AST CASE (x) WHEN y THEN z --> Plan CASE WHEN x = y THEN z
            val id = Identifier.delimited(FunctionUtils.OP_EQ)
            val createBranch: (Rex, Rex) -> Rex.Op.Case.Branch = { condition: Rex, result: Rex ->
                val updatedCondition = when (rex) {
                    null -> condition
                    else -> rex(type, rexOpCallUnresolved(id, listOf(rex, condition)))
                }
                rexOpCaseBranch(updatedCondition, result)
            }

            val branches = node.branches.map {
                val branchCondition = visitExprCoerce(it.condition, context)
                val branchRex = visitExprCoerce(it.expr, context)
                createBranch(branchCondition, branchRex)
            }.toMutableList()

            val defaultRex = when (val default = node.defaultExpr) {
                null -> rex(type = ANY, op = rexOpLit(value = Datum.nullValue()))
                else -> visitExprCoerce(default, context)
            }
            val op = rexOpCase(branches = branches, default = defaultRex)
            rex(type, op)
        }

        override fun visitExprArray(node: ExprArray, ctx: Env): Rex {
            val values = node.values.map { visitExprCoerce(it, ctx) }
            val op = rexOpCollection(values)
            return rex(LIST, op)
        }

        override fun visitExprBag(node: ExprBag, ctx: Env): Rex {
            val values = node.values.map { visitExprCoerce(it, ctx) }
            val op = rexOpCollection(values)
            return rex(BAG, op)
        }

        override fun visitExprStruct(node: ExprStruct, context: Env): Rex {
            val type = (STRUCT)
            val fields = node.fields.map {
                val k = visitExprCoerce(it.name, context)
                val v = visitExprCoerce(it.value, context)
                rexOpStructField(k, v)
            }
            val op = rexOpStruct(fields)
            return rex(type, op)
        }

        override fun visitExprMap(node: ExprMap, context: Env): Rex {
            val entries = node.entries.map {
                val k = visitExprCoerce(it.key, context)
                val v = visitExprCoerce(it.value, context)
                rexOpMapEntry(k, v)
            }
            val type = CompilerType(PType.dynamic())
            val op = rexOpMap(entries)
            return rex(type, op)
        }

        // SPECIAL FORMS

        /**
         * <arg0> NOT? LIKE <arg1> ( ESCAPE <arg2>)?
         */
        override fun visitExprLike(node: ExprLike, ctx: Env): Rex {
            val type = BOOL
            // Args
            val arg0 = visitExprCoerce(node.value, ctx)
            val arg1 = visitExprCoerce(node.pattern, ctx)
            val arg2 = node.escape?.let { visitExprCoerce(it, ctx) }
            // Call Variants
            var call = when (arg2) {
                null -> call(FunctionUtils.OP_LIKE, arg0, arg1)
                else -> call(FunctionUtils.OP_LIKE_ESCAPE, arg0, arg1, arg2)
            }
            // NOT?
            if (node.isNot) {
                call = negate(call)
            }
            return rex(type, call)
        }

        /**
         * <arg0> NOT? BETWEEN <arg1> AND <arg2>
         */
        override fun visitExprBetween(node: ExprBetween, ctx: Env): Rex = plan {
            val type = BOOL
            // Args
            val arg0 = visitExprCoerce(node.value, ctx)
            val arg1 = visitExprCoerce(node.from, ctx)
            val arg2 = visitExprCoerce(node.to, ctx)
            // Call
            var call = call(FunctionUtils.OP_BETWEEN, arg0, arg1, arg2)
            // NOT?
            if (node.isNot) {
                call = negate(call)
            }
            rex(type, call)
        }

        /**
         * <arg0> NOT? IN <arg1>
         *
         * SQL Spec 1999 section 8.4
         * RVC IN IPV is equivalent to RVC = ANY IPV -> Quantified Comparison Predicate
         * Which means:
         * Let the expression be T in C, where C is [a1, ..., an]
         * T in C is true iff T = a_x is true for any a_x in [a1, ...., an]
         * T in C is false iff T = a_x is false for every a_x in [a1, ....., an ] or cardinality of the collection is 0.
         * Otherwise, T in C is unknown.
         *
         */
        override fun visitExprInCollection(node: ExprInCollection, ctx: Env): Rex {
            val type = BOOL
            // Args
            val arg0 = visitExprCoerce(node.lhs, ctx)
            val arg1 = node.rhs.accept(this, ctx) // !! don't insert scalar subquery coercions

            // Use SQL-aware IN function when RHS is a SQL SELECT (SelectList/SelectStar),
            // because NormalizeSelect wraps each row as a struct. The sql_in_collection
            // function extracts field values from the struct before comparison.
            val fnName = if (isSqlSelect(node.rhs)) {
                FunctionUtils.OP_SQL_IN_COLLECTION
            } else {
                FunctionUtils.OP_IN_COLLECTION
            }

            // Call
            var call = call(fnName, arg0, arg1)
            // NOT?
            if (node.isNot) {
                call = negate(call)
            }
            return rex(type, call)
        }

        /**
         * <value> IS NOT? NULL
         */
        override fun visitExprNullPredicate(node: ExprNullPredicate, ctx: Env): Rex {
            val value = visitExprCoerce(node.value, ctx)
            var call = call(FunctionUtils.OP_IS_NULL, value)
            if (node.isNot) {
                call = negate(call)
            }
            return rex(BOOL, call)
        }

        /**
         * <value> IS NOT? MISSING
         */
        override fun visitExprMissingPredicate(node: ExprMissingPredicate, ctx: Env): Rex {
            val value = visitExprCoerce(node.value, ctx)
            var call = call(FunctionUtils.OP_IS_MISSING, value)
            if (node.isNot) {
                call = negate(call)
            }
            return rex(BOOL, call)
        }

        /**
         * <arg0> IS <NOT>? <type>
         */
        override fun visitExprIsType(node: ExprIsType, ctx: Env): Rex {
            val type = BOOL
            // arg
            val arg0 = visitExprCoerce(node.value, ctx)
            val targetType = node.type
            var call = when (targetType.code()) {
                // <character string types>
                // TODO CHAR_VARYING, CHARACTER_LARGE_OBJECT, CHAR_LARGE_OBJECT
                DataType.CHARACTER, DataType.CHAR -> call(FunctionUtils.OP_IS_CHAR, targetType.length.toRex(), arg0)
                DataType.CHARACTER_VARYING, DataType.VARCHAR -> call(FunctionUtils.OP_IS_VARCHAR, targetType.length.toRex(), arg0)
                DataType.CLOB -> call(FunctionUtils.OP_IS_CLOB, arg0)
                DataType.STRING -> {
                    when (targetType.length) {
                        null -> call(FunctionUtils.OP_IS_STRING, arg0)
                        else -> call(FunctionUtils.OP_IS_STRING, targetType.length.toRex(), arg0)
                    }
                }
                DataType.SYMBOL -> call(FunctionUtils.OP_IS_SYMBOL, arg0)
                // <binary large object string type>
                // TODO BINARY_LARGE_OBJECT
                DataType.BLOB -> call(FunctionUtils.OP_IS_BLOB, arg0)
                // <bit string type>
                DataType.BIT -> call(FunctionUtils.OP_IS_BIT, arg0) // TODO define in parser
                DataType.BIT_VARYING -> call(FunctionUtils.OP_IS_BIT_VARYING, arg0) // TODO define in parser
                // <numeric types> - <exact numeric types>
                DataType.NUMERIC, DataType.DEC, DataType.DECIMAL -> {
                    when {
                        targetType.precision == null && targetType.scale == null -> call(
                            FunctionUtils.OP_IS_DECIMAL,
                            arg0
                        )
                        targetType.scale == null -> call(
                            FunctionUtils.OP_IS_DECIMAL,
                            targetType.precision.toRex(),
                            0.toRex(),
                            arg0
                        )
                        else -> call(
                            FunctionUtils.OP_IS_DECIMAL,
                            targetType.precision.toRex(),
                            targetType.scale.toRex(),
                            arg0
                        )
                    }
                }
                DataType.BIGINT, DataType.INT8, DataType.INTEGER8 -> call(FunctionUtils.OP_IS_INT64, arg0)
                DataType.INT4, DataType.INTEGER4, DataType.INTEGER -> call(FunctionUtils.OP_IS_INT32, arg0)
                DataType.INT -> call(FunctionUtils.OP_IS_INT, arg0)
                DataType.INT2, DataType.SMALLINT -> call(FunctionUtils.OP_IS_INT16, arg0)
                DataType.TINYINT -> call(FunctionUtils.OP_IS_INT8, arg0)
                // <numeric type> - <approximate numeric type>
                DataType.FLOAT -> call(FunctionUtils.OP_IS_FLOAT32, arg0)
                DataType.REAL -> call(FunctionUtils.OP_IS_REAL, arg0)
                DataType.DOUBLE_PRECISION -> call(FunctionUtils.OP_IS_FLOAT64, arg0)
                // <boolean type>
                DataType.BOOLEAN, DataType.BOOL -> call(FunctionUtils.OP_IS_BOOL, arg0)
                // <datetime type>
                DataType.DATE -> call(FunctionUtils.OP_IS_DATE, arg0)
                // TODO: DO we want to separate with time zone vs without time zone into two different type in the plan?
                //  leave the parameterized type out for now until the above is answered
                DataType.TIME, DataType.TIME_WITHOUT_TIME_ZONE -> call(FunctionUtils.OP_IS_TIME, arg0)
                DataType.TIME_WITH_TIME_ZONE -> call(FunctionUtils.OP_IS_TIMEZ, arg0)
                DataType.TIMESTAMP, DataType.TIMESTAMP_WITHOUT_TIME_ZONE -> call(FunctionUtils.OP_IS_TIMESTAMP, arg0)
                DataType.TIMESTAMP_WITH_TIME_ZONE -> call(FunctionUtils.OP_IS_TIMESTAMPZ, arg0)
                // <interval type>
                DataType.INTERVAL -> call(FunctionUtils.OP_IS_INTERVAL, arg0) // TODO define in parser
                // <container type>
                DataType.STRUCT, DataType.TUPLE -> call(FunctionUtils.OP_IS_STRUCT, arg0)
                // <collection type>
                DataType.LIST -> call(FunctionUtils.OP_IS_LIST, arg0)
                DataType.BAG -> call(FunctionUtils.OP_IS_BAG, arg0)
                DataType.SEXP -> call(FunctionUtils.OP_IS_SEXP, arg0)
                DataType.MAP -> {
                    val keyPTypeCode = visitType(targetType.keyType).code()
                    val valuePTypeCode = visitType(targetType.elementType).code()
                    call(FunctionUtils.OP_IS_MAP, keyPTypeCode.toRex(), valuePTypeCode.toRex(), arg0)
                }
                // <user defined type>
                DataType.USER_DEFINED -> call(FunctionUtils.OP_IS_CUSTOM, arg0)
                else -> error("Unexpected DataType type: $targetType")
            }

            if (node.isNot) {
                call = negate(call)
            }

            return rex(type, call)
        }

        override fun visitExprCoalesce(node: ExprCoalesce, ctx: Env): Rex {
            val type = ANY
            val args = node.args.map { arg ->
                visitExprCoerce(arg, ctx)
            }
            val op = rexOpCoalesce(args)
            return rex(type, op)
        }

        override fun visitExprNullIf(node: ExprNullIf, ctx: Env): Rex {
            val type = ANY
            val v1 = visitExprCoerce(node.v1, ctx)
            val v2 = visitExprCoerce(node.v2, ctx)
            val op = rexOpNullif(v1, v2)
            return rex(type, op)
        }

        /**
         * SUBSTRING(<arg0> (FROM <arg1> (FOR <arg2>)?)? )
         */
        override fun visitExprSubstring(node: ExprSubstring, ctx: Env): Rex {
            val type = ANY
            // Args
            val arg0 = visitExprCoerce(node.value, ctx)
            val arg1 = node.start?.let { visitExprCoerce(it, ctx) } ?: rex(INT, rexOpLit(Datum.bigint(1L)))
            val arg2 = node.length?.let { visitExprCoerce(it, ctx) }
            // Call Variants
            val call = when (arg2) {
                null -> call(FunctionUtils.FN_SUBSTRING, arg0, arg1)
                else -> call(FunctionUtils.FN_SUBSTRING, arg0, arg1, arg2)
            }
            return rex(type, call)
        }

        /**
         * POSITION(<arg0> IN <arg1>)
         */
        override fun visitExprPosition(node: ExprPosition, ctx: Env): Rex {
            val type = ANY
            // Args
            val arg0 = visitExprCoerce(node.lhs, ctx)
            val arg1 = visitExprCoerce(node.rhs, ctx)
            // Call
            val call = call(FunctionUtils.OP_POSITION, arg0, arg1)
            return rex(type, call)
        }

        /**
         * JSON(<arg0> [WITH UNIQUE KEYS]), lowered to a hidden function that returns a value of type JSON.
         */
        @Suppress("DEPRECATION")
        override fun visitExprJsonParse(node: ExprJsonParse, ctx: Env): Rex {
            val arg0 = visitExprCoerce(node.value, ctx)
            val fn = if (node.isUniqueKeys) FunctionUtils.OP_JSON_UNIQUE_KEYS else FunctionUtils.OP_JSON
            return rex(CompilerType(PType.json()), call(fn, arg0))
        }

        /**
         * `JSON_VALUE`, lowered to the hidden `json_value` function: the input, the path, the `PASSING` names, values
         * and `FORMAT JSON` flags, the behaviors with their defaults, and an SQL `NULL` of the `RETURNING` type (default
         * `STRING`, ID074), which gives the call its type.
         */
        @Suppress("DEPRECATION")
        override fun visitExprJsonValue(node: ExprJsonValue, ctx: Env): Rex = jsonOperator(ctx) {
            val type = jsonReturning(node.returning, JSON_VALUE_RETURNING, JSON_VALUE_TYPES, "JSON_VALUE")
            val common = jsonCommon(node.input, node.path, node.passing, ctx)
            val (onEmpty, emptyDefault) = jsonValueBehavior(node.onEmpty, "ON EMPTY", type, ctx)
            val (onError, errorDefault) = jsonValueBehavior(node.onError, "ON ERROR", type, ctx)
            val args = common + listOf(onEmpty, emptyDefault, onError, errorDefault, typedNull(type))
            rex(CompilerType(type), call(FunctionUtils.OP_JSON_VALUE, *args.toTypedArray()))
        }

        /**
         * `JSON_QUERY`, lowered to `json_query`, or `json_query_returning` with an SQL `NULL` of the `RETURNING` type.
         * Without `RETURNING`, the function's instance types the result from the input (§6.35 SR 1, ID101), and the
         * typer rejects `OMIT QUOTES` with an input declared `JSON` (SR 3).
         */
        @Suppress("DEPRECATION")
        override fun visitExprJsonQuery(node: ExprJsonQuery, ctx: Env): Rex = jsonOperator(ctx) {
            val type = node.returning?.let { jsonReturning(it, JSON_QUERY_RETURNING, JSON_QUERY_TYPES, "JSON_QUERY") }
            val common = jsonCommon(node.input, node.path, node.passing, ctx)
            val wrapper = when (val code = node.wrapper?.code()) {
                null, JsonWrapper.WITHOUT -> "WITHOUT"
                JsonWrapper.CONDITIONAL -> "CONDITIONAL"
                JsonWrapper.UNCONDITIONAL -> "UNCONDITIONAL"
                else -> throw IllegalStateException("Unknown JsonWrapper code: $code")
            }
            val quotes = when (val code = node.quotes?.code()) {
                null, JsonQuotes.KEEP -> "KEEP"
                JsonQuotes.OMIT -> "OMIT"
                else -> throw IllegalStateException("Unknown JsonQuotes code: $code")
            }
            val onEmpty = jsonQueryBehavior(node.onEmpty, "ON EMPTY")
            val onError = jsonQueryBehavior(node.onError, "ON ERROR")
            val args = common + listOf(stringLit(wrapper), stringLit(quotes), onEmpty, onError)
            if (type == null) {
                rex(ANY, call(FunctionUtils.OP_JSON_QUERY, *args.toTypedArray()))
            } else {
                rex(CompilerType(type), call(FunctionUtils.OP_JSON_QUERY_RETURNING, *(args + typedNull(type)).toTypedArray()))
            }
        }

        /** `JSON_EXISTS`, lowered to `json_exists`. Without `ON ERROR`, it is `FALSE ON ERROR` (§8.23 SR 1). */
        @Suppress("DEPRECATION")
        override fun visitExprJsonExists(node: ExprJsonExists, ctx: Env): Rex = jsonOperator(ctx) {
            val common = jsonCommon(node.input, node.path, node.passing, ctx)
            val onError = when (val code = node.onError?.code()) {
                null, JsonBehavior.FALSE -> "FALSE"
                JsonBehavior.TRUE -> "TRUE"
                JsonBehavior.UNKNOWN -> "UNKNOWN"
                JsonBehavior.ERROR -> throw JsonCompileError(PErrors.featureNotSupported("ERROR ON ERROR in JSON_EXISTS"))
                else -> throw IllegalStateException("Not a JSON_EXISTS behavior: $code")
            }
            rex(BOOL, call(FunctionUtils.OP_JSON_EXISTS, *(common + stringLit(onError)).toTypedArray()))
        }

        /** A compile error in a JSON query operator, which [jsonOperator] reports. */
        private class JsonCompileError(val error: PError) : RuntimeException(null, null, false, false)

        /** Lowers a JSON query operator; a [JsonCompileError] is reported, and the operator becomes an error node. */
        private inline fun jsonOperator(ctx: Env, lower: () -> Rex): Rex = try {
            lower()
        } catch (e: JsonCompileError) {
            ctx.listener.report(e.error)
            rex(ANY, rexOpErr(e.error))
        }

        /**
         * The input, the path and the `PASSING` arrays. The path is checked now, with the hidden `json_path_check`
         * function, so a bad path is a compile error (§9.46 SR 3 and 4) even if no row reaches it.
         */
        @Suppress("DEPRECATION")
        private fun jsonCommon(input: Expr, path: String, passing: List<JsonPassing>, ctx: Env): List<Rex> {
            val namesDatum = Datum.array(passing.map { Datum.string(it.name.text) })
            val path = Datum.string(path)
            jsonCompileTime(FunctionUtils.OP_JSON_PATH_CHECK, listOf(path, namesDatum), ctx)
            return listOf(
                visitExprCoerce(input, ctx),
                rex(STRING, rexOpLit(path)),
                rex(LIST, rexOpLit(namesDatum)),
                rex(LIST, rexOpCollection(passing.map { visitExprCoerce(it.value, ctx) })),
                rex(LIST, rexOpLit(Datum.array(passing.map { Datum.bool(it.isFormatJson) }))),
            )
        }

        /**
         * Calls the hidden function [name] on the constants [args] while the query compiles, and returns its result.
         * What it raises is a compile error, so it is reported as [PErrorKind.SEMANTIC].
         */
        private fun jsonCompileTime(name: String, args: List<Datum>, ctx: Env): Datum {
            val resolution = ctx.resolveFn(Identifier.regular(name), args.map { rex(CompilerType(it.type), rexOpLit(it)) })
            val fn = ((resolution as? ScalarRoutineResolution.Success)?.rex?.op as? Rex.Op.Call.Static)?.fn
                ?: throw JsonCompileError(PErrors.internalError(IllegalStateException("The hidden function $name isn't registered")))
            return try {
                fn.invoke(args.toTypedArray())
            } catch (e: PRuntimeException) {
                throw JsonCompileError(e.error.copy().also { it.kind = PErrorKind.SEMANTIC() })
            }
        }

        /**
         * A `JSON_VALUE` behavior's name and its default, an SQL `NULL` of [type] for `NULL`. A `DEFAULT` must be a
         * literal: another expression needs T826, which evaluates it only when it is used, so it is
         * `FEATURE_NOT_SUPPORTED`. The literal is cast to [type] now, with `CAST`'s rules (the hidden
         * `json_value_default`). SQL:2023 §9.48 casts a default when it is used, and a failed cast is then an
         * exception condition; a literal's cast fails on every row that uses it, so it is reported as a compile error.
         * Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
         * `ERROR ON EMPTY` and `ERROR ON ERROR` aren't built yet: `FEATURE_NOT_SUPPORTED`.
         * Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
         */
        @Suppress("DEPRECATION")
        private fun jsonValueBehavior(behavior: JsonBehavior?, clause: String, type: PType, ctx: Env): Pair<Rex, Rex> =
            when (val code = behavior?.code()) {
                null, JsonBehavior.NULL -> stringLit("NULL") to typedNull(type)
                JsonBehavior.DEFAULT -> {
                    val literal = literalOf(requireNotNull(behavior.value))
                        ?: throw JsonCompileError(PErrors.featureNotSupported("DEFAULT $clause with an expression that isn't a literal in JSON_VALUE"))
                    val value = jsonCompileTime(FunctionUtils.OP_JSON_VALUE_DEFAULT, listOf(literal, Datum.nullValue(type)), ctx)
                    stringLit("DEFAULT") to rex(CompilerType(type), rexOpLit(value))
                }
                JsonBehavior.ERROR -> throw JsonCompileError(PErrors.featureNotSupported("ERROR $clause in JSON_VALUE"))
                else -> throw IllegalStateException("Not a JSON_VALUE behavior: $code")
            }

        /** A `JSON_QUERY` behavior's name. `ERROR ON EMPTY` and `ERROR ON ERROR` aren't built yet. */
        @Suppress("DEPRECATION")
        private fun jsonQueryBehavior(behavior: JsonBehavior?, clause: String): Rex = when (val code = behavior?.code()) {
            null, JsonBehavior.NULL -> stringLit("NULL")
            JsonBehavior.EMPTY_ARRAY -> stringLit("EMPTY_ARRAY")
            JsonBehavior.EMPTY_OBJECT -> stringLit("EMPTY_OBJECT")
            JsonBehavior.ERROR -> throw JsonCompileError(PErrors.featureNotSupported("ERROR $clause in JSON_QUERY"))
            else -> throw IllegalStateException("Not a JSON_QUERY behavior: $code")
        }

        /**
         * The value of a literal, or of a signed numeric literal such as `-1`, which the parser writes as an operator
         * on one; null for any other expression.
         */
        private fun literalOf(e: Expr): Datum? = when {
            e is ExprLit -> e.lit.toDatum()
            e is ExprOperator && e.lhs == null && e.rhs is ExprLit && (e.symbol == "-" || e.symbol == "+") -> {
                val d = (e.rhs as ExprLit).lit.toDatum()
                if (e.symbol == "+") {
                    d.takeIf { it.type.code() in SIGNED_LITERAL_TYPES }
                } else {
                    when (d.type.code()) {
                        PType.INTEGER -> Datum.integer(-d.int)
                        PType.BIGINT -> Datum.bigint(-d.long)
                        PType.DECIMAL -> Datum.decimal(d.bigDecimal.negate(), d.type.precision, d.type.scale)
                        PType.DOUBLE -> Datum.doublePrecision(-d.double)
                        else -> null
                    }
                }
            }
            else -> null
        }

        /**
         * The `RETURNING` type, which must be one of the types [allowed] (§6.28 SR 2, §6.35), given as [DataType] codes;
         * another is `TYPE_UNEXPECTED`, listing the [expected] types. A missing one is `STRING` (ID074). `RETURNING JSON` needs the JSON data type's syntax, which comes with
         * `CAST(... AS JSON)`, so it is `FEATURE_NOT_SUPPORTED` for now.
         * Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
         */
        private fun jsonReturning(returning: DataType?, allowed: Set<Int>, expected: List<PType>, operator: String): PType {
            if (returning == null) return PType.string()
            val code = returning.code()
            if (code == DataType.USER_DEFINED && returning.name?.identifier?.text.equals("JSON", ignoreCase = true)) {
                throw JsonCompileError(PErrors.featureNotSupported("RETURNING JSON in $operator"))
            }
            if (code !in allowed) {
                throw JsonCompileError(PErrors.typeUnexpected(null, null, expected, Severity.ERROR()))
            }
            return visitType(returning)
        }

        private fun stringLit(s: String): Rex = rex(STRING, rexOpLit(Datum.string(s)))

        private fun typedNull(type: PType): Rex = rex(CompilerType(type), rexOpLit(Datum.nullValue(type)))

        /**
         * TRIM([LEADING|TRAILING|BOTH]? (<arg1> FROM)? <arg0>)
         */
        override fun visitExprTrim(node: ExprTrim, ctx: Env): Rex {
            val type = STRING
            // Args
            val arg0 = visitExprCoerce(node.value, ctx)
            val arg1 = node.chars?.let { visitExprCoerce(it, ctx) }
            // Call Variants
            val call = when (node.trimSpec?.code()) {
                TrimSpec.LEADING -> when (arg1) {
                    null -> call(FunctionUtils.OP_TRIM_LEADING, arg0)
                    else -> call(FunctionUtils.OP_TRIM_LEADING_CHARS, arg0, arg1)
                }
                TrimSpec.TRAILING -> when (arg1) {
                    null -> call(FunctionUtils.OP_TRIM_TRAILING, arg0)
                    else -> call(FunctionUtils.OP_TRIM_TRAILING_CHARS, arg0, arg1)
                }
                // TODO: We may want to add a trim_both for trim(BOTH FROM arg)
                else -> when (arg1) {
                    null -> call(FunctionUtils.OP_TRIM, arg0)
                    else -> call(FunctionUtils.OP_TRIM_CHARS, arg0, arg1)
                }
            }
            return rex(type, call)
        }

        /**
         * SQL Spec 1999: Section 8.12 <overlaps predicate>
         *
         * <overlaps predicate> ::=
         *    <row value expression 1> OVERLAPS <row value expression 2>
         * <row value expression 1> ::= <row value expression>
         * <row value expression 2> ::= <row value expression>
         */
        override fun visitExprOverlaps(node: ExprOverlaps, ctx: Env): Rex {
            val type = BOOL
            val arg0 = visitExprCoerce(node.lhs, ctx)
            val arg1 = visitExprCoerce(node.rhs, ctx)
            val call = call(FunctionUtils.OP_OVERLAPS, arg0, arg1)
            return rex(type, call)
        }

        /**
         * SQL Spec 1999: Section 6.18 <string value function>
         *
         * <character overlay function> ::=
         *    OVERLAY <left paren> <character value expression>
         *    PLACING <character value expression>
         *    FROM <start position>
         *    [ FOR <string length> ] <right paren>
         *
         * The <character overlay function> is equivalent to:
         *
         *   SUBSTRING ( CV FROM 1 FOR SP - 1 ) || RS || SUBSTRING ( CV FROM SP + SL )
         *
         * Where CV is the first <character value expression>,
         * SP is the <start position>
         * RS is the second <character value expression>,
         * SL is the <string length> if specified, otherwise it is char_length(RS).
         */
        override fun visitExprOverlay(node: ExprOverlay, ctx: Env): Rex {
            val cv = visitExprCoerce(node.value, ctx)
            val sp = visitExprCoerce(node.from, ctx)
            val rs = visitExprCoerce(node.placing, ctx)
            val sl = node.forLength?.let { visitExprCoerce(it, ctx) } ?: rex(ANY, call(FunctionUtils.FN_CHAR_LENGTH, rs))
            val p1 = rex(
                ANY,
                call(
                    FunctionUtils.FN_SUBSTRING,
                    cv,
                    rex(INT4, rexOpLit(Datum.integer(1))),
                    rex(ANY, call(FunctionUtils.OP_MINUS, sp, rex(INT4, rexOpLit(Datum.integer(1)))))
                )
            )
            val p2 = rex(ANY, call(FunctionUtils.OP_CONCAT, p1, rs))
            return rex(
                ANY,
                call(
                    FunctionUtils.OP_CONCAT,
                    p2,
                    rex(ANY, call(FunctionUtils.FN_SUBSTRING, cv, rex(ANY, call(FunctionUtils.OP_PLUS, sp, sl))))
                )
            )
        }

        override fun visitExprExtract(node: ExprExtract, ctx: Env): Rex {
            val call = call(FunctionUtils.opExtract(node.field), visitExprCoerce(node.source, ctx))
            return rex(ANY, call)
        }

        override fun visitExprCast(node: ExprCast, ctx: Env): Rex {
            val type = visitType(node.asType)
            val arg = visitExprCoerce(node.value, ctx)
            return rex(ANY, rexOpCastUnresolved(type, arg))
        }

        private fun visitType(type: DataType): CompilerType {
            return when (type.code()) {
                // <character string types>
                // TODO CHAR_VARYING, CHARACTER_LARGE_OBJECT, CHAR_LARGE_OBJECT
                DataType.CHARACTER, DataType.CHAR -> {
                    val length = type.length ?: 1
                    assertGtZeroAndCreate(PType.CHAR, "length", length, PType::character).also {
                        if (type.length == null) {
                            it.setUnspecifiedLengthMeta()
                        }
                    }
                }
                DataType.CHARACTER_VARYING, DataType.VARCHAR -> {
                    // SQL's implicit length of 1 applies to CHAR, not VARCHAR. An omitted
                    // VARCHAR length is unbounded, using the same max length as CLOB and
                    // string functions whose result length cannot be computed at plan time.
                    val length = type.length ?: Int.MAX_VALUE
                    assertGtZeroAndCreate(PType.VARCHAR, "length", length, PType::varchar).also {
                        if (type.length == null) {
                            it.setUnspecifiedLengthMeta()
                        }
                    }
                }
                DataType.CLOB -> assertGtZeroAndCreate(PType.CLOB, "length", type.length ?: Int.MAX_VALUE, PType::clob).also {
                    if (type.length == null) {
                        it.setUnspecifiedLengthMeta()
                    }
                }
                DataType.STRING -> PType.string()
                // <binary large object string type>
                // TODO BINARY_LARGE_OBJECT
                DataType.BLOB -> assertGtZeroAndCreate(PType.BLOB, "length", type.length ?: Int.MAX_VALUE, PType::blob).also {
                    if (type.length == null) {
                        it.setUnspecifiedLengthMeta()
                    }
                }
                // <bit string type>
                DataType.BIT -> error("BIT is not supported yet.")
                DataType.BIT_VARYING -> error("BIT VARYING is not supported yet.")
                // <numeric types> - <exact numeric types>
                DataType.NUMERIC -> {
                    val p = type.precision
                    val s = type.scale
                    when {
                        p == null && s == null -> PType.decimal(38, 0).also {
                            it.setUnspecifiedPrecisionMeta()
                            it.setUnspecifiedScaleMeta()
                        }
                        p != null && s != null -> {
                            assertParamCompToZero(PType.NUMERIC, "precision", p, false)
                            assertParamCompToZero(PType.NUMERIC, "scale", s, true)
                            if (s > p) {
                                throw PErrors.internalErrorException(IllegalArgumentException("Scale cannot be greater than precision."))
                            }
                            PType.decimal(type.precision!!, type.scale!!)
                        }
                        p != null && s == null -> {
                            assertParamCompToZero(PType.NUMERIC, "precision", p, false)
                            PType.decimal(p, 0).also { it.setUnspecifiedScaleMeta() }
                        }
                        else -> error("Precision can never be null while scale is specified.")
                    }
                }
                DataType.DEC, DataType.DECIMAL -> {
                    val p = type.precision
                    val s = type.scale
                    when {
                        p == null && s == null -> PType.decimal(38, 0).also {
                            it.setUnspecifiedPrecisionMeta()
                            it.setUnspecifiedScaleMeta()
                        }
                        p != null && s != null -> {
                            assertParamCompToZero(PType.DECIMAL, "precision", p, false)
                            assertParamCompToZero(PType.DECIMAL, "scale", s, true)
                            if (s > p) {
                                throw PErrors.internalErrorException(IllegalArgumentException("Decimal scale cannot be greater than precision."))
                            }
                            PType.decimal(p, s)
                        }
                        p != null && s == null -> {
                            assertParamCompToZero(PType.DECIMAL, "precision", p, false)
                            PType.decimal(p, 0).also { it.setUnspecifiedScaleMeta() }
                        }
                        else -> error("Precision can never be null while scale is specified.")
                    }
                }
                DataType.BIGINT, DataType.INT8, DataType.INTEGER8 -> PType.bigint()
                DataType.INT4, DataType.INTEGER4, DataType.INTEGER, DataType.INT -> PType.integer()
                DataType.INT2, DataType.INTEGER2, DataType.SMALLINT -> PType.smallint()
                DataType.TINYINT -> PType.tinyint()
                // <numeric type> - <approximate numeric type>
                DataType.FLOAT -> PType.real()
                DataType.REAL -> PType.real()
                DataType.DOUBLE_PRECISION -> PType.doublePrecision()
                // <boolean type>
                DataType.BOOL, DataType.BOOLEAN -> PType.bool()
                // <datetime type>
                DataType.DATE -> PType.date()
                DataType.TIME, DataType.TIME_WITHOUT_TIME_ZONE -> assertGtEqZeroAndCreate(PType.TIME, "precision", type.precision ?: 0, PType::time).also {
                    if (type.precision == null) {
                        it.setUnspecifiedPrecisionMeta()
                    }
                }
                DataType.TIME_WITH_TIME_ZONE -> assertGtEqZeroAndCreate(
                    PType.TIMEZ,
                    "precision",
                    type.precision ?: 0,
                    PType::timez
                ).also {
                    if (type.precision == null) {
                        it.setUnspecifiedPrecisionMeta()
                    }
                }
                DataType.TIMESTAMP, DataType.TIMESTAMP_WITHOUT_TIME_ZONE -> assertGtEqZeroAndCreate(
                    PType.TIMESTAMP,
                    "precision",
                    type.precision ?: 6,
                    PType::timestamp
                ).also {
                    if (type.precision == null) {
                        it.setUnspecifiedPrecisionMeta()
                    }
                }
                DataType.TIMESTAMP_WITH_TIME_ZONE -> assertGtEqZeroAndCreate(
                    PType.TIMESTAMPZ,
                    "precision",
                    type.precision ?: 6,
                    PType::timestampz
                ).also {
                    if (type.precision == null) {
                        it.setUnspecifiedPrecisionMeta()
                    }
                }
                // <map type>
                DataType.MAP -> {
                    val keyType = visitType(type.keyType)
                    val valueType = visitType(type.elementType)
                    PType.map(keyType, valueType)
                }
                // <container type>
                DataType.STRUCT -> PType.struct()
                DataType.TUPLE -> PType.struct()
                // <collection type>
                DataType.LIST -> PType.array()
                DataType.ARRAY -> PType.array()
                DataType.BAG -> PType.bag()
                // <user defined type>
                DataType.USER_DEFINED -> TODO("Custom type not supported ")
                // <interval type>
                DataType.INTERVAL -> {
                    when (val q = type.intervalQualifier) {
                        is IntervalQualifier.Single -> {
                            val precision = q.precision ?: INTERVAL_DEFAULT_PRECISON
                            val fractionalPrecision = q.fractionalPrecision ?: INTERVAL_DEFAULT_FRACTIONAL_PRECISION
                            when (q.field.code()) {
                                DatetimeField.YEAR -> PType.intervalYear(precision)
                                DatetimeField.MONTH -> PType.intervalMonth(precision)
                                DatetimeField.DAY -> PType.intervalDay(precision)
                                DatetimeField.HOUR -> PType.intervalHour(precision)
                                DatetimeField.MINUTE -> PType.intervalMinute(precision)
                                DatetimeField.SECOND -> PType.intervalSecond(precision, fractionalPrecision)
                                else -> error("Unsupported DatetimeField: ${q.field}")
                            }.also {
                                if (q.precision == null) {
                                    it.setUnspecifiedPrecisionMeta()
                                }
                                if (q.fractionalPrecision == null) {
                                    it.setUnspecifiedFractionalPrecisionMeta()
                                }
                            }
                        }
                        is IntervalQualifier.Range -> {
                            val precision = q.startFieldPrecision ?: INTERVAL_DEFAULT_PRECISON
                            val scale = q.endFieldFractionalPrecision ?: INTERVAL_DEFAULT_FRACTIONAL_PRECISION
                            val lhsField = q.startField.code()
                            val rhsField = q.endField.code()
                            when (lhsField to rhsField) {
                                DatetimeField.YEAR to DatetimeField.MONTH -> PType.intervalYearMonth(precision)
                                DatetimeField.DAY to DatetimeField.HOUR -> PType.intervalDayHour(precision)
                                DatetimeField.DAY to DatetimeField.MINUTE -> PType.intervalDayMinute(precision)
                                DatetimeField.DAY to DatetimeField.SECOND -> PType.intervalDaySecond(precision, scale)
                                DatetimeField.HOUR to DatetimeField.MINUTE -> PType.intervalHourMinute(precision)
                                DatetimeField.HOUR to DatetimeField.SECOND -> PType.intervalHourSecond(precision, scale)
                                DatetimeField.MINUTE to DatetimeField.SECOND -> PType.intervalMinuteSecond(precision, scale)
                                else -> error("Unsupported DatetimeField: $lhsField to $rhsField")
                            }.also {
                                if (q.startFieldPrecision == null) {
                                    it.setUnspecifiedPrecisionMeta()
                                }
                                if (q.endFieldFractionalPrecision == null) {
                                    it.setUnspecifiedFractionalPrecisionMeta()
                                }
                            }
                        }
                        else -> error("Unsupported IntervalQualifier: $q")
                    }
                }
                else -> error("Unsupported DataType type: $type")
            }.toCType()
        }

        private fun assertGtZeroAndCreate(type: Int, param: String, value: Int, create: (Int) -> PType): PType {
            assertParamCompToZero(type, param, value, false)
            return create.invoke(value)
        }

        private fun assertGtEqZeroAndCreate(type: Int, param: String, value: Int, create: (Int) -> PType): PType {
            assertParamCompToZero(type, param, value, true)
            return create.invoke(value)
        }

        /**
         * @param allowZero when FALSE, this asserts that [value] > 0. If TRUE, this asserts that [value] >= 0.
         */
        private fun assertParamCompToZero(type: Int, param: String, value: Int, allowZero: Boolean) {
            val (result, compString) = when (allowZero) {
                true -> (value >= 0) to "greater than"
                false -> (value > 0) to "greater than or equal to"
            }
            if (!result) {
                throw PErrors.internalErrorException(IllegalArgumentException("$type $param must be an integer value $compString 0."))
            }
        }

        override fun visitExprSessionAttribute(node: ExprSessionAttribute, ctx: Env): Rex {
            return when (node.sessionAttribute.code()) {
                // The evaluator has no user of its own. Pass the planning session identity through
                // so CURRENT_USER returns Session.getIdentity() (default "unknown").
                SessionAttribute.CURRENT_USER -> {
                    val identity = rex(STRING, rexOpLit(Datum.string(ctx.getIdentity())))
                    rex(ANY, call(FunctionUtils.hide("current_user"), identity))
                }
                // Zero-arg call. The evaluator pins one date for the whole execution.
                SessionAttribute.CURRENT_DATE -> {
                    rex(ANY, call(FunctionUtils.hide("current_date")))
                }
                else -> error("Unsupported session attribute: ${node.sessionAttribute.name()}")
            }
        }

        override fun visitExprQuerySet(node: ExprQuerySet, context: Env): Rex = RelConverter.apply(node, context)

        // Helpers

        private fun negate(call: Rex.Op): Rex.Op.Call {
            val id = Identifier.delimited(FunctionUtils.OP_NOT)
            val arg = rex(BOOL, call)
            return rexOpCallUnresolved(id, listOf(arg))
        }

        /**
         * Create a [Rex.Op.Call.Static] node which has a hidden unresolved Function.
         * The purpose of having such hidden function is to prevent usage of generated function name in query text.
         */
        private fun call(name: String, vararg args: Rex): Rex.Op.Call {
            val id = Identifier.regular(name)
            return rexOpCallUnresolved(id, args.toList())
        }

        private fun Int?.toRex(): Rex {
            return when (this) {
                null -> rex(INT4, rexOpLit(Datum.nullValue(PType.integer())))
                else -> rex(INT4, rexOpLit(Datum.integer(this)))
            }
        }

        private val ANY: CompilerType = CompilerType(PType.dynamic())
        private val BOOL: CompilerType = CompilerType(PType.bool())
        private val STRING: CompilerType = CompilerType(PType.string())
        private val STRUCT: CompilerType = CompilerType(PType.struct())
        private val BAG: CompilerType = CompilerType(PType.bag())
        private val LIST: CompilerType = CompilerType(PType.array())

        /** The `<data type>`s `JSON_QUERY ... RETURNING` takes, other than `JSON`: the character string types (6.35). */
        private val JSON_QUERY_RETURNING: Set<Int> = setOf(
            DataType.CHARACTER, DataType.CHAR, DataType.CHARACTER_VARYING, DataType.VARCHAR, DataType.CLOB, DataType.STRING,
        )

        /**
         * The `<data type>`s `JSON_VALUE ... RETURNING` takes (SQL:2023 6.28 SR 2): character string, numeric, boolean and
         * datetime. Checked before the type is converted, since some types, such as `BIT`, have no [PType] yet.
         */
        private val JSON_VALUE_RETURNING: Set<Int> = JSON_QUERY_RETURNING + setOf(
            DataType.NUMERIC, DataType.DEC, DataType.DECIMAL,
            DataType.BIGINT, DataType.INT8, DataType.INTEGER8, DataType.INT4, DataType.INTEGER4, DataType.INTEGER, DataType.INT,
            DataType.INT2, DataType.INTEGER2, DataType.SMALLINT, DataType.TINYINT, DataType.FLOAT, DataType.REAL, DataType.DOUBLE_PRECISION,
            DataType.BOOL, DataType.BOOLEAN,
            DataType.DATE, DataType.TIME, DataType.TIME_WITHOUT_TIME_ZONE, DataType.TIME_WITH_TIME_ZONE,
            DataType.TIMESTAMP, DataType.TIMESTAMP_WITHOUT_TIME_ZONE, DataType.TIMESTAMP_WITH_TIME_ZONE,
        )

        /** The types reported when `RETURNING` names another type. */
        private val JSON_QUERY_TYPES: List<PType> = listOf(PType.character(), PType.varchar(), PType.clob(), PType.string())
        private val JSON_VALUE_TYPES: List<PType> = JSON_QUERY_TYPES + listOf(
            PType.tinyint(), PType.smallint(), PType.integer(), PType.bigint(), PType.decimal(), PType.real(), PType.doublePrecision(),
            PType.bool(), PType.date(), PType.time(), PType.timez(), PType.timestamp(), PType.timestampz(),
        )

        /** The literal types a sign can precede in a `DEFAULT`. */
        private val SIGNED_LITERAL_TYPES: Set<Int> = setOf(PType.INTEGER, PType.BIGINT, PType.DECIMAL, PType.DOUBLE)
        private val INT: CompilerType = CompilerType(PType.numeric(38, 0))
        private val INT4: CompilerType = CompilerType(PType.integer())
        private val TIMESTAMP: CompilerType = CompilerType(PType.timestamp(6))
    }
}
