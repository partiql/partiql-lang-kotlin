package org.partiql.eval.internal.operator.rex

import org.partiql.eval.Environment
import org.partiql.eval.ExprValue
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.value.Datum
import org.partiql.spi.value.InvalidOperationException

internal class ExprPermissive(private var expr: ExprValue) :
    ExprValue {

    override fun eval(env: Environment): Datum {
        return try {
            expr.eval(env)
        } catch (e: PRuntimeException) {
            val code = e.error.code()
            when (code) {
                PError.FUNCTION_NOT_FOUND,
                PError.FUNCTION_TYPE_MISMATCH,
                PError.CARDINALITY_VIOLATION,
                PError.NUMERIC_VALUE_OUT_OF_RANGE,
                PError.PATH_INDEX_NEVER_SUCCEEDS,
                PError.PATH_SYMBOL_NEVER_SUCCEEDS,
                PError.TYPE_UNEXPECTED,
                PError.UNDEFINED_CAST,
                PError.INVALID_CHAR_VALUE_FOR_CAST,
                PError.INVALID_JSON_TEXT,
                PError.JSON_DUPLICATE_KEY,
                PError.PATH_KEY_NEVER_SUCCEEDS,
                PError.MAP_KEY_NOT_FOUND,
                PError.MAP_KEY_TYPE_MISMATCH -> Datum.missing()
                else -> throw e
            }
        } catch (e: InvalidOperationException) {
            Datum.missing()
        }
    }
}
