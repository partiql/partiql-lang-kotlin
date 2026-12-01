package org.partiql.spi.internal.value.json

import com.fasterxml.jackson.core.StreamReadConstraints
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import kotlin.test.assertEquals

@Suppress("DEPRECATION")
class JsonTextParserTest {

    /** Renders an SQL/JSON item with each scalar's PartiQL type, so tests can compare structure and types. */
    private fun render(d: Datum): String = when (d.jsonKind) {
        JsonKind.NULL -> "null"
        JsonKind.ARRAY -> d.joinToString(",", "[", "]") { render(it) }
        JsonKind.OBJECT -> d.fields.asSequence().joinToString(",", "{", "}") { "${it.name}:${render(it.value)}" }
        else -> d.jsonScalar.let { s ->
            when (s.type.code()) {
                PType.STRING -> "STRING(${s.string})"
                PType.BOOL -> "BOOL(${s.boolean})"
                PType.INTEGER -> "INTEGER(${s.int})"
                PType.BIGINT -> "BIGINT(${s.long})"
                PType.DECIMAL -> "DECIMAL(${s.type.precision},${s.type.scale})(${s.bigDecimal.toPlainString()})"
                PType.DOUBLE -> "DOUBLE(${s.double})"
                else -> "OTHER(${s.type})"
            }
        }
    }

    private fun parse(text: String, uniqueKeys: Boolean = false): String = render(JsonTextParser.parse(text, uniqueKeys))

    private fun error(text: String, uniqueKeys: Boolean = false): PError =
        assertThrows<PRuntimeException>(text.take(60)) { JsonTextParser.parse(text, uniqueKeys) }.error

    private fun assertCode(code: Int, error: PError) = assertEquals(code, error.code(), "got ${error.name()}: $error")

    // ---------------------------------------------------------------- values

    @Test
    fun objectKeepsEveryMemberInOrderWithRepeats() {
        assertEquals("{b:INTEGER(1),a:INTEGER(2),b:INTEGER(3)}", parse("""{"b": 1, "a": 2, "b": 3}"""))
    }

    @Test
    fun nestedValuesAndScalars() {
        assertEquals(
            "{a:[BOOL(true),BOOL(false),null,STRING(x)],o:{}}",
            parse("""{"a": [true, false, null, "x"], "o": {}}""")
        )
    }

    @Test
    fun topLevelScalarsAndEmptyContainers() {
        assertEquals("STRING(abc)", parse("\"abc\""))
        assertEquals("null", parse(" null "))
        assertEquals("[]", parse("[]"))
        assertEquals("{}", parse("{}"))
    }

    @Test
    fun numbersHaveTheTypeOfTheSameLiteral() {
        assertEquals("INTEGER(7)", parse("7"))
        assertEquals("INTEGER(2147483647)", parse("2147483647"))
        assertEquals("BIGINT(2147483648)", parse("2147483648"))
        assertEquals("BIGINT(-9223372036854775808)", parse("-9223372036854775808"))
        assertEquals("DECIMAL(19,0)(9223372036854775808)", parse("9223372036854775808"))
        assertEquals("DECIMAL(3,1)(10.5)", parse("10.5"))
        assertEquals("DECIMAL(41,1)(1234567890123456789012345678901234567890.5)", parse("1234567890123456789012345678901234567890.5"))
        assertEquals("DECIMAL(43,0)(1000000000000000000000000000000000000000000)", parse("1000000000000000000000000000000000000000000"))
        assertEquals("DOUBLE(1000.0)", parse("1e3"))
        assertEquals("DOUBLE(150.0)", parse("1.5E+2"))
        assertEquals("DOUBLE(1.0E308)", parse("1e308"))
        assertEquals("INTEGER(0)", parse("-0"))
    }

    @Test
    fun aNumberTooCloseToZeroIsZero() {
        assertEquals("DOUBLE(0.0)", parse("1e-400"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["1e309", "1e400", "-1e400", "[1, 1e400]"])
    fun aNumberTooLargeForDoublePrecisionIsOutOfRange(text: String) {
        assertCode(PError.NUMERIC_VALUE_OUT_OF_RANGE, error(text))
    }

    @Test
    fun stringEscapesAndASurrogatePair() {
        assertEquals("STRING(a\"\\/\b\u000c\n\r\tz)", parse("\"a\\\"\\\\\\/\\b\\f\\n\\r\\tz\""))
        assertEquals("STRING(\uD83D\uDE00)", parse("\"\\uD83D\\uDE00\""))
        assertEquals("STRING(\uD83D\uDE00)", parse("\"\uD83D\uDE00\""))
    }

    @ParameterizedTest
    @ValueSource(strings = ["\"\\uD800\"", "\"\\uDC00\"", "\"a\\uD800b\"", "{\"\\uD800\": 1}"])
    fun anEscapedLoneSurrogateIsNotSupported(text: String) {
        assertCode(PError.FEATURE_NOT_SUPPORTED, error(text))
    }

    @Test
    fun aRawLoneSurrogateIsNotSupported() {
        assertCode(PError.FEATURE_NOT_SUPPORTED, error("\"a\uD800b\""))
    }

    // ---------------------------------------------------------------- invalid text

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", " ", "abc", "1 2", "[1] [2]", "[1,]", "{\"a\": 1,}", "01", "\uFEFF[1]", "NaN", "Infinity", "[1] // c",
            "/* c */ 1", "{'a': 1}", "{a: 1}", "[\"a\u0001b\"]", "{\"a\": 1", "[1", "\"abc", "tru", "[1 2]", "{\"a\" 1}",
            "\"\\x\"", "-", "1.", ".5", "1e", "+1",
        ]
    )
    fun invalidTextIsInvalidJsonText(text: String) {
        assertCode(PError.INVALID_JSON_TEXT, error(text))
    }

    // Jackson's messages end with advice about its own settings, or with where its source starts. A reason keeps the
    // rest of the message, and none of that.
    @ParameterizedTest
    @ValueSource(
        strings = [
            "NaN", "[Infinity]", "/* c */ 1", "[1] // c", "{\"a\": 1", "[1", "\"abc", "{'a': 1}", "{a: 1}",
            "[\"a\u0001b\"]", "01", "[1,]", "\"\\x\"", "tru", "[1 2]", "{\"a\" 1}", "-", "1.", ".5", "1e", "+1",
            "\uFEFF[1]", "abc", "[1] x",
        ]
    )
    fun aReasonHasNoJacksonSettingsOrSourceMarkers(text: String) {
        val reason = error(text).getOrNull("REASON", String::class.java)!!
        listOf("enable `", "Feature", "[Source", "REDACTED", "maybe a (non-standard)").forEach {
            assert(it !in reason) { "\"$it\" in the reason for $text: $reason" }
        }
        assert(reason.isNotBlank() && !reason.endsWith(":")) { "reason for $text: \"$reason\"" }
    }

    @Test
    fun reasonsKeepWhatJacksonFound() {
        fun reason(text: String) = error(text).getOrNull("REASON", String::class.java)
        assertEquals("Non-standard token 'NaN'", reason("NaN"))
        assertEquals("Unexpected character ('/' (code 47)): comments are not allowed in JSON text", reason("/* c */ 1"))
        assertEquals("Unexpected end-of-input: expected close marker for Object", reason("{\"a\": 1"))
        assertEquals("Unexpected end-of-input: No digit following sign", reason("-"))
    }

    @Test
    fun invalidTextReportsTheOffset() {
        val e = error("[1, 2,]")
        assertEquals(6L, e.getOrNull("OFFSET", java.lang.Long::class.java)?.toLong())
    }

    @Test
    fun textAfterTheValueReportsTheOffset() {
        val e = error("1 2")
        assertEquals(2L, e.getOrNull("OFFSET", java.lang.Long::class.java)?.toLong())
    }

    // ---------------------------------------------------------------- unique keys

    @Test
    fun withUniqueKeysARepeatedKeyIsInvalid() {
        assertCode(PError.INVALID_JSON_TEXT, error("""{"a": 1, "a": 2}""", uniqueKeys = true))
        assertCode(PError.INVALID_JSON_TEXT, error("""[{"x": {"a": 1, "a": 2}}]""", uniqueKeys = true))
    }

    @Test
    fun withUniqueKeysTheSameKeyInDifferentObjectsIsFine() {
        assertEquals("{a:{a:INTEGER(1)},b:[{a:INTEGER(2)},{a:INTEGER(3)}]}", parse("""{"a": {"a": 1}, "b": [{"a": 2}, {"a": 3}]}""", uniqueKeys = true))
    }

    @Test
    fun keysCompareByExactCodePoints() {
        assertEquals("{a:INTEGER(1),A:INTEGER(2)}", parse("""{"a": 1, "A": 2}""", uniqueKeys = true))
    }

    // ---------------------------------------------------------------- limits

    private fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)

    private fun assertLimit(limit: String, error: PError) {
        assertCode(PError.JSON_LIMIT_EXCEEDED, error)
        assertEquals(limit, error.getOrNull("LIMIT", String::class.java))
    }

    @Test
    fun nestingDepth() {
        JsonTextParser.parse(nested(JsonTextParser.MAX_DEPTH), false)
        assertLimit("nesting depth", error(nested(JsonTextParser.MAX_DEPTH + 1)))
    }

    @Test
    fun deepNestingDoesNotOverflowTheStack() {
        assertLimit("nesting depth", error(nested(200_000)))
    }

    @Test
    fun numberLength() {
        JsonTextParser.parse("1".repeat(JsonTextParser.MAX_NUMBER_LENGTH), false)
        assertLimit("number length", error("1".repeat(JsonTextParser.MAX_NUMBER_LENGTH + 1)))
    }

    @Test
    fun aHugeExponentIsBoundedByTheNumberLength() {
        assertLimit("number length", error("1e" + "9".repeat(JsonTextParser.MAX_NUMBER_LENGTH)))
    }

    @Test
    fun stringLength() {
        JsonTextParser.parse("\"" + "a".repeat(JsonTextParser.MAX_STRING_LENGTH) + "\"", false)
        assertLimit("string length", error("\"" + "a".repeat(JsonTextParser.MAX_STRING_LENGTH + 1) + "\""))
    }

    @Test
    fun keyLength() {
        JsonTextParser.parse("{\"" + "k".repeat(JsonTextParser.MAX_KEY_LENGTH) + "\": 1}", false)
        assertLimit("key length", error("{\"" + "k".repeat(JsonTextParser.MAX_KEY_LENGTH + 1) + "\": 1}"))
    }

    @Test
    fun textLengthIsCheckedBeforeParsing() {
        // Not even JSON: the length alone rejects it, so it is never parsed.
        assertLimit("text length", error("x".repeat(JsonTextParser.MAX_TEXT_LENGTH + 1)))
    }

    @Test
    fun raisingJacksonsGlobalDefaultsDoesNotRaiseOurLimits() {
        try {
            StreamReadConstraints.overrideDefaultStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(10_000).build())
            assertLimit("nesting depth", error(nested(JsonTextParser.MAX_DEPTH + 1)))
        } finally {
            StreamReadConstraints.overrideDefaultStreamReadConstraints(null)
        }
    }

    // ---------------------------------------------------------------- interrupts

    @Test
    fun anInterruptStopsALongParse() {
        val text = (1..20_000).joinToString(",", "[", "]")
        Thread.currentThread().interrupt()
        try {
            assertCode(PError.INTERRUPTED, error(text))
        } finally {
            Thread.interrupted() // clear the flag if the parse didn't
        }
    }
}
