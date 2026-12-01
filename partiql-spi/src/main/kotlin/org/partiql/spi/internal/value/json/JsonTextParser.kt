package org.partiql.spi.internal.value.json

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParseException
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.JsonToken
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Reads JSON text into an SQL/JSON item, a value of type JSON, following "Parsing JSON text" in the JSON type RFC
 * ([partiql/partiql-lang#107](https://github.com/partiql/partiql-lang/pull/107)) and SQL:2023 Subclause 9.42.
 *
 * It works in two layers, in a single pass over the text:
 *
 * 1. **Jackson tokenizes.** Jackson's streaming parser reads the text and rejects what RFC 8259 doesn't allow, such
 *    as a BOM, `01`, `[1,]`, `NaN`, comments and single quotes.
 * 2. **[Reader] post-checks each token.** As Jackson hands over each token, the reader builds the item and checks the
 *    token against the RFC's rules where Jackson's defaults differ, and against this parser's limits. Nothing walks
 *    the finished item again.
 *
 * The post-checks:
 *
 * - **A second value.** Jackson's streaming parser reads `1 2` as two values. The RFC says the text is invalid.
 * - **Number types.** Jackson reports `10.5` and `1e3` as the same float token. The reader types each number from
 *   its text, as the PartiQL literal written the same way: `DECIMAL` and `DOUBLE PRECISION`.
 * - **`1e400`.** Jackson reads a number too large for `DOUBLE PRECISION` as `Infinity`. The reader rejects it.
 * - **A lone surrogate.** Jackson accepts one. The RFC doesn't specify it yet, so the reader raises
 *   [PError.FEATURE_NOT_SUPPORTED].
 * - **`WITH UNIQUE KEYS`.** Jackson keeps repeated keys by default. With unique keys, the reader rejects a repeated
 *   key in any object.
 * - **Limits.** All five limits, the `MAX_` constants, are the reader's own checks, so they are the same whichever
 *   Jackson version a host loads. The whole-text limit, which Jackson doesn't have, is checked before Jackson reads
 *   the text. Jackson's own limits are larger, so they only act as a backstop.
 */
internal object JsonTextParser {

    /** Arrays and objects nested deeper than this are rejected. */
    internal const val MAX_DEPTH = 255

    /** A number written with more characters than this is rejected, before its value is built. */
    internal const val MAX_NUMBER_LENGTH = 1_000

    /** A string longer than this, in characters, is rejected. */
    internal const val MAX_STRING_LENGTH = 5_000_000

    /** A key longer than this, in characters, is rejected. */
    internal const val MAX_KEY_LENGTH = 50_000

    /** A text longer than this, in characters, is rejected before it is parsed. */
    internal const val MAX_TEXT_LENGTH = 20_000_000

    /** How many tokens are read between two checks for an interrupt. */
    private const val INTERRUPT_CHECK_INTERVAL = 4_096

    // Keys are read from untrusted text, so they are not canonicalized (or interned) into the factory's shared
    // symbol table, where they would outlive the parse.
    private val factory: JsonFactory = JsonFactory().disable(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES)

    /**
     * Parses [text] into an SQL/JSON item.
     *
     * Errors are raised as a [PRuntimeException] with one of these codes:
     *
     * - [PError.INVALID_JSON_TEXT]: not JSON text, or a repeated key with [uniqueKeys].
     * - [PError.JSON_LIMIT_EXCEEDED]: over one of the limits.
     * - [PError.NUMERIC_VALUE_OUT_OF_RANGE]: a number too large for `DOUBLE PRECISION`, such as `1e400`.
     * - [PError.FEATURE_NOT_SUPPORTED]: a lone surrogate.
     * - [PError.INTERRUPTED]: the thread was interrupted.
     *
     * @param text the JSON text
     * @param uniqueKeys true for `WITH UNIQUE KEYS`, where a repeated key in any object makes the text invalid
     * @return the SQL/JSON item, a value of type JSON
     */
    @JvmStatic
    fun parse(text: String, uniqueKeys: Boolean): Datum {
        if (text.length > MAX_TEXT_LENGTH) {
            throw PErrors.jsonLimitExceededException("text length", MAX_TEXT_LENGTH.toLong())
        }
        try {
            factory.createParser(text).use { parser -> return Reader(parser, uniqueKeys).read() }
        } catch (e: JsonParseException) {
            throw PErrors.invalidJsonTextException(reason(e.originalMessage), e.location?.charOffset)
        } catch (e: JsonProcessingException) {
            // Jackson's StreamConstraintsException (2.15 and later) is the only other JsonProcessingException
            // a parser raises. It isn't named here, so an older jackson-core on a host's classpath still loads.
            throw PErrors.jsonLimitExceededException(jacksonLimitName(e.originalMessage), null)
        }
    }

    /**
     * Turns one of Jackson's parse error messages into a reason for a PartiQL user. Jackson's messages end with advice
     * about its own settings, such as "enable `JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS` to allow", or with where its
     * source starts. Neither means anything to a user, so both are cut, and the rest of the message is kept.
     */
    internal fun reason(message: String): String {
        var m = message
        if (m.contains(COMMENT_HINT)) {
            m = m.substring(0, m.indexOf(COMMENT_HINT)) + ": comments are not allowed in JSON text"
        }
        for (hint in JACKSON_HINTS) {
            val i = m.indexOf(hint)
            if (i >= 0) m = m.substring(0, i)
        }
        // Jackson leaves out the separator in some messages, such as "Unexpected end-of-inputNo digit following sign".
        m = END_OF_INPUT_RUN_ON.replace(m, "Unexpected end-of-input: ")
        return m.trimEnd(' ', ':', '.')
    }

    private const val COMMENT_HINT = ": maybe a (non-standard) comment?"

    private val JACKSON_HINTS = listOf(": enable `", " (start marker at [Source:")

    private val END_OF_INPUT_RUN_ON = Regex("^Unexpected end-of-input(?=[A-Za-z])")

    /** The name of the Jackson limit in one of its StreamConstraintsException messages. */
    private fun jacksonLimitName(message: String): String = when {
        message.startsWith("Document nesting depth") -> "nesting depth"
        message.startsWith("Number value length") -> "number length"
        message.startsWith("String value length") -> "string length"
        message.startsWith("Name length") -> "key length"
        message.startsWith("Document length") -> "text length"
        else -> "parser"
    }

    /** An array or an object that is open while the parse reads its contents. */
    private class Container(val isObject: Boolean, uniqueKeys: Boolean) {
        val elements = mutableListOf<Datum>()
        val members = mutableListOf<Field>()
        val keys: MutableSet<String>? = if (isObject && uniqueKeys) HashSet() else null
        var key: String? = null

        @Suppress("DEPRECATION")
        fun build(): Datum = if (isObject) Datum.jsonObject(members) else Datum.jsonArray(elements)
    }

    /**
     * Builds the item from Jackson's tokens, and post-checks each token as it arrives. See [JsonTextParser] for the
     * list of checks.
     */
    private class Reader(private val parser: JsonParser, private val uniqueKeys: Boolean) {
        private val stack = ArrayList<Container>()
        private var tokens = 0

        fun read(): Datum {
            var result: Datum? = null
            while (result == null) {
                val token = next() ?: throw invalid("the text ends before a value is complete")
                val value = when (token) {
                    JsonToken.START_ARRAY, JsonToken.START_OBJECT -> {
                        if (stack.size >= MAX_DEPTH) {
                            throw PErrors.jsonLimitExceededException("nesting depth", MAX_DEPTH.toLong())
                        }
                        stack.add(Container(token == JsonToken.START_OBJECT, uniqueKeys))
                        null
                    }
                    JsonToken.END_ARRAY, JsonToken.END_OBJECT -> stack.removeAt(stack.size - 1).build()
                    JsonToken.FIELD_NAME -> {
                        val key = parser.currentName
                        if (key.length > MAX_KEY_LENGTH) {
                            throw PErrors.jsonLimitExceededException("key length", MAX_KEY_LENGTH.toLong())
                        }
                        checkSurrogates(key)
                        val container = stack[stack.size - 1]
                        if (container.keys != null && !container.keys.add(key)) {
                            throw invalid("the key \"${preview(key)}\" is repeated, and unique keys were asked for")
                        }
                        container.key = key
                        null
                    }
                    else -> scalar(token)
                }
                if (value != null) {
                    if (stack.isEmpty()) {
                        result = value
                    } else {
                        val container = stack[stack.size - 1]
                        if (container.isObject) {
                            container.members.add(Field.of(container.key!!, value))
                        } else {
                            container.elements.add(value)
                        }
                    }
                }
            }
            if (next() != null) {
                throw invalid("there is more text after the value")
            }
            return result
        }

        private fun next(): JsonToken? {
            if (++tokens % INTERRUPT_CHECK_INTERVAL == 0 && Thread.interrupted()) {
                throw PErrors.interruptedException()
            }
            return parser.nextToken()
        }

        @Suppress("DEPRECATION")
        private fun scalar(token: JsonToken): Datum = when (token) {
            JsonToken.VALUE_STRING -> {
                val s = parser.text
                if (s.length > MAX_STRING_LENGTH) {
                    throw PErrors.jsonLimitExceededException("string length", MAX_STRING_LENGTH.toLong())
                }
                checkSurrogates(s)
                Datum.jsonScalar(Datum.string(s))
            }
            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> Datum.jsonScalar(number(parser.text))
            JsonToken.VALUE_TRUE -> Datum.jsonScalar(Datum.bool(true))
            JsonToken.VALUE_FALSE -> Datum.jsonScalar(Datum.bool(false))
            JsonToken.VALUE_NULL -> Datum.jsonNull()
            else -> throw invalid("unexpected token $token")
        }

        /**
         * Types a JSON number as the PartiQL literal written the same way: `DOUBLE PRECISION` with an exponent,
         * `DECIMAL` with a fraction, and otherwise `INTEGER`, `BIGINT` or `DECIMAL` by size. An exact number keeps
         * every digit (SQL:2023 Subclause 5.3, Syntax Rule 29).
         */
        private fun number(text: String): Datum {
            if (text.length > MAX_NUMBER_LENGTH) {
                throw PErrors.jsonLimitExceededException("number length", MAX_NUMBER_LENGTH.toLong())
            }
            if (text.indexOf('e') >= 0 || text.indexOf('E') >= 0) {
                val d = text.toDouble()
                if (d.isInfinite()) {
                    throw PErrors.numericValueOutOfRangeException(text, PType.doublePrecision())
                }
                return Datum.doublePrecision(d) // a number too close to zero, such as 1e-400, is 0.0
            }
            if (text.indexOf('.') >= 0) {
                val dec = BigDecimal(text)
                return Datum.decimal(dec, dec.precision(), dec.scale()) // as RexConverter types an exact literal
            }
            val n = BigInteger(text)
            return when {
                n.bitLength() < Int.SIZE_BITS -> Datum.integer(n.toInt())
                n.bitLength() < Long.SIZE_BITS -> Datum.bigint(n.toLong())
                else -> BigDecimal(n).let { Datum.decimal(it, it.precision(), 0) }
            }
        }

        /**
         * Raises [PError.FEATURE_NOT_SUPPORTED] for a lone surrogate, escaped or raw, which the RFC doesn't specify
         * yet ([partiql/partiql-tests#175](https://github.com/partiql/partiql-tests/issues/175)).
         */
        private fun checkSurrogates(s: String) {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
                    i += 2
                    continue
                }
                if (Character.isSurrogate(c)) {
                    throw PErrors.featureNotSupportedException("a lone surrogate in JSON text")
                }
                i++
            }
        }

        private fun invalid(reason: String) = PErrors.invalidJsonTextException(reason, parser.tokenLocation?.charOffset)

        private fun preview(key: String): String = if (key.length <= 40) key else key.substring(0, 40) + "..."
    }
}
