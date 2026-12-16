package org.partiql.spi.internal.value.json.path

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tests for the item methods of SQL:2023 Subclause 9.46, General Rule 11g.ii.6, in lax and strict mode. */
class JsonPathMethodsTest {

    companion object {

        private fun json(text: String): Datum = JsonTextParser.parse(text, false)

        private fun case(path: String, input: String, expected: String) = Arguments.of(path, input, expected)

        @JvmStatic
        fun cases() = listOf(
            // type()
            case("lax $[*].type()", "[null,1,1.5,1e0,\"a\",true,[],{}]", "(\"null\" \"number\" \"number\" \"number\" \"string\" \"boolean\" \"array\" \"object\")"),
            case("lax $.type()", "[1,2]", "(\"array\")"), // type() doesn't unwrap
            case("strict $.type()", "{}", "(\"object\")"),
            case("lax $.a.type()", "{}", "()"),
            // size()
            case("lax $.size()", "[1,2,3]", "(3)"),
            case("lax $.size()", "[]", "(0)"),
            case("lax $.size()", "{\"a\":1}", "(1)"),
            case("lax $.size()", "5", "(1)"),
            case("strict $.size()", "[1,2]", "(2)"),
            case("strict $.size()", "5", "error 22039"),
            case("lax $[*].size()", "[[1,2],3]", "(2 1)"),
            // double()
            case("lax $.double()", "1", "(1.0e)"),
            case("lax $.double()", "1.5", "(1.5e)"),
            case("lax $.double()", "\" -2.5e1 \"", "(-25.0e)"),
            case("lax $.double()", "\"1\"", "(1.0e)"),
            case("lax $.double()", "\"abc\"", "error 22018"),
            case("lax $.double()", "\"1e400\"", "error 22003"),
            case("lax $.double()", "\"NaN\"", "error 22018"),
            case("lax $.double()", "\"0x\"", "error 22018"),
            case("lax $.integer()", "\"1_\"", "error 22018"), // not a T662 literal either
            case("lax $.integer()", "\"0b12\"", "error 22018"),
            case("lax $.double()", "true", "error 22036"),
            case("lax $.double()", "null", "error 22036"),
            case("lax $.double()", "{}", "error 22036"),
            case("lax $.double()", "[1,\"2\"]", "(1.0e 2.0e)"), // lax unwraps
            case("strict $.double()", "[1]", "error 22036"),
            // ceiling(), floor(), abs()
            case("lax $.ceiling()", "1.2", "(2d2,0)"),
            case("lax $.ceiling()", "-1.2", "(-1d2,0)"),
            case("lax $.floor()", "1.8", "(1d2,0)"),
            case("lax $.floor()", "-1.2", "(-2d2,0)"),
            case("lax $.ceiling()", "7", "(7)"),
            case("lax $.floor()", "1.5e0", "(1.0e)"),
            case("lax $.ceiling()", "\"1.5\"", "error 22036"), // numbers only
            case("lax $.abs()", "-3", "(3)"),
            case("lax $.abs()", "-1.50", "(1.50d3,2)"),
            case("lax $.abs()", "-2e0", "(2.0e)"),
            case("lax $.abs()", "-2147483648", "error 22003"), // an INTEGER, as in PartiQL's ABS
            case("lax $.abs()", "-2147483649", "(2147483649L)"),
            case("lax $.abs()", "\"-1\"", "error 22036"),
            case("lax $[*].abs()", "[-1,2]", "(1 2)"),
            // keyvalue()
            case("lax $.keyvalue()", "{\"a\":1,\"b\":[2]}", "({\"key\":\"a\",\"value\":1,\"id\":0} {\"key\":\"b\",\"value\":[2],\"id\":0})"),
            case("lax $.keyvalue()", "{}", "()"),
            case("lax $[*].keyvalue().id", "[{\"a\":1},{\"b\":2}]", "(0 1)"),
            case("lax $.keyvalue()", "{\"a\":1,\"a\":2}", "({\"key\":\"a\",\"value\":1,\"id\":0} {\"key\":\"a\",\"value\":2,\"id\":0})"), // IA072
            case("lax $.keyvalue()", "[{\"a\":1}]", "({\"key\":\"a\",\"value\":1,\"id\":0})"),
            case("strict $.keyvalue()", "[{\"a\":1}]", "error 2203C"),
            case("lax $.keyvalue()", "1", "error 2203C"),
            case("lax $.keyvalue() ? (@.value > 1).key", "{\"a\":1,\"b\":2}", "(\"b\")"),
            // bigint(), integer()
            case("lax $.integer()", "7", "(7)"),
            case("lax $.integer()", "\"7\"", "(7)"),
            case("lax $.integer()", "\" +7 \"", "(7)"),
            case("lax $.integer()", "2.5", "(2)"), // half to even, as PartiQL's CAST rounds a DECIMAL
            case("lax $.integer()", "3.5", "(4)"),
            case("lax $.integer()", "-2.5", "(-2)"),
            case("lax $.integer()", "2.9e0", "(2)"), // truncated, as PartiQL's CAST does a DOUBLE
            case("lax $.integer()", "\"2.5\"", "(2)"),
            case("lax $.integer()", "\"1e2\"", "(100)"),
            case("lax $.integer()", "2147483648", "error 22003"),
            case("lax $.integer()", "1e300", "error 22003"),
            case("lax $.integer()", "\"x\"", "error 22018"),
            case("lax $.integer()", "\"\"", "error 22018"),
            case("lax $.integer()", "\"1 2\"", "error 22018"),
            case("lax $.integer()", "true", "error 22036"),
            case("lax $.bigint()", "2147483648", "(2147483648L)"),
            case("lax $.bigint()", "\"9223372036854775807\"", "(9223372036854775807L)"),
            case("lax $.bigint()", "9223372036854775808", "error 22003"),
            case("lax $.bigint()", "\"-1.5\"", "(-2L)"),
            // boolean()
            case("lax $.boolean()", "true", "(true)"),
            case("lax $.boolean()", "\"TRUE\"", "(true)"),
            case("lax $.boolean()", "\" false \"", "(false)"),
            case("lax $.boolean()", "\"yes\"", "error 22018"),
            case("lax $.boolean()", "1", "error 2202V"),
            case("lax $.boolean()", "null", "error 2202V"),
            // decimal()
            case("lax $.decimal()", "1.5", "(2d38,0)"), // PartiQL's DECIMAL is DECIMAL(38, 0)
            case("lax $.decimal(5)", "123.4", "(123d5,0)"),
            case("lax $.decimal(5, 2)", "123.456", "(123.46d5,2)"),
            case("lax $.decimal(5, 2)", "\"1.005\"", "(1.01d5,2)"),
            case("lax $.decimal(5, 2)", "1.5e0", "(1.50d5,2)"),
            case("lax $.decimal(3, 1)", "123.4", "error 22003"),
            case("lax $.decimal(4, 2)", "1.0449", "(1.04d4,2)"), // rounded once, not to 1.045 and then 1.05
            case("lax $.decimal(38, 38)", "1", "error 22003"),
            case("lax $.decimal(2, 2)", "0.995", "error 22003"), // 1.00 needs three digits
            case("lax $.decimal(5, 2)", "\"x\"", "error 22018"),
            case("lax $.decimal(5, 2)", "[]", "()"), // lax unwraps an empty array to nothing
            case("lax $.decimal(5, 2)", "{}", "error 22036"),
            // number(): IV186, DECIMAL keeping every digit
            case("lax $.number()", "7", "(7d1,0)"),
            case("lax $.number()", "1.50", "(1.50d3,2)"),
            case("lax $.number()", "\"123456789012345678901234567890.5\"", "(123456789012345678901234567890.5d31,1)"),
            case("lax $.number()", "\"-0.05\"", "(-0.05d2,2)"),
            case("lax $.number()", "1.5e0", "(1.5d2,1)"),
            case("lax $.number()", "1e20", "(100000000000000000000d21,0)"),
            case("lax $.number()", "\"1e2\"", "(100d3,0)"), // an approximate literal, then its shortest decimal
            case("lax $.number()", "\"abc\"", "error 22018"),
            case("lax $.number()", "false", "error 22036"),
            // string(): IL006, PartiQL's unbounded STRING, with SQL:2023's text (Subclause 6.13 GR 12)
            case("lax $.string()", "\"a\"", "(\"a\")"),
            case("lax $.string()", "7", "(\"7\")"),
            case("lax $.string()", "-9223372036854775808", "(\"-9223372036854775808\")"),
            case("lax $.string()", "1.50", "(\"1.50\")"),
            case("lax $.string()", "0.0000001", "(\"0.0000001\")"),
            case("lax $.string()", "-12345678901234567890.5", "(\"-12345678901234567890.5\")"),
            case("lax $.string()", "1.5e0", "(\"1.5E0\")"),
            case("lax $.string()", "1e2", "(\"1.0E2\")"),
            case("lax $.string()", "1e23", "(\"1.0E23\")"), // Double.toString gives 9.999999999999999E22 on Java 11 and 17
            case("lax $.string()", "5.6843418860808015e-14", "(\"5.684341886080802E-14\")"), // the 16-digit neighbor above
            // A double becomes the shortest decimal that reads back as it, on every JVM (Java 17's
            // BigDecimal.valueOf gives 99999999999999990000000 for 1e23), then rounds once.
            case("lax $.number()", "1e23", "(100000000000000000000000d24,0)"),
            case("lax $.number()", "\"1e23\"", "(100000000000000000000000d24,0)"),
            case("lax $.number()", "2e23", "(200000000000000000000000d24,0)"),
            case("lax $.number()", "0.1e0", "(0.1d1,1)"),
            case("lax $.decimal(38, 0)", "1e23", "(100000000000000000000000d38,0)"),
            case("lax $.decimal(3, 2)", "2.675e0", "(2.68d3,2)"),
            case("lax $.string()", "4.9e-324", "(\"5.0E-324\")"), // the shortest digits that read back
            case("lax $.string()", "0.1e0", "(\"1.0E-1\")"),
            case("lax $.string()", "-1e-7", "(\"-1.0E-7\")"),
            case("lax $.string()", "123.456e10", "(\"1.23456E12\")"),
            case("lax $.string()", "0e0", "(\"0E0\")"),
            case("lax $.string()", "-0.0e0", "(\"0E0\")"),
            case("lax $.string()", "true", "(\"TRUE\")"),
            case("lax $.string()", "false", "(\"FALSE\")"),
            case("lax $.string()", "null", "error 2202X"),
            case("lax $.string()", "{}", "error 2202X"),
            case("lax $[*].string()", "[1,\"b\"]", "(\"1\" \"b\")"),
            case("lax $.string()", "[1,\"b\"]", "(\"1\" \"b\")"),
            case("strict $.string()", "[1]", "error 2202X"),
            // date()
            case("lax $.date()", "\"2024-01-31\"", "(DATE(2024-01-31))"),
            case("lax $.date()", "\" 2024-1-5 \"", "(DATE(2024-01-05))"),
            case("lax $.date()", "\"DATE '2024-01-31'\"", "(DATE(2024-01-31))"),
            case("lax $.date()", "\"date'2024-01-31'\"", "(DATE(2024-01-31))"),
            case("lax $.date()", "\"2024-02-30\"", "error 22007"),
            case("lax $.date()", "\"2024-13-01\"", "error 22007"),
            case("lax $.date()", "\"0000-01-01\"", "error 22007"),
            case("lax $.date()", "\"2024/01/31\"", "error 22007"),
            case("lax $.date()", "\"2024-01-31 10:00:00\"", "error 22007"),
            case("lax $.date()", "20240131", "error 2202W"),
            case("lax $.date().type()", "\"2024-01-31\"", "(\"date\")"),
            // time(), timestamp(), and the _tz forms
            case("lax $.time()", "\"10:20:30\"", "(TIME(0)(10:20:30))"),
            case("lax $.time()", "\"10:20:30.123456\"", "(TIME(0)(10:20:30))"), // TIME's precision is 0
            case("lax $.time(3)", "\"10:20:30.123456\"", "(TIME(3)(10:20:30.123))"),
            case("lax $.time(9)", "\"1:2:3.5\"", "(TIME(9)(01:02:03.500))"),
            case("lax $.time()", "\"10:20:30+02:00\"", "(TIME(0)(10:20:30))"), // keeps the local fields
            case("lax $.time()", "\"TIME '10:20:30'\"", "(TIME(0)(10:20:30))"),
            case("lax $.time()", "\"24:00:00\"", "error 22007"),
            case("lax $.time()", "\"10:20\"", "error 22007"),
            case("lax $.time()", "\"10:20:30Z\"", "error 22007"),
            case("lax $.time()", "1", "error 2202Y"),
            case("lax $.time_tz()", "\"10:20:30+02:00\"", "(TIMEZ(0)(10:20:30+02:00))"),
            case("lax $.time_tz(2)", "\"10:20:30.999-05:30\"", "(TIMEZ(2)(10:20:30.990-05:30))"),
            case("lax $.time_tz()", "\"10:20:30+19:00\"", "error 22007"),
            case("lax $.time_tz()", "true", "error 2202Y"),
            case("lax $.timestamp()", "\"2024-01-31 10:20:30.5\"", "(TIMESTAMP(6)(2024-01-31T10:20:30.500))"),
            case("lax $.timestamp(0)", "\"2024-01-31 10:20:30.5\"", "(TIMESTAMP(0)(2024-01-31T10:20:30))"),
            case("lax $.timestamp()", "\"2024-01-31 10:20:30+01:00\"", "(TIMESTAMP(6)(2024-01-31T10:20:30))"),
            case("lax $.timestamp()", "\"TIMESTAMP '2024-01-31 10:20:30'\"", "(TIMESTAMP(6)(2024-01-31T10:20:30))"),
            case("lax $.timestamp()", "\"2024-01-31T10:20:30\"", "error 22007"), // SQL needs a space
            case("lax $.timestamp()", "\"2024-01-31\"", "error 22007"),
            case("lax $.timestamp()", "1", "error 2202Z"),
            case("lax $.timestamp_tz()", "\"2024-01-31 10:20:30+01:00\"", "(TIMESTAMPZ(6)(2024-01-31T10:20:30+01:00))"),
            case("lax $.timestamp_tz()", "null", "error 2202Z"),
            // Every method in strict mode: a scalar works, and an array isn't unwrapped
            case("strict $.ceiling()", "1.5", "(2d2,0)"),
            case("strict $.floor()", "1.5", "(1d2,0)"),
            case("strict $.abs()", "-1", "(1)"),
            case("strict $.bigint()", "\"7\"", "(7L)"),
            case("strict $.integer()", "7", "(7)"),
            case("strict $.decimal(3, 1)", "1.25", "(1.3d3,1)"),
            case("strict $.number()", "7", "(7d1,0)"),
            case("strict $.boolean()", "true", "(true)"),
            case("strict $.type()", "[1]", "(\"array\")"),
            case("strict $.ceiling()", "[1]", "error 22036"),
            case("strict $.floor()", "[1]", "error 22036"),
            case("strict $.abs()", "[1]", "error 22036"),
            case("strict $.bigint()", "[1]", "error 22036"),
            case("strict $.integer()", "[1]", "error 22036"),
            case("strict $.decimal()", "[1]", "error 22036"),
            case("strict $.number()", "[1]", "error 22036"),
            case("strict $.boolean()", "[true]", "error 2202V"),
            case("strict $.date()", "[\"2024-01-01\"]", "error 2202W"),
            case("strict $.time()", "[\"12:00:00\"]", "error 2202Y"),
            case("strict $.time_tz()", "[\"12:00:00+01:00\"]", "error 2202Y"),
            case("strict $.timestamp()", "[\"2024-01-01 12:00:00\"]", "error 2202Z"),
            case("strict $.timestamp_tz()", "[\"2024-01-01 12:00:00+01:00\"]", "error 2202Z"),
            // Every method on SQL/JSON null
            case("lax $.type()", "null", "(\"null\")"),
            case("lax $.size()", "null", "(1)"),
            case("strict $.size()", "null", "error 22039"),
            case("lax $.ceiling()", "null", "error 22036"),
            case("lax $.floor()", "null", "error 22036"),
            case("lax $.abs()", "null", "error 22036"),
            case("lax $.keyvalue()", "null", "error 2203C"),
            case("lax $.bigint()", "null", "error 22036"),
            case("lax $.integer()", "null", "error 22036"),
            case("lax $.decimal()", "null", "error 22036"),
            case("lax $.number()", "null", "error 22036"),
            case("lax $.date()", "null", "error 2202W"),
            case("lax $.time()", "null", "error 2202Y"),
            case("lax $.time_tz()", "null", "error 2202Y"),
            case("lax $.timestamp()", "null", "error 2202Z"),
            // BIGINT and INTEGER boundaries
            case("lax $.abs()", "-9223372036854775808", "error 22003"),
            case("lax $.abs()", "-9223372036854775807", "(9223372036854775807L)"),
            case("lax $.abs()", "-2147483648", "error 22003"),
            case("lax $.bigint()", "1e19", "error 22003"),
            case("lax $.bigint()", "9223372036854775807", "(9223372036854775807L)"),
            case("lax $.integer()", "2147483647.5", "error 22003"), // rounds half to even, to 2147483648
            case("lax $.timestamp().type()", "\"2024-01-31 10:20:30\"", "(\"timestamp without time zone\")"),
            case("lax $.timestamp_tz().type()", "\"2024-01-31 10:20:30+00:00\"", "(\"timestamp with time zone\")"),
            case("lax $.time().type()", "\"10:20:30\"", "(\"time without time zone\")"),
            case("lax $.time_tz().type()", "\"10:20:30-01:00\"", "(\"time with time zone\")"),
            // Methods in filters and arithmetic
            case("lax $[*] ? (@.type() == \"number\")", "[1,\"a\",2]", "(1 2)"),
            case("lax $[*] ? (@.date() > \"2024-01-01\".date())", "[\"2023-12-31\",\"2024-06-01\"]", "(\"2024-06-01\")"),
            case("lax $[*] ? (@.integer() > 1)", "[\"1\",\"2\",\"x\"]", "(\"2\")"), // "x" fails, so Unknown
            case("lax $.a.size() + 1", "{\"a\":[1,2]}", "(3)"),
            case("lax $.a.number() * 2", "{\"a\":\"1.5\"}", "(3.0d13,1)"),
        )

        /** Renders like [JsonPathEvaluatorTest], with datetimes as their type and value. */
        private fun run(path: String, input: Datum): String =
            when (val r = JsonPathEvaluator(JsonPathReader.read(path)).evaluate(input)) {
                is JsonPathResult.Sequence -> r.items.joinToString(" ", "(", ")") { renderItem(it) }
                is JsonPathResult.Failure -> "error ${r.sqlState}"
            }

        private fun renderItem(d: Datum): String {
            if (d.jsonKind != JsonKind.SCALAR) return JsonPathEvaluatorTest.render(d)
            val v = d.jsonScalar
            return when (v.type.code()) {
                PType.DATE -> "DATE(${v.localDate})"
                PType.TIME -> "${v.type}(${v.localTime})"
                PType.TIMEZ -> "${v.type}(${v.offsetTime})"
                PType.TIMESTAMP -> "${v.type}(${v.localDateTime})"
                PType.TIMESTAMPZ -> "${v.type}(${v.offsetDateTime})"
                else -> JsonPathEvaluatorTest.render(d)
            }
        }
    }

    @ParameterizedTest
    @MethodSource("cases")
    fun `runs an item method`(path: String, input: String, expected: String) {
        assertEquals(expected, run(path, json(input)), path)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "lax $.time_tz()", // a string with no time zone needs the session's time zone
            "lax $.timestamp_tz()",
        ]
    )
    fun `a datetime without a time zone cast to one with a time zone is not supported yet`(path: String) {
        val input = if (path.contains("timestamp")) "\"2024-01-31 10:20:30\"" else "\"10:20:30\""
        val e = assertThrows<PRuntimeException> { run(path, json(input)) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
    }

    @Test
    fun `time_tz and timestamp_tz on a number are not supported yet`() {
        for (path in listOf("lax $.time_tz()", "lax $.timestamp_tz()")) {
            val e = assertThrows<PRuntimeException> { run(path, json("1")) }
            assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code(), path)
        }
    }

    @Test
    fun `boolean on 'unknown' is not supported yet`() {
        val e = assertThrows<PRuntimeException> { run("lax $.boolean()", json("\"Unknown\"")) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
    }

    @Test
    fun `type() names each datetime kind`() {
        val items = listOf(
            Datum.date(LocalDate.of(2024, 1, 1)),
            Datum.time(LocalTime.NOON, 0),
            Datum.timez(OffsetTime.of(LocalTime.NOON, ZoneOffset.UTC), 0),
            Datum.timestamp(LocalDateTime.of(2024, 1, 1, 0, 0), 6),
            Datum.timestampz(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC), 6),
        ).map { Datum.jsonScalar(it) }
        assertEquals(
            "(\"date\" \"time without time zone\" \"time with time zone\" \"timestamp without time zone\" \"timestamp with time zone\")",
            run("lax $[*].type()", Datum.jsonArray(items))
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["0x10", "-0X1f", "0o17", "0b101", "0x_F", "1_000", "1_0.5", ".5_1", "1e1_0"])
    fun `a hex, octal, binary or underscored numeric string is not a numeric literal`(text: String) {
        // PartiQL doesn't claim T661 or T662, so these are 22018, which a lax filter absorbs.
        assertEquals("error 22018", run("lax $.integer()", Datum.jsonScalar(Datum.string(text))), text)
        assertEquals("(5)", run("lax $[*] ? (@.integer() > 0)", Datum.jsonArray(listOf(Datum.jsonScalar(Datum.string(text)), json("5")))))
    }

    @Test
    fun `a numeric string past the length limit is a limit error`() {
        val long = Datum.jsonScalar(Datum.string("1".repeat(JsonTextParser.MAX_NUMBER_LENGTH + 1)))
        val e = assertThrows<PRuntimeException> { run("lax $.number()", long) }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, e.error.code())
        // A long string that isn't a numeric literal, with separators or letters, is 22018, on a small stack too.
        val separators = Datum.jsonScalar(Datum.string("1_".repeat(20_000) + "1"))
        val letters = Datum.jsonScalar(Datum.string("a".repeat(JsonTextParser.MAX_NUMBER_LENGTH + 1)))
        var result: Any? = null
        val t = Thread(null, {
            result = runCatching { listOf(run("strict $.number()", separators), run("strict $.double()", letters)) }
                .getOrElse { it }
        }, "small-stack", 512L * 1024)
        t.start()
        t.join()
        assertEquals(listOf("error 22018", "error 22018"), result)
        // So a lax filter drops it, as it drops a short non-numeric string.
        assertEquals("(5)", run("lax $[*] ? (@.double() > 0)", Datum.jsonArray(listOf(letters, json("5")))))
    }

    @Test
    fun `string() writes the shortest digits that read back`() {
        // Powers of two are the hard cases: the gap to the double below is half the gap above, so the decimal nearest
        // the exact value can read back as a neighbor. 2^-44 is 5.6843418860808015E-14. Each power of two, its two
        // neighbors, and random doubles are checked against the definition: it reads back, and no decimal with one
        // digit fewer does.
        val path = JsonPathEvaluator(JsonPathReader.read("lax $.string()"))
        val random = java.util.Random(42)
        val powers = (-1074..1023).flatMap { e ->
            val p = Math.scalb(1.0, e)
            listOf(p, Math.nextUp(p), Math.nextDown(p))
        }
        val randoms = List(50_000) { java.lang.Double.longBitsToDouble(random.nextLong()) }
        for (candidate in powers + randoms) {
            val d = if (candidate.isFinite() && candidate != 0.0) candidate else 1.5
            val result = path.evaluate(Datum.jsonScalar(Datum.doublePrecision(d))) as JsonPathResult.Sequence
            val text = result.items.single().jsonScalar.string
            assertEquals(d, text.toDouble(), text)
            // No decimal with one digit fewer reads back: neither neighbor of the exact value.
            val digits = text.substringBefore('E').replace(".", "").replace("-", "").trimEnd('0').length
            if (digits > 1) {
                val exact = java.math.BigDecimal(Math.abs(d))
                for (mode in listOf(java.math.RoundingMode.DOWN, java.math.RoundingMode.UP)) {
                    val shorter = exact.round(java.math.MathContext(digits - 1, mode)).toDouble()
                    assertTrue(shorter != Math.abs(d), "$text has a shorter spelling")
                }
            }
        }
    }

    @Test
    fun `each conversion checks for an interrupt`() {
        val methods = JsonPathMethods { if (Thread.interrupted()) throw PErrors.interruptedException() }
        val items = List(100_000) { Datum.jsonScalar(Datum.integer(it)) }
        Thread.currentThread().interrupt()
        try {
            val e = assertThrows<PRuntimeException> { methods.apply(ItemMethod.Integer, items, strict = false) }
            assertEquals(PError.INTERRUPTED, e.error.code())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `an error names the kind of item`() {
        val date = Datum.jsonScalar(Datum.date(LocalDate.of(2024, 1, 31)))
        val r = JsonPathEvaluator(JsonPathReader.read("strict $.string()")).evaluate(date) as JsonPathResult.Failure
        assertEquals("2202X", r.sqlState)
        assertEquals(".string() on a date", r.reason)
    }

    @Test
    fun `an out-of-range error shows only a preview of the number`() {
        val big = json("1" + "0".repeat(900))
        val r = JsonPathEvaluator(JsonPathReader.read("lax $.integer()")).evaluate(big) as JsonPathResult.Failure
        assertEquals("22003", r.sqlState)
        val value = r.cause!!.error.getOrNull("VALUE", String::class.java)!!
        assertEquals(JsonTextParser.MAX_NUMBER_PREVIEW_LENGTH, value.length)
    }

    @Test
    fun `chained keyvalue() is a limit error, not out of memory`() {
        // Each call triples the sequence with new objects: 16 calls ran out of a 1 GB heap.
        val e = assertThrows<PRuntimeException> { run("lax $" + ".keyvalue()".repeat(20), json("{\"a\":1}")) }
        assertEquals(PError.JSON_LIMIT_EXCEEDED, e.error.code())
    }

    @Test
    fun `keyvalue() gives each object its own id, the same each time it meets it`() {
        assertEquals("(0 1)", run("lax $.*.keyvalue().id", json("{\"a\":{\"x\":1},\"b\":{\"y\":2}}")))
        val obj = json("{\"x\":1,\"y\":2}")
        assertEquals("(0 0 0 0)", run("lax $[*].keyvalue().id", Datum.jsonArray(listOf(obj, obj))))
    }
}
