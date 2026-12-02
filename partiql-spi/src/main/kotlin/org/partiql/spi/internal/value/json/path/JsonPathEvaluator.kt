package org.partiql.spi.internal.value.json.path

import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.DiadicArithmeticOperator
import org.partiql.spi.function.builtins.DiadicOperator.Companion.DEC_BIG_INT
import org.partiql.spi.function.builtins.DiadicOperator.Companion.DEC_INT
import org.partiql.spi.function.builtins.FnDivide
import org.partiql.spi.function.builtins.FnMinus
import org.partiql.spi.function.builtins.FnModulo
import org.partiql.spi.function.builtins.FnPlus
import org.partiql.spi.function.builtins.FnTimes
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonItems
import org.partiql.spi.value.JsonKind
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneOffset

/**
 * The result of running a path, as SQL:2023 Subclause 9.46 returns it: a status, and on success an SQL/JSON sequence.
 * A path error is a [Failure], never an exception, so the query operator's `ON ERROR` clause can handle it.
 */
internal sealed interface JsonPathResult {

    /** Successful completion (00000). Each item is a value of type `JSON`. */
    class Sequence(val items: List<Datum>) : JsonPathResult

    /**
     * An exception condition.
     *
     * @property sqlState the SQLSTATE that SQL:2023 names, such as `2203A` for a member that isn't there.
     * @property reason a short description, for the error the query operator raises with `ERROR ON ERROR`.
     * @property cause the PartiQL error behind a failed arithmetic operation, such as a division by zero.
     */
    class Failure(val sqlState: String, val reason: String, val cause: PRuntimeException? = null) : JsonPathResult
}

/** The SQLSTATEs of SQL:2023 Subclause 9.46, and of the SQL operations it runs. */
internal object JsonPathSqlState {
    const val MEMBER_NOT_FOUND = "2203A"
    const val NUMBER_NOT_FOUND = "2203B"
    const val OBJECT_NOT_FOUND = "2203C"
    const val INVALID_SUBSCRIPT = "22033"
    const val SINGLETON_REQUIRED = "22038"
    const val ARRAY_NOT_FOUND = "22039"
    const val NON_NUMERIC_ITEM = "22036"
    const val NON_BOOLEAN_ITEM = "2202V"
    const val NON_DATE_ITEM = "2202W"
    const val NON_STRING_ITEM = "2202X"
    const val NON_TIME_ITEM = "2202Y"
    const val NON_TIMESTAMP_ITEM = "2202Z"
    const val NUMERIC_VALUE_OUT_OF_RANGE = "22003"
    const val INVALID_DATETIME_FORMAT = "22007"
    const val DIVISION_BY_ZERO = "22012"
    const val INVALID_CHARACTER_VALUE_FOR_CAST = "22018"
}

/**
 * Runs a [JsonPath] over an SQL/JSON item, following the General Rules of SQL:2023 Subclause 9.46 in lax and strict
 * mode. An instance holds no state between calls, so one instance can run the path for every row.
 *
 * The query operator prepares the inputs:
 * - `input` is the context item, a value of type `JSON`. A string input is parsed before the path runs (IA050, decided
 *   in the JSON type RFC).
 * - `variables` binds each named variable to its SQL/JSON sequence, from the `PASSING` clause (General Rule 11b). A
 *   `PASSING x FORMAT JSON AS v` argument is parsed before the path runs, whether or not the path reads `$v` (IA054),
 *   so all JSON text in one call is parsed at the same point, as IA050 does for the input. An SQL `NULL` with
 *   `FORMAT JSON` is the empty sequence; without it, SQL/JSON null.
 *
 * Choices SQL:2023 leaves to the implementation:
 * - **IA071** (§9.46 GR 11g.ii.1.C): a member step on an object with repeated keys raises no error, as the JSON type
 *   RFC decides. **UA075**: `.key` returns the first member with that key, as a tuple step does.
 * - **UA058** (GR 11g.ii.2.C): `.*` returns every member, repeated keys included, because the RFC keeps every member.
 * - **IA073** (GR 11g.ii.3.F): a subscript that isn't an integer is truncated toward zero, so `$[1.7]` is element 1.
 *   An index names a position, so a fraction never moves it to the next element; rounding would make `$[0.5]` read
 *   element 1.
 * - **UA073** (GR 12c–e): when a lax comparison finds both a match and an error, it is True. The evaluator stops at
 *   the first match in lax mode, and at the first error in strict mode.
 * - **Arithmetic** (GR 11h–j): `+ - * / %` use PartiQL's own operators, as in a query, so `7 / 2` is `3` and an
 *   exact result keeps PartiQL's precision and scale. SQL:2023 leaves the precision and scale to the implementation.
 *
 * Two literal readings of SQL:2023 that other engines don't share:
 * - GR 11j doesn't unwrap the operands of `+` and `-` in lax mode, unlike `*`, `/`, `%` and unary `+ -`, so
 *   `lax $.a + 1` on `{"a": [1]}` fails with `22038`, while `lax $.a * 1` is `1`.
 * - GR 11g.ii.3.E doesn't unwrap a subscript, so a subscript such as `$.i` must be one number.
 *
 * PostgreSQL's `jsonpath` unwraps both. The JSON type RFC follows SQL:2023 as written, so this evaluator does too.
 *
 * Numbers compare by their numeric values (Subclause 8.2, General Rule 2), so an exact and an approximate number
 * compare exactly: `0.1e0` is the `DOUBLE PRECISION` value closest to 0.1, which is a little more than 0.1, so
 * `@ == 0.1` is False for it and `@ > 0.1` is True. A PartiQL query converts both to `DOUBLE PRECISION` first, so
 * `0.1e0 = 0.1` is true there. Path arithmetic widens to `DOUBLE PRECISION` as a query does, so `@ - 0.1 == 0` is True.
 */
internal class JsonPathEvaluator(private val path: JsonPath, private val maxItems: Long = MAX_ITEMS) {

    /**
     * Runs the path over [input], with [variables] for its named variables.
     *
     * The query operator checks the preconditions, so a failed one is a bug, not a path error:
     * - [input] is a value of type `JSON`, not SQL `NULL` or `MISSING`; the operator handles those before the path runs.
     * - [variables] binds every name in [JsonPath.variables] (SQL:2023 Subclause 9.46, Syntax Rule 4), each to a
     *   sequence of values of type `JSON`.
     *
     * @throws IllegalArgumentException when a precondition fails.
     * @throws PRuntimeException only for what isn't a path error: [PError.INTERRUPTED] when the thread is interrupted,
     * [PError.JSON_LIMIT_EXCEEDED] when a sequence would hold more than [MAX_ITEMS] items, and [PError.FEATURE_NOT_SUPPORTED] for a part of the
     * language that isn't supported yet.
     */
    fun evaluate(input: Datum, variables: Map<String, List<Datum>> = emptyMap()): JsonPathResult {
        require(input.type.code() == PType.JSON && !input.isNull) { "The context item must be a value of type JSON, not ${input.type}" }
        path.variables.firstOrNull { it !in variables }?.let { throw IllegalArgumentException("No PASSING argument named $it") }
        return try {
            JsonPathResult.Sequence(Run(path.strict, input, variables, maxItems).eval(path.expr))
        } catch (f: PathFailure) {
            JsonPathResult.Failure(f.sqlState, f.reason, f.cause as? PRuntimeException)
        }
    }

    internal companion object {
        /**
         * The most items one SQL/JSON sequence may hold while the path runs. When a step would put more into its
         * result, [evaluate] raises [PError.JSON_LIMIT_EXCEEDED] as a [PRuntimeException], in both modes. It is not a
         * path error, so the query operator's `ON ERROR` clause can't turn it into a default value.
         *
         * SQL:2023 sets no limit on the length of an SQL/JSON sequence (IL039 to IL041 bound only arrays, objects and
         * strings); this is a resource limit of PartiQL's, like the JSON text parser's, and the JSON type RFC makes such
         * limits an error in both modes.
         *
         * Why a limit: a subscript list multiplies the sequence at every step, so a short path can ask for an
         * exponential number of items. `lax $[0,0][0,0]...` over `1`, with 24 steps and 125 characters, asked for 2^24
         * items and ran out of a 1 GB heap before a host's timeout could cancel it, which hurts every query in the JVM.
         *
         * Why each sequence, not the whole run: the limit bounds memory, and work that is thrown away doesn't hold any.
         * A filter evaluates its operands again for each item, so counting every item of the run made an ordinary
         * semi-join such as `$.orders[*] ? (@.id == $.ids[*])` over 10,000 orders and 1,000 ids fail, though it holds
         * about 1,000 references at a time. Long CPU work is bounded instead by the interrupt check, so a host can cancel
         * it.
         *
         * Why 10,000,000: an item read from the input costs one reference in a list (the lax array step doesn't build
         * a wrapper array), so one sequence takes about 40 to 80 MB at the limit. The JSON text parser accepts at most
         * [JsonTextParser.MAX_TEXT_LENGTH] characters, so the largest input has at most about 10,000,000 items, and a
         * step that returns each of them once stays under it. A step's input and its result are both alive while it
         * runs, so a run holds a few such sequences at most, one per nested step.
         *
         * Raising the limit trades memory per query for longer sequences over large inputs.
         */
        internal const val MAX_ITEMS = 10_000_000L
    }

    private enum class Truth { TRUE, FALSE, UNKNOWN }

    /** One run of the path, with its current item (`@`) and current array (`last`). */
    private class Run(val strict: Boolean, val input: Datum, val variables: Map<String, List<Datum>>, val maxItems: Long) {

        private val methods = JsonPathMethods(::check)
        private var current: Datum? = null
        private var lastIndex: Int? = null
        private var visited = 0

        private fun tick() {
            if (++visited % JsonTextParser.INTERRUPT_CHECK_INTERVAL == 0 && Thread.interrupted()) {
                throw PErrors.interruptedException()
            }
        }

        /** Adds [item] to [out], a step's result, which may hold at most [maxItems] items. */
        private fun add(out: MutableList<Datum>, item: Datum) {
            check(out.size + 1L)
            out.add(item)
        }

        /** Checks that a sequence of [size] items fits [maxItems], and checks for an interrupt. */
        private fun check(size: Long) {
            if (size > maxItems) throw PErrors.jsonLimitExceededException("path sequence length", maxItems)
            tick()
        }

        fun eval(e: PathExpr): List<Datum> = when (e) {
            PathExpr.ContextVariable -> listOf(input)
            PathExpr.CurrentItem -> listOf(current ?: error("'@' outside a filter"))
            PathExpr.LastSubscript -> listOf(Datum.jsonScalar(Datum.integer(lastIndex ?: error("'last' outside a subscript"))))
            is PathExpr.NamedVariable -> variables.getValue(e.name)
            is PathExpr.Literal -> listOf(e.item)
            is PathExpr.Member -> member(eval(e.base), e.key)
            is PathExpr.WildcardMember -> member(eval(e.base), null)
            is PathExpr.Elements -> elements(eval(e.base), e.subscripts)
            is PathExpr.WildcardElements -> elements(eval(e.base), null)
            is PathExpr.Filter -> filter(eval(e.base), e.predicate)
            is PathExpr.Method -> {
                // GR 11g.ii.6.A: lax mode unwraps the items, except for type() and size().
                val base = eval(e.base)
                val unwraps = !strict && e.method != ItemMethod.Type && e.method != ItemMethod.Size
                methods.apply(e.method, if (unwraps) unwrap(base) else base, strict)
            }
            is PathExpr.Unary -> unary(e)
            is PathExpr.Binary -> binary(e)
        }

        /** GR 8, Unwrap: each array is replaced by its elements. */
        private fun unwrap(seq: List<Datum>): List<Datum> {
            if (seq.none { it.jsonKind == JsonKind.ARRAY }) return seq
            val out = ArrayList<Datum>()
            for (item in seq) {
                if (item.jsonKind == JsonKind.ARRAY) item.iterator().forEach { add(out, it) } else add(out, item)
            }
            return out
        }

        /** GR 11g.ii.1 and 2: `.key`, `."key"` and `.*` (when [key] is null). */
        private fun member(base: List<Datum>, key: String?): List<Datum> {
            val items = if (strict) base else unwrap(base)
            val out = ArrayList<Datum>()
            for (item in items) {
                tick()
                if (item.jsonKind != JsonKind.OBJECT) {
                    if (!strict) continue
                    if (key == null) throw PathFailure(JsonPathSqlState.OBJECT_NOT_FOUND, "a member wildcard step on ${kind(item)}")
                    throw PathFailure(JsonPathSqlState.MEMBER_NOT_FOUND, "a member step on ${kind(item)}")
                }
                var found = false
                for (field in item.fields) {
                    if (key == null) {
                        add(out, field.value)
                    } else if (field.name == key) {
                        add(out, field.value)
                        found = true
                        break
                    }
                }
                if (key != null && !found && strict) {
                    throw PathFailure(JsonPathSqlState.MEMBER_NOT_FOUND, "an object has no member with the key")
                }
            }
            return out
        }

        /** GR 11g.ii.3 and 4: `[...]` and `[*]` (when [subscripts] is null). */
        private fun elements(base: List<Datum>, subscripts: List<Subscript>?): List<Datum> {
            if (strict) {
                base.firstOrNull { it.jsonKind != JsonKind.ARRAY }?.let {
                    throw PathFailure(JsonPathSqlState.ARRAY_NOT_FOUND, "an array step on ${kind(it)}")
                }
            }
            val out = ArrayList<Datum>()
            for (item in base) {
                tick()
                // GR 7, Wrap: in lax mode an item that isn't an array is read as a one-element array. It isn't built.
                val isArray = item.jsonKind == JsonKind.ARRAY
                if (subscripts == null) {
                    if (isArray) item.iterator().forEach { add(out, it) } else add(out, item)
                    continue
                }
                val elements = if (isArray) JsonItems.elements(item) else listOf(item)
                val saved = lastIndex
                lastIndex = elements.size - 1
                try {
                    // All subscripts are read before any element (GR 11g.ii.3.E and F).
                    // Each wff is evaluated once: a nested subscript would otherwise double the work at every level.
                    val ranges = subscripts.map { s ->
                        val from = index(eval(s.from))
                        from to (s.to?.let { index(eval(it)) } ?: from)
                    }
                    for ((from, to) in ranges) {
                        val bad = from < 0 || from >= elements.size || to < 0 || to >= elements.size || from > to
                        if (bad && strict) {
                            throw PathFailure(JsonPathSqlState.INVALID_SUBSCRIPT, "a subscript is out of range")
                        }
                        val lo = maxOf(from, 0L)
                        val hi = minOf(to, elements.size - 1L)
                        var i = lo
                        while (i <= hi) {
                            add(out, elements[i.toInt()])
                            i++
                        }
                    }
                } finally {
                    lastIndex = saved
                }
            }
            return out
        }

        /**
         * A subscript's value: a singleton number (GR 11g.ii.3.E), truncated toward zero (IA073). A value beyond
         * the range of a `Long` is out of range for any array, so it is clamped.
         */
        private fun index(seq: List<Datum>): Long {
            val n = seq.singleOrNull()?.let { numberOf(it) }
                ?: throw PathFailure(JsonPathSqlState.INVALID_SUBSCRIPT, "a subscript is not a single number")
            val t = n.setScale(0, RoundingMode.DOWN)
            return when {
                t > MAX_LONG -> Long.MAX_VALUE
                t < MIN_LONG -> Long.MIN_VALUE
                else -> t.toLong()
            }
        }

        /** GR 11g.ii.5: `? (...)`. An item passes when the predicate is True for it. */
        private fun filter(base: List<Datum>, predicate: PathPredicate): List<Datum> {
            val items = if (strict) base else unwrap(base)
            val saved = current
            try {
                return items.filter {
                    tick()
                    current = it
                    test(predicate) == Truth.TRUE
                }
            } finally {
                current = saved
            }
        }

        /** GR 11h: unary `+` and `-`. */
        private fun unary(e: PathExpr.Unary): List<Datum> {
            val base = eval(e.operand).let { if (strict) it else unwrap(it) }
            val values = base.map {
                scalarNumber(it) ?: throw PathFailure(JsonPathSqlState.NUMBER_NOT_FOUND, "unary ${e.op} on ${kind(it)}")
            }
            if (e.op == UnaryOp.PLUS) return base
            return values.map { Datum.jsonScalar(negate(it)) }
        }

        /** GR 11i and 11j: `* / %` unwrap their operands in lax mode; `+ -` don't. */
        private fun binary(e: PathExpr.Binary): List<Datum> {
            val unwraps = !strict && (e.op == BinaryOp.MULTIPLY || e.op == BinaryOp.DIVIDE || e.op == BinaryOp.MODULO)
            val left = eval(e.left).let { if (unwraps) unwrap(it) else it }
            val right = eval(e.right).let { if (unwraps) unwrap(it) else it }
            val x = left.singleOrNull()?.let { scalarNumber(it) }
            val y = right.singleOrNull()?.let { scalarNumber(it) }
            if (x == null || y == null) {
                throw PathFailure(JsonPathSqlState.SINGLETON_REQUIRED, "an operand of ${e.op} is not a single number")
            }
            return listOf(Datum.jsonScalar(arithmetic(e.op, x, y)))
        }

        fun test(p: PathPredicate): Truth = when (p) {
            is PathPredicate.Exists -> try {
                if (eval(p.expr).isEmpty()) Truth.FALSE else Truth.TRUE
            } catch (f: PathFailure) {
                Truth.UNKNOWN
            }
            is PathPredicate.Comparison -> compare(p)
            is PathPredicate.StartsWith -> startsWith(p)
            is PathPredicate.IsUnknown -> if (test(p.predicate) == Truth.UNKNOWN) Truth.TRUE else Truth.FALSE
            is PathPredicate.Not -> when (test(p.predicate)) {
                Truth.TRUE -> Truth.FALSE
                Truth.FALSE -> Truth.TRUE
                Truth.UNKNOWN -> Truth.UNKNOWN
            }
            // GR 12h and 12i. The right side is skipped when the left decides, which gives the same result.
            is PathPredicate.And -> {
                val l = test(p.left)
                val r = if (l == Truth.FALSE) Truth.FALSE else test(p.right)
                when {
                    l == Truth.FALSE || r == Truth.FALSE -> Truth.FALSE
                    l == Truth.UNKNOWN || r == Truth.UNKNOWN -> Truth.UNKNOWN
                    else -> Truth.TRUE
                }
            }
            is PathPredicate.Or -> {
                val l = test(p.left)
                val r = if (l == Truth.TRUE) Truth.TRUE else test(p.right)
                when {
                    l == Truth.TRUE || r == Truth.TRUE -> Truth.TRUE
                    l == Truth.UNKNOWN || r == Truth.UNKNOWN -> Truth.UNKNOWN
                    else -> Truth.FALSE
                }
            }
        }

        /** Evaluates the operands of a predicate. An exception condition makes the predicate Unknown. */
        private fun operand(e: PathExpr): List<Datum>? = try {
            eval(e).let { if (strict) it else unwrap(it) }
        } catch (f: PathFailure) {
            null
        }

        /** GR 12c: comparison of every pair, with ERR and FOUND. */
        private fun compare(p: PathPredicate.Comparison): Truth {
            val a = operand(p.left) ?: return Truth.UNKNOWN
            val b = operand(p.right) ?: return Truth.UNKNOWN
            var err = false
            var found = false
            for (x in a) {
                for (y in b) {
                    tick()
                    when (compareItems(p.op, x, y)) {
                        null -> err = true
                        true -> found = true
                        false -> Unit
                    }
                    if (strict && err) return Truth.UNKNOWN
                    if (!strict && found) return Truth.TRUE
                }
            }
            return when {
                found -> Truth.TRUE
                err -> Truth.UNKNOWN
                else -> Truth.FALSE
            }
        }

        /** GR 12e: `starts with`. */
        private fun startsWith(p: PathPredicate.StartsWith): Truth {
            val a = operand(p.whole) ?: return Truth.UNKNOWN
            val prefix = when (val i = p.initial) {
                is StartsWithInitial.Text -> i.value
                is StartsWithInitial.Variable -> variables[i.name]?.singleOrNull()?.let { stringOf(it) }
                    ?: return Truth.UNKNOWN
            }
            var err = false
            var found = false
            for (x in a) {
                tick()
                val s = stringOf(x)
                if (s == null) err = true else if (s.startsWith(prefix)) found = true
                if (strict && err) return Truth.UNKNOWN
                if (!strict && found) return Truth.TRUE
            }
            return when {
                found -> Truth.TRUE
                err -> Truth.UNKNOWN
                else -> Truth.FALSE
            }
        }
    }
}

/** An exception condition inside the path. It has no stack trace: lax filters may raise many. */
internal class PathFailure(val sqlState: String, val reason: String, cause: PRuntimeException? = null) :
    RuntimeException(reason, cause, false, false)

private val MAX_LONG = BigDecimal.valueOf(Long.MAX_VALUE)
private val MIN_LONG = BigDecimal.valueOf(Long.MIN_VALUE)

/**
 * The numeric and character string types an SQL/JSON scalar can hold ([Datum.jsonScalar]). If `jsonScalar` accepts
 * more, such as `SMALLINT` or `VARCHAR`, these sets and the conversions below widen with it.
 */
internal val NUMERIC_TYPES = setOf(PType.INTEGER, PType.BIGINT, PType.DECIMAL, PType.DOUBLE)
internal val STRING_TYPES = setOf(PType.STRING)

/** The SQL value of a numeric SQL/JSON scalar, or null for any other item. */
internal fun scalarNumber(item: Datum): Datum? =
    if (item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() in NUMERIC_TYPES) item.jsonScalar else null

/** The value of a numeric SQL/JSON scalar as a `BigDecimal`, or null for any other item. */
private fun numberOf(item: Datum): BigDecimal? = scalarNumber(item)?.let { exact(it) }

/** The string of a character string SQL/JSON scalar, or null for any other item. */
internal fun stringOf(item: Datum): String? =
    if (item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() in STRING_TYPES) item.jsonScalar.string else null

internal fun exact(v: Datum): BigDecimal = when (v.type.code()) {
    PType.INTEGER -> BigDecimal.valueOf(v.int.toLong())
    PType.BIGINT -> BigDecimal.valueOf(v.long)
    PType.DOUBLE -> BigDecimal(v.double) // finite: Datum.jsonScalar rejects Infinity and NaN
    PType.DECIMAL -> v.bigDecimal
    else -> error("not a number: ${v.type}")
}

/** What kind of item [item] is, for an error message. */
internal fun kind(item: Datum): String = when (item.jsonKind) {
    JsonKind.NULL -> "null"
    JsonKind.ARRAY -> "an array"
    JsonKind.OBJECT -> "an object"
    else -> "a scalar"
}

private fun outOfRange(e: PRuntimeException): Nothing = throw when (e.error.code()) {
    PError.NUMERIC_VALUE_OUT_OF_RANGE -> PathFailure(JsonPathSqlState.NUMERIC_VALUE_OUT_OF_RANGE, "a numeric value is out of range", e)
    PError.DIVISION_BY_ZERO -> PathFailure(JsonPathSqlState.DIVISION_BY_ZERO, "division by zero", e)
    else -> e
}

/** Negates a number, keeping its type. The most negative `INTEGER` or `BIGINT` has no negation in its type. */
private fun negate(v: Datum): Datum = when (v.type.code()) {
    PType.INTEGER -> if (v.int == Int.MIN_VALUE) overflow("-(${v.int})", v.type) else Datum.integer(-v.int)
    PType.BIGINT -> if (v.long == Long.MIN_VALUE) overflow("-(${v.long})", v.type) else Datum.bigint(-v.long)
    PType.DOUBLE -> Datum.doublePrecision(-v.double)
    PType.DECIMAL -> Datum.decimal(v.bigDecimal.negate(), v.type.precision, v.type.scale)
    else -> error("not a number: ${v.type}")
}

private fun overflow(value: String, type: PType): Nothing =
    outOfRange(PErrors.numericValueOutOfRangeException(value, type))

/**
 * Runs PartiQL's own operator for [op] on two numbers, after widening both to the wider of their types, as the
 * planner does for a query: `INTEGER` < `BIGINT` < `DECIMAL` < `DOUBLE PRECISION`.
 */
private fun arithmetic(op: BinaryOp, x: Datum, y: Datum): Datum {
    val rank = maxOf(rank(x), rank(y))
    val a = widen(x, rank)
    val b = widen(y, rank)
    val fn: DiadicArithmeticOperator = when (op) {
        BinaryOp.ADD -> FnPlus
        BinaryOp.SUBTRACT -> FnMinus
        BinaryOp.MULTIPLY -> FnTimes
        BinaryOp.DIVIDE -> FnDivide
        BinaryOp.MODULO -> FnModulo
    }
    val result = try {
        val instance = fn.getInstance(arrayOf(a.type, b.type)) ?: error("no $op operator for ${a.type} and ${b.type}")
        instance.invoke(arrayOf(a, b))
    } catch (e: PRuntimeException) {
        outOfRange(e)
    }
    if (result.type.code() == PType.DOUBLE && !result.double.isFinite()) {
        overflow("$op on ${a.double} and ${b.double}", result.type)
    }
    return result
}

private const val RANK_INTEGER = 0
private const val RANK_BIGINT = 1
private const val RANK_DECIMAL = 2
private const val RANK_DOUBLE = 3

private fun rank(v: Datum): Int = when (v.type.code()) {
    PType.INTEGER -> RANK_INTEGER
    PType.BIGINT -> RANK_BIGINT
    PType.DECIMAL -> RANK_DECIMAL
    PType.DOUBLE -> RANK_DOUBLE
    else -> error("not a number: ${v.type}")
}

/** Converts a number to the type of [rank]: `INTEGER`, `BIGINT`, `DECIMAL` (keeping its own precision) or `DOUBLE`. */
private fun widen(v: Datum, rank: Int): Datum {
    val code = v.type.code()
    return when (rank) {
        RANK_INTEGER -> if (code == PType.INTEGER) v else Datum.integer(exact(v).intValueExact())
        RANK_BIGINT -> if (code == PType.BIGINT) v else Datum.bigint(exact(v).longValueExact())
        RANK_DECIMAL -> when (code) {
            PType.DECIMAL -> v
            PType.BIGINT -> Datum.decimal(exact(v), DEC_BIG_INT.precision, DEC_BIG_INT.scale)
            else -> Datum.decimal(exact(v), DEC_INT.precision, DEC_INT.scale)
        }
        else -> if (code == PType.DOUBLE) v else Datum.doublePrecision(exact(v).toDouble())
    }
}

/**
 * Compares two SQL/JSON items with [op], as GR 12c.ii.2.D does: true when the pair is FOUND, false when it isn't, and
 * null when the pair isn't comparable (ERR). Strings compare by Unicode code point.
 */
private fun compareItems(op: CompOp, x: Datum, y: Datum): Boolean? {
    val xNull = x.jsonKind == JsonKind.NULL
    val yNull = y.jsonKind == JsonKind.NULL
    if (xNull || yNull) {
        // One SQL/JSON null makes the pair comparable for every operator (Subclause 4.48.3).
        return when (op) {
            CompOp.EQ, CompOp.LE, CompOp.GE -> xNull && yNull
            CompOp.NE -> xNull != yNull
            CompOp.LT, CompOp.GT -> false
        }
    }
    if (x.jsonKind != JsonKind.SCALAR || y.jsonKind != JsonKind.SCALAR) return null
    val c = compareScalars(x.jsonScalar, y.jsonScalar) ?: return null
    return when (op) {
        CompOp.EQ -> c == 0
        CompOp.NE -> c != 0
        CompOp.LT -> c < 0
        CompOp.GT -> c > 0
        CompOp.LE -> c <= 0
        CompOp.GE -> c >= 0
    }
}

/**
 * Compares two SQL values of the types an SQL/JSON scalar holds, or returns null when SQL doesn't compare them
 * (Subclause 4.48.3, with 9.11 and 9.14): numbers with numbers, strings with strings, booleans with booleans, and
 * datetimes with the same fields.
 */
private fun compareScalars(a: Datum, b: Datum): Int? {
    val ta = a.type.code()
    val tb = b.type.code()
    return when {
        ta in NUMERIC_TYPES && tb in NUMERIC_TYPES -> exact(a).compareTo(exact(b))
        ta in STRING_TYPES && tb in STRING_TYPES -> compareCodePoints(a.string, b.string)
        ta == PType.BOOL && tb == PType.BOOL -> a.boolean.compareTo(b.boolean)
        ta == PType.DATE && tb == PType.DATE -> a.localDate.compareTo(b.localDate)
        ta == PType.TIME && tb == PType.TIME -> a.localTime.compareTo(b.localTime)
        ta == PType.TIMEZ && tb == PType.TIMEZ ->
            a.offsetTime.withOffsetSameInstant(ZoneOffset.UTC).toLocalTime()
                .compareTo(b.offsetTime.withOffsetSameInstant(ZoneOffset.UTC).toLocalTime())
        ta == PType.TIMESTAMP && tb == PType.TIMESTAMP -> a.localDateTime.compareTo(b.localDateTime)
        ta == PType.TIMESTAMPZ && tb == PType.TIMESTAMPZ -> a.offsetDateTime.toInstant().compareTo(b.offsetDateTime.toInstant())
        setOf(ta, tb) == setOf(PType.TIME, PType.TIMEZ) || setOf(ta, tb) == setOf(PType.TIMESTAMP, PType.TIMESTAMPZ) ->
            // SQL compares them in the session's time zone, which the evaluator doesn't have yet. A query compares
            // them in UTC today; both move to the session time zone with
            // https://github.com/partiql/partiql-lang-kotlin/issues/1858.
            throw PErrors.featureNotSupportedException("comparing a datetime with and without a time zone in an SQL/JSON path")
        else -> null
    }
}

/** Compares two strings by Unicode code point, which differs from UTF-16 order for characters above U+FFFF. */
private fun compareCodePoints(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a.codePointAt(i)
        val cb = b.codePointAt(j)
        if (ca != cb) return ca.compareTo(cb)
        i += Character.charCount(ca)
        j += Character.charCount(cb)
    }
    return (a.length - i).compareTo(b.length - j)
}
