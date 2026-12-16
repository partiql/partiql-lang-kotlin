package org.partiql.spi.function.builtins

import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.internal.value.json.path.JsonPaths
import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils
import org.partiql.spi.value.Datum

/**
 * `json_path_check(path, names)`, a hidden function that the planner calls while it compiles `JSON_VALUE`,
 * `JSON_QUERY` or `JSON_EXISTS`, on the path string literal and the array of `PASSING` names. It returns true, or
 * raises the path's compile error ([JsonPaths.compile]), so a bad path is reported when the query is compiled, even
 * if no row reaches it, as SQL:2023 Subclause 9.46 Syntax Rule 3 says.
 *
 * It is hidden, so it is not part of the public API: the planner needs it because a function's instance sees only its
 * argument types, not the path literal.
 */
internal object FnJsonPathCheck : FnOverload() {

    @JvmField
    val NAME: String = FunctionUtils.hide("json_path_check")

    override fun getSignature(): RoutineOverloadSignature =
        RoutineOverloadSignature(NAME, listOf(PType.string(), PType.array()))

    override fun getInstance(args: Array<PType>): Fn = Function.instance(
        name = NAME,
        returns = PType.bool(),
        parameters = arrayOf(Parameter("path", PType.string()), Parameter("names", PType.array())),
    ) { params ->
        JsonPaths.compile(params[0].string, params[1].map { it.string })
        Datum.bool(true)
    }
}
