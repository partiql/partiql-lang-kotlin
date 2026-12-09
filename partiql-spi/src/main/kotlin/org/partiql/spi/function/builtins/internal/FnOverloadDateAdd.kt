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

import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum

/**
 * Wraps a `DATE_ADD` [FnOverload] declared as `(<interval>, TIME(6)) -> TIME(6)` or
 * `(<interval>, TIMESTAMP(6)) -> TIMESTAMP(6)` so that its declared result type is the type of the datetime argument,
 * matching `<datetime> + <interval>` (SQL:2023 Subclause 6.42). Arguments of the WITH TIME ZONE counterpart are
 * accepted too; the [base] function computes the result on the local value, and the argument's time zone offset and
 * precision are put back on the result.
 *
 * WITH TIME ZONE datums are passed to the [base] instance as they are; it reads only their local time or local
 * date-time, so the offset does not affect the computed value.
 */
internal class FnOverloadDateAdd(private val base: FnOverload) : FnOverload() {

    private val interval = base.signature.parameterTypes[0]

    private val codes = when (base.signature.parameterTypes[1].code()) {
        PType.TIME -> setOf(PType.TIME, PType.TIMEZ)
        PType.TIMESTAMP -> setOf(PType.TIMESTAMP, PType.TIMESTAMPZ)
        else -> error("Unsupported DATE_ADD datetime parameter type: ${base.signature.parameterTypes[1]}")
    }

    override fun getSignature(): RoutineOverloadSignature = base.signature

    override fun getInstance(args: Array<PType>): Fn? {
        // Keep the base behavior for anything the wrapper does not handle: a wrong arity is rejected by the base, and
        // other argument types (e.g. DYNAMIC, or types coercible to the base parameter) resolve to the base instance
        // with its declared result type, exactly as before.
        if (args.size != 2) return base.getInstance(args)
        val type = args[1]
        if (type.code() !in codes) return base.getInstance(args)
        val fn = base.getInstance(base.signature.parameterTypes.toTypedArray()) ?: return null
        val precision = type.precision
        val convert: (Datum, Datum) -> Datum = when (type.code()) {
            PType.TIME -> { _, result -> Datum.time(result.localTime, precision) }
            PType.TIMEZ -> { datetime, result -> Datum.timez(result.localTime.atOffset(datetime.offsetTime.offset), precision) }
            PType.TIMESTAMP -> { _, result -> Datum.timestamp(result.localDateTime, precision) }
            PType.TIMESTAMPZ -> { datetime, result -> Datum.timestampz(result.localDateTime.atOffset(datetime.offsetDateTime.offset), precision) }
            else -> error("Unsupported DATE_ADD datetime argument type: $type")
        }
        return Function.instance(
            name = base.signature.name,
            returns = type,
            parameters = arrayOf(
                Parameter("interval", interval),
                Parameter("datetime", type),
            ),
            isNullCall = fn.signature.isNullCall,
            isMissingCall = fn.signature.isMissingCall,
        ) { values -> convert(values[1], fn.invoke(values)) }
    }
}
