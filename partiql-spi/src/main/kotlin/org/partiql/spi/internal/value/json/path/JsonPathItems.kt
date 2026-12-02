package org.partiql.spi.internal.value.json.path

import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import java.math.BigDecimal

/** Reads SQL/JSON items for the path evaluator and its item methods. */
internal object JsonPathItems {

    /**
     * The numeric and character string types an SQL/JSON scalar can hold ([Datum.jsonScalar]). If `jsonScalar` accepts
     * more, such as `SMALLINT` or `VARCHAR`, these sets and the conversions below widen with it.
     */
    val NUMERIC_TYPES = setOf(PType.INTEGER, PType.BIGINT, PType.DECIMAL, PType.DOUBLE)
    val STRING_TYPES = setOf(PType.STRING)

    /** The SQL value of a numeric SQL/JSON scalar, or null for any other item. */
    fun scalarNumber(item: Datum): Datum? =
        if (item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() in NUMERIC_TYPES) item.jsonScalar else null

    /** The string of a character string SQL/JSON scalar, or null for any other item. */
    fun stringOf(item: Datum): String? =
        if (item.jsonKind == JsonKind.SCALAR && item.jsonScalar.type.code() in STRING_TYPES) item.jsonScalar.string else null

    fun exact(v: Datum): BigDecimal = when (v.type.code()) {
        PType.INTEGER -> BigDecimal.valueOf(v.int.toLong())
        PType.BIGINT -> BigDecimal.valueOf(v.long)
        PType.DOUBLE -> BigDecimal(v.double) // finite: Datum.jsonScalar rejects Infinity and NaN
        PType.DECIMAL -> v.bigDecimal
        else -> error("not a number: ${v.type}")
    }

    /** What kind of item [item] is, for an error message. */
    fun kind(item: Datum): String = when (item.jsonKind) {
        JsonKind.NULL -> "null"
        JsonKind.ARRAY -> "an array"
        JsonKind.OBJECT -> "an object"
        else -> when (item.jsonScalar.type.code()) {
            in NUMERIC_TYPES -> "a number"
            in STRING_TYPES -> "a string"
            PType.BOOL -> "a boolean"
            PType.DATE -> "a date"
            PType.TIME -> "a time"
            PType.TIMEZ -> "a time with time zone"
            PType.TIMESTAMP -> "a timestamp"
            PType.TIMESTAMPZ -> "a timestamp with time zone"
            else -> "a scalar"
        }
    }
}
