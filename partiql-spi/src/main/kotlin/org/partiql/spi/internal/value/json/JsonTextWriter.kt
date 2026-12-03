package org.partiql.spi.internal.value.json

import org.partiql.spi.errors.PError
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.utils.NumberUtils
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind

/**
 * Writes an SQL/JSON item as JSON text (SQL:2023 Subclause 9.43, "Serializing an SQL/JSON item"), for `JSON_QUERY` with
 * a string result and, later, `JSON_SERIALIZE`.
 *
 * SQL:2023 leaves the text to the implementation (UV097), and only requires that it parses back to an equivalent item
 * (IW149). This writer's text, from the `JSON_SERIALIZE` LLD (section 4):
 * - **Compact.** No whitespace.
 * - **Members in stored order**, which is the text's order for a parsed item (US039), repeated keys included.
 * - **Strings** escape `"`, `\` and the characters below U+0020 (`\b \f \n \r \t`, others as `\u00XX`), and write
 *   everything else as it is. A lone surrogate has no rule in the RFC, so it raises [PError.FEATURE_NOT_SUPPORTED],
 *   as in `JSON(...)`.
 * - **Numbers** are written so they parse back as the same kind: `INTEGER` and `BIGINT` as plain digits, `DECIMAL` as
 *   plain digits with its scale (`10.50`, never an exponent, so it reads back exact), and `DOUBLE PRECISION` always
 *   with an exponent, as SQL's approximate literal ([NumberUtils.approximateLiteral]: `1.0E3`, `0E0`), so it reads back
 *   approximate. Writing a double as `1000.0` would read back as a `DECIMAL`.
 * - **A datetime** has no JSON text, so an item that holds one at any depth raises [PError.INVALID_JSON_TEXT] (22032),
 *   and no partial text is returned (§9.43 General Rule 2, "If there is no such JV").
 *
 * The writer recurses once per level of nesting. Parsed items nest at most [JsonTextParser.MAX_DEPTH] levels.
 */
internal object JsonTextWriter {

    /** Writes [item], a value of type `JSON`, as JSON text. */
    fun write(item: Datum): String = StringBuilder().also { it.item(item) }.toString()

    private fun StringBuilder.item(item: Datum) {
        when (item.jsonKind) {
            JsonKind.NULL -> append("null")
            JsonKind.ARRAY -> {
                append('[')
                var first = true
                for (element in item) {
                    if (!first) append(',')
                    first = false
                    item(element)
                }
                append(']')
            }
            JsonKind.OBJECT -> {
                append('{')
                var first = true
                for (member in item.fields) {
                    if (!first) append(',')
                    first = false
                    string(member.name)
                    append(':')
                    item(member.value)
                }
                append('}')
            }
            else -> scalar(item.jsonScalar)
        }
    }

    private fun StringBuilder.scalar(v: Datum) {
        when (v.type.code()) {
            PType.STRING -> string(v.string)
            PType.BOOL -> append(if (v.boolean) "true" else "false")
            PType.INTEGER -> append(v.int)
            PType.BIGINT -> append(v.long)
            PType.DECIMAL -> append(v.bigDecimal.toPlainString())
            PType.DOUBLE -> append(NumberUtils.approximateLiteral(v.double))
            PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ ->
                throw PErrors.invalidJsonTextException("an SQL/JSON item that holds a datetime has no JSON text", null)
            else -> error("not an SQL/JSON scalar type: ${v.type}")
        }
    }

    private fun StringBuilder.string(s: String) {
        JsonTextParser.checkSurrogates(s, "a string written as JSON text")
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}
