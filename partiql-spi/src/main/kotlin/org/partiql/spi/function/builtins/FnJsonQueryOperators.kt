package org.partiql.spi.function.builtins

import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.SqlTypeFamily
import org.partiql.spi.internal.value.json.JsonQueryOperators
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior
import org.partiql.spi.internal.value.json.JsonQueryOperators.Quotes
import org.partiql.spi.internal.value.json.JsonQueryOperators.Wrapper
import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils
import org.partiql.spi.value.Datum

/**
 * The hidden functions that `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` lower to. The planner passes the constant
 * parts of the call as literal arguments, and [JsonQueryOperators] does the work:
 *
 * ```
 * json_value(input, path, names, values, formats, onEmpty, emptyDefault, onError, errorDefault, returning)
 * json_query(input, path, names, values, formats, wrapper, quotes, onEmpty, onError)
 * json_query_returning(input, path, names, values, formats, wrapper, quotes, onEmpty, onError, returning)
 * json_exists(input, path, names, values, formats, onError)
 * json_value_default(literal, returning)
 * ```
 *
 * - `path` is the path string literal; `names`, `values` and `formats` are arrays of the `PASSING` names as written,
 *   their values and their `FORMAT JSON` flags.
 * - Behaviors, the wrapper and the quotes are their names ([Behavior], [Wrapper], [Quotes]). A name an operator
 *   doesn't take is an internal error, and an argument that isn't a string is `TYPE_UNEXPECTED`.
 * - `emptyDefault` and `errorDefault` are `JSON_VALUE`'s `DEFAULT` literals, already cast to the `RETURNING` type by
 *   `json_value_default`, which the planner calls while it compiles the query.
 * - `returning` is an SQL `NULL` of the `RETURNING` type, so the instance's result type is that type: an instance
 *   sees only argument types.
 *
 * The input's declared type must be a string type, `JSON`, or a type not known at compile time; another type matches
 * no instance, and the planner reports it as a compile error. SQL `NULL` input gives SQL `NULL` of the result type,
 * and `MISSING` gives `MISSING`, so the functions handle both themselves rather than through null and missing
 * propagation, which would also act on a `NULL` default or `PASSING` value.
 *
 * Each instance reads its constant arguments on the first row and keeps what it read ([JsonQueryOperators.Site] and
 * the behaviors); the planner has already checked the path with `json_path_check`. A later row whose constant
 * arguments aren't the same values is read again, so an instance is correct for any caller.
 */
internal object FnJsonQueryOperators {

    @JvmField
    val JSON_VALUE: FnOverload = Operator("json_value", 10) { args, name ->
        val type = args[9]
        val constants = Constants(intArrayOf(1, 2, 4, 5, 6, 7, 8)) { p ->
            val values = setOf(Behavior.NULL, Behavior.DEFAULT)
            ValueConfig(site(p), behavior(p[5], values), p[6], behavior(p[7], values), p[8])
        }
        Function.instance(name, parameters(args), type, isNullCall = false, isMissingCall = false) { p ->
            when {
                p[0].isMissing -> Datum.missing()
                p[0].isNull -> Datum.nullValue(type)
                else -> {
                    val c = constants.of(p)
                    JsonQueryOperators.value(type, c.onEmpty, c.emptyDefault, c.onError, c.errorDefault) {
                        JsonQueryOperators.run(c.site, p[0], passing(p))
                    }
                }
            }
        }
    }

    @JvmField
    val JSON_QUERY: FnOverload = Operator("json_query", 9) { args, name -> query(args, name, null) }

    @JvmField
    val JSON_QUERY_RETURNING: FnOverload = Operator("json_query_returning", 10) { args, name -> query(args, name, args[9]) }

    @JvmField
    val JSON_EXISTS: FnOverload = Operator("json_exists", 6) { args, name ->
        val constants = Constants(intArrayOf(1, 2, 4, 5)) { p ->
            ExistsConfig(site(p), behavior(p[5], setOf(Behavior.TRUE, Behavior.FALSE, Behavior.UNKNOWN)))
        }
        Function.instance(name, parameters(args), PType.bool(), isNullCall = false, isMissingCall = false) { p ->
            when {
                p[0].isMissing -> Datum.missing()
                p[0].isNull -> Datum.nullValue(PType.bool())
                else -> {
                    val c = constants.of(p)
                    JsonQueryOperators.exists(c.onError) { JsonQueryOperators.run(c.site, p[0], passing(p)) }
                }
            }
        }
    }

    /**
     * `json_value_default(literal, returning)`: `JSON_VALUE`'s `DEFAULT` literal cast to the type of `returning`
     * ([JsonQueryOperators.castDefault]). The planner calls it while it compiles the query, and reports what it raises
     * as a compile error.
     */
    @JvmField
    val JSON_VALUE_DEFAULT: FnOverload = Operator("json_value_default", 2, anyInput = true) { args, name ->
        val type = args[1]
        Function.instance(name, parameters(args), type, isNullCall = false, isMissingCall = false) { p ->
            JsonQueryOperators.castDefault(p[0], type)
        }
    }

    /**
     * `JSON_QUERY`. With `RETURNING` the result has that type; without it, a `JSON` input gives `JSON` and a string
     * input `STRING` (§6.35 SR 1; ID101 is `STRING`), and an input whose type isn't known gives each row the type its
     * input has, as the RFC says.
     */
    private fun query(args: Array<PType>, name: String, returning: PType?): Fn {
        val declared = returning ?: when (args[0].code()) {
            PType.JSON -> PType.json()
            PType.DYNAMIC, PType.UNKNOWN -> PType.dynamic()
            else -> PType.string()
        }
        val constants = Constants(intArrayOf(1, 2, 4, 5, 6, 7, 8)) { p ->
            val behaviors = setOf(Behavior.NULL, Behavior.EMPTY_ARRAY, Behavior.EMPTY_OBJECT)
            QueryConfig(site(p), wrapper(p[5]), quotes(p[6]), behavior(p[7], behaviors), behavior(p[8], behaviors))
        }
        return Function.instance(name, parameters(args), declared, isNullCall = false, isMissingCall = false) { p ->
            val type = returning ?: if (p[0].type.code() == PType.JSON) PType.json() else if (declared.code() == PType.DYNAMIC) PType.string() else declared
            when {
                p[0].isMissing -> Datum.missing()
                p[0].isNull -> Datum.nullValue(type)
                else -> {
                    val c = constants.of(p)
                    JsonQueryOperators.query(type, c.wrapper, c.quotes, c.onEmpty, c.onError) {
                        JsonQueryOperators.run(c.site, p[0], passing(p))
                    }
                }
            }
        }
    }

    private class ValueConfig(val site: JsonQueryOperators.Site, val onEmpty: Behavior, val emptyDefault: Datum, val onError: Behavior, val errorDefault: Datum)
    private class QueryConfig(val site: JsonQueryOperators.Site, val wrapper: Wrapper, val quotes: Quotes, val onEmpty: Behavior, val onError: Behavior)
    private class ExistsConfig(val site: JsonQueryOperators.Site, val onError: Behavior)

    /**
     * What an instance read from its constant arguments, the ones at [indices]. [of] reads them on the first row, and
     * again on a row whose constants aren't the same [Datum]s; the planner passes literals, so that is only the first.
     */
    private class Constants<C>(private val indices: IntArray, private val read: (Array<Datum>) -> C) {
        private var seen: Array<Datum>? = null
        private var config: C? = null

        fun of(p: Array<Datum>): C {
            val last = seen
            val config = config
            if (last != null && config != null && indices.all { p[it] === last[it] }) return config
            return read(p).also {
                this.config = it
                seen = p.copyOf()
            }
        }
    }

    private fun site(p: Array<Datum>) = JsonQueryOperators.Site(
        path = string(p[1], "path"),
        names = array(p[2], "PASSING names").map { string(it, "PASSING name") },
        formatJson = array(p[4], "FORMAT JSON flags").map {
            if (it.type.code() != PType.BOOL || it.isNull || it.isMissing) throw PErrors.unexpectedTypeException(it.type, listOf(PType.bool()))
            it.boolean
        },
    )

    private fun passing(p: Array<Datum>): List<Datum> = array(p[3], "PASSING values").toList()

    private fun behavior(d: Datum, allowed: Set<Behavior>): Behavior = named(d, "behavior", allowed)

    private fun wrapper(d: Datum): Wrapper = named(d, "wrapper", Wrapper.values().toSet())

    private fun quotes(d: Datum): Quotes = named(d, "quotes", Quotes.values().toSet())

    private inline fun <reified E : Enum<E>> named(d: Datum, what: String, allowed: Set<E>): E {
        val name = string(d, what)
        return allowed.firstOrNull { it.name == name }
            ?: throw PErrors.internalErrorException(IllegalArgumentException("$name is not a $what of this JSON query operator"))
    }

    private fun string(d: Datum, what: String): String {
        if (d.type !in SqlTypeFamily.TEXT || d.isNull || d.isMissing) throw PErrors.unexpectedTypeException(d.type, listOf(PType.string()))
        return d.string
    }

    private fun array(d: Datum, what: String): Datum {
        if (d.type.code() != PType.ARRAY || d.isNull || d.isMissing) throw PErrors.unexpectedTypeException(d.type, listOf(PType.array()))
        return d
    }

    private fun parameters(args: Array<PType>): Array<Parameter> =
        args.mapIndexed { i, t -> Parameter("arg$i", t) }.toTypedArray()

    /** The input types the operators take: a string type, `JSON`, or a type not known at compile time. */
    private fun isInput(type: PType): Boolean =
        type in SqlTypeFamily.TEXT || type.code() == PType.JSON || type.code() == PType.DYNAMIC || type.code() == PType.UNKNOWN

    /**
     * One function's overload: [arity] arguments of any type, and an [instance] per call site, named [hidden]. Unless
     * [anyInput], the first argument must be an operator's input type.
     */
    private class Operator(
        name: String,
        private val arity: Int,
        private val anyInput: Boolean = false,
        private val instance: (Array<PType>, String) -> Fn,
    ) : FnOverload() {
        private val hidden = FunctionUtils.hide(name)

        override fun getSignature(): RoutineOverloadSignature = RoutineOverloadSignature(hidden, List(arity) { PType.dynamic() })

        override fun getInstance(args: Array<PType>): Fn? {
            if (!anyInput && !isInput(args[0])) return null
            return instance(args, hidden)
        }
    }
}
