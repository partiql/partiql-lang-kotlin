package org.partiql.spi.internal.value.json.path

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Tests for [JsonPathEvaluator]: the General Rules of SQL:2023 Subclause 9.46 in lax and strict mode, starting from
 * the examples in the JSON type RFC.
 */
class JsonPathEvaluatorTest {

    companion object {

        /** The RFC's sample document. */
        private const val P = """{"id": 7, "customer": {"name": "Bob", "Tier": "gold"},
            "items": [{"sku": "A1", "price": 10.5}, {"sku": "B2", "price": 4}], "note": null}"""

        private fun json(text: String): Datum = JsonTextParser.parse(text, false)

        /** Renders an item as JSON-like text, with each number's PartiQL type, so tests check types too. */
        fun render(d: Datum): String = when (d.jsonKind) {
            JsonKind.NULL -> "null"
            JsonKind.ARRAY -> d.joinToString(",", "[", "]") { render(it) }
            JsonKind.OBJECT -> d.fields.asSequence().joinToString(",", "{", "}") { "\"${it.name}\":${render(it.value)}" }
            else -> d.jsonScalar.let { s ->
                when (s.type.code()) {
                    PType.STRING -> "\"${s.string}\""
                    PType.BOOL -> s.boolean.toString()
                    PType.INTEGER -> "${s.int}"
                    PType.BIGINT -> "${s.long}L"
                    PType.DECIMAL -> "${s.bigDecimal.toPlainString()}d${s.type.precision},${s.type.scale}"
                    PType.DOUBLE -> "${s.double}e"
                    else -> "${s.type}($s)"
                }
            }
        }

        fun run(path: String, input: Datum, vars: Map<String, List<Datum>> = emptyMap()): String =
            when (val r = JsonPathEvaluator(JsonPathReader.read(path)).evaluate(input, vars)) {
                is JsonPathResult.Sequence -> r.items.joinToString(" ", "(", ")") { render(it) }
                is JsonPathResult.Failure -> "error ${r.sqlState}"
            }

        private fun case(path: String, input: String, expected: String) = Arguments.of(path, input, expected)

        /** Each path in lax and strict mode, over a document, and the expected sequence or SQLSTATE. */
        @JvmStatic
        fun cases() = listOf(
            // The RFC's examples
            case("lax $.id", P, "(7)"),
            case("lax $.customer.name", P, "(\"Bob\")"),
            case("lax $.note", P, "(null)"),
            case("lax $.age", P, "()"),
            case("strict $.age", P, "error 2203A"),
            case("lax $.customer", P, "({\"name\":\"Bob\",\"Tier\":\"gold\"})"),
            case("lax $.items[*].sku", P, "(\"A1\" \"B2\")"),
            case("lax $.items[*].price", P, "(10.5d3,1 4)"),
            case("lax $.items[1].sku", P, "(\"B2\")"),
            case("lax $.customer.tier", P, "()"), // keys are case sensitive
            case("lax $.customer.Tier", P, "(\"gold\")"),

            // Context variable and literals
            case("lax $", "1", "(1)"),
            case("strict $", "[1,2]", "([1,2])"),
            case("lax 1", "{}", "(1)"),
            case("lax \"a\"", "{}", "(\"a\")"),
            case("lax null", "{}", "(null)"),
            case("lax true", "{}", "(true)"),
            case("lax 0x10", "{}", "(16)"),
            case("lax 1.5e2", "{}", "(150.0e)"),

            // Member accessor: lax unwraps arrays, and skips what isn't an object
            case("lax $.a", "[{\"a\":1},{\"a\":2},3,{\"b\":4}]", "(1 2)"),
            case("strict $.a", "[{\"a\":1},{\"a\":2}]", "error 2203A"),
            case("strict $.a", "{\"a\":[1,2]}", "([1,2])"),
            case("lax $.a", "1", "()"),
            case("strict $.a", "1", "error 2203A"),
            case("strict $.a", "null", "error 2203A"),
            case("lax $.a.b", "{\"a\":[{\"b\":1},{\"b\":2}]}", "(1 2)"),
            case("lax $.a", "[[{\"a\":1}]]", "()"), // Unwrap goes one level only
            case("lax $.\"a b\"", "{\"a b\":1}", "(1)"),
            case("lax $.\"\"", "{\"\":1}", "(1)"),
            // UA075: a repeated key gives its first member; IA071: no error
            case("lax $.a", "{\"a\":1,\"a\":2}", "(1)"),
            case("strict $.a", "{\"a\":1,\"a\":2}", "(1)"),

            // Wildcard member accessor
            case("lax $.*", "{\"a\":1,\"b\":[2]}", "(1 [2])"),
            case("lax $.*", "[{\"a\":1},{\"b\":2},3]", "(1 2)"),
            case("strict $.*", "[{\"a\":1}]", "error 2203C"),
            case("strict $.*", "{\"a\":1,\"a\":2}", "(1 2)"), // UA058: every member
            case("lax $.*", "{}", "()"),

            // Array accessor: lax wraps what isn't an array
            case("lax $[0]", "[1,2,3]", "(1)"),
            case("lax $[2]", "[1,2,3]", "(3)"),
            case("lax $[last]", "[1,2,3]", "(3)"),
            case("lax $[last - 1]", "[1,2,3]", "(2)"),
            case("lax $[0 to 1]", "[1,2,3]", "(1 2)"),
            case("lax $[1 to last]", "[1,2,3]", "(2 3)"),
            case("lax $[2, 0, 1 to 2]", "[1,2,3]", "(3 1 2 3)"),
            case("lax $[0]", "5", "(5)"),
            case("lax $[0]", "{\"a\":1}", "({\"a\":1})"),
            case("lax $[1]", "5", "()"),
            case("strict $[0]", "5", "error 22039"),
            case("strict $[0]", "{\"a\":1}", "error 22039"),
            case("lax $[3]", "[1,2,3]", "()"),
            case("strict $[3]", "[1,2,3]", "error 22033"),
            case("lax $[-1]", "[1,2,3]", "()"),
            case("strict $[-1]", "[1,2,3]", "error 22033"),
            case("lax $[1 to 5]", "[1,2,3]", "(2 3)"),
            case("strict $[1 to 5]", "[1,2,3]", "error 22033"),
            case("lax $[2 to 1]", "[1,2,3]", "()"),
            case("strict $[2 to 1]", "[1,2,3]", "error 22033"),
            case("lax $[last]", "[]", "()"),
            case("strict $[last]", "[]", "error 22033"),
            case("lax $[100000000000]", "[1]", "()"),
            case("lax $[-100000000000000000000 to 0]", "[1]", "(1)"),
            // IA073: a fraction is truncated toward zero
            case("lax $[1.7]", "[1,2,3]", "(2)"),
            case("lax $[0.5]", "[1,2,3]", "(1)"),
            case("lax $[-0.5]", "[1,2,3]", "(1)"),
            case("lax $[1.9e0]", "[1,2,3]", "(2)"),
            // A subscript must be one number
            case("lax $[\"0\"]", "[1]", "error 22033"),
            case("lax $[$]", "[1]", "error 22033"),
            case("lax $[$[*]]", "[0,1]", "error 22033"),
            case("lax $[null]", "[1]", "error 22033"),
            case("lax $.a[$.i]", "{\"a\":[1,2],\"i\":1}", "(2)"),
            case("lax $.a[$.i]", "{\"a\":[1,2],\"i\":[1]}", "error 22033"),
            // "last" is the last index of the innermost array accessor
            case("lax $[$[last]]", "[0,1,2]", "(2)"),
            case("lax $[last][last]", "[[1,2],[3,4,5]]", "(5)"),
            case("lax $[0][1]", "[[1,2],[3]]", "(2)"),
            case("lax $[*][0]", "[[1,2],[3],4]", "(1 3 4)"),
            case("strict $[*][0]", "[[1,2],[3],4]", "error 22039"),

            // Wildcard array accessor
            case("lax $[*]", "[1,[2],3]", "(1 [2] 3)"),
            case("lax $[*]", "7", "(7)"),
            case("strict $[*]", "7", "error 22039"),
            case("lax $[*]", "[]", "()"),

            // Arithmetic
            case("lax 1 + 2 * 3", "{}", "(7)"),
            case("lax 7 / 2", "{}", "(3)"), // PartiQL's integer division
            case("lax 7.0 / 2", "{}", "(3.500000000000d13,12)"), // PartiQL's DECIMAL division scale
            case("lax 7 % 3", "{}", "(1)"),
            case("lax -7 % 3", "{}", "(-1)"),
            case("lax 1 / 0", "{}", "error 22012"),
            case("lax 1.5 / 0", "{}", "error 22012"),
            case("lax 1 % 0", "{}", "error 22012"),
            case("lax 2147483647 + 1", "{}", "error 22003"), // INTEGER overflow, as in PartiQL
            case("lax 2147483648 + 1", "{}", "(2147483649L)"), // a BIGINT literal plus an INTEGER
            case("lax $ + 1", "2147483647", "error 22003"),
            case("lax $ * 2", "9223372036854775807", "error 22003"),
            case("lax $ * 2", "1e308", "error 22003"),
            case("lax 1 + 1.5", "{}", "(2.5d12,1)"),
            case("lax 1 + 1e0", "{}", "(2.0e)"),
            case("lax $.a + $.b", "{\"a\":1,\"b\":2}", "(3)"),
            case("lax $.a * 2", "{\"a\":[3]}", "(6)"), // * unwraps in lax mode
            case("strict $.a * 2", "{\"a\":[3]}", "error 22038"),
            case("lax $.a + 1", "{\"a\":[3]}", "error 22038"), // + doesn't (GR 11j)
            case("lax $[*] + 1", "[1,2]", "error 22038"),
            case("lax $.x + 1", "{}", "error 22038"),
            case("lax \"a\" + 1", "{}", "error 22038"),
            case("lax $.a * 2", "{\"a\":[1,2]}", "error 22038"),
            case("lax -$", "3", "(-3)"),
            case("lax -$[*]", "[1,2.5,-3]", "(-1 -2.5d2,1 3)"),
            case("lax +$[*]", "[1,2]", "(1 2)"),
            case("strict -$", "[1,2]", "error 2203B"),
            case("lax -$", "[1,2]", "(-1 -2)"),
            case("lax -$", "\"a\"", "error 2203B"),
            case("lax +$", "\"a\"", "error 2203B"),
            case("lax -$.x", "{}", "()"),
            case("lax -$", "-2147483648", "error 22003"),
            case("lax -2147483648", "{}", "(-2147483648L)"),
            // The other integer boundaries, as PartiQL's own operators check them.
            case("lax -$", "-9223372036854775808", "error 22003"),
            case("lax -$", "9223372036854775807", "(-9223372036854775807L)"),
            case("lax $ - 1", "-2147483648", "error 22003"),
            case("lax $ / -1", "-2147483648", "error 22003"),
            case("lax $ % -1", "-2147483648", "(0)"),
            case("lax $ + 1", "9223372036854775807", "error 22003"),
            case("lax $ / -1", "-9223372036854775808", "error 22003"),

            // Filters
            case("lax $.items[*] ? (@.price > 5).sku", P, "(\"A1\")"),
            case("lax $.items ? (@.price > 5).sku", P, "(\"A1\")"), // lax unwraps before filtering
            case("strict $.items ? (@.price > 5).sku", P, "()"), // the array itself has no price
            case("strict $.items[*] ? (@.price > 5).sku", P, "(\"A1\")"),
            case("lax $[*] ? (@ == 1)", "[1,2,1]", "(1 1)"),
            case("lax $[*] ? (@ != 1)", "[1,2,null,\"1\"]", "(2 null)"),
            case("lax $[*] ? (@ <> 1)", "[1,2]", "(2)"),
            case("lax $[*] ? (@ < 2)", "[1,2,3]", "(1)"),
            case("lax $[*] ? (@ <= 2)", "[1,2,3]", "(1 2)"),
            case("lax $[*] ? (@ > 2)", "[1,2,3]", "(3)"),
            case("lax $[*] ? (@ >= 2)", "[1,2,3]", "(2 3)"),
            case("lax $[*] ? (@ == 1.0)", "[1,1.00,1e0,2]", "(1 1.00d3,2 1.0e)"),
            // Numbers compare by numeric value (8.2 GR 2): the double 0.1e0 is a little more than the exact 0.1.
            case("lax $ ? (@ == 0.1)", "0.1e0", "()"),
            case("lax $ ? (@ > 0.1)", "0.1e0", "(0.1e)"),
            case("lax $ ? (@ - 0.1 == 0)", "0.1e0", "(0.1e)"),
            case("lax $[*] ? (@ == \"a\")", "[\"a\",\"A\",\"a \"]", "(\"a\")"),
            case("lax $[*] ? (@ < \"b\")", "[\"a\",\"B\",\"c\",\"\"]", "(\"a\" \"B\" \"\")"),
            case("lax $[*] ? (@ == true)", "[true,false,1]", "(true)"),
            case("lax $[*] ? (@ < true)", "[true,false]", "(false)"),
            case("lax $[*] ? (@ == null)", "[null,0,\"\",false]", "(null)"),
            case("lax $[*] ? (@ <= null)", "[null,0]", "(null)"),
            case("lax $[*] ? (@ < null)", "[null,0]", "()"),
            case("lax $[*] ? (@ != null)", "[null,0,[1]]", "(0 1)"), // lax unwraps [1] before filtering
            case("strict $[*] ? (@ != null)", "[null,0,[1]]", "(0 [1])"), // null is comparable with anything
            // Not comparable: Unknown, so the item is dropped in both modes
            case("strict $[*] ? (@ == 1)", "[\"1\",[1],{\"a\":1},true]", "()"),
            case("lax $[*] ? (@ > \"a\")", "[1,\"b\"]", "(\"b\")"),
            // Lax unwraps the operands: an array matches if any element does
            case("lax $ ? (@.a == 2)", "{\"a\":[1,2]}", "({\"a\":[1,2]})"),
            case("strict $ ? (@.a == 2)", "{\"a\":[1,2]}", "()"),
            case("lax $ ? (@.a[*] == 2)", "{\"a\":[1,2]}", "({\"a\":[1,2]})"),
            case("strict $ ? (@.a[*] == 2)", "{\"a\":[1,2]}", "({\"a\":[1,2]})"),
            // UA073: lax stops at a match, strict at an error
            case("lax $ ? (@.a[*] == 2)", "{\"a\":[\"x\",2]}", "({\"a\":[\"x\",2]})"),
            case("strict $ ? (@.a[*] == 2)", "{\"a\":[\"x\",2]}", "()"),
            case("strict $ ? (@.a[*] == 2)", "{\"a\":[2,\"x\"]}", "()"),
            case("lax $ ? ((@.a[*] == 2) is unknown)", "{\"a\":[\"x\"]}", "({\"a\":[\"x\"]})"),
            // An error in an operand is Unknown, not an error
            case("strict $ ? (@.b == 1)", "{\"a\":1}", "()"),
            case("strict $ ? ((@.b == 1) is unknown)", "{\"a\":1}", "({\"a\":1})"),
            case("lax $ ? (@ + 1 == 2)", "[1,\"a\"]", "(1)"),
            case("lax $ ? (1 / @ > 0)", "[0,1]", "(1)"),
            // exists
            case("lax $.items ? (exists (@.sku)).sku", P, "(\"A1\" \"B2\")"),
            case("lax $ ? (exists (@.x))", "{\"a\":1}", "()"),
            case("lax $ ? (exists (@.a))", "{\"a\":null}", "({\"a\":null})"),
            case("strict $ ? (exists (@.x))", "{\"a\":1}", "()"),
            case("strict $ ? ((exists (@.x)) is unknown)", "{\"a\":1}", "({\"a\":1})"),
            case("lax $ ? ((exists (@.x)) is unknown)", "{\"a\":1}", "()"),
            // starts with
            case("lax $[*] ? (@ starts with \"ab\")", "[\"abc\",\"ab\",\"a\",\"xab\",1]", "(\"abc\" \"ab\")"),
            case("lax $[*] ? (@ starts with \"\")", "[\"\",\"a\",1]", "(\"\" \"a\")"),
            case("lax $ ? (@ starts with \"a\")", "[\"x\",1,\"ab\"]", "(\"ab\")"),
            case("strict $ ? (@[*] starts with \"a\")", "[\"ab\",1]", "()"),
            case("lax $ ? (@.a[*] starts with \"a\")", "{\"a\":[1,\"ab\"]}", "({\"a\":[1,\"ab\"]})"),
            case("strict $ ? (@.a[*] starts with \"a\")", "{\"a\":[1,\"ab\"]}", "()"),
            // Boolean operators, with three-valued logic
            case("lax $[*] ? (@ > 1 && @ < 3)", "[1,2,3]", "(2)"),
            case("lax $[*] ? (@ < 2 || @ > 2)", "[1,2,3]", "(1 3)"),
            case("lax $[*] ? (!(@ == 2))", "[1,2,3]", "(1 3)"),
            case("lax $[*] ? (!(@ == 2))", "[\"a\",2]", "()"), // !Unknown is Unknown
            case("lax $[*] ? (@ == 2 || @ == \"a\")", "[\"a\",2]", "(\"a\" 2)"),
            case("lax $[*] ? ((@ == 1) is unknown)", "[\"a\",1,null]", "(\"a\")"),
            case("lax $[*] ? ((@ > 0 && @ < 2) is unknown)", "[1,\"a\",5]", "(\"a\")"),
            case("lax $[*] ? ((@ < 0 && @ == \"x\") is unknown)", "[1]", "()"), // False && Unknown is False
            case("lax $[*] ? ((@ > 0 || @ == \"x\") is unknown)", "[1]", "()"), // True || Unknown is True
            case("lax $[*] ? ((@ < 0 || @ == \"x\") is unknown)", "[1]", "(1)"),
            // @ is the innermost filter's item
            case("lax $[*] ? (@.a[*] ? (@ > 1) == 2)", "[{\"a\":[1,2]},{\"a\":[3]}]", "({\"a\":[1,2]})"),
            case("lax $[*] ? (exists (@ ? (@ > 1)))", "[1,2,3]", "(2 3)"),
            // Chained filters and steps after a filter
            case("lax $[*] ? (@ > 1) ? (@ < 3)", "[1,2,3]", "(2)"),
            case("lax $.items[*] ? (@.price < 5).sku", P, "(\"B2\")"),
            case("lax $[*] ? (@ == $[0])", "[1,2,1]", "(1 1)"),
        )
    }

    @ParameterizedTest
    @MethodSource("cases")
    fun `runs a path`(path: String, input: String, expected: String) {
        assertEquals(expected, run(path, json(input)), path)
    }

    @Test
    fun `named variables are bound from the PASSING clause`() {
        val one = listOf(Datum.jsonScalar(Datum.integer(1)))
        assertEquals("(\"B2\")", run("lax $.items[\$i].sku", json(P), mapOf("i" to one)))
        assertEquals("(5)", run("lax \$s.a", json("{}"), mapOf("s" to listOf(json("{\"a\": 5}")))))
        assertEquals("()", run("lax \$s.a", json("{}"), mapOf("s" to listOf(Datum.jsonScalar(Datum.string("{\"a\": 5}"))))))
        assertEquals("()", run("lax \$n", json("{}"), mapOf("n" to emptyList())))
        assertEquals("(null)", run("lax \$n", json("{}"), mapOf("n" to listOf(Datum.jsonNull()))))
        assertEquals(
            "(\"ab\")",
            run("lax $[*] ? (@ starts with \$p)", json("[\"ab\",\"b\"]"), mapOf("p" to listOf(Datum.jsonScalar(Datum.string("a")))))
        )
        // A starts with variable that isn't one string is Unknown.
        assertEquals("()", run("lax $[*] ? (@ starts with \$p)", json("[\"ab\"]"), mapOf("p" to one)))
        assertEquals("(1)", run("lax \$\$", json("{}"), mapOf("$" to one)))
    }

    @Test
    fun `datetime scalars compare with the same kind`() {
        val d1 = Datum.jsonScalar(Datum.date(LocalDate.of(2024, 1, 1)))
        val d2 = Datum.jsonScalar(Datum.date(LocalDate.of(2024, 6, 1)))
        val input = Datum.jsonArray(listOf(d1, d2, Datum.jsonScalar(Datum.string("2024-01-01"))))
        assertEquals(1, items("lax $[*] ? (@ < \$d)", input, mapOf("d" to listOf(d2))).size)
        assertEquals(1, items("lax $[*] ? (@ == \$d)", input, mapOf("d" to listOf(d1))).size)
        // TIME WITH TIME ZONE compares instants: 10:00+02:00 is 08:00Z.
        val t1 = Datum.jsonScalar(Datum.timez(OffsetTime.of(10, 0, 0, 0, ZoneOffset.ofHours(2)), 0))
        val t2 = Datum.jsonScalar(Datum.timez(OffsetTime.of(8, 0, 0, 0, ZoneOffset.UTC), 0))
        assertEquals(1, items("lax $ ? (@ == \$t)", t1, mapOf("t" to listOf(t2))).size)
        // A date and a time aren't comparable.
        val t = Datum.jsonScalar(Datum.time(LocalTime.NOON, 0))
        assertEquals(0, items("lax $ ? (@ == \$t)", d1, mapOf("t" to listOf(t))).size)
        assertEquals(1, items("lax $ ? ((@ == \$t) is unknown)", d1, mapOf("t" to listOf(t))).size)
    }

    @Test
    fun `a datetime with and without a time zone is not supported yet`() {
        val t = Datum.jsonScalar(Datum.time(LocalTime.NOON, 0))
        val tz = Datum.jsonScalar(Datum.timez(OffsetTime.of(12, 0, 0, 0, ZoneOffset.UTC), 0))
        val e = assertThrows<PRuntimeException> { items("lax $ ? (@ == \$t)", t, mapOf("t" to listOf(tz))) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
    }

    @Test
    fun `strings compare by code point`() {
        // U+FF5E is less than U+1F600 by code point, but greater by UTF-16 unit.
        val input = json("[\"\\uFF5E\",\"\\uD83D\\uDE00\"]")
        assertEquals("(\"\uFF5E\")", run("lax $[*] ? (@ < \"\uD83D\uDE00\")", input))
    }

    @Test
    fun `an arithmetic failure keeps the PartiQL error as its cause`() {
        val r = JsonPathEvaluator(JsonPathReader.read("lax 1 / 0")).evaluate(json("{}"))
        assertIs<JsonPathResult.Failure>(r)
        assertEquals(PError.DIVISION_BY_ZERO, r.cause!!.error.code())
    }

    @Test
    fun `item methods are not supported yet`() {
        val e = assertThrows<PRuntimeException> { run("lax $.size()", json("[]")) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
    }

    @Test
    fun `one evaluator runs the path for many inputs`() {
        val evaluator = JsonPathEvaluator(JsonPathReader.read("lax $.a"))
        val a = evaluator.evaluate(json("{\"a\":1}")) as JsonPathResult.Sequence
        val b = evaluator.evaluate(json("{\"a\":2}")) as JsonPathResult.Sequence
        assertEquals("1 2", render(a.items.single()) + " " + render(b.items.single()))
    }

    @Test
    fun `a path at the depth limit runs on a 256 KB thread stack`() {
        val depth = JsonPathReader.MAX_DEPTH - 1
        val text = "{\"a\":".repeat(200) + "1" + "}".repeat(200)
        var thrown: Throwable? = null
        val t = Thread(null, {
            try {
                assertEquals("(1)", run("lax $" + ".a".repeat(200), json(text)))
                assertEquals("()", run("lax $" + ".a".repeat(depth), json(text)))
                assertEquals("(${depth / 2 + 1})", run("lax 1" + " + 1".repeat(depth / 2), json("{}")))
            } catch (e: Throwable) {
                thrown = e
            }
        }, "small-stack", 256L * 1024)
        t.start()
        t.join()
        thrown?.let { throw it }
    }

    @Test
    fun `a path at the nesting limit runs on a 512 KB thread stack`() {
        val n = JsonPathReader.MAX_NESTING
        val paths = listOf(
            "lax $" + " ? (exists(@".repeat(n / 2) + "))".repeat(n / 2),
            "lax " + "(".repeat(n) + "$" + ")".repeat(n),
            "lax $" + "[$".repeat(n - 1) + "[0]" + "]".repeat(n - 1),
        )
        var thrown: Throwable? = null
        val t = Thread(null, { try { paths.forEach { run(it, json("[0]")) } } catch (e: Throwable) { thrown = e } }, "small-stack", 512L * 1024)
        t.start()
        t.join()
        thrown?.let { throw it }
    }

    @Test
    fun `a nested subscript is evaluated once`() {
        // Evaluating each subscript twice made this 2^60 steps.
        val n = JsonPathReader.MAX_NESTING - 4
        assertTimeoutPreemptively(Duration.ofSeconds(30)) {
            assertEquals("(0)", run("lax $" + "[$".repeat(n) + "[0]" + "]".repeat(n), json("[0]")))
        }
    }

    @Test
    fun `a filter that reads many operands stays under the limit`() {
        // The limit is on each sequence: this semi-join reads about 10^7 items over the run, far over 20,000, but no
        // sequence holds more than 10,000 at a time.
        val orders = (0 until 10_000).joinToString(",", "[", "]") { "{\"id\":$it}" }
        val ids = (0 until 999).joinToString(",", "[", "]") { "${it * 10}" }
        val doc = json("{\"orders\":$orders,\"ids\":$ids}")
        val r = JsonPathEvaluator(JsonPathReader.read("lax $.orders[*] ? (@.id == $.ids[*])"), maxItems = 20_000).evaluate(doc)
        assertEquals(999, (r as JsonPathResult.Sequence).items.size)
    }

    @Test
    fun `a path that grows its sequence past the limit is a limit error`() {
        val doubling = JsonPathReader.read("lax $" + "[0,0]".repeat(30))
        val e = assertThrows<PRuntimeException> { JsonPathEvaluator(doubling, maxItems = 1_000).evaluate(json("1")) }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, e.error.code())
        // With the default limit: 1,000 subscripts read three times ask for 10^9 items.
        val thousand = "[" + List(1_000) { "0" }.joinToString(",") + "]"
        val e2 = assertThrows<PRuntimeException> { run("lax $" + thousand.repeat(3), json("1")) }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, e2.error.code())
        // A path error doesn't hide it, so ON ERROR can't either.
        val e3 = assertThrows<PRuntimeException> { run("lax $ ? (exists($" + thousand.repeat(3) + "))", json("1")) }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, e3.error.code())
    }

    @Test
    fun `a subscript reads an array without copying it`() {
        // Copying the array at each step made this quadratic: 10^10 steps for 100,000 elements.
        val big = Datum.jsonArray(List(100_000) { Datum.jsonScalar(Datum.integer(it)) })
        assertTimeoutPreemptively(Duration.ofSeconds(30)) {
            assertEquals("(0)", run("lax $[*] ? (@ == $[0])", big))
        }
    }

    @Test
    fun `an interrupt stops a long run`() {
        val big = Datum.jsonArray(List(10_000) { Datum.jsonScalar(Datum.integer(it)) })
        Thread.currentThread().interrupt()
        try {
            val e = assertThrows<PRuntimeException> { run("lax $[*] ? (@ == $[*])", big) }
            assertEquals(PError.INTERRUPTED, e.error.code())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `the input must be a value of type JSON, and every variable bound`() {
        val evaluator = JsonPathEvaluator(JsonPathReader.read("lax $"))
        for (input in listOf(Datum.integer(1), Datum.nullValue(PType.json()), Datum.missing())) {
            assertThrows<IllegalArgumentException>(input.toString()) { evaluator.evaluate(input) }
        }
        val withVariable = JsonPathEvaluator(JsonPathReader.read("lax $ ? (@ == \$x)"))
        assertThrows<IllegalArgumentException> { withVariable.evaluate(json("1")) }
    }

    private fun items(path: String, input: Datum, vars: Map<String, List<Datum>>): List<Datum> =
        (JsonPathEvaluator(JsonPathReader.read(path)).evaluate(input, vars) as JsonPathResult.Sequence).items
}
