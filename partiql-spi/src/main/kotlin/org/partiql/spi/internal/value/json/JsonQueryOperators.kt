package org.partiql.spi.internal.value.json

import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.SqlTypeFamily
import org.partiql.spi.internal.value.json.path.JsonPathEvaluator
import org.partiql.spi.internal.value.json.path.JsonPathResult
import org.partiql.spi.internal.value.json.path.JsonPathSqlState
import org.partiql.spi.internal.value.json.path.JsonPaths
import org.partiql.spi.internal.value.json.path.PathFailure
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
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
 * Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
 *
 * The constant parts of a call come from the planner as literals (the behavior, wrapper and quotes names are
 * [Behavior], [Wrapper] and [Quotes]), and the path is compiled once per call site and cached on the function
 * instance ([Site]).
 */
internal object JsonQueryOperators {

    /** An `ON EMPTY` or `ON ERROR` behavior, by the name the planner passes. `ERROR` isn't built yet. */
    enum class Behavior { NULL, DEFAULT, EMPTY_ARRAY, EMPTY_OBJECT, TRUE, FALSE, UNKNOWN }

    /** `JSON_QUERY`'s wrapper behavior, by the name the planner passes. */
    enum class Wrapper { WITHOUT, CONDITIONAL, UNCONDITIONAL }

    /** `JSON_QUERY`'s quotes behavior, by the name the planner passes. */
    enum class Quotes { KEEP, OMIT }

    /**
     * A compiled call site: the path, read once with its `PASSING` names ([JsonPaths.compile]), and whether each
     * `PASSING` argument has `FORMAT JSON`.
     */
    class Site(path: String, val names: List<String>, val formatJson: List<Boolean>) {
        init {
            require(names.size == formatJson.size) { "PASSING has ${names.size} names and ${formatJson.size} FORMAT JSON flags" }
        }
        val evaluator = JsonPathEvaluator(JsonPaths.compile(path, names))
    }

    /**
     * §9.47: runs the path over the context item [input] (not SQL `NULL` or `MISSING`, which the operators handle
     * first) with the `PASSING` values [passing], one per name of the [site], and returns the SQL/JSON sequence. A failed parse of JSON text, here or in
     * a `PASSING FORMAT JSON` argument, and every path error, is a [PathFailure] with its SQLSTATE.
     */
    fun run(site: Site, input: Datum, passing: List<Datum>): List<Datum> {
        val item = contextItem(input)
        val variables = HashMap<String, List<Datum>>(site.names.size * 2)
        for (i in site.names.indices) {
            variables[site.names[i]] = variable(passing[i], site.formatJson[i])
        }
        return when (val result = site.evaluator.evaluate(item, variables)) {
            is JsonPathResult.Sequence -> result.items
            is JsonPathResult.Failure -> throw PathFailure(result.sqlState, result.reason, result.cause)
        }
    }

    /**
     * The context item (§10.14, the RFC's "Inputs"): a value of type `JSON` as it is, and a string parsed as JSON text
     * first (IA050). A value of another type is only possible when the input's type isn't known at compile time: it is
     * [PError.TYPE_UNEXPECTED], which is `MISSING` in permissive mode and an error in strict mode. That includes an
     * Ion value, whose JSON form the RFC hasn't specified.
     */
    private fun contextItem(input: Datum): Datum = when (input.type.code()) {
        PType.JSON -> input
        PType.STRING, PType.VARCHAR, PType.CHAR, PType.CLOB -> parse(input)
        else -> throw PErrors.unexpectedTypeException(input.type, listOf(PType.string(), PType.json()))
    }

    /**
     * Parses a string as JSON text. A data exception, such as invalid text or a number too large for `DOUBLE
     * PRECISION` (`1e400`), is status 22032 (§9.47 GR 4b), which goes to `ON ERROR`. A parser limit, an interrupt and
     * a part that isn't supported yet (a lone surrogate) are not statuses, so they are raised as they are.
     */
    private fun parse(text: Datum): Datum = try {
        if (text.type.code() == PType.CLOB) JsonTextParser.parseUtf8(text.bytes, false) else JsonTextParser.parse(text.string, false)
    } catch (e: PRuntimeException) {
        when (e.error.code()) {
            PError.JSON_LIMIT_EXCEEDED, PError.INTERRUPTED, PError.FEATURE_NOT_SUPPORTED -> throw e
        }
        throw PathFailure(JsonPathSqlState.INVALID_JSON_TEXT, "the value is not valid JSON text", e)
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
     *   Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
     */
    private fun variable(value: Datum, formatJson: Boolean): List<Datum> {
        if (value.isMissing) throw PErrors.featureNotSupportedException("PASSING MISSING to an SQL/JSON path")
        if (value.type.code() == PType.JSON) return if (value.isNull) emptyList() else listOf(value)
        if (formatJson) {
            if (value.isNull) return emptyList()
            if (value.type in SqlTypeFamily.TEXT) return listOf(parse(value))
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
     * Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
     */
    fun scalarOf(value: Datum): Datum? = when (value.type.code()) {
        PType.STRING, PType.INTEGER, PType.BIGINT, PType.DECIMAL, PType.BOOL,
        PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ -> Datum.jsonScalar(value)
        PType.CHAR, PType.VARCHAR -> Datum.jsonScalar(Datum.string(value.string))
        PType.CLOB -> Datum.jsonScalar(Datum.string(utf8(value.bytes)))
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

    /** Decodes a `CLOB`'s bytes as UTF-8; bytes that aren't UTF-8 are status 22021, which goes to `ON ERROR`. */
    private fun utf8(bytes: ByteArray): String = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        throw PathFailure(JsonPathSqlState.CHARACTER_NOT_IN_REPERTOIRE, "the CLOB is not UTF-8")
    }

    // -------------------------------------------------------------------------------------------------------------
    // JSON_VALUE (§6.28, §9.48)

    /**
     * `JSON_VALUE`'s result from the path's outcome: [run] gives the sequence, or throws a [PathFailure]. [onEmpty] and
     * [onError] are [Behavior.NULL] or [Behavior.DEFAULT]; [emptyDefault] and [errorDefault] are their defaults, which
     * the planner has already cast to [type], the `RETURNING` type, with `CAST`'s rules ([JsonValueCast]), since a
     * default is a literal.
     */
    fun value(type: PType, onEmpty: Behavior, emptyDefault: Datum, onError: Behavior, errorDefault: Datum, run: () -> List<Datum>): Datum {
        return try {
            val seq = run()
            when (seq.size) {
                0 -> if (onEmpty == Behavior.DEFAULT) emptyDefault else Datum.nullValue(type)
                1 -> cast(seq[0], type)
                else -> throw PathFailure(JsonPathSqlState.MORE_THAN_ONE_ITEM, "the path found more than one item")
            }
        } catch (f: PathFailure) {
            if (onError == Behavior.DEFAULT) errorDefault else Datum.nullValue(type)
        }
    }

    /**
     * §9.48 General Rule 4b: one SQL/JSON item cast to the `RETURNING` type [type]. An array or object is 2203F, and
     * SQL/JSON null is SQL `NULL`. A scalar is `CAST(I AS DT)` with PartiQL's `CAST` ([JsonValueCast]), as the RFC
     * says. A cast `CAST` doesn't define is 2203G (GR 4b.iii.1), and a cast that fails is its own SQLSTATE: 22018 for
     * a string that isn't a value of [type], 22003 for a number out of its range. All three go to `ON ERROR`.
     */
    fun cast(item: Datum, type: PType): Datum {
        when (item.jsonKind) {
            JsonKind.NULL -> return Datum.nullValue(type)
            JsonKind.ARRAY, JsonKind.OBJECT -> throw PathFailure(JsonPathSqlState.SCALAR_REQUIRED, "the path found an array or an object")
            JsonKind.SCALAR -> {}
        }
        return try {
            JsonValueCast.cast(item.jsonScalar, type)
        } catch (e: PRuntimeException) {
            val state = when (e.error.code()) {
                PError.UNDEFINED_CAST -> JsonPathSqlState.ITEM_CANNOT_BE_CAST
                PError.INVALID_CHAR_VALUE_FOR_CAST -> JsonPathSqlState.INVALID_CHARACTER_VALUE_FOR_CAST
                PError.NUMERIC_VALUE_OUT_OF_RANGE -> JsonPathSqlState.NUMERIC_VALUE_OUT_OF_RANGE
                else -> throw e
            }
            throw PathFailure(state, "the SQL/JSON item can't be cast to $type", e)
        }
    }

    /**
     * A literal `DEFAULT` of `JSON_VALUE` cast to the `RETURNING` type [type], which the planner does once, when it
     * compiles the call. SQL:2023 §9.48 casts a default only when it is used, and a failed cast is then an exception
     * condition; a literal is the same on every row, so its cast fails on every row that uses it, and the planner
     * reports it as a compile error instead (the exception this raises). SQL `NULL` is SQL `NULL` of [type]; a literal
     * that isn't a string, number, boolean or datetime, such as `MISSING`, has no SQL/JSON item to cast and raises
     * `FEATURE_NOT_SUPPORTED`.
     */
    fun castDefault(literal: Datum, type: PType): Datum {
        if (literal.isNull) return Datum.nullValue(type)
        val item = if (literal.isMissing) null else scalarOf(literal)
        return JsonValueCast.cast((item ?: throw PErrors.featureNotSupportedException("a DEFAULT of type ${literal.type} in JSON_VALUE")).jsonScalar, type)
    }

    // -------------------------------------------------------------------------------------------------------------
    // JSON_QUERY (§6.35, §9.44, §9.49)

    /**
     * `JSON_QUERY`'s result. [type] is the result type: `JSON` (§9.44) or a character string type (§9.49), [wrapper]
     * and [quotes] the behaviors, and [onEmpty] and [onError] [Behavior.NULL], [Behavior.EMPTY_ARRAY] or
     * [Behavior.EMPTY_OBJECT]. `OMIT QUOTES` with a `JSON` result is a compile error when the input is declared `JSON`
     * (§6.35 SR 3); when the input's type isn't known until a row has a `JSON` value, the RFC doesn't say what it
     * gives, so it is `FEATURE_NOT_SUPPORTED`.
     */
    fun query(type: PType, wrapper: Wrapper, quotes: Quotes, onEmpty: Behavior, onError: Behavior, run: () -> List<Datum>): Datum {
        val json = type.code() == PType.JSON
        if (json && quotes == Quotes.OMIT) throw PErrors.featureNotSupportedException("OMIT QUOTES in JSON_QUERY of a value of type JSON without RETURNING")
        return try {
            val seq = run()
            // §9.44 GR 4a and §9.49 GR 4a: whether to wrap. An empty sequence is never wrapped (NOTE 479, NOTE 501).
            // CONDITIONAL differs by result type: a JSON result leaves any single item unwrapped (§9.44), a string
            // result only a single array or object (§9.49), as the RFC's "Wrappers" says.
            val wrap = seq.isNotEmpty() && when (wrapper) {
                Wrapper.WITHOUT -> false
                Wrapper.UNCONDITIONAL -> true
                Wrapper.CONDITIONAL ->
                    if (json) seq.size != 1 else !(seq.size == 1 && (seq[0].jsonKind == JsonKind.ARRAY || seq[0].jsonKind == JsonKind.OBJECT))
            }
            val seq2 = if (wrap) listOf(Datum.jsonArray(seq)) else seq
            val v = when (seq2.size) {
                0 -> empty(onEmpty) ?: return Datum.nullValue(type)
                1 -> seq2[0]
                else -> throw PathFailure(JsonPathSqlState.MORE_THAN_ONE_ITEM, "the path found more than one item, and there is no wrapper")
            }
            if (json) v else serialize(v, quotes, type)
        } catch (f: PathFailure) {
            val v = empty(onError) ?: return Datum.nullValue(type)
            // §9.49 GR 6a.iii: the empty array or object is serialized, and its status is the result's. `[]` and `{}`
            // don't fit only CHAR(1), VARCHAR(1) and CLOB(1), and raising a status isn't built yet (ERROR ON ERROR).
            // Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
            if (json) {
                v
            } else {
                try {
                    serialize(v, Quotes.KEEP, type)
                } catch (g: PathFailure) {
                    throw PErrors.featureNotSupportedException("an ON ERROR result that doesn't fit $type (${g.sqlState})")
                }
            }
        }
    }

    /** The value of `EMPTY ARRAY` or `EMPTY OBJECT`, or null for `NULL`. */
    private fun empty(behavior: Behavior): Datum? = when (behavior) {
        Behavior.EMPTY_ARRAY -> Datum.jsonArray(emptyList())
        Behavior.EMPTY_OBJECT -> Datum.jsonObject(emptyList())
        Behavior.NULL -> null
        Behavior.DEFAULT, Behavior.TRUE, Behavior.FALSE, Behavior.UNKNOWN -> error("not a JSON_QUERY behavior: $behavior")
    }

    /**
     * §9.49 General Rule 5: an item as a value of the string type [type]. With `OMIT QUOTES`, a single string scalar
     * is the string itself, cast to [type] (GR 5b.i): PartiQL's `CAST`, as `JSON_VALUE ... RETURNING` uses, so a string
     * longer than `VARCHAR(n)` or `CHAR(n)` is truncated, as `CAST('abc' AS VARCHAR(2))` is, and doesn't reach
     * `ON ERROR`. Otherwise it is the item's JSON text (§9.43, [JsonTextWriter]), which is never cut. An item
     * that holds a datetime has no JSON text, and text that doesn't fit `VARCHAR(n)`, `CHAR(n)` or `CLOB(n)` has no
     * representation in it ("If there is no such JV"): both are 22032. A `STRING` result longer than
     * [JsonTextParser.MAX_TEXT_LENGTH] raises [PError.JSON_LIMIT_EXCEEDED], the limit `JSON(...)` reads.
     */
    private fun serialize(item: Datum, quotes: Quotes, type: PType): Datum {
        if (quotes == Quotes.OMIT && item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() == PType.STRING) {
            return JsonValueCast.text(item.jsonScalar.string, type)
        }
        // The text's length in UTF-16 units past which it can't fit: a code point is one or two units, and one to
        // four UTF-8 bytes.
        val bound = when (type.code()) {
            PType.STRING -> Long.MAX_VALUE
            PType.CLOB -> type.length.toLong()
            else -> 2L * type.length
        }
        val max = minOf(bound, JsonTextParser.MAX_TEXT_LENGTH.toLong()).toInt()
        val s = try {
            JsonTextWriter.write(item, max)
        } catch (e: PRuntimeException) {
            if (e.error.code() != PError.INVALID_JSON_TEXT) throw e
            throw PathFailure(JsonPathSqlState.INVALID_JSON_TEXT, "the result has no JSON text", e)
        }
        if (s == null && bound > max) throw PErrors.jsonLimitExceededException("text length", JsonTextParser.MAX_TEXT_LENGTH.toLong())
        if (s == null || !JsonValueCast.fits(s, type)) {
            throw PathFailure(JsonPathSqlState.INVALID_JSON_TEXT, "the JSON text doesn't fit $type")
        }
        return JsonValueCast.text(s, type)
    }

    // -------------------------------------------------------------------------------------------------------------
    // JSON_EXISTS (§8.23)

    /**
     * `JSON_EXISTS`'s result: true when the path finds at least one item (an SQL/JSON null counts), false when it finds
     * none, and on an exception condition [onError]: [Behavior.FALSE] (the default), [Behavior.TRUE], or
     * [Behavior.UNKNOWN], SQL `NULL`.
     */
    fun exists(onError: Behavior, run: () -> List<Datum>): Datum = try {
        Datum.bool(run().isNotEmpty())
    } catch (f: PathFailure) {
        when (onError) {
            Behavior.TRUE -> Datum.bool(true)
            Behavior.FALSE -> Datum.bool(false)
            Behavior.UNKNOWN -> Datum.nullValue(PType.bool())
            Behavior.NULL, Behavior.DEFAULT, Behavior.EMPTY_ARRAY, Behavior.EMPTY_OBJECT -> error("not a JSON_EXISTS behavior: $onError")
        }
    }
}
