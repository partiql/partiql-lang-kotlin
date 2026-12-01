package org.partiql.spi.internal.value.json

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParseException
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.JsonToken
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Reads JSON text into an SQL/JSON item, a value of type JSON, as the JSON type RFC (partiql/partiql-lang#107,
 * "Parsing JSON text") and SQL:2023 Subclause 9.42 say.
 *
 * Jackson's streaming parser does the tokenizing and the RFC 8259 syntax. This loop builds the item from its tokens
 * and applies, in the same pass, the rules where Jackson's defaults differ from the RFC, and all the limits:
 *
 * - Nothing may follow the first value. Jackson's streaming parser reads `1 2` as two values.
 * - A number is typed by how it is written, like the PartiQL literal written the same way. Jackson reports `10.5`
 *   and `1e3` as the same float token, so the type comes from the token's text.
 * - A number with an exponent too large for DOUBLE PRECISION, such as `1e400`, is rejected. Jackson gives `Infinity`.
 * - A lone surrogate is not specified in the RFC yet, so it raises FEATURE_NOT_SUPPORTED. Jackson accepts it.
 * - With unique keys, a repeated key in any object is invalid text. Jackson keeps repeated keys by default.
 * - The limits below are this parser's own, so they are the same whichever Jackson version a host loads, and the
 *   whole text has one too, which Jackson doesn't have. Jackson's own limits are larger, so they only act as a
 *   backstop.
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
     * @param text the JSON text
     * @param uniqueKeys true for `WITH UNIQUE KEYS`: a repeated key in any object makes the text invalid
     * @return the SQL/JSON item
     * @throws org.partiql.spi.errors.PRuntimeException with INVALID_JSON_TEXT, JSON_LIMIT_EXCEEDED,
     * NUMERIC_VALUE_OUT_OF_RANGE, FEATURE_NOT_SUPPORTED or INTERRUPTED
     */
    @JvmStatic
    fun parse(text: String, uniqueKeys: Boolean): Datum {
        if (text.length > MAX_TEXT_LENGTH) {
            throw PErrors.jsonLimitExceededException("text length", MAX_TEXT_LENGTH.toLong())
        }
        try {
            factory.createParser(text).use { parser -> return Reader(parser, uniqueKeys).read() }
        } catch (e: JsonParseException) {
            throw PErrors.invalidJsonTextException(e.originalMessage, e.location?.charOffset)
        } catch (e: JsonProcessingException) {
            // Jackson's StreamConstraintsException (2.15 and later) is the only other JsonProcessingException
            // a parser raises. It isn't named here, so an older jackson-core on a host's classpath still loads.
            throw PErrors.jsonLimitExceededException(jacksonLimitName(e.originalMessage), null)
        }
    }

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
         * A JSON number has the type of the PartiQL literal written the same way: DOUBLE PRECISION with an exponent,
         * DECIMAL with a fraction, and otherwise INTEGER, BIGINT or DECIMAL by size. An exact number keeps every
         * digit (SQL:2023 Subclause 5.3, Syntax Rule 29).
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

        /** A lone surrogate, escaped or raw, is not specified in the RFC yet (partiql/partiql-tests#175). */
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
