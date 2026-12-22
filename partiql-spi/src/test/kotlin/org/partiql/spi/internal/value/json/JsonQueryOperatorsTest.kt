package org.partiql.spi.internal.value.json

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.FnJsonQueryOperators
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.DEFAULT
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.EMPTY_ARRAY
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.EMPTY_OBJECT
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.FALSE
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.NULL
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.TRUE
import org.partiql.spi.internal.value.json.JsonQueryOperators.Behavior.UNKNOWN
import org.partiql.spi.internal.value.json.JsonQueryOperators.Quotes
import org.partiql.spi.internal.value.json.JsonQueryOperators.Quotes.KEEP
import org.partiql.spi.internal.value.json.JsonQueryOperators.Quotes.OMIT
import org.partiql.spi.internal.value.json.JsonQueryOperators.Wrapper
import org.partiql.spi.internal.value.json.JsonQueryOperators.Wrapper.CONDITIONAL
import org.partiql.spi.internal.value.json.JsonQueryOperators.Wrapper.UNCONDITIONAL
import org.partiql.spi.internal.value.json.JsonQueryOperators.Wrapper.WITHOUT
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests for `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` at runtime, through the hidden functions the planner calls,
 * following the RFC's examples on its sample document.
 */
class JsonQueryOperatorsTest {

    private val doc = """{"id": 7, "customer": {"name": "Bob", "Tier": "gold"},
        "items": [{"sku": "A1", "price": 10.5}, {"sku": "B2", "price": 4}], "note": null}"""

    private val p = Datum.string(doc)
    private val pj = JsonTextParser.parse(doc, false)

    private data class Arg(val name: String, val value: Datum, val formatJson: Boolean = false)

    private fun passing(args: List<Arg>) = listOf(
        Datum.array(args.map { Datum.string(it.name) }),
        Datum.array(args.map { it.value }),
        Datum.array(args.map { Datum.bool(it.formatJson) }),
    )

    private fun value(
        input: Datum,
        path: String,
        returning: PType = PType.string(),
        onEmpty: Behavior = NULL,
        emptyDefault: Datum = Datum.nullValue(),
        onError: Behavior = NULL,
        errorDefault: Datum = Datum.nullValue(),
        args: List<Arg> = emptyList(),
        inputType: PType = input.type,
    ): Datum {
        // The planner casts a default to the RETURNING type when it compiles the call.
        val params = listOf(input, Datum.string(path)) + passing(args) + listOf(
            Datum.string(onEmpty.name), default(emptyDefault, returning), Datum.string(onError.name), default(errorDefault, returning),
            Datum.nullValue(returning),
        )
        val types = (listOf(inputType) + params.drop(1).map { it.type }).toTypedArray()
        val fn = FnJsonQueryOperators.JSON_VALUE.getInstance(types)!!
        return fn.invoke(params.toTypedArray())
    }

    private fun default(literal: Datum, returning: PType): Datum {
        val params = arrayOf(literal, Datum.nullValue(returning))
        return FnJsonQueryOperators.JSON_VALUE_DEFAULT.getInstance(params.map { it.type }.toTypedArray())!!.invoke(params)
    }

    private fun query(
        input: Datum,
        path: String,
        returning: PType? = null,
        wrapper: Wrapper = WITHOUT,
        quotes: Quotes = KEEP,
        onEmpty: Behavior = NULL,
        onError: Behavior = NULL,
        args: List<Arg> = emptyList(),
        inputType: PType = input.type,
    ): Datum {
        val params = listOf(input, Datum.string(path)) + passing(args) +
            listOf(Datum.string(wrapper.name), Datum.string(quotes.name), Datum.string(onEmpty.name), Datum.string(onError.name)) +
            listOfNotNull(returning?.let { Datum.nullValue(it) })
        val overload = if (returning == null) FnJsonQueryOperators.JSON_QUERY else FnJsonQueryOperators.JSON_QUERY_RETURNING
        val types = (listOf(inputType) + params.drop(1).map { it.type }).toTypedArray()
        return overload.getInstance(types)!!.invoke(params.toTypedArray())
    }

    private fun exists(input: Datum, path: String, onError: Behavior = FALSE, args: List<Arg> = emptyList(), inputType: PType = input.type): Datum {
        val params = listOf(input, Datum.string(path)) + passing(args) + listOf(Datum.string(onError.name))
        val types = (listOf(inputType) + params.drop(1).map { it.type }).toTypedArray()
        return FnJsonQueryOperators.JSON_EXISTS.getInstance(types)!!.invoke(params.toTypedArray())
    }

    private fun text(d: Datum): String = JsonTextWriter.write(d, Int.MAX_VALUE)!!

    private fun code(block: () -> Unit): Int = assertThrows<PRuntimeException> { block() }.error.code()

    @Test
    fun `JSON_VALUE reads a scalar as STRING by default`() {
        assertEquals("Bob", value(p, "lax $.customer.name").string)
        assertEquals("7", value(pj, "lax $.id").string)
        assertEquals(PType.STRING, value(pj, "lax $.id").type.code())
    }

    @Test
    fun `JSON_VALUE casts to the RETURNING type`() {
        assertEquals(7, value(p, "lax $.id", PType.integer()).int)
        assertEquals(BigDecimal("10.50"), value(p, "lax $.items[0].price", PType.decimal(5, 2)).bigDecimal)
        assertEquals(10.5, value(p, "lax $.items[0].price", PType.doublePrecision()).double)
        assertEquals(LocalDate.of(2024, 1, 31), value(Datum.string("""{"d": "2024-01-31"}"""), "lax $.d.date()", PType.date()).localDate)
        assertEquals(true, value(Datum.string("""{"b": " TRUE "}"""), "lax $.b", PType.bool()).boolean)
        // PartiQL's CAST: a boolean is 1 or 0, a number is true unless it is 0, and a string reads as Ion's numbers.
        assertEquals(1, value(Datum.string("""{"b": true}"""), "lax $.b", PType.integer()).int)
        assertEquals(false, value(Datum.string("""{"n": 0.0}"""), "lax $.n", PType.bool()).boolean)
        assertEquals(16, value(Datum.string("""{"s": "0x10"}"""), "lax $.s", PType.integer()).int)
        assertEquals(1000, value(Datum.string("""{"s": "1_000"}"""), "lax $.s", PType.integer()).int)
        assertEquals(-2.5F, value(Datum.string("""{"n": -2.5e0}"""), "lax $.n", PType.real()).float)
        assertEquals("1", value(Datum.string("""{"n": 12}"""), "lax $.n", PType.varchar(1)).string) // CAST truncates
        // A string isn't a datetime to PartiQL's CAST, so it is 2203G; a path's .date() reads it.
        assertTrue(value(Datum.string("""{"d": "2024-01-31"}"""), "lax $.d", PType.date()).isNull)
        assertEquals("2024-01-31", value(Datum.string("""{"d": "2024-01-31"}"""), "lax $.d.date()").string)
        // Code points, not UTF-16 units.
        assertEquals("😀", value(Datum.string("""{"s": "😀😀"}"""), "lax $.s", PType.varchar(1)).string)
        assertEquals("😀", String(value(Datum.string("""{"s": "😀é"}"""), "lax $.s", PType.clob(5)).bytes, Charsets.UTF_8))
        // A character string result is PartiQL's CAST text, as the RFC says, not SQL:2023's (TRUE, 1.5E0).
        val texts = mapOf(
            "true" to "true", "1e3" to "1000.0", "1.5e0" to "1.5", "1e23" to "1.0E23", "1e7" to "1.0E7",
            "0.001e0" to "0.001", "10.50" to "10.50", "0.0000001" to "1E-7", "-7" to "-7",
        )
        for ((json, text) in texts) {
            assertEquals(text, value(Datum.string("""{"b": $json}"""), "lax $.b").string, json)
        }
        assertEquals("7", value(p, "lax $.id", PType.varchar(10)).string)
        assertEquals("Bob  ", value(p, "lax $.customer.name", PType.character(5)).string)
    }

    @Test
    fun `JSON_VALUE gives NULL for SQL JSON null, empty and errors by default`() {
        assertTrue(value(p, "lax $.note").isNull)
        assertTrue(value(p, "lax $.age").isNull) // empty
        assertTrue(value(p, "lax $.customer").isNull) // 2203F, ON ERROR
        assertTrue(value(p, "lax $.items[*].sku").isNull) // 22034
        assertTrue(value(Datum.string("abc"), "lax $.a").isNull) // 22032
        assertTrue(value(Datum.string("""{"n": 3000000000}"""), "lax $.n", PType.integer()).isNull) // 22003
        assertTrue(value(p, "lax $.customer.name", PType.integer()).isNull) // 22018
        assertTrue(value(Datum.string("""{"d": "2024-01-31"}"""), "lax $.d.date()", PType.time()).isNull) // 2203G
        assertTrue(value(Datum.string("""{"n": 1e400}"""), "lax $.n").isNull) // 22032: too large for DOUBLE PRECISION
        assertTrue(value(Datum.string("""{"n": 40000}"""), "lax $.n", PType.smallint()).isNull) // 22003, not wrapped
        assertEquals(PType.INTEGER, value(p, "lax $.note", PType.integer()).type.code())
    }

    @Test
    fun `JSON_VALUE DEFAULT ON EMPTY and ON ERROR`() {
        assertEquals(0, value(p, "lax $.age", PType.integer(), DEFAULT, Datum.integer(0)).int)
        // Strict mode: a missing member is an error, so ON ERROR applies, not ON EMPTY.
        assertEquals(2, value(p, "strict $.age", PType.integer(), DEFAULT, Datum.integer(1), DEFAULT, Datum.integer(2)).int)
        assertEquals(1, value(p, "lax $.age", PType.integer(), DEFAULT, Datum.integer(1), DEFAULT, Datum.integer(2)).int)
        assertEquals(true, value(p, "lax $.age", PType.bool(), DEFAULT, Datum.integer(5)).boolean)
        assertEquals(PType.INTEGER, value(p, "lax $.age", PType.integer(), DEFAULT, Datum.nullValue()).type.code())
    }

    @Test
    fun `json_value_default casts a literal with CAST's rules, and raises what CAST raises`() {
        assertEquals(1, default(Datum.bool(true), PType.integer()).int)
        assertEquals("2024-01-31", default(Datum.date(LocalDate.of(2024, 1, 31)), PType.string()).string)
        assertEquals(16, default(Datum.string("0x10"), PType.bigint()).long)
        assertTrue(default(Datum.nullValue(), PType.date()).isNull)
        assertEquals(PError.INVALID_CHAR_VALUE_FOR_CAST, code { default(Datum.string("x"), PType.integer()) })
        assertEquals(PError.NUMERIC_VALUE_OUT_OF_RANGE, code { default(Datum.integer(300), PType.tinyint()) })
        assertEquals(PError.UNDEFINED_CAST, code { default(Datum.string("2024-01-31"), PType.date()) })
        assertEquals(PError.FEATURE_NOT_SUPPORTED, code { default(Datum.missing(), PType.integer()) })
    }

    @Test
    fun `JSON_VALUE of a string with a huge exponent doesn't write out its digits`() {
        val exact = listOf(PType.tinyint(), PType.smallint(), PType.integer(), PType.bigint(), PType.decimal(5, 2), PType.numeric(5, 2), PType.decimal(38, 38))
        assertTimeoutPreemptively(Duration.ofSeconds(30)) {
            for (type in exact) {
                for (s in listOf("1d99999999", "-1d99999999", "12.5d2147483647")) {
                    assertTrue(value(Datum.string("\"$s\""), "lax $", type).isNull, "$s to $type") // 22003
                    assertEquals(PError.NUMERIC_VALUE_OUT_OF_RANGE, code { default(Datum.string(s), type) }, "$s to $type")
                }
                val zero = default(Datum.integer(0), type).toString()
                for (s in listOf("1d-99999999", "-1d-99999999", "12.5d-2147483640")) {
                    assertEquals(zero, value(Datum.string("\"$s\""), "lax $", type).toString(), "$s to $type")
                }
                // Zero is in range whatever its exponent.
                for (n in listOf("0E+99999999", "0E-99999999")) {
                    val args = listOf(Arg("n", Datum.decimal(BigDecimal(n))))
                    assertEquals(zero, value(Datum.string("{}"), "lax \$n", type, args = args).toString(), "$n to $type")
                }
            }
        }
    }

    @Test
    fun `JSON_VALUE of a string with an exponent rounds and checks the range at the limits`() {
        fun cast(s: String, type: PType) = value(Datum.string("\"$s\""), "lax $", type)
        assertEquals(1000, cast("1d3", PType.integer()).int)
        assertEquals(Long.MAX_VALUE, cast("922337203685477580.7d1", PType.bigint()).long)
        assertEquals(Long.MIN_VALUE, cast("-922337203685477580.8d1", PType.bigint()).long)
        assertTrue(cast("922337203685477580.8d1", PType.bigint()).isNull)
        assertTrue(cast("9999999999999999999.5d0", PType.bigint()).isNull)
        // Half to even for an integer, half up for a decimal.
        assertEquals(listOf(0, 1, 2, 0), listOf("5d-1", "6d-1", "15d-1", "5d-2").map { cast(it, PType.integer()).int })
        assertEquals(listOf("0.01", "0.00", "0.00"), listOf("5d-3", "4d-3", "9d-4").map { cast(it, PType.decimal(5, 2)).bigDecimal.toString() })
        assertEquals(BigDecimal("999.99"), cast("99999d-2", PType.decimal(5, 2)).bigDecimal)
        assertTrue(cast("999995d-3", PType.decimal(5, 2)).isNull) // rounds up to 1000.00
        assertTrue(cast("1d3", PType.decimal(5, 2)).isNull)
    }

    @Test
    fun `NULL and MISSING inputs`() {
        assertTrue(value(Datum.nullValue(PType.string()), "lax $.a").isNull)
        assertTrue(value(Datum.missing(), "lax $.a").isMissing)
        assertTrue(query(Datum.nullValue(PType.json()), "lax $.a").isNull)
        assertTrue(exists(Datum.missing(), "lax $.a").isMissing)
        assertTrue(exists(Datum.nullValue(PType.string()), "lax $.a").isNull)
    }

    @Test
    fun `an input of another type at runtime is TYPE_UNEXPECTED, MISSING in permissive mode`() {
        assertEquals(PError.TYPE_UNEXPECTED, code { value(Datum.integer(5), "lax $", inputType = PType.dynamic()) })
        // An Ion value: the RFC hasn't specified its JSON form.
        assertEquals(PError.TYPE_UNEXPECTED, code { value(Datum.ion("{a: 1}"), "lax $", inputType = PType.dynamic()) })
        assertEquals(PError.TYPE_UNEXPECTED, code { exists(Datum.ion("1"), "lax $", inputType = PType.dynamic()) })
        // Declared as an Ion value, it matches no instance, so the planner reports it.
        assertEquals(null, FnJsonQueryOperators.JSON_EXISTS.getInstance(arrayOf(PType.variant("ion"), PType.string(), PType.array(), PType.array(), PType.array(), PType.string())))
    }

    @Test
    fun `a CLOB input and a CLOB in PASSING are UTF-8`() {
        assertEquals("é", value(Datum.clob("""{"a": "é"}""".toByteArray()), "lax $.a").string)
        assertEquals("é", value(Datum.string("{}"), "lax \$c", args = listOf(Arg("c", Datum.clob("é".toByteArray())))).string)
        // Bytes that aren't UTF-8: 22032 for the input, 22021 for PASSING; both go to ON ERROR.
        assertTrue(value(Datum.clob(byteArrayOf(0x22, 0xC3.toByte(), 0x22)), "lax $").isNull)
        assertTrue(value(Datum.string("{}"), "lax \$c", args = listOf(Arg("c", Datum.clob(byteArrayOf(0xC3.toByte()))))).isNull)
    }

    @Test
    fun `a parser data exception is a status, a parser limit is raised`() {
        assertTrue(value(Datum.string("{}"), "lax \$j", args = listOf(Arg("j", Datum.string("1e400"), formatJson = true))).isNull)
        assertEquals(false, exists(Datum.string("[1e400]"), "lax $").boolean)
        assertEquals(PError.JSON_LIMIT_EXCEEDED, code { value(Datum.string("[".repeat(300) + "]".repeat(300)), "lax $") })
    }

    @Test
    fun `constant arguments are checked`() {
        val params = listOf(Datum.string("{}"), Datum.string("lax $")) + passing(emptyList()) + listOf(Datum.string("ERROR"))
        val fn = FnJsonQueryOperators.JSON_EXISTS.getInstance(params.map { it.type }.toTypedArray())!!
        assertEquals(PError.INTERNAL_ERROR, code { fn.invoke(params.toTypedArray()) })
        val notAString = (params.dropLast(1) + listOf(Datum.integer(1))).toTypedArray()
        assertEquals(PError.TYPE_UNEXPECTED, code { fn.invoke(notAString) })
        // Another path on a later row is read again.
        val other = listOf(Datum.string("{}"), Datum.string("lax $.a")) + passing(emptyList()) + listOf(Datum.string("FALSE"))
        assertEquals(true, fn.invoke((params.dropLast(1) + listOf(Datum.string("FALSE"))).toTypedArray()).boolean)
        assertEquals(false, fn.invoke(other.toTypedArray()).boolean)
    }

    @Test
    fun `JSON_QUERY returns JSON for a JSON input and JSON text for a string input`() {
        val r = query(pj, "lax $.customer")
        assertEquals(PType.JSON, r.type.code())
        assertEquals("""{"name":"Bob","Tier":"gold"}""", text(r))
        val s = query(Datum.string("""{"a": [1]}"""), "lax $.a")
        assertEquals(PType.STRING, s.type.code())
        assertEquals("[1]", s.string)
    }

    @Test
    fun `JSON_QUERY wrappers, by result type`() {
        assertTrue(query(pj, "lax $.items[*].price").isNull) // 22034
        assertEquals("[10.5,4]", text(query(pj, "lax $.items[*].price", wrapper = CONDITIONAL)))
        assertEquals("7", text(query(pj, "lax $.id", wrapper = CONDITIONAL))) // a JSON result: one item isn't wrapped
        assertEquals("[7]", text(query(pj, "lax $.id", wrapper = UNCONDITIONAL)))
        assertEquals("[7]", query(Datum.string("""{"id": 7}"""), "lax $.id", wrapper = CONDITIONAL).string) // a string result wraps a scalar
        assertEquals("""{"a":1}""", query(Datum.string("""{"c": {"a": 1}}"""), "lax $.c", wrapper = CONDITIONAL).string)
    }

    @Test
    fun `JSON_QUERY quotes`() {
        assertEquals("\"Bob\"", query(pj, "lax $.customer.name", PType.string()).string)
        assertEquals("Bob", query(pj, "lax $.customer.name", PType.string(), quotes = OMIT).string)
    }

    @Test
    fun `JSON_QUERY ON EMPTY and ON ERROR`() {
        assertTrue(query(pj, "lax $.age").isNull)
        assertEquals("[]", text(query(pj, "lax $.age", onEmpty = EMPTY_ARRAY)))
        assertEquals("{}", text(query(pj, "lax $.age", onEmpty = EMPTY_OBJECT)))
        assertEquals("{}", text(query(pj, "strict $.age", onEmpty = EMPTY_ARRAY, onError = EMPTY_OBJECT)))
        assertEquals("[]", text(query(pj, "lax $.items[*].price", onError = EMPTY_ARRAY)))
        assertTrue(query(Datum.string("abc"), "lax $.a").isNull)
        // A datetime has no JSON text (9.43), so a string result is an error, which ON ERROR handles.
        assertTrue(query(Datum.string("""{"d": "2024-01-01"}"""), "lax $.d.date()", PType.string()).isNull)
        assertTrue(query(pj, "lax $.customer", PType.varchar(5)).isNull) // the text doesn't fit
        assertEquals("\"😀\"", query(Datum.string("[\"😀\"]"), "lax $[0]", PType.varchar(3)).string) // 3 code points
        assertTrue(query(Datum.string("[\"😀\"]"), "lax $[0]", PType.clob(5)).isNull) // 6 bytes
        assertEquals("[]", String(query(pj, "lax $.age", PType.clob(2), onEmpty = EMPTY_ARRAY).bytes, Charsets.UTF_8))
    }

    @Test
    fun `JSON_QUERY stops writing at the result's length`() {
        // 2^21 items, whose text is millions of characters: a short result stops after its length.
        val path = "lax $" + "[0,0]".repeat(21)
        val r: Datum = assertTimeoutPreemptively(Duration.ofSeconds(30)) { query(Datum.string("[0]"), path, PType.varchar(100), wrapper = UNCONDITIONAL) }
        assertTrue(r.isNull)
    }

    @Test
    fun `OMIT QUOTES with a JSON result is not supported`() {
        assertEquals(PError.FEATURE_NOT_SUPPORTED, code { query(pj, "lax $.id", quotes = OMIT, inputType = PType.dynamic()) })
    }

    @Test
    fun `JSON_EXISTS`() {
        assertEquals(true, exists(p, "lax $.note").boolean) // SQL/JSON null is found
        assertEquals(false, exists(p, "lax $.age").boolean)
        assertEquals(false, exists(p, "strict $.age").boolean)
        assertEquals(true, exists(p, "strict $.age", TRUE).boolean)
        assertTrue(exists(p, "strict $.age", UNKNOWN).isNull)
        assertEquals(false, exists(Datum.string("abc"), "lax $.a").boolean)
        assertEquals(false, exists(p, "strict $.age", FALSE).boolean)
    }

    @Test
    fun `PASSING arguments`() {
        assertEquals("B2", value(pj, "lax $.items[\$i].sku", args = listOf(Arg("i", Datum.integer(1)))).string)
        assertEquals("string", value(Datum.string("{}"), "lax \$s.type()", args = listOf(Arg("s", Datum.string("x")))).string)
        assertEquals("date", value(Datum.string("{}"), "lax \$d.type()", args = listOf(Arg("d", Datum.date(LocalDate.of(2024, 1, 1))))).string)
        assertEquals("null", value(Datum.string("{}"), "lax \$n.type()", args = listOf(Arg("n", Datum.nullValue(PType.integer())))).string)
        assertEquals("5", value(Datum.string("{}"), "lax \$s.a", args = listOf(Arg("s", Datum.string("""{"a": 5}"""), formatJson = true))).string)
        assertTrue(value(Datum.string("{}"), "lax \$s.a", args = listOf(Arg("s", Datum.string("""{"a": 5}""")))).isNull)
        assertEquals(false, exists(Datum.string("{}"), "lax \$n", args = listOf(Arg("n", Datum.nullValue(PType.string()), formatJson = true))).boolean)
        assertEquals("5", value(Datum.string("{}"), "lax \$j.a", args = listOf(Arg("j", JsonTextParser.parse("""{"a": 5}""", false)))).string)
        // The RFC doesn't specify these yet.
        listOf(Datum.missing(), Datum.array(emptyList())).forEach {
            val e = assertThrows<PRuntimeException> { value(Datum.string("{}"), "lax \$x", args = listOf(Arg("x", it))) }
            assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
        }
    }

    @Test
    fun `a bad path or an unbound variable is INVALID_JSON_PATH`() {
        assertEquals(PError.INVALID_JSON_PATH, assertThrows<PRuntimeException> { value(p, "lax $.") }.error.code())
        assertEquals(PError.INVALID_JSON_PATH, assertThrows<PRuntimeException> { value(p, "lax \$x") }.error.code())
    }

    @Test
    fun `a declared input type that isn't a string or JSON matches no instance`() {
        val args = (listOf(PType.integer(), PType.string()) + List(8) { PType.dynamic() }).toTypedArray()
        assertEquals(null, FnJsonQueryOperators.JSON_VALUE.getInstance(args))
    }
}
