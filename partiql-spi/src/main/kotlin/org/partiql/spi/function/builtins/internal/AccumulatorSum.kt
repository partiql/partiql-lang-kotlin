package org.partiql.spi.function.builtins.internal

import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils.checkIsNumberType
import org.partiql.spi.utils.FunctionUtils.unwrap
import org.partiql.spi.utils.NumberUtils.AccumulatorType
import org.partiql.spi.utils.NumberUtils.MATH_CONTEXT
import org.partiql.spi.utils.NumberUtils.add
import org.partiql.spi.utils.NumberUtils.bigDecimalOf
import org.partiql.spi.utils.NumberUtils.checkDecimalResult
import org.partiql.spi.utils.NumberUtils.doubleValue
import org.partiql.spi.utils.NumberUtils.longValue
import org.partiql.spi.utils.NumberUtils.numberValue
import org.partiql.spi.utils.NumberUtils.toTargetType
import org.partiql.spi.value.Datum
import java.math.BigDecimal

internal class AccumulatorSumBigInt : Accumulator() {
    var sum: Long = 0L
    var init = false
    override fun nextValue(value: Datum) {
        checkIsNumberType(funcName = "SUM", value = value)
        if (!init) {
            init = true
        }
        val longValue = value.longValue()
        sum = try {
            Math.addExact(sum, longValue)
        } catch (e: ArithmeticException) {
            // In case of overflow, give a data exception
            throw PErrors.numericValueOutOfRangeException("$sum + $longValue", PType.bigint())
        }
    }

    override fun value(): Datum {
        return if (init) Datum.bigint(sum) else Datum.nullValue(PType.bigint())
    }
}

internal class AccumulatorSumDecimal(
    private val targetType: PType = PType.dynamic()
) : Accumulator() {
    var sum: BigDecimal = BigDecimal.ZERO
    var init = false

    override fun nextValue(value: Datum) {
        checkIsNumberType(funcName = "SUM", value = value)
        if (!init) {
            init = true
        }
        val arg1 = bigDecimalOf(value.numberValue(), MATH_CONTEXT)
        sum = sum.add(arg1) // exact, checked once in value()
    }

    override fun value(): Datum {
        if (!init) return Datum.nullValue(targetType)
        val result = checkDecimalResult(sum, "SUM")
        return when (targetType.code()) {
            PType.DECIMAL -> Datum.decimal(result, targetType.precision, targetType.scale)
            else -> result.toTargetType(targetType)
        }
    }
}

internal class AccumulatorSumDouble : Accumulator() {
    var sum: Double = 0.0
    var init = false
    override fun nextValue(value: Datum) {
        checkIsNumberType(funcName = "SUM", value = value)
        if (!init) {
            init = true
        }
        val arg1 = value.doubleValue()
        sum += arg1
    }

    override fun value(): Datum {
        return if (init) Datum.doublePrecision(sum) else Datum.nullValue(PType.doublePrecision())
    }
}

internal class AccumulatorSumDynamic : Accumulator() {
    var sum: Number? = null
    private var accumulatorType: AccumulatorType? = null

    override fun nextValue(value: Datum) {
        val v = unwrap(value)
        checkIsNumberType(funcName = "SUM", value = v)
        // Initialize `sum` and `accumulatorType`
        if (sum == null) {
            sum = when (v.type.code()) {
                PType.TINYINT, PType.SMALLINT, PType.INTEGER -> {
                    accumulatorType = AccumulatorType.INTEGRAL
                    0L
                }
                PType.REAL, PType.DOUBLE -> {
                    accumulatorType = AccumulatorType.APPROX
                    0.0
                }
                PType.BIGINT, PType.DECIMAL, PType.NUMERIC -> {
                    accumulatorType = AccumulatorType.DECIMAL
                    BigDecimal.ZERO
                }
                else -> error("Unexpected type: ${v.type}")
            }
        } else {
            // Update our `accumulatorType` if v is decimal or approximate
            when (v.type.code()) {
                PType.REAL, PType.DOUBLE -> {
                    accumulatorType = AccumulatorType.APPROX
                }
                PType.BIGINT, PType.DECIMAL, PType.NUMERIC -> {
                    if (accumulatorType!! != AccumulatorType.APPROX) {
                        accumulatorType = AccumulatorType.DECIMAL
                    }
                }
            }
        }
        sum = add(sum!!, v, accumulatorType!!)
    }

    override fun value(): Datum {
        val sum = sum ?: return Datum.nullValue(PType.dynamic())
        return (if (sum is BigDecimal) checkDecimalResult(sum, "SUM") else sum).toTargetType(PType.dynamic())
    }
}
