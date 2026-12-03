package org.partiql.spi.internal.value.json

import org.partiql.spi.errors.PError
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.utils.NumberUtils
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import org.partiql.spi.value.JsonKind

/**
 * Writes an SQL/JSON item as JSON text (SQL:2023 Subclause 9.43, "Serializing an SQL/JSON item"), for `JSON_QUERY` with
 * a string result.
 *
 * SQL:2023 leaves the text to the implementation (UV097), and only requires that it parses back to an equivalent item
 * (IW149). This writer's text:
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
 * The writer keeps its own stack, so an item of any depth is written without recursion, and it stops as soon as the
 * text is longer than the caller's limit, so a path result that is much larger than its text may be (such as the
 * `2^k` items of `$[0,0][0,0]...`) costs no more than the limit. It checks for an interrupt every
 * [JsonTextParser.INTERRUPT_CHECK_INTERVAL] items, as the parser does.
 */
internal object JsonTextWriter {

    /** Writes [item], a value of type `JSON`, as JSON text, or returns null once the text is longer than [maxLength]. */
    fun write(item: Datum, maxLength: Int): String? {
        val out = StringBuilder()
        val stack = ArrayDeque<Frame>()
        var items = 0L
        var next: Datum? = item
        while (true) {
            if (next != null) {
                if (++items % JsonTextParser.INTERRUPT_CHECK_INTERVAL == 0L && Thread.interrupted()) {
                    throw PErrors.interruptedException()
                }
                when (next.jsonKind) {
                    JsonKind.NULL -> out.append("null")
                    JsonKind.ARRAY -> {
                        out.append('[')
                        stack.addLast(Frame(next.iterator(), null))
                    }
                    JsonKind.OBJECT -> {
                        out.append('{')
                        stack.addLast(Frame(null, next.fields))
                    }
                    else -> out.scalar(next.jsonScalar)
                }
                if (out.length > maxLength) return null
            }
            val frame = stack.lastOrNull() ?: break
            next = frame.next(out)
            if (next == null) {
                out.append(if (frame.members != null) '}' else ']')
                stack.removeLast()
            }
            if (out.length > maxLength) return null
        }
        return out.toString()
    }

    /** An array's elements or an object's members, and whether one has been written. */
    private class Frame(val elements: Iterator<Datum>?, val members: Iterator<Field>?) {
        private var first = true

        /** Writes the separator and, for a member, its key, and returns the next value, or null at the end. */
        fun next(out: StringBuilder): Datum? {
            val more = elements?.hasNext() ?: members!!.hasNext()
            if (!more) return null
            if (!first) out.append(',')
            first = false
            if (elements != null) return elements.next()
            val member = members!!.next()
            out.string(member.name)
            out.append(':')
            return member.value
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
