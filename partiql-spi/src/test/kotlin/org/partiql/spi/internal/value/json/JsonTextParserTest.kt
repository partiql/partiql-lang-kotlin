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
import kotlin.test.assertTrue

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

    // Every reason is one of the parser's own, never Jackson's message.
    @ParameterizedTest
    @ValueSource(
        strings = [
            "NaN", "[Infinity]", "/* c */ 1", "[1] // c", "{\"a\": 1", "[1", "\"abc", "{'a': 1}", "{a: 1}",
            "[\"a\u0001b\"]", "01", "[1,]", "\"\\x\"", "tru", "[1 2]", "{\"a\" 1}", "-", "1.", ".5", "1e", "+1",
            "\uFEFF[1]", "abc", "[1] x", "[}", "", "1 2",
        ]
    )
    fun everyReasonIsTheParsersOwn(text: String) {
        val reason = error(text).getOrNull("REASON", String::class.java)
        assert(reason in JsonTextParser.Reasons.ALL) { "reason for $text: $reason" }
    }

    @Test
    fun reasonsDescribeTheProblem() {
        fun reason(text: String, uniqueKeys: Boolean = false) = error(text, uniqueKeys).getOrNull("REASON", String::class.java)
        assertEquals(JsonTextParser.Reasons.ENDS_EARLY, reason("{\"a\": 1"))
        assertEquals(JsonTextParser.Reasons.ENDS_EARLY, reason(""))
        assertEquals(JsonTextParser.Reasons.MORE_TEXT, reason("1 2"))
        assertEquals(JsonTextParser.Reasons.UNEXPECTED_CHARACTER, reason("[1,]"))
        assertEquals(JsonTextParser.Reasons.UNEXPECTED_CHARACTER, reason("[}"))
        assertEquals(JsonTextParser.Reasons.KEY_NOT_A_STRING, reason("{'a': 1}"))
        assertEquals(JsonTextParser.Reasons.INVALID_NUMBER, reason("01"))
        assertEquals(JsonTextParser.Reasons.INVALID_NUMBER, reason("NaN"))
        assertEquals(JsonTextParser.Reasons.INVALID_NUMBER, reason("+1"))
        assertEquals(JsonTextParser.Reasons.INVALID_ESCAPE, reason("\"\\x\""))
        assertEquals(JsonTextParser.Reasons.CONTROL_CHARACTER, reason("[\"a\u0001b\"]"))
        assertEquals(JsonTextParser.Reasons.COMMENT, reason("/* c */ 1"))
    }

    @Test
    fun clobBytesAreDecodedStrictlyAsUtf8() {
        assertEquals("STRING(\u00e9)", render(JsonTextParser.parseUtf8("\"\u00e9\"".toByteArray(Charsets.UTF_8), false)))
        val e = assertThrows<PRuntimeException> { JsonTextParser.parseUtf8(byteArrayOf(0x22, 0xFF.toByte(), 0xC0.toByte(), 0x22), false) }.error
        assertCode(PError.INVALID_JSON_TEXT, e)
        assertEquals(JsonTextParser.Reasons.NOT_UTF8, e.getOrNull("REASON", String::class.java))
    }

    @Test
    fun clobBytesOverTheTextLimitAreRejectedBeforeDecoding() {
        val e = assertThrows<PRuntimeException> { JsonTextParser.parseUtf8(ByteArray(3 * JsonTextParser.MAX_TEXT_LENGTH + 1), false) }.error
        assertLimit("text length", e)
    }

    @Test
    fun anAsciiClobOneCharacterOverTheTextLimitStopsDecodingAtTheLimit() {
        val bytes = ByteArray(JsonTextParser.MAX_TEXT_LENGTH + 1) { 'x'.code.toByte() }
        assertLimit("text length", assertThrows<PRuntimeException> { JsonTextParser.parseUtf8(bytes, false) }.error)
    }

    @Test
    fun aClobAtTheTextLimitIsDecodedAndParsed() {
        val text = "\"" + "x".repeat(JsonTextParser.MAX_TEXT_LENGTH - 2) + "\""
        val e = assertThrows<PRuntimeException> { JsonTextParser.parseUtf8(text.toByteArray(Charsets.UTF_8), false) }.error
        // Within the text limit, so the next limit that applies is the string length.
        assertLimit("string length", e)
    }

    @Test
    fun aNumberOutOfRangeKeepsOnlyAShortPreviewOfTheText() {
        val e = error("1" + "0".repeat(500) + "e400")
        assertCode(PError.NUMERIC_VALUE_OUT_OF_RANGE, e)
        val value = e.getOrNull("VALUE", String::class.java)!!
        assertEquals(JsonTextParser.MAX_NUMBER_PREVIEW_LENGTH, value.length)
        assertTrue(value.startsWith("1000") && value.endsWith("..."), "VALUE is $value")
    }

    @Test
    fun aMessageNotRecognizedIsNotJson() {
        assertEquals(JsonTextParser.Reasons.NOT_JSON, JsonTextParser.reason("some other Jackson message"))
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
        val top = error("""{"a": 1, "a": 2}""", uniqueKeys = true)
        assertCode(PError.JSON_DUPLICATE_KEY, top)
        assertEquals(9L, top.getOrNull("OFFSET", java.lang.Long::class.java)?.toLong())
        assertCode(PError.JSON_DUPLICATE_KEY, error("""[{"x": {"a": 1, "a": 2}}]""", uniqueKeys = true))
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
        val max = when (limit) {
            "nesting depth" -> JsonTextParser.MAX_DEPTH
            "number length" -> JsonTextParser.MAX_NUMBER_LENGTH
            "string length" -> JsonTextParser.MAX_STRING_LENGTH
            "key length" -> JsonTextParser.MAX_KEY_LENGTH
            else -> JsonTextParser.MAX_TEXT_LENGTH
        }
        assertEquals(max.toLong(), error.getOrNull("MAX", java.lang.Long::class.java)?.toLong(), "MAX of $error")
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

    // Jackson's own number and key limits equal this parser's, so Jackson's check fires first for these. The error
    // still names this parser's limit and value, as it does when this parser's check fires.
    @Test
    fun aLimitJacksonRaisesFirstHasTheSameError() {
        assertLimit("number length", error("1".repeat(JsonTextParser.MAX_NUMBER_LENGTH + 1)))
        assertLimit("number length", error("-" + "1".repeat(JsonTextParser.MAX_NUMBER_LENGTH)))
        assertLimit("number length", error("1".repeat(JsonTextParser.MAX_NUMBER_LENGTH) + ".5"))
        assertLimit("key length", error("{\"" + "k".repeat(JsonTextParser.MAX_KEY_LENGTH + 1) + "\": 1}"))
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
