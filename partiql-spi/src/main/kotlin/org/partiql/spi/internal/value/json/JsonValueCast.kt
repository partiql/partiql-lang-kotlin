package org.partiql.spi.internal.value.json

import com.amazon.ionelement.api.ElementType
import com.amazon.ionelement.api.IonElementException
import com.amazon.ionelement.api.createIonElementLoader
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.utils.NumberUtils
import org.partiql.spi.value.Datum
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * `CAST(v AS t)` for `JSON_VALUE ... RETURNING t` and its `DEFAULT` literals. The JSON type RFC
 * (partiql/partiql-lang#107, "`JSON_VALUE`") casts the item "with an ordinary `CAST`", which is PartiQL's `CAST`, so this
 * follows partiql-eval's `CastTable`, which partiql-spi can't call: the same casts are defined, with the same results.
 * A test in partiql-eval compares the two over every `RETURNING` type and every kind of scalar.
 *
 * [v] is an SQL value of a type an SQL/JSON scalar holds (`STRING`, `INTEGER`, `BIGINT`, `DECIMAL`, `DOUBLE PRECISION`,
 * `BOOL` and the datetimes), not `NULL` or `MISSING`. A cast `CAST` doesn't define raises [PErrors.castUndefinedException]
 * (`UNDEFINED_CAST`), which `JSON_VALUE` reports as 2203G (SQL:2023 §9.48 GR 4b.iii.1). Among them are a string to a
 * datetime type, and a datetime to a character string type other than `STRING`, which PartiQL's `CAST` doesn't have.
 *
 * Where `CastTable` fails in a way that isn't a cast rule, this gives the result the rule implies (the `CastTable`
 * bugs are tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2050), and the partiql-eval
 * test lists each case:
 * - a `DOUBLE PRECISION` value whose magnitude fits `REAL` casts to `REAL` (`CastTable` rejects every negative value);
 * - `DOUBLE PRECISION` to `SMALLINT` checks the range (`CastTable` wraps around);
 * - a string that isn't `true` or `false` to `BOOLEAN` is 22018, and an exact number too large for `BIGINT` is 22003
 *   (`CastTable` raises `INTERNAL_ERROR`);
 * - an exact zero with a scale, such as `0.0`, is false (`CastTable` compares with the scale);
 * - `DOUBLE PRECISION` to `DECIMAL` and to a string use the shortest decimal that reads back as the double
 *   ([NumberUtils.decimalOf], [NumberUtils.castText]), so the result is the same on every JVM;
 * - `DECIMAL(p, s)` rounds once, half up, to the scale (`Datum.decimal` rounds to the precision first);
 * - `DATE` to `TIMESTAMP(p)` has the precision asked for (`CastTable` gives precision 0);
 * - `CLOB(n)` keeps at most `n` bytes of whole code points (`CastTable` keeps all of them), and a number or a
 *   boolean casts to it as `CastTable` defines (the planner rejects that `CAST`).
 */
internal object JsonValueCast {

    /** Casts [v] to [type]; see the class KDoc. */
    fun cast(v: Datum, type: PType): Datum {
        val source = v.type.code()
        return when (val target = type.code()) {
            // CAST writes a datetime only as a STRING.
            PType.STRING -> Datum.string(textOf(v))
            PType.VARCHAR, PType.CHAR, PType.CLOB -> if (source in DATETIME) undefined(v, type) else text(textOf(v), type)
            PType.BOOL -> when (source) {
                PType.BOOL -> v
                PType.INTEGER, PType.BIGINT -> Datum.bool(long(v) != 0L)
                PType.DECIMAL -> Datum.bool(v.bigDecimal.signum() != 0)
                PType.DOUBLE -> Datum.bool(v.double != 0.0)
                PType.STRING -> when (v.string.lowercase().trim()) {
                    "true" -> Datum.bool(true)
                    "false" -> Datum.bool(false)
                    else -> throw PErrors.invalidCharValueForCastException(v.string)
                }
                else -> undefined(v, type)
            }
            PType.TINYINT, PType.SMALLINT, PType.INTEGER, PType.BIGINT, PType.NUMERIC, PType.DECIMAL, PType.REAL, PType.DOUBLE ->
                number(if (source == PType.STRING) numberFromString(v.string) else v, type)
            PType.DATE -> when (source) {
                PType.DATE -> v
                PType.TIMESTAMP, PType.TIMESTAMPZ -> Datum.date(v.localDate)
                else -> undefined(v, type)
            }
            PType.TIME -> when (source) {
                PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ -> Datum.time(v.localTime, type.precision)
                else -> undefined(v, type)
            }
            PType.TIMEZ -> when (source) {
                PType.TIME -> Datum.timez(v.localTime.atOffset(ZoneOffset.UTC), type.precision)
                PType.TIMEZ -> Datum.timez(v.offsetTime, type.precision)
                else -> undefined(v, type)
            }
            PType.TIMESTAMP -> when (source) {
                PType.DATE -> Datum.timestamp(v.localDate.atTime(LocalTime.MIN), type.precision)
                PType.TIME, PType.TIMEZ -> Datum.timestamp(v.localTime.atDate(LocalDate.now()), type.precision)
                PType.TIMESTAMP, PType.TIMESTAMPZ -> Datum.timestamp(v.localDateTime, type.precision)
                else -> undefined(v, type)
            }
            PType.TIMESTAMPZ -> when (source) {
                PType.DATE -> Datum.timestampz(v.localDate.atTime(LocalTime.MIN).atOffset(ZoneOffset.UTC), type.precision)
                PType.TIME -> Datum.timestampz(v.localTime.atDate(LocalDate.now()).atOffset(ZoneOffset.UTC), type.precision)
                PType.TIMEZ -> Datum.timestampz(v.offsetTime.atDate(LocalDate.now()), type.precision)
                PType.TIMESTAMP -> Datum.timestampz(v.localDateTime.atOffset(ZoneOffset.UTC), type.precision)
                PType.TIMESTAMPZ -> Datum.timestampz(v.offsetDateTime, type.precision)
                else -> undefined(v, type)
            }
            else -> throw IllegalArgumentException("not a JSON_VALUE RETURNING type: $target")
        }
    }

    /** The text `CAST(v AS STRING)` writes. */
    private fun textOf(v: Datum): String = when (v.type.code()) {
        PType.STRING -> v.string
        PType.BOOL -> if (v.boolean) "true" else "false"
        PType.INTEGER -> v.int.toString()
        PType.BIGINT -> v.long.toString()
        PType.DECIMAL -> v.bigDecimal.toString()
        PType.DOUBLE -> NumberUtils.castText(v.double)
        PType.DATE -> v.localDate.toString()
        PType.TIME -> v.localTime.toString()
        PType.TIMEZ -> v.offsetTime.toString()
        PType.TIMESTAMP, PType.TIMESTAMPZ -> v.localDateTime.toString()
        else -> throw IllegalArgumentException("not an SQL/JSON scalar type: ${v.type}")
    }

    /**
     * A character string of [type] from [s], as `CAST` gives it: `STRING` as it is; `VARCHAR(n)` keeps the first `n`
     * code points, and `CHAR(n)` also pads with spaces to `n`. A `CLOB(n)` holds UTF-8 bytes, so it keeps the longest
     * run of whole code points whose UTF-8 is at most `n` bytes.
     */
    fun text(s: String, type: PType): Datum = when (type.code()) {
        PType.STRING -> Datum.string(s)
        PType.VARCHAR -> Datum.varchar(s, type.length)
        PType.CHAR -> Datum.character(s, type.length)
        PType.CLOB -> {
            val n = type.length
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            var end = minOf(n, bytes.size)
            // Don't split a code point: step back over UTF-8 continuation bytes.
            while (end in 1 until bytes.size && (bytes[end].toInt() and 0xC0) == 0x80) end--
            Datum.clob(if (end == bytes.size) bytes else bytes.copyOf(end), n)
        }
        else -> throw IllegalArgumentException("not a character string type: $type")
    }

    /** True if [s] fits [type] whole: `n` code points for `VARCHAR(n)` and `CHAR(n)`, `n` UTF-8 bytes for `CLOB(n)`. */
    fun fits(s: String, type: PType): Boolean = when (type.code()) {
        PType.STRING -> true
        PType.CLOB -> s.length <= type.length / 3 || s.toByteArray(StandardCharsets.UTF_8).size <= type.length
        else -> s.length <= type.length || s.codePointCount(0, s.length) <= type.length
    }

    /** A number, [v] (a number or a boolean), cast to the numeric [type]. */
    private fun number(v: Datum, type: PType): Datum {
        if (v.isNull) return Datum.nullValue(type) // a string that reads as Ion's null
        val source = v.type.code()
        if (source !in NUMERIC_SOURCES) undefined(v, type)
        return when (type.code()) {
            PType.TINYINT -> Datum.tinyint(whole(v, Byte.MIN_VALUE.toLong(), Byte.MAX_VALUE.toLong(), type).toByte())
            PType.SMALLINT -> Datum.smallint(whole(v, Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong(), type).toShort())
            PType.INTEGER -> Datum.integer(whole(v, Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong(), type).toInt())
            PType.BIGINT -> Datum.bigint(whole(v, Long.MIN_VALUE, Long.MAX_VALUE, type))
            PType.NUMERIC, PType.DECIMAL -> {
                val value = when (source) {
                    PType.BOOL -> if (v.boolean) BigDecimal.ONE else BigDecimal.ZERO
                    PType.DOUBLE -> NumberUtils.decimalOf(v.double)
                    PType.DECIMAL, PType.NUMERIC -> v.bigDecimal
                    else -> BigDecimal.valueOf(long(v))
                }
                // Rounds once, to the scale.
                val rounded = round(value, type.precision, type.scale, RoundingMode.HALF_UP) ?: throw outOfRange(value, type)
                if (type.code() == PType.NUMERIC) Datum.numeric(rounded, type.precision, type.scale) else Datum.decimal(rounded, type.precision, type.scale)
            }
            PType.REAL -> {
                val f = when (source) {
                    PType.BOOL -> if (v.boolean) 1F else 0F
                    PType.DOUBLE -> {
                        if (Math.abs(v.double) > Float.MAX_VALUE) throw outOfRange(v.double, type)
                        v.double.toFloat()
                    }
                    PType.DECIMAL, PType.NUMERIC -> v.bigDecimal.toFloat().also { if (it.isInfinite()) throw outOfRange(v.bigDecimal, type) }
                    else -> long(v).toFloat()
                }
                Datum.real(f)
            }
            else -> Datum.doublePrecision(
                when (source) {
                    PType.BOOL -> if (v.boolean) 1.0 else 0.0
                    PType.DOUBLE -> v.double
                    PType.DECIMAL, PType.NUMERIC -> v.bigDecimal.toDouble()
                    else -> long(v).toDouble()
                }
            )
        }
    }

    /**
     * An integer in [min] to [max] from [v]: an exact number rounds half to even, an approximate one truncates toward
     * zero after its range is checked, and a boolean is 1 or 0, as `CAST` does.
     */
    private fun whole(v: Datum, min: Long, max: Long, type: PType): Long = when (v.type.code()) {
        PType.BOOL -> if (v.boolean) 1 else 0
        PType.DOUBLE -> {
            val d = v.double
            if (d > max || d < min) throw outOfRange(d, type)
            d.toLong()
        }
        PType.DECIMAL, PType.NUMERIC -> {
            val r = round(v.bigDecimal, MAX_LONG_DIGITS, 0, RoundingMode.HALF_EVEN)
            if (r == null || r < BigDecimal.valueOf(min) || r > BigDecimal.valueOf(max)) throw outOfRange(v.bigDecimal, type)
            r.toLong()
        }
        else -> long(v).also { if (it < min || it > max) throw outOfRange(it, type) }
    }

    /**
     * [value] rounded to [scale] with [mode], `HALF_UP` or `HALF_EVEN`, or null if that takes more than [precision]
     * digits. A string such as `1d99999999` is a short decimal with a huge exponent, and `setScale` computes every digit
     * the exponent stands for, so this checks the magnitude first.
     */
    private fun round(value: BigDecimal, precision: Int, scale: Int, mode: RoundingMode): BigDecimal? {
        // Unless value is zero, 10^(digits - 1) <= |value| < 10^digits.
        val digits = value.precision().toLong() - value.scale()
        return when {
            value.signum() == 0 || digits < -scale -> BigDecimal.ZERO.setScale(scale) // under a tenth of the last place
            digits > precision - scale -> null
            else -> value.setScale(scale, mode).takeIf { it.precision() <= precision }
        }
    }

    private fun long(v: Datum): Long = when (v.type.code()) {
        PType.INTEGER -> v.int.toLong()
        PType.BIGINT -> v.long
        else -> throw IllegalArgumentException("not an integer: ${v.type}")
    }

    /**
     * A string read as a number, as `CAST` reads it: Ion's numeric syntax after leading zeros are dropped, so `'0x10'`
     * is 16, `'1_000'` is 1000 and `'1e3'` is a double. Anything else is 22018.
     */
    private fun numberFromString(s: String): Datum {
        val ion = try {
            createIonElementLoader().loadSingleElement(normalize(s))
        } catch (e: IonElementException) {
            throw PErrors.invalidCharValueForCastException(s)
        }
        if (ion.isNull) return Datum.nullValue()
        return when (ion.type) {
            ElementType.INT -> Datum.numeric(ion.bigIntegerValue.toBigDecimal())
            ElementType.FLOAT -> Datum.doublePrecision(ion.doubleValue)
            ElementType.DECIMAL -> Datum.decimal(ion.decimalValue)
            else -> throw PErrors.invalidCharValueForCastException(s)
        }
    }

    /** Drops a `+` and leading zeros, which Ion's syntax doesn't take, as `CAST` does. */
    private fun normalize(s: String): String {
        fun Char.isSign() = this == '-' || this == '+'
        fun Char.isRadixMarker() = lowercaseChar() == 'x' || lowercaseChar() == 'b'
        if (s.isEmpty()) return s
        if ((s.length >= 2 && s[1].isRadixMarker()) || (s.length >= 3 && s[0].isSign() && s[2].isRadixMarker())) {
            return if (s[0] == '+') s.drop(1) else s
        }
        val negative = s[0] == '-'
        val start = if (s[0].isSign()) 1 else 0
        var drop = start
        while (drop < s.length && s[drop] == '0') drop++
        return when {
            drop == s.length -> "0"
            drop == 0 -> s
            drop == 1 && negative -> s
            drop > 1 && negative -> "-" + s.drop(drop)
            else -> s.drop(drop)
        }
    }

    private fun undefined(v: Datum, type: PType): Nothing = throw PErrors.castUndefinedException(v.type, type)

    private fun outOfRange(value: Any, type: PType): PRuntimeException =
        PErrors.numericValueOutOfRangeException(JsonTextParser.numberPreview(value.toString()), type)

    /** The digits of `Long.MAX_VALUE`. */
    private const val MAX_LONG_DIGITS = 19

    private val DATETIME = setOf(PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ)

    private val NUMERIC_SOURCES = setOf(PType.BOOL, PType.INTEGER, PType.BIGINT, PType.NUMERIC, PType.DECIMAL, PType.DOUBLE)
}
