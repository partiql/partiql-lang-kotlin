// ktlint-disable filename
@file:Suppress("ClassName")

package org.partiql.spi.function.builtins

import org.partiql.spi.function.Fn
import org.partiql.spi.function.FnOverload
import org.partiql.spi.function.Function
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.RoutineOverloadSignature
import org.partiql.spi.function.builtins.FnUtils.isTextOrUnknown
import org.partiql.spi.function.builtins.FnUtils.textValue
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.types.PType
import org.partiql.spi.utils.FunctionUtils

/**
 * `json(text)` and `json_unique_keys(text)`, the hidden functions that `JSON(text [WITH UNIQUE KEYS])` lowers to.
 * They parse the JSON text with [JsonTextParser] and return a value of type JSON.
 *
 * The text is a CHAR, VARCHAR, CLOB or STRING. Any other type doesn't match, so the planner reports a type mismatch,
 * or, when the type is only known at runtime, the call gives MISSING in permissive mode and an error in type checking
 * mode. SQL NULL gives SQL NULL of type JSON, and MISSING gives MISSING.
 */
internal class FnJsonParse private constructor(private val name: String, private val uniqueKeys: Boolean) : FnOverload() {

    override fun getSignature(): RoutineOverloadSignature {
        return RoutineOverloadSignature(name, listOf(PType.dynamic()))
    }

    @Suppress("DEPRECATION")
    override fun getInstance(args: Array<PType>): Fn? {
        val textType = args[0]
        if (!textType.isTextOrUnknown()) return null
        // An UNKNOWN argument (literal NULL) gets a resolution-only instance; the framework's isNullCall handles propagation.
        if (textType.code() == PType.UNKNOWN) {
            return FnUtils.nullResolutionInstance(name, PType.json(), args)
        }
        return Function.instance(
            name = name,
            returns = PType.json(),
            parameters = arrayOf(Parameter("text", textType)),
        ) { params ->
            when (textType.code()) {
                // A CLOB holds bytes: they are decoded strictly as UTF-8, so invalid bytes are invalid JSON text.
                PType.CLOB -> JsonTextParser.parseUtf8(params[0].bytes, uniqueKeys)
                else -> JsonTextParser.parse(params[0].textValue(textType), uniqueKeys)
            }
        }
    }

    companion object {
        /** `JSON(text)` and `JSON(text WITHOUT UNIQUE KEYS)`. */
        @JvmField
        val JSON = FnJsonParse(FunctionUtils.hide("json"), uniqueKeys = false)

        /** `JSON(text WITH UNIQUE KEYS)`. */
        @JvmField
        val JSON_UNIQUE_KEYS = FnJsonParse(FunctionUtils.hide("json_unique_keys"), uniqueKeys = true)
    }
}
