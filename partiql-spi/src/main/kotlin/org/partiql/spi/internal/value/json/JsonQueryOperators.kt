package org.partiql.spi.internal.value.json

import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.value.json.path.DatetimeKind
import org.partiql.spi.internal.value.json.path.JsonItemConversions
import org.partiql.spi.internal.value.json.path.JsonPathEvaluator
import org.partiql.spi.internal.value.json.path.JsonPathResult
import org.partiql.spi.internal.value.json.path.JsonPathSqlState
import org.partiql.spi.internal.value.json.path.JsonPaths
import org.partiql.spi.internal.value.json.path.PathFailure
import org.partiql.spi.types.PType
import org.partiql.spi.utils.NumberUtils
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import java.nio.charset.StandardCharsets

/**
 * `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` (SQL:2023 Subclauses 6.28, 6.35 and 8.23), as the JSON type RFC
 * (partiql/partiql-lang#107, "Querying JSON") specifies them. The hidden functions in `FnJsonQueryOperators` call it.
 *
 * Each run follows §9.47 ("Processing `<JSON API common syntax>`"): the context item and the `PASSING` arguments become
 * SQL/JSON items, the path runs, and the result is a status and a sequence. Then the operator's own rules apply:
 * §9.48 for `JSON_VALUE`, §9.44 (a `JSON` result) or §9.49 (a string result) for `JSON_QUERY`, and §8.23 for
 * `JSON_EXISTS`. Every exception condition inside an operator is a status that goes to its `ON EMPTY` or `ON ERROR`
 * behavior, in both execution modes, as the RFC says ("Errors go to `ON ERROR`"). `ERROR ON ERROR` and
 * `ERROR ON EMPTY` aren't built yet: the planner rejects them with `FEATURE_NOT_SUPPORTED`, so no behavior here raises
 * a status. A limit, an interrupt and a part that isn't supported yet are not statuses: they are raised as they are.
 *
 * The constant parts of a call come from the planner as strings (the behavior, wrapper and quotes names below), and
 * the path is compiled once per call site and cached on the function instance ([Site]).
 */
internal object JsonQueryOperators {

    // Names of the behaviors, wrappers and quotes, as the planner passes them.
    const val NULL = "NULL"
    const val DEFAULT = "DEFAULT"
    const val EMPTY_ARRAY = "EMPTY_ARRAY"
    const val EMPTY_OBJECT = "EMPTY_OBJECT"
    const val TRUE = "TRUE"
    const val FALSE = "FALSE"
    const val UNKNOWN = "UNKNOWN"
    const val WITHOUT = "WITHOUT"
    const val CONDITIONAL = "CONDITIONAL"
    const val UNCONDITIONAL = "UNCONDITIONAL"
    const val KEEP = "KEEP"
    const val OMIT = "OMIT"

    /** A compiled call site: the path, read once with its `PASSING` names ([JsonPaths.compile]). */
    class Site(val path: String, val names: List<String>) {
        val evaluator = JsonPathEvaluator(JsonPaths.compile(path, names))
    }

    /** The `PASSING` arguments of one row: names as written, values, and whether each has `FORMAT JSON`. */
    class Passing(val names: List<String>, val values: List<Datum>, val formatJson: List<Boolean>)

    /**
     * §9.47: runs the path over the context item [input] (not SQL `NULL` or `MISSING`, which the operators handle
     * first) with the [passing] arguments, and returns the SQL/JSON sequence. A failed parse of JSON text, here or in
     * a `PASSING FORMAT JSON` argument, and every path error, is a [PathFailure] with its SQLSTATE.
     */
    fun run(site: Site, input: Datum, passing: Passing): List<Datum> {
        val item = contextItem(input)
        val variables = HashMap<String, List<Datum>>()
        for (i in passing.names.indices) {
            variables[passing.names[i]] = variable(passing.values[i], passing.formatJson[i])
        }
        return when (val result = site.evaluator.evaluate(item, variables)) {
            is JsonPathResult.Sequence -> result.items
            is JsonPathResult.Failure -> throw PathFailure(result.sqlState, result.reason, result.cause)
        }
    }

    /**
     * The context item (§10.14, the RFC's "Inputs"): a value of type `JSON` as it is, and a string parsed as JSON text
     * first (IA050). A value of another type is only possible when the input's type isn't known at compile time: it is
     * [PError.TYPE_UNEXPECTED], which is `MISSING` in permissive mode and an error in type checking mode.
     */
    private fun contextItem(input: Datum): Datum = when (input.type.code()) {
        PType.JSON -> input
        PType.STRING, PType.VARCHAR, PType.CHAR, PType.CLOB -> parse(input)
        else -> throw PErrors.unexpectedTypeException(input.type, listOf(PType.string(), PType.json()))
    }

    /** Parses a string as JSON text. Invalid text is status 22032; a parser limit is raised as it is. */
    private fun parse(text: Datum): Datum = try {
        if (text.type.code() == PType.CLOB) JsonTextParser.parseUtf8(text.bytes, false) else JsonTextParser.parse(text.string, false)
    } catch (e: PRuntimeException) {
        if (e.error.code() != PError.INVALID_JSON_TEXT) throw e
        throw PathFailure(JsonPathSqlState.INVALID_JSON_TEXT, "the input is not valid JSON text", e)
    }

    /**
     * A `PASSING` argument as an SQL/JSON sequence (§9.47 General Rule 11b, the RFC's "`PASSING`"):
     * - a value of type `JSON` is the item itself, and an SQL `NULL` of type `JSON` is the empty sequence, as for the
     *   result of a constructor or `JSON_QUERY`;
     * - with `FORMAT JSON`, a string is parsed as JSON text, and SQL `NULL` is the empty sequence;
     * - without it, SQL `NULL` is SQL/JSON null, and a string, number, boolean or datetime is an SQL/JSON scalar of that
     *   value ([scalarOf]);
     * - another SQL type is cast to `STRING` first (IV165), but PartiQL has no `CAST` to `STRING` from the others it
     *   has, such as an interval, so they raise `FEATURE_NOT_SUPPORTED`;
     * - `MISSING`, a tuple, an array, a bag and an Ion value are "not specified yet" in the RFC: `FEATURE_NOT_SUPPORTED`.
     */
    private fun variable(value: Datum, formatJson: Boolean): List<Datum> {
        if (value.isMissing) throw PErrors.featureNotSupportedException("PASSING MISSING to an SQL/JSON path")
        if (value.type.code() == PType.JSON) return if (value.isNull) emptyList() else listOf(value)
        if (formatJson) {
            if (value.isNull) return emptyList()
            if (value.type.code() in TEXT) return listOf(parse(value))
        }
        if (value.isNull) return listOf(Datum.jsonNull())
        return listOf(scalarOf(value) ?: throw PErrors.featureNotSupportedException("PASSING a value of type ${value.type} to an SQL/JSON path"))
    }

    /**
     * An SQL value as an SQL/JSON scalar of that value, or null if it isn't a string, number, boolean or datetime.
     * [Datum.jsonScalar] holds `STRING`, `INTEGER`, `BIGINT`, `DECIMAL`, `DOUBLE PRECISION`, `BOOL` and the datetimes,
     * so a `CHAR`, `VARCHAR` or `CLOB` becomes its string, a `TINYINT` or `SMALLINT` an `INTEGER`, a `NUMERIC` a
     * `DECIMAL`, and a `REAL` the `DOUBLE PRECISION` with the same value; each keeps its value exactly. Infinity and
     * NaN, which JSON has no number for, raise `FEATURE_NOT_SUPPORTED`, since the RFC doesn't say what they give here.
     */
    fun scalarOf(value: Datum): Datum? = when (value.type.code()) {
        PType.STRING, PType.INTEGER, PType.BIGINT, PType.DECIMAL, PType.BOOL,
        PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ -> Datum.jsonScalar(value)
        PType.CHAR, PType.VARCHAR -> Datum.jsonScalar(Datum.string(value.string))
        PType.CLOB -> Datum.jsonScalar(Datum.string(String(value.bytes, StandardCharsets.UTF_8)))
        PType.TINYINT -> Datum.jsonScalar(Datum.integer(value.byte.toInt()))
        PType.SMALLINT -> Datum.jsonScalar(Datum.integer(value.short.toInt()))
        PType.NUMERIC -> Datum.jsonScalar(Datum.decimal(value.bigDecimal, value.type.precision, value.type.scale))
        PType.REAL, PType.DOUBLE -> {
            val d = if (value.type.code() == PType.REAL) value.float.toDouble() else value.double
            if (!d.isFinite()) throw PErrors.featureNotSupportedException("Infinity or NaN as an SQL/JSON item")
            Datum.jsonScalar(Datum.doublePrecision(d))
        }
        else -> null
    }

    // -------------------------------------------------------------------------------------------------------------
    // JSON_VALUE (§6.28, §9.48)

    /**
     * `JSON_VALUE`'s result from the path's outcome: [run] gives the sequence, or throws a [PathFailure]. [onEmpty] and
     * [onError] are `NULL` or `DEFAULT`, with the literal defaults [emptyDefault] and [errorDefault]; [type] is the
     * `RETURNING` type.
     */
    fun value(type: PType, onEmpty: String, emptyDefault: Datum, onError: String, errorDefault: Datum, run: () -> List<Datum>): Datum {
        return try {
            val seq = run()
            when (seq.size) {
                // §9.48 GR 4c. A DEFAULT that doesn't cast is a status, which ON ERROR handles.
                0 -> if (onEmpty == DEFAULT) castDefault(emptyDefault, type) else Datum.nullValue(type)
                1 -> cast(seq[0], type)
                else -> throw PathFailure(JsonPathSqlState.MORE_THAN_ONE_ITEM, "the path found more than one item")
            }
        } catch (f: PathFailure) {
            if (onError != DEFAULT) return Datum.nullValue(type)
            // §9.48 GR 5d: a default for ON ERROR that doesn't cast raises that exception. Raising a status isn't built
            // yet (ERROR ON ERROR), so it is FEATURE_NOT_SUPPORTED.
            try {
                castDefault(errorDefault, type)
            } catch (g: PathFailure) {
                throw PErrors.featureNotSupportedException("a DEFAULT ... ON ERROR that can't be cast to the RETURNING type (${g.sqlState})")
            }
        }
    }

    /** `CAST(VE AS DT)` for a literal `DEFAULT` (§9.48), done the same way as for an item, only when it is used. */
    private fun castDefault(literal: Datum, type: PType): Datum {
        if (literal.isNull) return Datum.nullValue(type)
        val item = scalarOf(literal) ?: throw PErrors.featureNotSupportedException("a DEFAULT of type ${literal.type}")
        return cast(item, type)
    }

    /**
     * §9.48 General Rule 4b: one SQL/JSON item cast to the `RETURNING` type [type]. An array or object is 2203F, and
     * SQL/JSON null is SQL `NULL`. A scalar whose type SQL can't cast to [type] (Subclause 6.13's Syntax Rules, such
     * as a boolean to a number) is 2203G. Otherwise it is `CAST(I AS DT)`, with the item methods' conversions
     * ([JsonItemConversions]), which follow §6.13, so `RETURNING INT` agrees with `.integer()`; a failed cast keeps
     * its own SQLSTATE.
     *
     * Not supported yet, so `FEATURE_NOT_SUPPORTED`: a datetime item to a character string type (§6.13 GR 12e writes
     * the `<literal>`, such as `DATE '2024-01-31'`, which PartiQL's `CAST` doesn't, so the RFC has to decide the text),
     * and a datetime item to a datetime type of another kind or precision.
     */
    fun cast(item: Datum, type: PType): Datum {
        when (item.jsonKind) {
            JsonKind.NULL -> return Datum.nullValue(type)
            JsonKind.ARRAY, JsonKind.OBJECT -> throw PathFailure(JsonPathSqlState.SCALAR_REQUIRED, "the path found an array or an object")
        }
        val v = item.jsonScalar
        val source = v.type.code()
        val datetime = source in DATETIME
        val target = type.code()
        return when (target) {
            in TEXT -> {
                if (datetime) throw PErrors.featureNotSupportedException("JSON_VALUE of a datetime item RETURNING a character string type")
                text(if (source == PType.STRING) v.string else castText(v), source == PType.STRING, type)
            }
            PType.TINYINT, PType.SMALLINT, PType.INTEGER, PType.BIGINT -> {
                if (!numberOrString(source)) cannotCast(v, type)
                val n = JsonItemConversions.toInteger(v, PType.bigint()).long
                when (target) {
                    PType.TINYINT -> if (n in Byte.MIN_VALUE..Byte.MAX_VALUE) Datum.tinyint(n.toByte()) else outOfRange(n, type)
                    PType.SMALLINT -> if (n in Short.MIN_VALUE..Short.MAX_VALUE) Datum.smallint(n.toShort()) else outOfRange(n, type)
                    PType.INTEGER -> if (n in Int.MIN_VALUE..Int.MAX_VALUE) Datum.integer(n.toInt()) else outOfRange(n, type)
                    else -> Datum.bigint(n)
                }
            }
            PType.DECIMAL, PType.NUMERIC -> {
                if (!numberOrString(source)) cannotCast(v, type)
                val d = JsonItemConversions.toDecimal(v, type.precision, type.scale)
                if (target == PType.NUMERIC) Datum.numeric(d.bigDecimal, type.precision, type.scale) else d
            }
            PType.REAL, PType.DOUBLE -> {
                if (!numberOrString(source)) cannotCast(v, type)
                val d = JsonItemConversions.toDouble(v)
                if (target == PType.DOUBLE) {
                    d
                } else {
                    val f = d.double.toFloat()
                    if (f.isInfinite()) outOfRange(d.double, type) else Datum.real(f)
                }
            }
            PType.BOOL -> when (source) {
                PType.BOOL -> v
                PType.STRING -> JsonItemConversions.toBoolean(item)
                else -> cannotCast(v, type)
            }
            PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ -> when {
                source == PType.STRING ->
                    if (target == PType.DATE) JsonItemConversions.toDate(v.string) else JsonItemConversions.toDatetime(item, kindOf(target), type.precision)
                datetime && source == target && (target == PType.DATE || v.type.precision == type.precision) -> v
                datetime -> throw PErrors.featureNotSupportedException("JSON_VALUE of a ${v.type} item RETURNING $type")
                else -> cannotCast(v, type)
            }
            else -> error("not a JSON_VALUE RETURNING type: $type")
        }
    }

    private fun numberOrString(code: Int) = code == PType.STRING || code in NUMBERS

    private fun cannotCast(v: Datum, type: PType): Nothing =
        throw PathFailure(JsonPathSqlState.ITEM_CANNOT_BE_CAST, "an SQL/JSON item of type ${v.type} can't be cast to $type")

    private fun outOfRange(value: Number, type: PType): Nothing = throw PathFailure(
        JsonPathSqlState.NUMERIC_VALUE_OUT_OF_RANGE,
        "the value is out of range for $type",
        PErrors.numericValueOutOfRangeException(JsonTextParser.numberPreview(value.toString()), type),
    )

    private fun kindOf(code: Int): DatetimeKind = when (code) {
        PType.TIME -> DatetimeKind.TIME
        PType.TIMEZ -> DatetimeKind.TIME_TZ
        PType.TIMESTAMP -> DatetimeKind.TIMESTAMP
        else -> DatetimeKind.TIMESTAMP_TZ
    }

    /**
     * The text of a number or boolean scalar for a character string `RETURNING` type. The JSON type RFC casts the item
     * "with an ordinary `CAST`", so this is the text PartiQL's `CAST(x AS STRING)` writes: `true`/`false`, integers and
     * decimals by `toString` (so `0.0000001` is `1E-7`), and doubles in `Double.toString`'s format
     * ([NumberUtils.castText], the same on every JVM). It differs from SQL:2023 §6.13 General Rule 12 (`TRUE`, `1.5E0`),
     * which `.string()` inside a path follows; PostgreSQL 17 and Trino 484 also write each engine's own `CAST` text
     * (Trino: `true`, `1.0E3`). A test in partiql-eval checks it against `CAST`, so the two can't drift.
     */
    private fun castText(v: Datum): String = when (v.type.code()) {
        PType.BOOL -> if (v.boolean) "true" else "false"
        PType.INTEGER -> v.int.toString()
        PType.BIGINT -> v.long.toString()
        PType.DECIMAL -> v.bigDecimal.toString()
        PType.DOUBLE -> NumberUtils.castText(v.double)
        else -> error("not a number or boolean: ${v.type}")
    }

    /**
     * A character string result of [type] from [s] (§6.13 GR 11 and 12). A `STRING` is unbounded. For `VARCHAR(n)` and
     * `CLOB(n)`, a string item longer than `n` keeps its first `n` characters (GR 12d), and the text of a number or
     * boolean that doesn't fit is 22001 (GR 12a, b, f). `CHAR(n)` pads with spaces, and truncates a string item the
     * same way.
     */
    private fun text(s: String, fromString: Boolean, type: PType): Datum {
        val target = type.code()
        if (target == PType.STRING) return Datum.string(s)
        val n = type.length
        if (s.length > n && !fromString) {
            throw PathFailure(JsonPathSqlState.STRING_DATA_RIGHT_TRUNCATION, "the value doesn't fit $type")
        }
        return when (target) {
            PType.VARCHAR -> Datum.varchar(s, n)
            PType.CHAR -> Datum.character(s, n)
            else -> Datum.clob(s.take(n).toByteArray(StandardCharsets.UTF_8), n)
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // JSON_QUERY (§6.35, §9.44, §9.49)

    /**
     * `JSON_QUERY`'s result. [type] is the result type: `JSON` (§9.44) or a character string type (§9.49), [wrapper]
     * and [quotes] the behaviors, and [onEmpty] and [onError] `NULL`, `EMPTY_ARRAY` or `EMPTY_OBJECT`.
     */
    fun query(type: PType, wrapper: String, quotes: String, onEmpty: String, onError: String, run: () -> List<Datum>): Datum {
        val json = type.code() == PType.JSON
        return try {
            val seq = run()
            // §9.44 GR 4a and §9.49 GR 4a: whether to wrap. An empty sequence is never wrapped (NOTE 479, NOTE 501).
            // CONDITIONAL differs by result type: a JSON result leaves any single item unwrapped (§9.44), a string
            // result only a single array or object (§9.49), as the RFC's "Wrappers" says.
            val wrap = when {
                seq.isEmpty() || wrapper == WITHOUT -> false
                wrapper == UNCONDITIONAL -> true
                json -> seq.size != 1
                else -> !(seq.size == 1 && (seq[0].jsonKind == JsonKind.ARRAY || seq[0].jsonKind == JsonKind.OBJECT))
            }
            val seq2 = if (wrap) listOf(Datum.jsonArray(seq)) else seq
            val v = when (seq2.size) {
                0 -> when (onEmpty) {
                    EMPTY_ARRAY -> Datum.jsonArray(emptyList())
                    EMPTY_OBJECT -> Datum.jsonObject(emptyList())
                    else -> return Datum.nullValue(type)
                }
                1 -> seq2[0]
                else -> throw PathFailure(JsonPathSqlState.MORE_THAN_ONE_ITEM, "the path found more than one item, and there is no wrapper")
            }
            if (json) v else serialize(v, quotes, type)
        } catch (f: PathFailure) {
            val v = when (onError) {
                EMPTY_ARRAY -> Datum.jsonArray(emptyList())
                EMPTY_OBJECT -> Datum.jsonObject(emptyList())
                else -> return Datum.nullValue(type)
            }
            // §9.49 GR 6a.iii: the empty array or object is serialized, and its status is the result's.
            if (json) {
                v
            } else {
                try {
                    serialize(v, KEEP, type)
                } catch (g: PathFailure) {
                    throw PErrors.featureNotSupportedException("an ON ERROR result that doesn't fit $type (${g.sqlState})")
                }
            }
        }
    }

    /**
     * §9.49 General Rule 5: an item as a value of the string type [type]. With `OMIT QUOTES`, a single string scalar
     * is the string itself, cast to [type]; otherwise it is the item's JSON text (§9.43, [JsonTextWriter]). An item
     * that holds a datetime has no JSON text, and text that doesn't fit `VARCHAR(n)`, `CHAR(n)` or `CLOB(n)` has no
     * representation in it ("If there is no such JV"): both are 22032.
     */
    private fun serialize(item: Datum, quotes: String, type: PType): Datum {
        if (quotes == OMIT && item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() == PType.STRING) {
            return text(item.jsonScalar.string, true, type)
        }
        val s = try {
            JsonTextWriter.write(item)
        } catch (e: PRuntimeException) {
            if (e.error.code() != PError.INVALID_JSON_TEXT) throw e
            throw PathFailure(JsonPathSqlState.INVALID_JSON_TEXT, "the result has no JSON text", e)
        }
        if (type.code() != PType.STRING && s.length > type.length) {
            throw PathFailure(JsonPathSqlState.INVALID_JSON_TEXT, "the JSON text doesn't fit $type")
        }
        return text(s, true, type)
    }

    // -------------------------------------------------------------------------------------------------------------
    // JSON_EXISTS (§8.23)

    /**
     * `JSON_EXISTS`'s result: true when the path finds at least one item (an SQL/JSON null counts), false when it finds
     * none, and on an exception condition [onError]: `FALSE` (the default), `TRUE`, or `UNKNOWN`, SQL `NULL`.
     */
    fun exists(onError: String, run: () -> List<Datum>): Datum = try {
        Datum.bool(run().isNotEmpty())
    } catch (f: PathFailure) {
        when (onError) {
            TRUE -> Datum.bool(true)
            UNKNOWN -> Datum.nullValue(PType.bool())
            else -> Datum.bool(false)
        }
    }

    private val TEXT = setOf(PType.STRING, PType.VARCHAR, PType.CHAR, PType.CLOB)
    private val NUMBERS = setOf(PType.INTEGER, PType.BIGINT, PType.DECIMAL, PType.DOUBLE)
    private val DATETIME = setOf(PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ)

    /** The types `JSON_VALUE ... RETURNING` takes (§6.28 SR 2): character string, numeric, boolean and datetime. */
    val VALUE_RETURNING_TYPES: Set<Int> = TEXT + setOf(
        PType.TINYINT, PType.SMALLINT, PType.INTEGER, PType.BIGINT, PType.NUMERIC, PType.DECIMAL, PType.REAL, PType.DOUBLE, PType.BOOL,
    ) + DATETIME

    /** The types `JSON_QUERY ... RETURNING` takes, other than `JSON`: the character string types (§6.35). */
    val QUERY_RETURNING_TYPES: Set<Int> = TEXT
}
