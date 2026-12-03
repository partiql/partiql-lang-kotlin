package org.partiql.spi.internal.value.json.path

import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.internal.value.json.path.JsonPathItems.STRING_TYPES
import org.partiql.spi.internal.value.json.path.JsonPathItems.exact
import org.partiql.spi.internal.value.json.path.JsonPathItems.kind
import org.partiql.spi.internal.value.json.path.JsonPathItems.scalarNumber
import org.partiql.spi.internal.value.json.path.JsonPathItems.stringOf
import org.partiql.spi.types.PType
import org.partiql.spi.utils.IntervalUtils
import org.partiql.spi.utils.NumberUtils
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import org.partiql.spi.value.JsonKind
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import java.util.IdentityHashMap

/**
 * The item methods of SQL:2023 Subclause 9.46, General Rule 11g.ii.6, other than `.datetime()`, which the reader
 * rejects as not supported yet.
 *
 * Each conversion is the `CAST` that the General Rule names, with SQL:2023's rules for `CAST` (Subclause 6.13), and
 * PartiQL's choices where SQL leaves one open, so `.integer()` agrees with `CAST(x AS INT)` on a number:
 * - A number with a fraction rounds half to even into `INTEGER` or `BIGINT`, and a `DOUBLE PRECISION` truncates, as
 *   PartiQL's `CAST` does (IA002). Into `DECIMAL(p, s)` it rounds half up once, to scale `s`.
 * - A string must be an SQL `<signed numeric literal>` after trimming spaces, such as `' -1.5e3 '`; anything else is
 *   `22018`, a path error that lax mode can absorb. SQL:2023 also writes integers in hex, octal and binary (`0x10`,
 *   `0o17`, `0b101`, feature T661) and with underscores (`1_000`, T662). PartiQL doesn't claim either feature, so in
 *   its dialect those strings aren't numeric literals, and they are `22018` too. A numeric literal longer than
 *   [JsonTextParser.MAX_NUMBER_LENGTH] raises `JSON_LIMIT_EXCEEDED`, in both modes; any other long string is `22018`.
 * - A datetime string must be an SQL `<unquoted date string>`, `<unquoted time string>` or
 *   `<unquoted timestamp string>`, or the literal with its key word, such as `DATE '2024-01-01'`; anything else is
 *   `22007`. A timestamp has a space, not `T`, between the date and the time. Fractional seconds beyond the precision
 *   are truncated (IA002). With no precision, `TIME` has 0 and `TIMESTAMP` has 6 (Subclause 6.1).
 * - A string with no time zone can't become `TIME WITH TIME ZONE` or `TIMESTAMP WITH TIME ZONE`: SQL gives it the
 *   session's time zone, which the evaluator doesn't have yet, so `FEATURE_NOT_SUPPORTED`. The session time zone is
 *   https://github.com/partiql/partiql-lang-kotlin/issues/1858.
 *
 * Three cases raise `FEATURE_NOT_SUPPORTED`, which isn't a path error, so it depends on the data and stops a lax
 * filter too: one such string or number in a document fails the whole query until the RFC decides it. They are
 * `.time_tz()` and `.timestamp_tz()` on a string with no time zone or on a number, and `.boolean()` on `'unknown'`.
 */
internal class JsonPathMethods(private val check: (Long) -> Unit) {

    /** The ids of objects seen by `.keyvalue()` in one run of the path. */
    private val ids = IdentityHashMap<Datum, Int>()

    /**
     * Applies [method] to each item of [base]. In lax mode, [base] has already been unwrapped, except for `type` and
     * `size` (GR 11g.ii.6.A).
     */
    fun apply(method: ItemMethod, base: List<Datum>, strict: Boolean): List<Datum> = when (method) {
        ItemMethod.Type -> base.each { scalar(Datum.string(typeName(it))) }
        ItemMethod.Size -> base.each {
            if (it.jsonKind == JsonKind.ARRAY) {
                scalar(Datum.integer(it.iterator().asSequence().count()))
            } else if (strict) {
                throw PathFailure(JsonPathSqlState.ARRAY_NOT_FOUND, ".size() on ${kind(it)} in strict mode")
            } else {
                scalar(Datum.integer(1))
            }
        }
        ItemMethod.Double -> base.each { scalar(toDouble(numberOrString(it, ".double()"))) }
        ItemMethod.Ceiling -> base.each { scalar(round(number(it, ".ceiling()"), RoundingMode.CEILING)) }
        ItemMethod.Floor -> base.each { scalar(round(number(it, ".floor()"), RoundingMode.FLOOR)) }
        ItemMethod.Abs -> base.each { scalar(abs(number(it, ".abs()"))) }
        ItemMethod.KeyValue -> ArrayList<Datum>().also { out -> base.forEach { keyValue(it, out) } }
        ItemMethod.BigInt -> base.each { scalar(toInteger(numberOrString(it, ".bigint()"), PType.bigint())) }
        ItemMethod.Integer -> base.each { scalar(toInteger(numberOrString(it, ".integer()"), PType.integer())) }
        ItemMethod.Boolean -> base.each { scalar(toBoolean(it)) }
        ItemMethod.Date -> base.each { scalar(toDate(string(it, JsonPathSqlState.NON_DATE_ITEM, ".date()"))) }
        is ItemMethod.Decimal -> base.each { scalar(toDecimal(numberOrString(it, ".decimal()"), method.precision, method.scale)) }
        ItemMethod.Number -> base.each { scalar(toNumber(numberOrString(it, ".number()"))) }
        ItemMethod.String -> base.each { scalar(Datum.string(toText(it))) }
        is ItemMethod.DatetimeWithPrecision -> base.each { scalar(toDatetime(it, method.kind, method.precision)) }
    }

    /** Maps each item, checking for an interrupt on each one, as the evaluator's steps do. */
    private inline fun List<Datum>.each(f: (Datum) -> Datum): List<Datum> = map {
        check(0)
        f(it)
    }

    /**
     * GR 11g.ii.6.C.VIII, `.keyvalue()`: one object `{"key": k, "value": v, "id": n}` per member, in stored order.
     *
     * IA072: an object with repeated keys raises no error, and every member is returned (no duplicate elimination,
     * UA058), as for member steps (IA071, decided in the JSON type RFC), and because the RFC keeps every member.
     *
     * The id is "an implementation-defined exact numeric value of scale 0 that uniquely identifies" the object: here
     * an `INTEGER`, counting from 0 in the order this run of the path first meets each object.
     */
    private fun keyValue(item: Datum, out: MutableList<Datum>) {
        if (item.jsonKind != JsonKind.OBJECT) {
            throw PathFailure(JsonPathSqlState.OBJECT_NOT_FOUND, ".keyvalue() on ${kind(item)}")
        }
        val id = scalar(Datum.integer(ids.getOrPut(item) { ids.size }))
        for (m in item.fields) {
            check((out.size + 1L) * KEYVALUE_COST)
            out.add(Datum.jsonObject(listOf(Field.of("key", scalar(Datum.string(m.name))), Field.of("value", m.value), Field.of("id", id))))
        }
    }

    private companion object {
        /**
         * How many items one `.keyvalue()` result counts as against the sequence limit, [JsonPathEvaluator.MAX_ITEMS].
         * Every other method returns one item per input item, so its result is no longer than its input.
         *
         * Why a weight: the limit counts references, but `.keyvalue()` builds a new object for each member, so
         * counting it as one item would let a sequence hold about ten times the memory the limit is meant to allow.
         * Chaining the method triples the sequence each time, so 16 calls over `{"a":1}` ran out of a 1 GB heap
         * before a count of one per object reached the limit.
         *
         * Why 10: each result allocates about ten JVM objects: the object, its member list and its backing array,
         * three members and their copies in the object, and the key's string and SQL/JSON scalar (the value and the
         * id are shared). With it, one sequence holds at most 1,000,000 `.keyvalue()` objects, about 250 MB at roughly
         * 250 bytes each. It is an estimate of memory, not an exact count, so a change to how `Datum.jsonObject`
         * stores members may move it.
         */
        const val KEYVALUE_COST = 10
    }
}

/**
 * The item methods' conversions, which follow SQL:2023's `CAST` (Subclause 6.13) as the class KDoc of [JsonPathMethods]
 * says, for the query operators: `JSON_VALUE ... RETURNING` casts an item the same way (Subclause 9.48), so `.integer()`
 * and `RETURNING INT` agree. Each raises a [PathFailure] with the SQLSTATE of a failed cast.
 */
internal object JsonItemConversions {
    /** `CAST(v AS DOUBLE PRECISION)`, [v] an SQL number or string. */
    fun toDouble(v: Datum): Datum = org.partiql.spi.internal.value.json.path.toDouble(v)

    /** `CAST(v AS INTEGER)` or `CAST(v AS BIGINT)`, by [type]; [v] an SQL number or string. */
    fun toInteger(v: Datum, type: PType): Datum = org.partiql.spi.internal.value.json.path.toInteger(v, type)

    /** `CAST(v AS DECIMAL(p, s))`; [v] an SQL number or string. */
    fun toDecimal(v: Datum, precision: Int?, scale: Int?): Datum = org.partiql.spi.internal.value.json.path.toDecimal(v, precision, scale)

    /** `CAST(item AS BOOLEAN)`; [item] an SQL/JSON boolean or string. */
    fun toBoolean(item: Datum): Datum = org.partiql.spi.internal.value.json.path.toBoolean(item)

    /** `CAST(item AS VARCHAR)`'s text (Subclause 6.13 GR 12); [item] an SQL/JSON string, number or boolean. */
    fun toText(item: Datum): String = org.partiql.spi.internal.value.json.path.toText(item)

    /** `CAST(s AS DATE)`. */
    fun toDate(s: String): Datum = org.partiql.spi.internal.value.json.path.toDate(s)

    /** `CAST(item AS TIME/TIMESTAMP [WITH TIME ZONE] (precision))`; [item] an SQL/JSON string. */
    fun toDatetime(item: Datum, kind: DatetimeKind, precision: Int?): Datum =
        org.partiql.spi.internal.value.json.path.toDatetime(item, kind, precision)
}

/** GR 11g.ii.6.C.I: the name of an item's kind. */
private fun typeName(item: Datum): String = when (item.jsonKind) {
    JsonKind.NULL -> "null"
    JsonKind.ARRAY -> "array"
    JsonKind.OBJECT -> "object"
    else -> when (item.jsonScalar.type.code()) {
        PType.BOOL -> "boolean"
        PType.DATE -> "date"
        PType.TIME -> "time without time zone"
        PType.TIMEZ -> "time with time zone"
        PType.TIMESTAMP -> "timestamp without time zone"
        PType.TIMESTAMPZ -> "timestamp with time zone"
        in STRING_TYPES -> "string"
        else -> "number"
    }
}

private fun scalar(v: Datum): Datum = Datum.jsonScalar(v)

/** The SQL value of a numeric item, or `22036`. */
private fun number(item: Datum, method: String): Datum =
    scalarNumber(item) ?: throw PathFailure(JsonPathSqlState.NON_NUMERIC_ITEM, "$method on ${kind(item)}")

/** The SQL value of a numeric or string item, or `22036`. */
private fun numberOrString(item: Datum, method: String): Datum =
    scalarNumber(item) ?: stringOf(item)?.let { Datum.string(it) }
        ?: throw PathFailure(JsonPathSqlState.NON_NUMERIC_ITEM, "$method on ${kind(item)}")

/** The string of a string item, or [sqlState]. */
private fun string(item: Datum, sqlState: String, method: String): String =
    stringOf(item) ?: throw PathFailure(sqlState, "$method on ${kind(item)}")

/**
 * Subclause 6.13 GR 8b and 9b: a string cast to a number is first read as an SQL `<signed numeric literal>`, after
 * trimming spaces, and typed as that literal: `INTEGER`, `BIGINT` or `DECIMAL` if exact, `DOUBLE PRECISION` if
 * approximate, the same way a path literal or JSON number is typed.
 */
private fun literal(v: Datum): Datum {
    if (v.type.code() !in STRING_TYPES) return v
    val text = v.string.trim(' ')
    // The pattern has no repeated group, so java.util.regex doesn't recurse on a long string; a JSON string can be
    // millions of characters. Only a numeric literal past the length limit is a limit error.
    if (!SIGNED_NUMERIC_LITERAL.matches(text)) {
        throw PathFailure(JsonPathSqlState.INVALID_CHARACTER_VALUE_FOR_CAST, "the string is not a numeric literal")
    }
    JsonTextParser.checkNumberLength(text, "number length")
    return try {
        JsonTextParser.numberOf(text)
    } catch (e: PRuntimeException) {
        failure(e)
    }
}

private val SIGNED_NUMERIC_LITERAL = Regex("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?")

/** Maps a PartiQL error from a conversion to its SQLSTATE. */
private fun failure(e: PRuntimeException): Nothing = throw when (e.error.code()) {
    PError.NUMERIC_VALUE_OUT_OF_RANGE -> PathFailure(JsonPathSqlState.NUMERIC_VALUE_OUT_OF_RANGE, "a numeric value is out of range", e)
    else -> e
}

private fun outOfRange(value: Any, type: PType): Nothing =
    failure(PErrors.numericValueOutOfRangeException(JsonTextParser.numberPreview(value.toString()), type))

/** `CAST(x AS DOUBLE PRECISION)`. */
private fun toDouble(v: Datum): Datum {
    val n = literal(v)
    val d = if (n.type.code() == PType.DOUBLE) n.double else exact(n).toDouble()
    if (!d.isFinite()) outOfRange(exact(n), PType.doublePrecision())
    return Datum.doublePrecision(d)
}

/** `CAST(x AS INTEGER)` and `CAST(x AS BIGINT)`, rounding as PartiQL's `CAST` does. */
private fun toInteger(v: Datum, type: PType): Datum {
    val n = literal(v)
    val whole: BigDecimal = if (n.type.code() == PType.DOUBLE) {
        BigDecimal(n.double).setScale(0, RoundingMode.DOWN)
    } else {
        exact(n).setScale(0, RoundingMode.HALF_EVEN)
    }
    return try {
        if (type.code() == PType.INTEGER) Datum.integer(whole.intValueExact()) else Datum.bigint(whole.longValueExact())
    } catch (e: ArithmeticException) {
        outOfRange(whole, type)
    }
}

/**
 * `CAST(x AS DECIMAL [(p [, s])])`. With no precision, PartiQL's `DECIMAL` is `DECIMAL(38, 0)`. A double is first the
 * shortest decimal that reads back as it ([NumberUtils.decimalOf]), then rounded once to the scale, as PostgreSQL 17
 * and Trino 484 cast a double, so `2.675e0.decimal(3, 2)` is `2.68` and `1e23.decimal(38, 0)` is
 * `100000000000000000000000` on every JVM.
 */
private fun toDecimal(v: Datum, precision: Int?, scale: Int?): Datum {
    val n = literal(v)
    val value = if (n.type.code() == PType.DOUBLE) NumberUtils.decimalOf(n.double) else exact(n)
    val type = when {
        precision == null -> PType.decimal()
        scale == null -> PType.decimal(precision, 0)
        else -> PType.decimal(precision, scale)
    }
    // Round once, to the scale. Datum.decimal rounds to the precision first and then to the scale, so 1.0449 would
    // become 1.045 and then 1.05 for DECIMAL(4, 2).
    val rounded = value.setScale(type.scale, RoundingMode.HALF_UP)
    if (rounded.precision() > type.precision) outOfRange(rounded, type)
    return Datum.decimal(rounded, type.precision, type.scale)
}

/**
 * `.number()`: IV186 lets the implementation pick one numeric type. It is `DECIMAL`, with the precision and scale of
 * the value, so it holds exactly any number or numeric string written without an exponent. `DOUBLE PRECISION` would
 * round long numbers. A number or numeric string with an exponent is an approximate literal, whose value SQL reads as
 * `DOUBLE PRECISION` (Subclause 5.3), so `"1.00000000000000000001e0".number()` is `1.0`; that item becomes the
 * shortest decimal that reads back as its double ([NumberUtils.decimalOf]), as PostgreSQL 17 and Trino 484 convert a
 * double to a decimal, so `1e23.number()` is `100000000000000000000000` on every JVM.
 */
private fun toNumber(v: Datum): Datum {
    val n = literal(v)
    var value = if (n.type.code() == PType.DOUBLE) NumberUtils.decimalOf(n.double) else exact(n)
    if (value.scale() < 0) value = value.setScale(0)
    return Datum.decimal(value, maxOf(value.precision(), value.scale(), 1), value.scale())
}

/** `CAST(x AS BOOLEAN)`: `true` or `false` in any case, after trimming spaces. Other items are `2202V`. */
private fun toBoolean(item: Datum): Datum {
    if (item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() == PType.BOOL) return item.jsonScalar
    val s = stringOf(item) ?: throw PathFailure(JsonPathSqlState.NON_BOOLEAN_ITEM, ".boolean() on ${kind(item)}")
    return when (s.trim(' ').lowercase()) {
        "true" -> Datum.bool(true)
        "false" -> Datum.bool(false)
        // SQL casts 'unknown' to the null value, which has no SQL/JSON item, and the RFC doesn't say what it is.
        "unknown" -> throw PErrors.featureNotSupportedException("'unknown'.boolean() in an SQL/JSON path")
        else -> throw PathFailure(JsonPathSqlState.INVALID_CHARACTER_VALUE_FOR_CAST, "the string is not a boolean")
    }
}

/**
 * `.string()`: `CAST(x AS VARCHAR(ML))` (GR 11g.ii.6.C.XV). IL006 lets the implementation pick the maximum length
 * ML. The result is PartiQL's unbounded `STRING`, so no value is cut short. The text follows SQL:2023 Subclause 6.13
 * General Rule 12, which leaves nothing else open, so it can differ from PartiQL's `CAST(x AS STRING)`:
 * - an exact number is the shortest exact numeric literal with its scale, never with an exponent: `1.50`, `0.0000001`;
 * - an approximate number is `0E0` for zero, and otherwise the shortest approximate literal whose mantissa is one
 *   digit, a period and an unsigned integer: `1.5E0`, `1.0E-7`;
 * - a boolean is `TRUE` or `FALSE`.
 *
 * Other items, including datetimes, are `2202X`.
 */
private fun toText(item: Datum): String {
    stringOf(item)?.let { return it }
    if (item.jsonKind == JsonKind.SCALAR) {
        val v = item.jsonScalar
        when (v.type.code()) {
            PType.BOOL -> return if (v.boolean) "TRUE" else "FALSE"
            PType.INTEGER -> return v.int.toString()
            PType.BIGINT -> return v.long.toString()
            PType.DECIMAL -> return v.bigDecimal.toPlainString()
            PType.DOUBLE -> return approximateLiteral(v.double)
        }
    }
    throw PathFailure(JsonPathSqlState.NON_STRING_ITEM, ".string() on ${kind(item)}")
}

/** Subclause 6.13 General Rule 12b: `0E0`, or the shortest `d.dddE±n` that reads back as [d]. */
private fun approximateLiteral(d: Double): String = NumberUtils.approximateLiteral(d)

/** `CEILING(x)` and `FLOOR(x)`: an exact number keeps its type with scale 0; a double stays a double. */
private fun round(v: Datum, mode: RoundingMode): Datum = when (v.type.code()) {
    PType.DOUBLE -> Datum.doublePrecision(if (mode == RoundingMode.CEILING) Math.ceil(v.double) else Math.floor(v.double))
    PType.DECIMAL -> {
        val r = v.bigDecimal.setScale(0, mode)
        Datum.decimal(r, maxOf(v.type.precision - v.type.scale + 1, r.precision(), 1), 0)
    }
    else -> v
}

/** `ABS(x)`, keeping the type. The most negative `INTEGER` or `BIGINT` has no absolute value in its type. */
private fun abs(v: Datum): Datum = when (v.type.code()) {
    PType.INTEGER -> if (v.int == Int.MIN_VALUE) outOfRange(v.int, v.type) else Datum.integer(Math.abs(v.int))
    PType.BIGINT -> if (v.long == Long.MIN_VALUE) outOfRange(v.long, v.type) else Datum.bigint(Math.abs(v.long))
    PType.DOUBLE -> Datum.doublePrecision(Math.abs(v.double))
    PType.DECIMAL -> Datum.decimal(v.bigDecimal.abs(), v.type.precision, v.type.scale)
    else -> error("not a number: ${v.type}")
}

/** `CAST(x AS DATE)` from a string (Subclause 6.13 GR 14a). */
private fun toDate(s: String): Datum = Datum.date(parseDate(unquote(s, DATE_LITERAL)) ?: invalidDatetime())

/**
 * `.time()`, `.time_tz()`, `.timestamp()` and `.timestamp_tz()` (GR 11g.ii.6.C.XVI to XIX): `CAST` from a string.
 *
 * GR XVII and XIX accept a number as well as a string for `time_tz` and `timestamp_tz`, but SQL has no `CAST` from a
 * number to a datetime, so a number raises `FEATURE_NOT_SUPPORTED` until the RFC decides it.
 */
private fun toDatetime(item: Datum, kind: DatetimeKind, precision: Int?): Datum {
    val withZone = kind == DatetimeKind.TIME_TZ || kind == DatetimeKind.TIMESTAMP_TZ
    val time = kind == DatetimeKind.TIME || kind == DatetimeKind.TIME_TZ
    val sqlState = if (time) JsonPathSqlState.NON_TIME_ITEM else JsonPathSqlState.NON_TIMESTAMP_ITEM
    if (withZone && scalarNumber(item) != null) {
        throw PErrors.featureNotSupportedException(".${kind.name.lowercase()}() on a number in an SQL/JSON path")
    }
    val s = string(item, sqlState, ".${kind.name.lowercase()}()")
    val p = precision ?: if (time) DEFAULT_TIME_PRECISION else DEFAULT_TIMESTAMP_PRECISION
    val noZone = {
        PErrors.featureNotSupportedException(
            "a datetime string with no time zone cast to a type with one in an SQL/JSON path, which needs the session's time zone"
        )
    }
    // A value with a time zone keeps its local fields when cast to a type without one (Subclause 6.13 GR 16c).
    if (time) {
        val (local, offset) = parseTime(unquote(s, TIME_LITERAL)) ?: invalidDatetime()
        val t = truncate(local, p)
        if (!withZone) return Datum.time(t, p)
        return Datum.timez(OffsetTime.of(t, offset ?: throw noZone()), p)
    }
    val (local, offset) = parseTimestamp(unquote(s, TIMESTAMP_LITERAL)) ?: invalidDatetime()
    val t = truncate(local, p)
    if (!withZone) return Datum.timestamp(t, p)
    return Datum.timestampz(OffsetDateTime.of(t, offset ?: throw noZone()), p)
}

/** The precision of `TIME` and `TIMESTAMP` when none is given (SQL:2023 Subclause 6.1, Syntax Rule 38). */
private const val DEFAULT_TIME_PRECISION = 0
private const val DEFAULT_TIMESTAMP_PRECISION = 6

private fun invalidDatetime(): Nothing =
    throw PathFailure(JsonPathSqlState.INVALID_DATETIME_FORMAT, "the string is not a valid datetime of the type")

/** Removes a datetime literal's key word and quotes, such as `DATE '2024-01-01'`, which SQL's `CAST` also accepts. */
private fun unquote(s: String, literal: Regex): String {
    val t = s.trim(' ')
    val m = literal.matchEntire(t) ?: return t
    return m.groupValues[1].trim(' ')
}

private val DATE_LITERAL = Regex("(?i)DATE *'(.*)'")
private val TIME_LITERAL = Regex("(?i)TIME *'(.*)'")
private val TIMESTAMP_LITERAL = Regex("(?i)TIMESTAMP *'(.*)'")

private val DATE = Regex("([0-9]+)-([0-9]+)-([0-9]+)")
private val TIME = Regex("([0-9]+):([0-9]+):([0-9]+)(?:\\.([0-9]*))?(?:([+-])([0-9]+):([0-9]+))?")

/** An `<unquoted date string>`: years, months and days, each one or more digits, with years from 1 to 9999. */
private fun parseDate(s: String): LocalDate? {
    val m = DATE.matchEntire(s) ?: return null
    val (y, mo, d) = m.destructured
    return try {
        val year = y.toInt()
        if (year !in 1..9999) null else LocalDate.of(year, mo.toInt(), d.toInt())
    } catch (e: RuntimeException) {
        null // a field too large for an Int, or a date that doesn't exist
    }
}

/** An `<unquoted time string>`, and its time zone if it has one. */
private fun parseTime(s: String): Pair<LocalTime, ZoneOffset?>? {
    val m = TIME.matchEntire(s) ?: return null
    val g = m.groupValues
    return try {
        val nanos = (g[4] + "000000000").substring(0, 9).toInt()
        val local = LocalTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), nanos)
        val offset = if (g[5].isEmpty()) {
            null
        } else {
            val sign = if (g[5] == "-") -1 else 1
            ZoneOffset.ofHoursMinutes(sign * g[6].toInt(), sign * g[7].toInt())
        }
        local to offset
    } catch (e: RuntimeException) {
        null // a field out of range (DateTimeException), or too large for an Int
    }
}

/** An `<unquoted timestamp string>`: a date, one space, and a time. */
private fun parseTimestamp(s: String): Pair<LocalDateTime, ZoneOffset?>? {
    val space = s.indexOf(' ')
    if (space < 0) return null
    val date = parseDate(s.substring(0, space)) ?: return null
    val (time, offset) = parseTime(s.substring(space + 1)) ?: return null
    return LocalDateTime.of(date, time) to offset
}

/** Truncates fractional seconds to [precision] digits (IA002). */
private fun truncate(t: LocalTime, precision: Int): LocalTime = t.withNano(truncateNanos(t.nano, precision))

private fun truncate(t: LocalDateTime, precision: Int): LocalDateTime = t.withNano(truncateNanos(t.nano, precision))

private fun truncateNanos(nanos: Int, precision: Int): Int {
    val max = IntervalUtils.NANO_MAX_PRECISION
    val unit = BigInteger.TEN.pow(max - minOf(precision, max)).toInt()
    return nanos / unit * unit
}
