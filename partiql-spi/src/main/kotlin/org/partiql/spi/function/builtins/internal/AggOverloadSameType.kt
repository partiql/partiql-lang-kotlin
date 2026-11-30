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
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.function.RoutineSignature
import org.partiql.spi.types.PType

/**
 * A single-argument [AggOverload] whose declared result type is the declared type of its argument, as required for
 * `MIN` and `MAX` by SQL:2023 Subclause 10.9 (`<aggregate function>`). The overload matches arguments whose
 * [PType.code] equals the code of [parameter]; for such an argument, the returned [Agg] keeps the argument's type
 * parameters (e.g. the length of `VARCHAR(n)` or the precision of `TIMESTAMP(p)`).
 *
 * @param name the name of the aggregate function.
 * @param parameter the representative parameter type; only its [PType.code] is used for matching.
 * @param accumulator the accumulator provider.
 */
internal class AggOverloadSameType(
    private val name: String,
    private val parameter: PType,
    private val accumulator: () -> Accumulator,
) : AggOverload() {

    private val signature = RoutineOverloadSignature(name, listOf(parameter))

    private val default = instance(parameter)

    override fun getSignature(): RoutineOverloadSignature = signature

    override fun getInstance(args: Array<PType>): Agg {
        val arg = args.singleOrNull() ?: return default
        return if (arg.code() == parameter.code()) instance(arg) else default
    }

    private fun instance(type: PType): Agg {
        val signature = RoutineSignature(name, listOf(Parameter("value", type)), type)
        return object : Agg() {
            override fun getAccumulator(): Accumulator = accumulator()
            override fun getSignature(): RoutineSignature = signature
        }
    }
}
