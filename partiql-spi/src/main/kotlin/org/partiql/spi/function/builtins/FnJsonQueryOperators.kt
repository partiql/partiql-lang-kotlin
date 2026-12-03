package org.partiql.spi.function.builtins

import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.internal.value.json.JsonQueryOperators
import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils
import org.partiql.spi.value.Datum

/**
 * The hidden functions that `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` lower to (the step 6 LLD, S4). The planner
 * passes the constant parts of the call as literal arguments, and [JsonQueryOperators] does the work:
 *
 * ```
 * json_value(input, path, names, values, formats, onEmpty, emptyDefault, onError, errorDefault, returning)
 * json_query(input, path, names, values, formats, wrapper, quotes, onEmpty, onError)
 * json_query_returning(input, path, names, values, formats, wrapper, quotes, onEmpty, onError, returning)
 * json_exists(input, path, names, values, formats, onError)
 * ```
 *
 * - `path` is the path string literal; `names`, `values` and `formats` are arrays of the `PASSING` names as written,
 *   their values and their `FORMAT JSON` flags.
 * - Behaviors, the wrapper and the quotes are their names ([JsonQueryOperators.NULL] and so on).
 * - `returning` is an SQL `NULL` of the `RETURNING` type, so the instance's result type is that type: an instance
 *   sees only argument types.
 *
 * The input's declared type must be a string type or `JSON`; another type matches no instance, and the planner reports
 * it as a compile error. SQL `NULL` input gives SQL `NULL` of the result type, and `MISSING` gives `MISSING`, so the
 * functions handle both themselves rather than through null and missing propagation, which would also act on a
 * `NULL` default or `PASSING` value.
 *
 * Each instance compiles its path on the first row and keeps it ([JsonQueryOperators.Site]); the planner has already
 * checked it with `json_path_check`.
 */
internal object FnJsonQueryOperators {

    @JvmField
    val JSON_VALUE: FnOverload = Operator("json_value", 10) { args, site ->
        val type = args[9]
        Function.instance(FunctionUtils.hide("json_value"), parameters(args), type, isNullCall = false, isMissingCall = false) { p ->
            when {
                p[0].isMissing -> Datum.missing()
                p[0].isNull -> Datum.nullValue(type)
                else -> JsonQueryOperators.value(type, p[5].string, p[6], p[7].string, p[8]) {
                    JsonQueryOperators.run(site(p), p[0], passing(p))
                }
            }
        }
    }

    @JvmField
    val JSON_QUERY: FnOverload = Operator("json_query", 9) { args, site -> query(args, site, null) }

    @JvmField
    val JSON_QUERY_RETURNING: FnOverload = Operator("json_query_returning", 10) { args, site -> query(args, site, args[9]) }

    @JvmField
    val JSON_EXISTS: FnOverload = Operator("json_exists", 6) { args, site ->
        Function.instance(FunctionUtils.hide("json_exists"), parameters(args), PType.bool(), isNullCall = false, isMissingCall = false) { p ->
            when {
                p[0].isMissing -> Datum.missing()
                p[0].isNull -> Datum.nullValue(PType.bool())
                else -> JsonQueryOperators.exists(p[5].string) { JsonQueryOperators.run(site(p), p[0], passing(p)) }
            }
        }
    }

    /**
     * `JSON_QUERY`. With `RETURNING` the result has that type; without it, a `JSON` input gives `JSON` and a string
     * input `STRING` (§6.35 SR 1; ID101 is `STRING`), and an input whose type isn't known gives each row the type its
     * input has, as the RFC says.
     */
    private fun query(args: Array<PType>, site: (Array<Datum>) -> JsonQueryOperators.Site, returning: PType?): Fn {
        val input = args[0].code()
        val declared = returning ?: when (input) {
            PType.JSON -> PType.json()
            PType.DYNAMIC, PType.UNKNOWN -> PType.dynamic()
            else -> PType.string()
        }
        return Function.instance(FunctionUtils.hide("json_query"), parameters(args), declared, isNullCall = false, isMissingCall = false) { p ->
            val type = returning ?: if (p[0].type.code() == PType.JSON) PType.json() else if (declared.code() == PType.DYNAMIC) PType.string() else declared
            when {
                p[0].isMissing -> Datum.missing()
                p[0].isNull -> Datum.nullValue(type)
                else -> JsonQueryOperators.query(type, p[5].string, p[6].string, p[7].string, p[8].string) {
                    JsonQueryOperators.run(site(p), p[0], passing(p))
                }
            }
        }
    }

    private fun parameters(args: Array<PType>): Array<Parameter> =
        args.mapIndexed { i, t -> Parameter("arg$i", t) }.toTypedArray()

    private fun passing(p: Array<Datum>) = JsonQueryOperators.Passing(
        names = p[2].map { it.string },
        values = p[3].toList(),
        formatJson = p[4].map { it.boolean },
    )

    /** The input types the operators take: a string type, `JSON`, or a type not known at compile time. */
    private val INPUT_TYPES = setOf(PType.STRING, PType.VARCHAR, PType.CHAR, PType.CLOB, PType.JSON, PType.DYNAMIC, PType.UNKNOWN)

    /**
     * One operator's overload: [arity] arguments of any type, and an instance per call site that compiles the path
     * once, from the first row's path and `PASSING` names, which are literals, so every row has the same ones.
     */
    private class Operator(
        name: String,
        private val arity: Int,
        private val instance: (Array<PType>, (Array<Datum>) -> JsonQueryOperators.Site) -> Fn,
    ) : FnOverload() {
        private val hidden = FunctionUtils.hide(name)

        override fun getSignature(): RoutineOverloadSignature = RoutineOverloadSignature(hidden, List(arity) { PType.dynamic() })

        override fun getInstance(args: Array<PType>): Fn? {
            if (args[0].code() !in INPUT_TYPES) return null
            var site: JsonQueryOperators.Site? = null
            return instance(args) { p ->
                site ?: JsonQueryOperators.Site(p[1].string, p[2].map { it.string }).also { site = it }
            }
        }
    }
}
