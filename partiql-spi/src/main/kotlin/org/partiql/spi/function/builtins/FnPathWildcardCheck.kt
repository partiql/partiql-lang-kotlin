package org.partiql.spi.function.builtins

import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils

/**
 * `path_wildcard_check(x)`, a hidden function the planner puts around the root of a `[*]` or `.*` path step when the
 * root's type is only known at runtime. The planner rewrites those steps into a scan and an unpivot, which the public
 * plan doesn't mark, so this is where a value of type JSON is caught.
 *
 * A `[*]` or `.*` step on a value of type JSON is SQL:2023's simplified accessor (§6.36), which the JSON type RFC
 * (partiql/partiql-lang#107) leaves open, so it raises `FEATURE_NOT_SUPPORTED` in both modes, including for an SQL NULL
 * of type JSON. Any other value, `NULL` and `MISSING` included, is returned unchanged, so the scan or unpivot keeps
 * its usual rules.
 */
internal object FnPathWildcardCheck : FnOverload() {

    /** The same feature name the planner and the evaluator report for a path step on a value of type JSON. */
    private const val FEATURE = "a path step on a value of type JSON (the simplified accessor)"

    private val name = FunctionUtils.hide("path_wildcard_check")

    override fun getSignature(): RoutineOverloadSignature = RoutineOverloadSignature(name, listOf(PType.dynamic()))

    override fun getInstance(args: Array<PType>): Fn = Function.instance(
        name = name,
        returns = PType.dynamic(),
        parameters = arrayOf(Parameter("value", args[0])),
        isNullCall = false,
        isMissingCall = false,
    ) { params ->
        val value = params[0]
        if (value.type.code() == PType.JSON) throw PErrors.featureNotSupportedException(FEATURE)
        value
    }
}
