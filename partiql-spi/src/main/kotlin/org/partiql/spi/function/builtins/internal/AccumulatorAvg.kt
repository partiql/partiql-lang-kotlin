package org.partiql.spi.function.builtins.internal

import org.partiql.spi.function.builtins.DefaultDecimal
import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils.checkIsNumberType
import org.partiql.spi.utils.FunctionUtils.unwrap
import org.partiql.spi.utils.NumberUtils.AccumulatorType
import org.partiql.spi.utils.NumberUtils.MATH_CONTEXT
import org.partiql.spi.utils.NumberUtils.add
import org.partiql.spi.utils.NumberUtils.bigDecimalOf
import org.partiql.spi.utils.NumberUtils.checkDecimalResult
import org.partiql.spi.utils.NumberUtils.numberValue
import org.partiql.spi.utils.NumberUtils.toTargetType
import org.partiql.spi.value.Datum
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * @param targetType the `DECIMAL` result type, which the average is rounded (half up, as for `/`) to; when null, the
 * average keeps up to 38 significant digits and is typed `DECIMAL(38, 0)` whatever its scale (legacy behavior, still
 * used by `AVG` over integer and `NUMERIC` arguments).
 */
internal class AccumulatorAvgDecimal(private val targetType: PType? = null) : Accumulator() {
    private var sum: BigDecimal = BigDecimal.ZERO
    private var count: Long = 0L
    private var init = false

    override fun nextValue(value: Datum) {
        checkIsNumberType(funcName = "AVG", value = value)
        if (!init) {
            init = true
        }
        val arg1 = bigDecimalOf(value.numberValue(), MATH_CONTEXT)
        sum = sum.add(arg1) // exact, checked once in value()
        count += 1L
    }

    override fun value(): Datum = when {
        count == 0L -> Datum.nullValue(targetType ?: DefaultDecimal.DECIMAL)
        targetType != null -> {
            val avg = sum.divide(bigDecimalOf(count), targetType.scale, RoundingMode.HALF_UP)
            Datum.decimal(checkDecimalResult(avg, "AVG"), targetType.precision, targetType.scale)
        }
        else -> Datum.decimal(checkDecimalResult(bigDecimalOf(sum).divide(bigDecimalOf(count), MATH_CONTEXT), "AVG"))
    }
}

internal class AccumulatorAvgDouble : Accumulator() {
    private var sum: Double = 0.0
    private var count: Long = 0L
    private var init = false

    override fun nextValue(value: Datum) {
        checkIsNumberType(funcName = "AVG", value = value)
        val arg1 = value.double
        if (!init) {
            init = true
        }
        sum += arg1
        count += 1L
    }

    override fun value(): Datum = when (count) {
        0L -> Datum.nullValue(PType.doublePrecision())
        else -> Datum.doublePrecision(sum / count.toDouble())
    }
}

internal class AccumulatorAvgDynamic : Accumulator() {
    private var sum: Number? = null
    private var count: Long = 0L
    private var accumulatorType: AccumulatorType? = null

    override fun nextValue(value: Datum) {
        val v = unwrap(value)
        checkIsNumberType(funcName = "AVG", value = v)
        if (sum == null) {
            sum = when (v.type.code()) {
                PType.REAL, PType.DOUBLE -> {
                    accumulatorType = AccumulatorType.APPROX
                    0.0
                }
                else -> {
                    accumulatorType = AccumulatorType.DECIMAL
                    BigDecimal.ZERO
                }
            }
        } else {
            if (v.type.code() == PType.REAL || v.type.code() == PType.DOUBLE) {
                accumulatorType = AccumulatorType.APPROX
            }
        }
        sum = add(sum!!, v, accumulatorType!!)
        count += 1L
    }

    override fun value(): Datum = when (count) {
        0L -> Datum.nullValue(PType.dynamic())
        else -> {
            when (sum) {
                is BigDecimal -> {
                    checkDecimalResult(bigDecimalOf(sum!!).divide(bigDecimalOf(count), MATH_CONTEXT), "AVG")
                }
                is Double -> {
                    (sum!!.toDouble()) / count.toDouble()
                }
                else -> error("Sum should be BigDecimal or Double")
            }.toTargetType(PType.dynamic())
        }
    }
}
