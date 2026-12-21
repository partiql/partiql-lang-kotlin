/*
 * Copyright Amazon.com, Inc. or its affiliates.  All rights reserved.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License").
 *  You may not use this file except in compliance with the License.
 *  A copy of the License is located at:
 *
 *       http://aws.amazon.com/apache2.0/
 *
 *  or in the "license" file accompanying this file. This file is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific
 *  language governing permissions and limitations under the License.
 */

package org.partiql.spi.function.builtins.internal

import org.partiql.spi.function.Accumulator
import org.partiql.spi.function.Agg
import org.partiql.spi.function.AggOverload
import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.function.RoutineSignature
import org.partiql.spi.function.builtins.DefaultDecimal
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import java.math.BigDecimal

/**
 * A single-argument [FnOverload] over `DECIMAL` whose declared result type is the declared type of its argument, as
 * SQL:2023 requires for unary `+` and `-` (Subclause 6.29) and for `ABS` (Subclause 6.31). For a `DECIMAL(p, s)`
 * argument, the returned [Fn] takes and returns `DECIMAL(p, s)`, and its result value has that precision and scale.
 *
 * An argument of another type can only reach this overload through an implicit coercion; it gets the legacy
 * `DECIMAL(38, 19)` instance, so overload resolution is unchanged.
 *
 * @param name the (possibly hidden) name of the function.
 * @param body computes the result value from the argument value.
 */
internal class FnOverloadDecimalSameType(
    private val name: String,
    private val body: (BigDecimal) -> BigDecimal,
) : FnOverload() {

    private val signature = RoutineOverloadSignature(name, listOf(DefaultDecimal.DECIMAL))

    private val default = instance(DefaultDecimal.DECIMAL)

    override fun getSignature(): RoutineOverloadSignature = signature

    override fun getInstance(args: Array<PType>): Fn {
        val arg = args.singleOrNull() ?: return default
        return if (arg.code() == PType.DECIMAL) instance(arg) else default
    }

    private fun instance(type: PType): Fn = Function.instance(
        name = name,
        returns = type,
        parameters = arrayOf(Parameter("value", type)),
    ) { args ->
        Datum.decimal(body(args[0].bigDecimal), type.precision, type.scale)
    }
}

/**
 * A single-argument [AggOverload] over `DECIMAL` whose declared result type is computed from the declared type of its
 * argument. For a `DECIMAL(p, s)` argument, the returned [Agg] takes `DECIMAL(p, s)` and returns [returns] of it, and
 * [accumulator] is given that result type.
 *
 * An argument of another type can only reach this overload through an implicit coercion; it gets the legacy
 * `DECIMAL(38, 19)` instance with [legacyAccumulator], so overload resolution is unchanged.
 *
 * @param name the name of the aggregate function.
 * @param returns computes the result type from a `DECIMAL` argument type.
 * @param accumulator creates an accumulator producing values of the given result type.
 * @param legacyAccumulator creates the accumulator of the legacy `DECIMAL(38, 19)` instance.
 */
internal class AggOverloadDecimal(
    private val name: String,
    private val returns: (PType) -> PType,
    private val accumulator: (PType) -> Accumulator,
    legacyAccumulator: () -> Accumulator,
) : AggOverload() {

    private val signature = RoutineOverloadSignature(name, listOf(DefaultDecimal.DECIMAL))

    private val default = instance(DefaultDecimal.DECIMAL, DefaultDecimal.DECIMAL, legacyAccumulator)

    override fun getSignature(): RoutineOverloadSignature = signature

    override fun getInstance(args: Array<PType>): Agg {
        val arg = args.singleOrNull() ?: return default
        if (arg.code() != PType.DECIMAL) return default
        val type = returns(arg)
        return instance(arg, type) { accumulator(type) }
    }

    private fun instance(parameter: PType, returns: PType, accumulator: () -> Accumulator): Agg {
        val signature = RoutineSignature(name, listOf(Parameter("value", parameter)), returns)
        return object : Agg() {
            override fun getAccumulator(): Accumulator = accumulator()
            override fun getSignature(): RoutineSignature = signature
        }
    }
}

/**
 * Result types of `SUM` and `AVG` over exact numeric arguments. SQL:2023 Subclause 10.9 (`<aggregate function>`)
 * leaves the precision implementation-defined; it requires the scale of `SUM` to be the scale of the argument, and the
 * precision and scale of `AVG` to be at least those of the argument.
 */
internal object DecimalAggTypes {

    /**
     * The precision of `SUM` and `AVG` results; an argument longer than this keeps its own precision.
     */
    private const val MAX_PRECISION = 38

    /**
     * The minimum scale of an `AVG` result, as in SQL Server, when the argument's integer digits leave room for it.
     */
    private const val MIN_AVG_SCALE = 6

    /**
     * `SUM(DECIMAL(p, s))` is `DECIMAL(max(38, p), s)`.
     */
    fun sum(arg: PType): PType = PType.decimal(maxOf(MAX_PRECISION, arg.precision), arg.scale)

    /**
     * `AVG(DECIMAL(p, s))` is `DECIMAL(P, max(s, min(6, P - (p - s))))` with `P = max(38, p)`: the scale is raised to 6
     * as far as the `p - s` integer digits of the argument still fit, since an average never has more of them.
     */
    fun avg(arg: PType): PType {
        val precision = maxOf(MAX_PRECISION, arg.precision)
        val integerDigits = arg.precision - arg.scale
        val scale = maxOf(arg.scale, minOf(MIN_AVG_SCALE, precision - integerDigits))
        return PType.decimal(precision, scale)
    }
}
