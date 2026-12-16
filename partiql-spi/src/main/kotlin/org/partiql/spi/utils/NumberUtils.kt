package org.partiql.spi.utils

/*
 * Copyright 2019 Amazon.com, Inc. or its affiliates.  All rights reserved.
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

import com.amazon.ion.Decimal
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

internal object NumberUtils {
    // TODO should this be configurable?
    internal val MATH_CONTEXT = MathContext(38, RoundingMode.HALF_EVEN)

    /**
     * The decimal value of a finite double: the decimal with the fewest significant digits that reads back as [value],
     * and of two with that many digits, the one nearer its exact value. This is how PostgreSQL 17 and Trino 484 turn a
     * double into a decimal (`1e23` is `100000000000000000000000`, `0.1` is `0.1`), and what Java 19's `Double.toString`
     * prints. `BigDecimal.valueOf(Double)` and Kotlin's `toBigDecimal()` go through `Double.toString`, which isn't always
     * the shortest before Java 19: on Java 11 and 17, `1e23` prints as `9.999999999999999E22`, so the result would depend
     * on the JVM.
     *
     * The decimals that read back as a double form one interval around its exact value. So if any decimal with `p` significant
     * digits is in it, so is one of the two `p`-digit neighbors of the exact value, the one just below or just above, and
     * trying both for `p` from 1 up finds the shortest. Trying only the nearer one misses cases: for
     * `5.6843418860808015E-14`, 16 digits round half-even down to a decimal that doesn't read back, while the one above,
     * `5.684341886080802E-14`, does. Seventeen digits always read back.
     */
    internal fun decimalOf(value: Double): BigDecimal {
        require(value.isFinite()) { "not a finite double: $value" }
        if (value == 0.0) return BigDecimal.ZERO
        val d = Math.abs(value)
        val exact = BigDecimal(d)
        for (p in 1..17) {
            val below = exact.round(MathContext(p, RoundingMode.DOWN))
            val above = exact.round(MathContext(p, RoundingMode.UP))
            val fits = listOf(below, above).filter { it.toDouble() == d }
            if (fits.isNotEmpty()) {
                val shortest = fits.minWith(compareBy<BigDecimal> { (it - exact).abs() }.thenBy { it.unscaledValue().testBit(0) })
                    .stripTrailingZeros()
                return if (value < 0) shortest.negate() else shortest
            }
        }
        error("17 significant digits always read back as a double")
    }

    /**
     * A finite double as PartiQL's `CAST(x AS STRING)` writes it: `Double.toString`'s format, with [decimalOf]'s digits,
     * so the text is the same on every JVM. `Double.toString` writes plain digits with at least one after the period
     * for a magnitude from 10^-3 up to 10^7 (`1000.0`, `0.001`), and otherwise one digit, a period, digits and an
     * exponent (`1.0E7`, `1.5E-4`). Its digits are the shortest that read back only from Java 19 on, so on Java 11 and
     * 17 `CAST(1e23 AS STRING)` is `9.999999999999999E22`; this writes `1.0E23`, as Java 19 and later do.
     */
    internal fun castText(value: Double): String {
        if (value == 0.0) return if (1.0 / value < 0) "-0.0" else "0.0"
        val magnitude = Math.abs(value)
        val shortest = decimalOf(magnitude)
        val sign = if (value < 0) "-" else ""
        if (magnitude >= 1e-3 && magnitude < 1e7) {
            val plain = shortest.toPlainString()
            return sign + if (plain.contains('.')) plain else "$plain.0"
        }
        return sign + scientific(shortest)
    }

    /**
     * A finite double as SQL:2023's approximate numeric literal (Subclause 6.13, General Rule 12b): `0E0` for zero, and
     * otherwise the shortest literal whose mantissa is one digit, a period and an unsigned integer, such as `1.5E0` or
     * `-1.0E-7`. Its digits are [decimalOf]'s, so it reads back as the same double on every JVM. It is also valid JSON
     * text for a number, which reads back as `DOUBLE PRECISION` because it has an exponent.
     */
    internal fun approximateLiteral(value: Double): String {
        if (value == 0.0) return "0E0"
        return (if (value < 0) "-" else "") + scientific(decimalOf(Math.abs(value)))
    }

    /** A positive decimal as one digit, a period, at least one more digit and an exponent: `1.0E23`, `1.5E-4`. */
    private fun scientific(d: BigDecimal): String {
        val digits = d.unscaledValue().toString()
        val exponent = digits.length - 1 - d.scale()
        return "${digits[0]}.${digits.substring(1).ifEmpty { "0" }}E$exponent"
    }

    /**
     * Checks the result of SUM or AVG over decimals, which add exactly. A result that needs more than 38 digits raises
     * the same NUMERIC_VALUE_OUT_OF_RANGE as `+`, instead of being rounded to 38 digits. Only the result is checked, not
     * each partial sum, so the order of the rows doesn't matter (SQL:2023 §10.9 General Rule 7.d.vi, data exception
     * 22003).
     */
    internal fun checkDecimalResult(result: BigDecimal, function: String): BigDecimal {
        val digits = maxOf(result.precision(), result.precision() - result.scale()) // a negative scale adds integer digits
        if (digits > MATH_CONTEXT.precision) {
            throw PErrors.numericValueOutOfRangeException("$function = $result", PType.decimal(MATH_CONTEXT.precision, result.scale().coerceIn(0, MATH_CONTEXT.precision)))
        }
        return result
    }

    /**
     * Creates a DECIMAL [Datum] whose type is the smallest well-formed DECIMAL(precision, scale) that holds [value]
     * exactly. java.math.BigDecimal may report a precision below its scale (for magnitude < 1 values such as 0.001)
     * or a negative scale (e.g. 1E+3), neither of which is a valid DECIMAL type.
     */
    internal fun toDecimalDatum(value: BigDecimal): Datum {
        val scale = maxOf(value.scale(), 0)
        val precision = maxOf(maxOf(value.precision() - value.scale(), 0) + scale, 1)
        return Datum.decimal(value, precision, scale)
    }

    /**
     * Factory function to create a [BigDecimal] using correct precision, use it in favor of native BigDecimal constructors
     * and factory methods
     */
    internal fun bigDecimalOf(num: Number, mc: MathContext = MATH_CONTEXT): BigDecimal = when (num) {
        is Decimal -> num
        is Int -> BigDecimal(num, mc)
        is Long -> BigDecimal(num, mc)
        is Float -> BigDecimal(num.toDouble(), mc)
        is Double -> BigDecimal(num, mc)
        is BigInteger -> BigDecimal(num, mc)
        is BigDecimal -> num
        else -> throw IllegalArgumentException("Unsupported number type: $num, ${num.javaClass}")
    }

    /**
     * TODO figure out if this is actually correct? Especially when dealing with floating point numbers
     * This should handle Byte, Short, Int, Long, BigInteger, Float, Double, BigDecimal
     */
    private val CONVERSION_MAP = mapOf<Set<Class<*>>, Class<out Number>>(
        // BYTE
        setOf(Byte::class.javaObjectType, Byte::class.javaObjectType) to Byte::class.javaObjectType,
        setOf(Byte::class.javaObjectType, Short::class.javaObjectType) to Short::class.javaObjectType,
        setOf(Byte::class.javaObjectType, Int::class.javaObjectType) to Int::class.javaObjectType,
        setOf(Byte::class.javaObjectType, Long::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Byte::class.javaObjectType, BigInteger::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(Byte::class.javaObjectType, Float::class.javaObjectType) to Float::class.javaObjectType,
        setOf(Byte::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Byte::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // SHORT
        setOf(Short::class.javaObjectType, Byte::class.javaObjectType) to Short::class.javaObjectType,
        setOf(Short::class.javaObjectType, Short::class.javaObjectType) to Short::class.javaObjectType,
        setOf(Short::class.javaObjectType, Int::class.javaObjectType) to Int::class.javaObjectType,
        setOf(Short::class.javaObjectType, Long::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Short::class.javaObjectType, BigInteger::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(Short::class.javaObjectType, Float::class.javaObjectType) to Float::class.javaObjectType,
        setOf(Short::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Short::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // INT
        setOf(Int::class.javaObjectType, Byte::class.javaObjectType) to Int::class.javaObjectType,
        setOf(Int::class.javaObjectType, Short::class.javaObjectType) to Int::class.javaObjectType,
        setOf(Int::class.javaObjectType, Int::class.javaObjectType) to Int::class.javaObjectType,
        setOf(Int::class.javaObjectType, Long::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Int::class.javaObjectType, BigInteger::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(Int::class.javaObjectType, Float::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Int::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Int::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // LONG
        setOf(Long::class.javaObjectType, Byte::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Long::class.javaObjectType, Short::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Long::class.javaObjectType, Int::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Long::class.javaObjectType, Long::class.javaObjectType) to Long::class.javaObjectType,
        setOf(Long::class.javaObjectType, BigInteger::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(Long::class.javaObjectType, Float::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Long::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Long::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // FLOAT
        setOf(Float::class.javaObjectType, Byte::class.javaObjectType) to Float::class.javaObjectType,
        setOf(Float::class.javaObjectType, Short::class.javaObjectType) to Float::class.javaObjectType,
        setOf(Float::class.javaObjectType, Int::class.javaObjectType) to Float::class.javaObjectType,
        setOf(Float::class.javaObjectType, Long::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Float::class.javaObjectType, BigInteger::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Float::class.javaObjectType, Float::class.javaObjectType) to Float::class.javaObjectType,
        setOf(Float::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Float::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // DOUBLE
        setOf(Double::class.javaObjectType, Byte::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, Short::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, Int::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, Long::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, BigInteger::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, Float::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(Double::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // BIG INTEGER
        setOf(BigInteger::class.javaObjectType, Byte::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, Short::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, Int::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, Long::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, BigInteger::class.javaObjectType) to BigInteger::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, Float::class.javaObjectType) to Double::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, Double::class.javaObjectType) to Double::class.javaObjectType,
        setOf(BigInteger::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
        // BIG DECIMAL
        setOf(BigDecimal::class.javaObjectType, Byte::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, Short::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, Int::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, Long::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, BigInteger::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, Float::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, Double::class.javaObjectType) to BigDecimal::class.javaObjectType,
        setOf(BigDecimal::class.javaObjectType, BigDecimal::class.javaObjectType) to BigDecimal::class.javaObjectType,
    )

    private val CONVERTERS = mapOf<Class<*>, (Number) -> Number>(
        Byte::class.javaObjectType to Number::toByte,
        Short::class.javaObjectType to Number::toShort,
        Int::class.javaObjectType to Number::toInt,
        Long::class.javaObjectType to Number::toLong,
        Float::class.javaObjectType to Number::toFloat,
        Double::class.javaObjectType to Number::toDouble,
        BigInteger::class.javaObjectType to { num ->
            when (num) {
                is Byte -> num.toInt().toBigInteger()
                is Short -> num.toInt().toBigInteger()
                is Int -> num.toBigInteger()
                is Long -> num.toBigInteger()
                is BigInteger -> num
                else -> throw IllegalArgumentException(
                    "Unsupported number for BigInteger conversion: $num"
                )
            }
        },
        BigDecimal::class.java to { num ->
            when (num) {
                is Byte -> bigDecimalOf(num)
                is Short -> bigDecimalOf(num)
                is Int -> bigDecimalOf(num)
                is Long -> bigDecimalOf(num)
                is Float -> bigDecimalOf(num)
                is Double -> bigDecimalOf(num)
                is BigDecimal -> bigDecimalOf(num)
                is BigInteger -> bigDecimalOf(num)
                else -> throw IllegalArgumentException(
                    "Unsupported number for decimal conversion: $num (${num.javaClass.simpleName})"
                )
            }
        }
    )

    internal fun Number.isZero() = when (this) {
        is Byte -> this.toInt() == 0
        is Short -> this.toInt() == 0
        is Int -> this == 0
        is Long -> this == 0L
        is Float -> this == 0.0f || this == -0.0f
        is Double -> this == 0.0 || this == -0.0
        is BigDecimal -> this.signum() == 0
        is BigInteger -> this.signum() == 0
        else -> throw IllegalStateException("$this (${this.javaClass.simpleName})")
    }

    @Suppress("UNCHECKED_CAST")
    /** Provides a narrowing or widening operator on supported numbers. */
    private fun <T> Number.coerce(type: Class<T>): T where T : Number {
        val conv = CONVERTERS[type] ?: throw IllegalArgumentException("No converter for $type")
        return conv(this) as T
    }

    /**
     * Implements a very simple number tower to convert two numbers to their arithmetic
     * compatible type.
     *
     * This is only supported on limited types needed by the expression system.
     */
    private fun coerceNumbers(first: Number, second: Number): Pair<Number, Number> {
        fun typeFor(n: Number): Class<*> = if (n is Decimal) {
            BigDecimal::class.javaObjectType
        } else {
            n.javaClass
        }

        val type = CONVERSION_MAP[setOf(typeFor(first), typeFor(second))]
            ?: throw IllegalArgumentException("No coercion support for ${typeFor(first)} to ${typeFor(second)}")

        return Pair(first.coerce(type), second.coerce(type))
    }

    internal operator fun Number.compareTo(other: Number): Int {
        val (first, second) = coerceNumbers(this, other)
        return when (first) {
            is Byte -> first.compareTo(second as Byte)
            is Short -> first.compareTo(second as Short)
            is Int -> first.compareTo(second as Int)
            is Long -> first.compareTo(second as Long)
            is Float -> first.compareTo(second as Float)
            is Double -> first.compareTo(second as Double)
            is BigDecimal -> first.compareTo(second as BigDecimal)
            is BigInteger -> first.compareTo(second as BigInteger)
            else -> throw IllegalStateException()
        }
    }

    internal fun Int.byteOverflows() = this < Byte.MIN_VALUE || this > Byte.MAX_VALUE

    internal fun Int.shortOverflows() = this < Short.MIN_VALUE || this > Short.MAX_VALUE

    internal fun Datum.longValue(): Long = when (this.type.code()) {
        PType.VARIANT -> this.lower().longValue()
        PType.TINYINT -> this.byte.toLong()
        PType.SMALLINT -> this.short.toLong()
        PType.INTEGER -> this.int.toLong()
        PType.BIGINT -> this.long
        else -> error("Cannot convert Datum ($this) to long.")
    }

    internal fun Datum.doubleValue(): Double = when (this.type.code()) {
        PType.VARIANT -> this.lower().doubleValue()
        PType.TINYINT -> this.byte.toDouble()
        PType.SMALLINT -> this.short.toDouble()
        PType.INTEGER -> this.int.toDouble()
        PType.BIGINT -> this.long.toDouble()
        PType.NUMERIC -> this.bigDecimal.toDouble()
        PType.REAL -> this.float.toDouble()
        PType.DOUBLE -> this.double
        PType.DECIMAL -> this.bigDecimal.toDouble()
        else -> error("Cannot convert Datum ($this) to double.")
    }

    internal fun Datum.numberValue(): Number = when (this.type.code()) {
        PType.VARIANT -> this.lower().numberValue()
        PType.TINYINT -> this.byte
        PType.SMALLINT -> this.short
        PType.INTEGER -> this.int
        PType.BIGINT -> this.long
        PType.NUMERIC -> this.bigDecimal
        PType.REAL -> this.float
        PType.DOUBLE -> this.double
        PType.DECIMAL -> this.bigDecimal
        else -> error("Cannot convert Datum ($this) to number.")
    }

    internal fun PType.isNumber(): Boolean = when (this.code()) {
        PType.INTEGER,
        PType.TINYINT,
        PType.SMALLINT,
        PType.BIGINT,
        PType.NUMERIC,
        PType.REAL,
        PType.DOUBLE,
        PType.DECIMAL,
        -> true
        else -> false
    }

    /**
     * This is specifically for SUM/AVG
     */
    internal fun Number.toTargetType(type: PType): Datum = when (type.code()) {
        PType.DYNAMIC -> this.toDatum()
        PType.REAL -> Datum.real(this.toFloat())
        PType.DOUBLE -> Datum.doublePrecision(this.toDouble())
        PType.DECIMAL -> {
            when (this) {
                is BigDecimal -> toDecimalDatum(this)
                is BigInteger -> toDecimalDatum(this.toBigDecimal())
                else -> toDecimalDatum(BigDecimal.valueOf(this.toDouble()))
            }
        }
        PType.TINYINT -> Datum.tinyint(this.toByte())
        PType.SMALLINT -> Datum.smallint(this.toShort())
        PType.INTEGER -> Datum.integer(this.toInt())
        PType.BIGINT -> Datum.bigint(this.toLong())
        PType.NUMERIC -> when (this) {
            is BigInteger -> Datum.numeric(this.toBigDecimal())
            is BigDecimal -> Datum.numeric(this)
            else -> Datum.numeric(BigDecimal.valueOf(this.toLong()))
        }
        else -> TODO("Unsupported target type $type")
    }

    private fun Number.toDatum(): Datum = when (this) {
        is Int -> Datum.integer(this)
        is Long -> Datum.bigint(this)
        is Double -> Datum.doublePrecision(this)
        is BigDecimal -> toDecimalDatum(this)
        is BigInteger -> Datum.numeric(this.toBigDecimal())
        else -> TODO("Could not convert $this to PartiQL Value")
    }

    // Enum for distinguishing between the different numerical accumulators. Otherwise, could use PType, but it may be
    // prone to error in the casing.
    internal enum class AccumulatorType {
        INTEGRAL,
        DECIMAL,
        APPROX
    }

    // If types of the current sum and value are dynamic, use this function with the given `AccumulatorType`.
    fun add(curSum: Number, value: Datum, type: AccumulatorType): Number {
        return when (type) {
            AccumulatorType.INTEGRAL -> {
                val arg0 = curSum.toLong()
                val arg1 = value.longValue()
                try {
                    Math.addExact(arg0, arg1)
                } catch (e: ArithmeticException) {
                    // In case of overflow, give a data exception
                    throw PErrors.numericValueOutOfRangeException("$arg0 + $arg1", PType.bigint())
                }
            }
            AccumulatorType.DECIMAL -> {
                val arg0 = bigDecimalOf(curSum)
                val arg1 = bigDecimalOf(value.numberValue())
                arg0.add(arg1) // exact, checked once in value()
            }
            AccumulatorType.APPROX -> {
                val arg0 = curSum.toDouble()
                val arg1 = value.doubleValue()
                arg0 + arg1
            }
        }
    }
}
