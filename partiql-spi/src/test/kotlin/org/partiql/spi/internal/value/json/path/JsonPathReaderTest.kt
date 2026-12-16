package org.partiql.spi.internal.value.json.path

import org.antlr.v4.runtime.CharStreams
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.internal.value.json.path.antlr.JsonPathLexer
import org.partiql.spi.types.PType
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Tests for [JsonPathReader]: each production of SQL:2023 Subclause 9.46 and the lexical rules of Subclause 9.45,
 * precedence, positions of syntax errors, the deferred forms and the limits.
 */
class JsonPathReaderTest {

    private fun read(path: String): String = JsonPathReader.read(path).toString()

    private fun syntaxError(path: String): JsonPathSyntaxException =
        assertThrows<JsonPathSyntaxException>(path.take(60)) { JsonPathReader.read(path) }

    /** Runs [block] on a thread with a 512 KB stack, or [kb], and rethrows what it throws. */
    private fun onSmallStack(kb: Long = 512, block: () -> Unit) {
        var thrown: Throwable? = null
        val t = Thread(null, { try { block() } catch (e: Throwable) { thrown = e } }, "small-stack", kb * 1024)
        t.start()
        t.join()
        thrown?.let { throw it }
    }

    private fun error(path: String): PError =
        assertThrows<PRuntimeException>(path.take(60)) { JsonPathReader.read(path) }.error

    @ParameterizedTest
    @MethodSource("valid")
    fun `reads a valid path`(path: String, expected: String) {
        assertEquals(expected, read(path), path)
    }

    @ParameterizedTest
    @MethodSource("invalid")
    fun `rejects an invalid path at its position`(path: String, position: Int) {
        assertEquals(position, syntaxError(path).position, path)
    }

    @Test
    fun `a syntax error message names the 1-based character`() {
        assertEquals("Unexpected ']' at character 8 of the SQL/JSON path", syntaxError("lax $.a]").message)
        assertEquals("The path ends unexpectedly at character 7 of the SQL/JSON path", syntaxError("lax $.").message)
    }

    @Test
    fun `positions count code points, not UTF-16 units`() {
        // U+1F600 is two UTF-16 units but one character.
        assertEquals(10, syntaxError("lax $.\"\uD83D\uDE00\" ]").position)
        assertEquals(6, syntaxError("lax \"\uD83D\uDE00\\9\"").position)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "lax $ ? (@ like_regex \"a.*\")",
            "lax $ ? (@ like_regex \"a\" flag \"i\")",
            "lax $.datetime()",
            "lax $.datetime(\"YYYY-MM-DD\")",
        ]
    )
    fun `like_regex and datetime() parse but are not supported yet`(path: String) {
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error(path).code())
    }

    /** IA039: lexical features of ECMAScript editions after 5.1. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "lax 0b101", "lax 0B1", "lax 0o17", "lax 0O7", "lax 10n", "lax 0n", "lax 0xFFn",
            "lax 1_000", "lax 1_0.5", "lax 1.5_1", "lax 1e1_0", "lax .5_1", "lax 0x1_F", "lax $[1_0]",
            "lax \"\\u{41}\"", "lax '\\u{1F600}'", "lax \"a\u2028b\"", "lax 'a\u2029b'",
            "lax $.\\u{61}", "lax $.a\\u{62}", "lax $.a\uD835\uDC00", "lax $.\uD835\uDC00", "lax \$\uD835\uDC00",
        ]
    )
    fun `lexical features of later ECMAScript editions are not supported yet`(path: String) {
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error(path).code())
    }

    @Test
    fun `a lone surrogate in a string literal is not supported yet, as in JSON text`() {
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error("lax \"\\uD800\"").code())
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error("lax $.\"a\\uDC00\"").code())
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error("lax \"\\uDE00\\uD83D\"").code())
    }

    @Test
    fun `a syntax error anywhere wins over a deferred form`() {
        // Wherever the unsupported part is, an invalid path is a syntax error.
        assertEquals(19, syntaxError("lax $.datetime() + last").position)
        assertEquals(29, syntaxError("lax $ ? (@ like_regex \"a\") + @").position)
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax $.datetime()" + ".a".repeat(JsonPathReader.MAX_DEPTH)).code())
    }

    @Test
    fun `a deferred form is still a syntax error when the rest is invalid`() {
        syntaxError("lax $ ? (@ like_regex 1)")
        syntaxError("lax $.datetime(1)")
    }

    /** 9.45 Syntax Rule 2d: there are no reserved words, so each <SQL/JSON key word> is also a key name. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "abs", "bigint", "boolean", "ceiling", "date", "datetime", "decimal", "double", "exists", "false", "flag",
            "floor", "integer", "is", "keyvalue", "last", "lax", "like_regex", "null", "number", "size", "starts",
            "strict", "string", "time", "time_tz", "timestamp", "timestamp_tz", "to", "true", "type", "unknown", "with",
        ]
    )
    fun `every key word is a key name after a period`(keyWord: String) {
        assertEquals("(lax (member (member $ \"$keyWord\") \"$keyWord\"))", read("lax $.$keyWord.$keyWord"))
        assertEquals("(strict (filter $ (== (member @ \"$keyWord\") (integer 1))))", read("strict $ ? (@.$keyWord == 1)"))
    }

    @Test
    fun `every key word is in the key word block of the grammar`() {
        // endsOperand treats ABS..WITH as the key words, so a key word added outside the block would fail here.
        for (word in KEY_WORDS) {
            val type = JsonPathLexer(CharStreams.fromString(word)).nextToken().type
            assertTrue(type in JsonPathReader.KEY_WORDS, "$word has token type $type, outside ABS..WITH")
        }
        assertEquals(KEY_WORDS.size, JsonPathReader.KEY_WORDS.count())
    }

    @Test
    fun `collects the named variables`() {
        assertEquals(setOf("x", "y", "z"), JsonPathReader.read("lax \$x[\$y] ? (@ starts with \$z && @ == \$x)").variables)
        assertEquals(emptySet(), JsonPathReader.read("lax $.a").variables)
    }

    @Test
    fun `nesting up to the limit is accepted on a 512 KB thread stack`() {
        val n = JsonPathReader.MAX_NESTING
        onSmallStack {
            read("lax " + "(".repeat(n) + "$" + ")".repeat(n))
            read("lax " + "- ".repeat(n) + "1")
            read("lax $" + "[$".repeat(n) + "]".repeat(n))
            read("lax $" + " ? (exists(@".repeat(n / 2) + "))".repeat(n / 2))
            read("lax $ ? (" + "!(".repeat(n - 2) + "@ == 1" + ")".repeat(n - 1))
        }
    }

    @Test
    fun `nesting beyond the limit is a limit error, not a stack overflow`() {
        val n = JsonPathReader.MAX_NESTING + 1
        // A "-" after a multiplication "*" is a prefix operator, so it counts.
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax 1 * " + "- ".repeat(n) + "1").code())
        // So is a "-" after "to", which comes before an operand.
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax $[1 to " + "- ".repeat(n - 1) + "1]").code())
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax " + "(".repeat(n) + "$" + ")".repeat(n)).code())
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax " + "- ".repeat(n) + "1").code())
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax $" + "[$".repeat(n) + "]".repeat(n)).code())
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax $ ? (" + "!(".repeat(n) + "@ == 1" + ")".repeat(n + 1)).code())
        // Unbalanced input is still rejected without overflowing the stack.
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax " + "(".repeat(100_000)).code())
    }

    @Test
    fun `a long chain is a depth error, not a stack overflow`() {
        // At the limit, reading and printing the path fit a 256 KB stack.
        onSmallStack(256) {
            read("lax $" + ".a".repeat(JsonPathReader.MAX_DEPTH - 1))
            read("lax 1" + " + 1".repeat((JsonPathReader.MAX_DEPTH - 1) / 2))
        }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax $" + ".a".repeat(JsonPathReader.MAX_DEPTH)).code())
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax 1" + " + 1".repeat(100_000)).code())
    }

    @Test
    fun `an error message quotes only an escaped preview of the path`() {
        val message = syntaxError("lax $ " + "\"" + "x".repeat(400_000) + "\"").message!!
        assertTrue(message.length < 200, message.take(200))
        assertEquals("Unexpected character '\\u0001' at character 5 of the SQL/JSON path", syntaxError("lax \u0001").message)
        assertEquals("Unexpected '\\'a\\'' at character 7 of the SQL/JSON path", syntaxError("lax $ 'a'").message)
    }

    @Test
    fun `an interrupt stops reading a long path`() {
        val long = "lax 1" + " + 1".repeat(200_000)
        for (text in listOf(long, "lax $" + ".a".repeat(10))) {
            Thread.currentThread().interrupt()
            try {
                val e = assertThrows<PRuntimeException> { JsonPathReader.read(text) }
                assertEquals(PError.INTERRUPTED, e.error.code(), text.take(20))
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test
    fun `a plan-time error keeps the original, with its stack trace`() {
        val e = assertThrows<PRuntimeException> { JsonPathReader.read("lax " + "1".repeat(1_001)) }
        assertIs<PRuntimeException>(e.suppressed.single())
    }

    @Test
    fun `a limit or unsupported feature is a plan-time error`() {
        val paths = listOf("lax " + "(".repeat(100), "lax " + "1".repeat(1_001), "lax $ ? (@ like_regex \"a\")", "lax 0b1")
        for (path in paths) assertEquals(PErrorKind.SEMANTIC(), error(path).kind, path)
    }

    @Test
    fun `a long identifier or string is read in linear time`() {
        // Counting the error offset at every character made these quadratic: about 10^11 steps for n = 400,000, far
        // beyond the timeout, which is loose so a slow CI runner does not flake.
        val n = 400_000
        assertTimeoutPreemptively(Duration.ofSeconds(30)) {
            read("lax $." + "a".repeat(n))
            read("lax \"" + "\\n".repeat(n) + "\"")
        }
    }

    @Test
    fun `a numeric literal at the length limit is read`() {
        val n = JsonTextParser.MAX_NUMBER_LENGTH
        assertEquals(PType.DECIMAL, (JsonPathReader.read("lax " + "1".repeat(n)).expr as PathExpr.Literal).item.jsonScalar.type.code())
        assertEquals(PType.DECIMAL, (JsonPathReader.read("lax 0x" + "f".repeat(n - 2)).expr as PathExpr.Literal).item.jsonScalar.type.code())
    }

    @Test
    fun `a long numeric literal with separators is a limit error, not a stack overflow`() {
        onSmallStack {
            val e = error("lax 1" + "_1".repeat(100_000))
            assertEquals(PError.JSON_LIMIT_EXCEEDED, e.code())
            assertEquals("path number length", e.getOrNull("LIMIT", String::class.java))
        }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax 1" + "_1".repeat(500)).code())
    }

    @Test
    fun `a numeric literal too long for the JSON text limit is a limit error`() {
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax " + "1".repeat(1_001)).code())
        assertEquals(PError.JSON_LIMIT_EXCEEDED, error("lax 0x" + "f".repeat(1_000)).code())
    }

    companion object {

        private fun case(path: String, expected: String) = Arguments.of(path, expected)

        @JvmStatic
        fun valid() = listOf(
            // <JSON path mode>
            case("lax $", "(lax $)"),
            case("strict $", "(strict $)"),
            case("  strict\t$\n", "(strict $)"),

            // <JSON path primary>: variables
            case("lax \$var", "(lax \$var)"),
            case("lax \$_1", "(lax \$_1)"),
            case("lax \$\$", "(lax \$\$)"),
            case("lax $[last]", "(lax (elements $ last))"),
            case("lax $ ? (@ == 1)", "(lax (filter $ (== @ (integer 1))))"),
            case("lax ($)", "(lax $)"),
            case("lax (($.a))", "(lax (member $ \"a\"))"),

            // <JSON path literal>
            case("lax null", "(lax null)"),
            case("lax true", "(lax (bool true))"),
            case("lax false", "(lax (bool false))"),
            case("lax 0", "(lax (integer 0))"),
            case("lax 2147483647", "(lax (integer 2147483647))"),
            case("lax 2147483648", "(lax (bigint 2147483648))"),
            case("lax 9223372036854775807", "(lax (bigint 9223372036854775807))"),
            case("lax 9223372036854775808", "(lax (decimal(19, 0) 9223372036854775808))"),
            case("lax 1.50", "(lax (decimal(3, 2) 1.50))"),
            case("lax 1.", "(lax (decimal(1, 0) 1))"),
            case("lax .5", "(lax (decimal(1, 1) 0.5))"),
            case("lax 0.5e1", "(lax (double 5.0))"),
            case("lax 1E-2", "(lax (double 0.01))"),
            case("lax 1e+2", "(lax (double 100.0))"),
            case("lax 0x1F", "(lax (integer 31))"),
            case("lax 0XfF", "(lax (integer 255))"),
            case("lax 0x7FFFFFFF", "(lax (integer 2147483647))"),
            case("lax 0x80000000", "(lax (bigint 2147483648))"),
            case("lax 0x7FFFFFFFFFFFFFFF", "(lax (bigint 9223372036854775807))"),
            case("lax 0x8000000000000000", "(lax (decimal(19, 0) 9223372036854775808))"),
            case("lax 0xFFFFFFFFFF", "(lax (bigint 1099511627775))"),
            case("lax \"a\"", "(lax (string \"a\"))"),
            case("lax 'a'", "(lax (string \"a\"))"),
            case("lax \"it's\"", "(lax (string \"it's\"))"),
            case("lax 'say \"hi\"'", "(lax (string \"say \\\"hi\\\"\"))"),
            case("lax \"\"", "(lax (string \"\"))"),

            // ECMAScript 5.1 7.8.4 escapes
            case("lax \"\\\"\\'\\\\\"", "(lax (string \"\\\"'\\\\\"))"),
            case("lax \"\\b\\f\\n\\r\\t\\v\"", "(lax (string \"\\u0008\\u000c\\u000a\\u000d\\u0009\\u000b\"))"),
            case("lax \"\\0\"", "(lax (string \"\\u0000\"))"),
            case("lax \"\\x41\\u00e9\\u0042\"", "(lax (string \"A\u00e9B\"))"),
            case("lax \"\\uD83D\\uDE00\"", "(lax (string \"\uD83D\uDE00\"))"),
            case("lax \"\\a\\q\\$\"", "(lax (string \"aq$\"))"),
            case("lax \"a\\\nb\"", "(lax (string \"ab\"))"),
            case("lax \"a\\\r\nb\"", "(lax (string \"ab\"))"),
            case("lax \"a\\\rb\"", "(lax (string \"ab\"))"),
            case("lax \"a\\\u2028b\\\u2029c\"", "(lax (string \"abc\"))"),
            case("lax \"\u00e9\uD83D\uDE00\"", "(lax (string \"\u00e9\uD83D\uDE00\"))"),

            // <JSON member accessor>, <JSON wildcard member accessor>
            case("lax $.a", "(lax (member $ \"a\"))"),
            case("lax $.a.b", "(lax (member (member $ \"a\") \"b\"))"),
            case("lax $.\"a b\"", "(lax (member $ \"a b\"))"),
            case("lax $.'a.b'", "(lax (member $ \"a.b\"))"),
            case("lax $.\"\"", "(lax (member $ \"\"))"),
            case("lax $ . a", "(lax (member $ \"a\"))"),
            case("lax $.*", "(lax (member $ *))"),
            case("lax $._a1\$b", "(lax (member $ \"_a1\$b\"))"),
            case("lax $.\u00e9t\u00e9", "(lax (member $ \"\u00e9t\u00e9\"))"),
            case("lax $.\\u0061b", "(lax (member $ \"ab\"))"),
            // An escaped key word is an identifier, not the key word.
            case("lax $.n\\u0075ll", "(lax (member $ \"null\"))"),
            case("lax \$\\u0061", "(lax \$a)"),
            case("lax \$\$\$", "(lax \$\$\$)"),
            case("lax $.a\\u0062", "(lax (member $ \"ab\"))"),
            case("lax \\u0024.a", "(lax (member $ \"a\"))"),
            case("lax \\u0024x", "(lax \$x)"),
            case("lax $.a\u0301", "(lax (member $ \"a\u0301\"))"),
            case("lax $.a\u200Cb", "(lax (member $ \"a\u200Cb\"))"),
            // Key words are not reserved (9.45 SR 2d) and are case sensitive.
            case("lax $.type", "(lax (member $ \"type\"))"),
            case("lax $.size.last.lax", "(lax (member (member (member $ \"size\") \"last\") \"lax\"))"),
            case("lax $.null.true.false", "(lax (member (member (member $ \"null\") \"true\") \"false\"))"),
            case("lax $.exists.is.unknown.starts.with.to.flag.like_regex", "(lax (member (member (member (member (member (member (member (member $ \"exists\") \"is\") \"unknown\") \"starts\") \"with\") \"to\") \"flag\") \"like_regex\"))"),
            case("lax $.datetime.decimal.number.string", "(lax (member (member (member (member $ \"datetime\") \"decimal\") \"number\") \"string\"))"),
            case("lax $.Type", "(lax (member $ \"Type\"))"),
            case("lax $.STRICT", "(lax (member $ \"STRICT\"))"),

            // <JSON array accessor>, <JSON wildcard array accessor>
            case("lax $[0]", "(lax (elements $ (integer 0)))"),
            case("lax $[*]", "(lax (elements $ *))"),
            case("lax $[ * ]", "(lax (elements $ *))"),
            case("lax $[0, 2 to 4, last]", "(lax (elements $ (integer 0) (to (integer 2) (integer 4)) last))"),
            case("lax $[last - 1 to last]", "(lax (elements $ (to (- last (integer 1)) last)))"),
            case("lax $[\$i + 1]", "(lax (elements $ (+ \$i (integer 1))))"),
            case("lax $[$.a[0]]", "(lax (elements $ (elements (member $ \"a\") (integer 0))))"),
            case("lax $[$[last]]", "(lax (elements $ (elements $ last)))"),
            case("lax $[1.5]", "(lax (elements $ (decimal(2, 1) 1.5)))"),
            case("lax $[0][1]", "(lax (elements (elements $ (integer 0)) (integer 1)))"),
            case("lax $.a[*].b", "(lax (member (elements (member $ \"a\") *) \"b\"))"),
            case("lax $[0 to\"a\"]", "(lax (elements $ (to (integer 0) (string \"a\"))))"),

            // <JSON item method>
            case("lax $.type()", "(lax (method $ type))"),
            case("lax $.size()", "(lax (method $ size))"),
            case("lax $.double()", "(lax (method $ double))"),
            case("lax $.ceiling()", "(lax (method $ ceiling))"),
            case("lax $.floor()", "(lax (method $ floor))"),
            case("lax $.abs()", "(lax (method $ abs))"),
            case("lax $.keyvalue()", "(lax (method $ keyvalue))"),
            case("lax $.bigint()", "(lax (method $ bigint))"),
            case("lax $.boolean()", "(lax (method $ boolean))"),
            case("lax $.date()", "(lax (method $ date))"),
            case("lax $.integer()", "(lax (method $ integer))"),
            case("lax $.number()", "(lax (method $ number))"),
            case("lax $.string()", "(lax (method $ string))"),
            case("lax $.decimal()", "(lax (method $ decimal()))"),
            case("lax $.decimal(5)", "(lax (method $ decimal(5)))"),
            case("lax $.decimal(5, 2)", "(lax (method $ decimal(5,2)))"),
            case("lax $.time()", "(lax (method $ time()))"),
            case("lax $.time(3)", "(lax (method $ time(3)))"),
            case("lax $.time_tz(0)", "(lax (method $ time_tz(0)))"),
            case("lax $.timestamp()", "(lax (method $ timestamp()))"),
            case("lax $.timestamp_tz(6)", "(lax (method $ timestamp_tz(6)))"),
            case("lax $.decimal(38, 38)", "(lax (method $ decimal(38,38)))"),
            case("lax $.decimal(1, 0)", "(lax (method $ decimal(1,0)))"),
            case("lax $.time(9)", "(lax (method $ time(9)))"),
            case("lax $ . size ( )", "(lax (method $ size))"),
            case("lax $.a.size().type()", "(lax (method (method (member $ \"a\") size) type))"),

            // Arithmetic, precedence and associativity
            case("lax 1 + 2 * 3", "(lax (+ (integer 1) (* (integer 2) (integer 3))))"),
            case("lax (1 + 2) * 3", "(lax (* (+ (integer 1) (integer 2)) (integer 3)))"),
            case("lax 1 - 2 - 3", "(lax (- (- (integer 1) (integer 2)) (integer 3)))"),
            case("lax 8 / 4 / 2", "(lax (/ (/ (integer 8) (integer 4)) (integer 2)))"),
            case("lax 7 % 4 * 2", "(lax (* (% (integer 7) (integer 4)) (integer 2)))"),
            case("lax -1", "(lax (- (integer 1)))"),
            case("lax - - 1", "(lax (- (- (integer 1))))"),
            case("lax +$.a", "(lax (+ (member $ \"a\")))"),
            case("lax -$.a.b", "(lax (- (member (member $ \"a\") \"b\")))"),
            case("lax -$.a * 2", "(lax (* (- (member $ \"a\")) (integer 2)))"),
            case("lax 1 - -1", "(lax (- (integer 1) (- (integer 1))))"),
            case("lax 1-+1", "(lax (- (integer 1) (+ (integer 1))))"),
            case("lax $.a+1", "(lax (+ (member $ \"a\") (integer 1)))"),
            case("lax $.a-1", "(lax (- (member $ \"a\") (integer 1)))"),
            case("lax (1 + 2).abs()", "(lax (method (+ (integer 1) (integer 2)) abs))"),
            case("lax 1.5.abs()", "(lax (method (decimal(2, 1) 1.5) abs))"),
            case("lax 1..abs()", "(lax (method (decimal(1, 0) 1) abs))"),
            case("lax 1.e2", "(lax (double 100.0))"),
            case("lax \$x.a", "(lax (member \$x \"a\"))"),

            // <JSON filter expression> and the predicate language
            case("lax $ ? (@ > 1)", "(lax (filter $ (> @ (integer 1))))"),
            case("lax $?(@>1)", "(lax (filter $ (> @ (integer 1))))"),
            case("lax $ ? (@ == 1)", "(lax (filter $ (== @ (integer 1))))"),
            case("lax $ ? (@ != 1)", "(lax (filter $ (!= @ (integer 1))))"),
            case("lax $ ? (@ <> 1)", "(lax (filter $ (!= @ (integer 1))))"),
            case("lax $ ? (@ < 1)", "(lax (filter $ (< @ (integer 1))))"),
            case("lax $ ? (@ <= 1)", "(lax (filter $ (<= @ (integer 1))))"),
            case("lax $ ? (@ >= 1)", "(lax (filter $ (>= @ (integer 1))))"),
            case("lax $ ? (@.a + 1 == $.b * 2)", "(lax (filter $ (== (+ (member @ \"a\") (integer 1)) (* (member $ \"b\") (integer 2)))))"),
            case("lax $ ? (exists (@.a))", "(lax (filter $ (exists (member @ \"a\"))))"),
            case("lax $ ? (exists(@))", "(lax (filter $ (exists @)))"),
            case("lax $ ? (@ starts with \"ab\")", "(lax (filter $ (starts_with @ \"ab\")))"),
            case("lax $ ? (@ starts with \$p)", "(lax (filter $ (starts_with @ \$p)))"),
            case("lax $ ? ((@ > 1) is unknown)", "(lax (filter $ (is_unknown (> @ (integer 1)))))"),
            case("lax $ ? (!(@ > 1))", "(lax (filter $ (! (> @ (integer 1)))))"),
            case("lax $ ? (!exists(@.a))", "(lax (filter $ (! (exists (member @ \"a\")))))"),
            case("lax $ ? (@ > 1 && @ < 5)", "(lax (filter $ (&& (> @ (integer 1)) (< @ (integer 5)))))"),
            case("lax $ ? (@ < 1 || @ > 5)", "(lax (filter $ (|| (< @ (integer 1)) (> @ (integer 5)))))"),
            case(
                "lax $ ? (@ == 1 || @ == 2 && @ == 3)",
                "(lax (filter $ (|| (== @ (integer 1)) (&& (== @ (integer 2)) (== @ (integer 3))))))"
            ),
            case(
                "lax $ ? ((@ == 1 || @ == 2) && @ == 3)",
                "(lax (filter $ (&& (|| (== @ (integer 1)) (== @ (integer 2))) (== @ (integer 3)))))"
            ),
            case(
                "lax $ ? (@ == 1 && @ == 2 && @ == 3)",
                "(lax (filter $ (&& (&& (== @ (integer 1)) (== @ (integer 2))) (== @ (integer 3)))))"
            ),
            case("lax $ ? ((@ == 1))", "(lax (filter $ (== @ (integer 1))))"),
            case("lax $ ? (($.a) == 1)", "(lax (filter $ (== (member $ \"a\") (integer 1))))"),
            case("lax $ ? ((((@)) == 1))", "(lax (filter $ (== @ (integer 1))))"),
            case("lax $ ? (@ ? (@ > 1) == 2)", "(lax (filter $ (== (filter @ (> @ (integer 1))) (integer 2))))"),
            case("lax $.a ? (@.b == 1).c", "(lax (member (filter (member $ \"a\") (== (member @ \"b\") (integer 1))) \"c\"))"),
            case("lax $[*] ? (@[last] == 1)", "(lax (filter (elements $ *) (== (elements @ last) (integer 1))))"),
            case("lax $ ? (@.type() == \"number\")", "(lax (filter $ (== (method @ type) (string \"number\"))))"),
            case("lax $ ? (@ == null)", "(lax (filter $ (== @ null)))"),
            case("lax $ ? (true == @)", "(lax (filter $ (== (bool true) @)))"),
            case("lax $ ? (@.starts starts with \"a\")", "(lax (filter $ (starts_with (member @ \"starts\") \"a\")))"),
            case("lax $ ? (@ > 1) ? (@ < 5)", "(lax (filter (filter $ (> @ (integer 1))) (< @ (integer 5))))"),
            case("lax $.a ? (exists(@.b))[0]", "(lax (elements (filter (member $ \"a\") (exists (member @ \"b\"))) (integer 0)))"),
            case("lax $[$ ? (@ == last)]", "(lax (elements $ (filter $ (== @ last))))"),
            case("lax $[$.to to 1]", "(lax (elements $ (to (member $ \"to\") (integer 1))))"),
            // "is" and "unknown" are ordinary key names elsewhere.
            case("lax $ ? (@.is == @.unknown)", "(lax (filter $ (== (member @ \"is\") (member @ \"unknown\"))))"),
        )

        private fun bad(path: String, position: Int) = Arguments.of(path, position)

        @JvmStatic
        fun invalid() = listOf(
            // Mode
            bad("$", 0),
            bad("", 0),
            bad("LAX $", 0),
            bad("Strict $", 0),
            bad("lax", 3),
            bad("lax $ $", 6),
            bad("lax strict $", 4),
            // 9.46 SR 5 and SR 6
            bad("lax @", 4),
            bad("lax @.a", 4),
            bad("lax last", 4),
            bad("lax $.a[0] + last", 13),
            bad("lax $ ? (@ == last)", 14),
            bad("lax $[(@)]", 7),
            // Comments, regex literals and other punctuators of ECMAScript are not part of the language.
            bad("lax $ /* c */", 7), // "/" and "*" are operators
            bad("lax $ // c", 7),
            bad("lax $;", 5),
            bad("lax $.a = 1", 8),
            bad("lax $.a === 1", 8),
            bad("lax $.a ** 2", 9),
            bad("lax $.**", 8),
            bad("lax $.a{1}", 7),
            bad("lax #", 4),
            bad("lax $.a ~ 1", 8),
            // ECMAScript punctuators split by longest match, as in ECMAScript.
            bad("lax 1--1", 5),
            bad("lax --1", 4),
            bad("lax $[1++1]", 7),
            bad("lax $ ? (@ === 1)", 11),
            bad("lax $ ? (@ !== 1)", 11),
            bad("lax $ ? (@ << 1)", 11),
            bad("lax $ ? (@ >>= 1)", 11),
            bad("lax $ ? (@ <<= 1)", 11),
            bad("lax $.a -= 1", 8),
            // Numeric literals (ECMAScript 5.1 7.8.3)
            bad("lax 01", 4),
            bad("lax 01n", 4),
            bad("lax 0b", 4),
            bad("lax 00.5", 4),
            bad("lax 1e", 4),
            bad("lax 1e+", 4),
            bad("lax 1x", 4),
            // Not a numeric literal in any ECMAScript edition, so not a later-edition feature either.
            bad("lax 0b12", 4),
            bad("lax 0o9", 4),
            bad("lax 0bad", 4),
            bad("lax 1_", 4),
            bad("lax 1__0", 4),
            bad("lax 0_1", 4),
            bad("lax 1_e2", 4),
            bad("lax 0x", 4),
            bad("lax 0xg", 4),
            bad("lax 3in", 4),
            bad("lax $[3to 5]", 6),
            bad("lax 1\\u0061", 4),
            bad("lax 1e400", 4),
            bad("lax -1e400", 5),
            bad("lax Infinity", 4),
            bad("lax NaN", 4),
            // String literals (ECMAScript 5.1 7.8.4)
            bad("lax \"abc", 4),
            bad("lax 'abc", 4),
            bad("lax \"a\nb\"", 4),
            bad("lax \"\\1\"", 5),
            bad("lax \"ab\\9\"", 7),
            bad("lax \"\\01\"", 5),
            bad("lax \"\\x4\"", 5),
            bad("lax \"\\xZZ\"", 5),
            bad("lax \"\\u12\"", 5),
            bad("lax \"a\" \"b\"", 8),
            bad("lax `a`", 4),
            // Identifiers (ECMAScript 5.1 7.6)
            bad("lax $.1a", 5), // ".1a" is a number followed by a letter
            bad("lax $.5", 5), // ".5" is a number, so it is not a key name
            bad("lax $.\\uD800", 6),
            bad("lax $.\\u0041\\uD800", 12),
            bad("lax $.-a", 6),
            bad("lax $.\\u0031", 6),
            bad("lax $.a\\u002D", 7),
            bad("lax $.\\u0024a", 6),
            bad("lax $.\\u004", 6),
            bad("lax $.\uD83D\uDE00", 6),
            bad("lax \$a\\u0020", 6),
            bad("lax a", 4),
            bad("lax \$1", 5), // the name of a named variable is an identifier
            bad("lax \$\\u0031", 5),
            bad("lax $ a", 6),
            bad("lax n\\u0075ll", 4),
            bad("lax $.t\\u0079pe()", 15),
            bad("lax 1.abs()", 4), // "1.abs" is a number followed by a letter
            bad("lax $.a b", 8),
            // Member and array accessors
            bad("lax $.", 6),
            bad("lax $..a", 6),
            bad("lax $.[0]", 6),
            bad("lax .a", 4),
            bad("lax $[]", 6),
            bad("lax $[0,]", 8),
            bad("lax $[,0]", 6),
            bad("lax $[0 to]", 10),
            bad("lax $[0 to 1 to 2]", 13),
            bad("lax $[*, 0]", 7),
            bad("lax $[0", 7),
            bad("lax $.*.*.", 10),
            bad("lax $[\"a\":1]", 9),
            // Item methods
            bad("lax $.type(1)", 11),
            bad("lax $.size(", 11),
            bad("lax $.decimal(1.5)", 14),
            bad("lax $.decimal(1e2)", 14),
            bad("lax $.decimal(-1)", 14),
            bad("lax $.decimal(,2)", 14),
            bad("lax $.decimal(1,)", 16),
            bad("lax $.decimal(1, 2, 3)", 18),
            bad("lax $.decimal(99999999999)", 14),
            bad("lax $.decimal(0)", 14), // DECIMAL precision is 1 to 38
            bad("lax $.decimal(39)", 14),
            bad("lax $.decimal(5, 6)", 17), // the scale is at most the precision
            bad("lax $.decimal(5, 0x1)", 17),
            bad("lax $.time(10)", 11), // fractional seconds are 0 to 9 digits
            bad("lax $.timestamp_tz(10)", 19),
            bad("lax $.time(\$p)", 11),
            bad("lax $.time(1.)", 11),
            bad("lax $.time(.5)", 11),
            bad("lax $.timestamp(1, 2)", 17),
            bad("lax $.datetime(\$p)", 15),
            bad("lax $.ceiling(1)", 14),
            bad("lax $.foo()", 9),
            bad("lax $.Abs()", 9),
            // Filters and predicates
            bad("lax $ ? @ > 1", 8),
            bad("lax $ ? ()", 9),
            bad("lax $ (@ > 1)", 6),
            bad("lax $ ? (@)", 10),
            bad("lax $ ? (1)", 10),
            bad("lax $ ? (@.a)", 12),
            bad("lax $ ? (true)", 13),
            bad("lax $ ? (@ == 1 == 2)", 16),
            bad("lax $ ? (@ < 1 < 2)", 15),
            bad("lax $ ? (!@ == 1)", 10),
            bad("lax $ ? (! @.a > 1)", 11),
            bad("lax $ ? (@ = 1)", 11),
            bad("lax $ ? (@ & @)", 11),
            bad("lax $ ? (@ | @)", 11),
            bad("lax $ ? (@ == 1 and @ == 2)", 16),
            bad("lax $ ? (@ starts with 1)", 23),
            bad("lax $ ? (@ starts with @)", 23),
            bad("lax $ ? (@ starts with \"a\" + \"b\")", 27),
            bad("lax $ ? (@ starts \"a\")", 18),
            bad("lax $ ? (@ > 1 is unknown)", 15),
            bad("lax $ ? ((@ > 1) is known)", 20),
            bad("lax $ ? ((@ > 1) is not unknown)", 20),
            bad("lax $ ? (exists @)", 16),
            bad("lax $ ? (exists (@ > 1))", 19),
            bad("lax $ ? (@ like_regex \$p)", 22),
            bad("lax $ ? (@ like_regex \"a\" flag)", 30),
            bad("lax $ ? (@ > 1) == 1", 16),
            bad("lax $ == 1", 6),
            bad("lax $ && $", 6),
            bad("lax !$", 4),
            bad("lax exists($)", 4),
            bad("lax $ ? (EXISTS(@))", 9),
        )
    }
}

/** The 33 <SQL/JSON key word>s of SQL:2023 Subclause 9.45. */
private val KEY_WORDS = listOf(
    "abs", "bigint", "boolean", "ceiling", "date", "datetime", "decimal", "double", "exists", "false", "flag",
    "floor", "integer", "is", "keyvalue", "last", "lax", "like_regex", "null", "number", "size", "starts",
    "strict", "string", "time", "time_tz", "timestamp", "timestamp_tz", "to", "true", "type", "unknown", "with",
)
