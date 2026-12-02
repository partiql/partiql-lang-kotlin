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
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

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
 *   key in any object with [PError.JSON_DUPLICATE_KEY].
 * - **Limits.** All five limits, the `MAX_` constants, are the reader's own checks, so they are the same whichever
 *   Jackson version a host loads. The whole-text limit, which Jackson doesn't have, is checked before Jackson reads
 *   the text. Jackson's own limits are the same or larger, so they only act as a backstop; when one of them
 *   fires first, the error still names this parser's limit and value.
 *
 * **Memory.** The item is built in full, as a tree of [Datum]s. It takes about 16 to 45 bytes of heap per character
 * of text, depending on its shape: an array of numbers about 27, and an array of empty strings, the worst case
 * measured, about 45. At [MAX_TEXT_LENGTH] that is up to about 900 MB for one value, not counting the text itself.
 * `JSON(...)` parses once per row, so a query over many large texts multiplies that.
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

    /** The most characters of an out-of-range number kept in its error: the number itself, or a cut with "...". */
    internal const val MAX_NUMBER_PREVIEW_LENGTH = 32

    /** A text longer than this, in characters, is rejected before it is parsed. */
    internal const val MAX_TEXT_LENGTH = 20_000_000

    /** How many tokens are read between two checks for an interrupt. */
    private const val INTERRUPT_CHECK_INTERVAL = 4_096

    /**
     * Types a number as the PartiQL literal written the same way: `DOUBLE PRECISION` with an exponent, `DECIMAL` with a
     * fraction, and otherwise `INTEGER`, `BIGINT` or `DECIMAL` by size. An exact number keeps every digit (SQL:2023
     * Subclause 5.3, Syntax Rule 29). JSON text and SQL/JSON path literals (Subclause 9.45, General Rule 1a) share it,
     * so a number has the same type in both.
     *
     * @throws PRuntimeException [PError.JSON_LIMIT_EXCEEDED] past [MAX_NUMBER_LENGTH] characters, and
     * [PError.NUMERIC_VALUE_OUT_OF_RANGE] for a number with an exponent that is too large for `DOUBLE PRECISION`.
     */
    internal fun numberOf(text: String): Datum {
        checkNumberLength(text, "number length")
        if (text.indexOf('e') >= 0 || text.indexOf('E') >= 0) {
            val d = text.toDouble()
            if (d.isInfinite()) {
                // Only a short preview of the number goes into the error, which may end up in a host's logs.
                val preview = if (text.length <= MAX_NUMBER_PREVIEW_LENGTH) {
                    text
                } else {
                    text.substring(0, MAX_NUMBER_PREVIEW_LENGTH - "...".length) + "..."
                }
                throw PErrors.numericValueOutOfRangeException(preview, PType.doublePrecision())
            }
            return Datum.doublePrecision(d) // a number too close to zero, such as 1e-400, is 0.0
        }
        if (text.indexOf('.') >= 0) {
            val dec = BigDecimal(text)
            return Datum.decimal(dec, dec.precision(), dec.scale()) // as RexConverter types an exact literal
        }
        return integerOf(BigInteger(text))
    }

    /**
     * Raises [PError.FEATURE_NOT_SUPPORTED] for a lone surrogate, escaped or raw, which the RFC doesn't specify
     * yet ([partiql/partiql-tests#175](https://github.com/partiql/partiql-tests/issues/175)). [where] names the text in
     * the message.
     */
    internal fun checkSurrogates(s: String, where: String = "JSON text") {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
                i += 2
                continue
            }
            if (Character.isSurrogate(c)) {
                throw PErrors.featureNotSupportedException("a lone surrogate in $where")
            }
            i++
        }
    }

    /** Types an integer as the PartiQL literal with the same digits: `INTEGER`, `BIGINT` or `DECIMAL` by size. */
    internal fun integerOf(n: BigInteger): Datum = when {
        n.bitLength() < Int.SIZE_BITS -> Datum.integer(n.toInt())
        n.bitLength() < Long.SIZE_BITS -> Datum.bigint(n.toLong())
        else -> BigDecimal(n).let { Datum.decimal(it, it.precision(), 0) }
    }

    // Keys are read from untrusted text, so they are not canonicalized (or interned) into the factory's shared
    // symbol table, where they would outlive the parse.
    private val factory: JsonFactory = JsonFactory().disable(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES)

    /**
     * Parses [text] into an SQL/JSON item.
     *
     * Errors are raised as a [PRuntimeException] with one of these codes:
     *
     * - [PError.INVALID_JSON_TEXT]: not JSON text.
     * - [PError.JSON_DUPLICATE_KEY]: a repeated key in an object, with [uniqueKeys].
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
            throw limit("text length", MAX_TEXT_LENGTH)
        }
        try {
            factory.createParser(text).use { parser -> return Reader(parser, uniqueKeys).read() }
        } catch (e: JsonParseException) {
            throw PErrors.invalidJsonTextException(reason(e.originalMessage), e.location?.charOffset)
        } catch (e: JsonProcessingException) {
            // Jackson's StreamConstraintsException (2.15 and later) is the only other JsonProcessingException
            // a parser raises. It isn't named here, so an older jackson-core on a host's classpath still loads.
            throw jacksonLimit(e.originalMessage)
        }
    }

    /**
     * The reasons an [PError.INVALID_JSON_TEXT] can give. They are this parser's own words: Jackson's messages are not
     * passed through, because PLK doesn't control them and they mention Jackson's own settings.
     */
    internal object Reasons {
        const val NOT_JSON = "not valid JSON text"
        const val ENDS_EARLY = "the text ends before a value is complete"
        const val MORE_TEXT = "there is more text after the value"
        const val UNEXPECTED_CHARACTER = "an unexpected character"
        const val KEY_NOT_A_STRING = "a key must be a string in double quotes"
        const val INVALID_NUMBER = "an invalid number"
        const val INVALID_ESCAPE = "an invalid escape in a string"
        const val CONTROL_CHARACTER = "a control character in a string must be escaped"
        const val COMMENT = "comments are not allowed in JSON text"
        const val NOT_UTF8 = "the text is not valid UTF-8"

        val ALL = setOf(
            NOT_JSON, ENDS_EARLY, MORE_TEXT, UNEXPECTED_CHARACTER, KEY_NOT_A_STRING, INVALID_NUMBER, INVALID_ESCAPE,
            CONTROL_CHARACTER, COMMENT, NOT_UTF8,
        )
    }

    /**
     * Parses JSON text given as UTF-8 bytes, such as a CLOB. RFC 8259 Section 8.1 requires UTF-8, so bytes that aren't
     * valid UTF-8 are [PError.INVALID_JSON_TEXT], not replaced with U+FFFD. A UTF-16 character takes at most 3 bytes
     * of UTF-8, so more than 3 times [MAX_TEXT_LENGTH] bytes is over the text limit before anything is decoded. Below
     * that, decoding stops at [MAX_TEXT_LENGTH] characters, so a long ASCII text is rejected without decoding it all.
     */
    @JvmStatic
    fun parseUtf8(bytes: ByteArray, uniqueKeys: Boolean): Datum {
        if (bytes.size.toLong() > 3L * MAX_TEXT_LENGTH) {
            throw limit("text length", MAX_TEXT_LENGTH)
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        // UTF-8 never decodes to more characters than it has bytes, so this holds any text within the limit.
        val out = CharBuffer.allocate(minOf(bytes.size, MAX_TEXT_LENGTH + 1))
        val decoded = decoder.decode(ByteBuffer.wrap(bytes), out, true)
        val flushed = if (decoded.isUnderflow) decoder.flush(out) else decoded
        when {
            decoded.isOverflow || flushed.isOverflow || out.position() > MAX_TEXT_LENGTH ->
                throw limit("text length", MAX_TEXT_LENGTH)
            decoded.isError || flushed.isError -> throw PErrors.invalidJsonTextException(Reasons.NOT_UTF8, null)
        }
        out.flip()
        return parse(out.toString(), uniqueKeys)
    }

    /**
     * Picks one of [Reasons] for one of Jackson's parse errors. Jackson's exceptions carry no code, so the reason is
     * chosen from the start of its message. Anything not recognized here is [Reasons.NOT_JSON].
     */
    internal fun reason(message: String): String = when {
        message.startsWith("Unexpected end-of-input") -> Reasons.ENDS_EARLY
        "maybe a (non-standard) comment" in message -> Reasons.COMMENT
        "was expecting double-quote to start field name" in message -> Reasons.KEY_NOT_A_STRING
        message.startsWith("Illegal unquoted character") -> Reasons.CONTROL_CHARACTER
        message.startsWith("Unrecognized character escape") -> Reasons.INVALID_ESCAPE
        message.startsWith("Invalid numeric value") || "in numeric value" in message ||
            message.startsWith("Non-standard token") -> Reasons.INVALID_NUMBER
        message.startsWith("Unexpected character") || message.startsWith("Unrecognized token") ||
            message.startsWith("Unexpected close marker") -> Reasons.UNEXPECTED_CHARACTER
        else -> Reasons.NOT_JSON
    }

    /**
     * Turns one of Jackson's StreamConstraintsException messages into this parser's limit, by name. Jackson's number
     * and key limits are the same as this parser's, so Jackson's check fires first for those two. Reporting this
     * parser's name and value keeps the error the same whichever Jackson version a host loads.
     */
    private fun jacksonLimit(message: String): PRuntimeException = when {
        message.startsWith("Document nesting depth") -> limit("nesting depth", MAX_DEPTH)
        message.startsWith("Number value length") -> limit("number length", MAX_NUMBER_LENGTH)
        message.startsWith("String value length") -> limit("string length", MAX_STRING_LENGTH)
        message.startsWith("Name length") -> limit("key length", MAX_KEY_LENGTH)
        message.startsWith("Document length") -> limit("text length", MAX_TEXT_LENGTH)
        else -> PErrors.jsonLimitExceededException("parser", null)
    }

    /**
     * Raises [PError.JSON_LIMIT_EXCEEDED], with [name] as its `LIMIT`, if [text] is longer than [MAX_NUMBER_LENGTH].
     * Check before matching a number with a regex: `java.util.regex` recurses on repeated groups, so a long number
     * could overflow the stack.
     */
    internal fun checkNumberLength(text: String, name: String) {
        if (text.length > MAX_NUMBER_LENGTH) throw limit(name, MAX_NUMBER_LENGTH)
    }

    private fun limit(name: String, max: Int): PRuntimeException = PErrors.jsonLimitExceededException(name, max.toLong())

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
                val token = next() ?: throw invalid(Reasons.ENDS_EARLY)
                val value = when (token) {
                    JsonToken.START_ARRAY, JsonToken.START_OBJECT -> {
                        if (stack.size >= MAX_DEPTH) {
                            throw limit("nesting depth", MAX_DEPTH)
                        }
                        stack.add(Container(token == JsonToken.START_OBJECT, uniqueKeys))
                        null
                    }
                    JsonToken.END_ARRAY, JsonToken.END_OBJECT -> stack.removeAt(stack.size - 1).build()
                    JsonToken.FIELD_NAME -> {
                        val key = parser.currentName
                        if (key.length > MAX_KEY_LENGTH) {
                            throw limit("key length", MAX_KEY_LENGTH)
                        }
                        checkSurrogates(key)
                        val container = stack[stack.size - 1]
                        if (container.keys != null && !container.keys.add(key)) {
                            throw PErrors.jsonDuplicateKeyException(parser.tokenLocation?.charOffset)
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
                throw invalid(Reasons.MORE_TEXT)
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
                    throw limit("string length", MAX_STRING_LENGTH)
                }
                checkSurrogates(s)
                Datum.jsonScalar(Datum.string(s))
            }
            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> Datum.jsonScalar(numberOf(parser.text))
            JsonToken.VALUE_TRUE -> Datum.jsonScalar(Datum.bool(true))
            JsonToken.VALUE_FALSE -> Datum.jsonScalar(Datum.bool(false))
            JsonToken.VALUE_NULL -> Datum.jsonNull()
            else -> throw invalid(Reasons.NOT_JSON)
        }

        private fun invalid(reason: String) = PErrors.invalidJsonTextException(reason, parser.tokenLocation?.charOffset)
    }
}
