package org.partiql.spi.internal.value.json

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.FnJsonQueryOperators
import org.partiql.spi.internal.value.json.JsonQueryOperators.CONDITIONAL
import org.partiql.spi.internal.value.json.JsonQueryOperators.DEFAULT
import org.partiql.spi.internal.value.json.JsonQueryOperators.EMPTY_ARRAY
import org.partiql.spi.internal.value.json.JsonQueryOperators.EMPTY_OBJECT
import org.partiql.spi.internal.value.json.JsonQueryOperators.FALSE
import org.partiql.spi.internal.value.json.JsonQueryOperators.KEEP
import org.partiql.spi.internal.value.json.JsonQueryOperators.NULL
import org.partiql.spi.internal.value.json.JsonQueryOperators.OMIT
import org.partiql.spi.internal.value.json.JsonQueryOperators.TRUE
import org.partiql.spi.internal.value.json.JsonQueryOperators.UNCONDITIONAL
import org.partiql.spi.internal.value.json.JsonQueryOperators.UNKNOWN
import org.partiql.spi.internal.value.json.JsonQueryOperators.WITHOUT
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import java.math.BigDecimal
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
        onEmpty: String = NULL,
        emptyDefault: Datum = Datum.nullValue(PType.unknown()),
        onError: String = NULL,
        errorDefault: Datum = Datum.nullValue(PType.unknown()),
        args: List<Arg> = emptyList(),
        inputType: PType = input.type,
    ): Datum {
        val params = listOf(input, Datum.string(path)) + passing(args) +
            listOf(Datum.string(onEmpty), emptyDefault, Datum.string(onError), errorDefault, Datum.nullValue(returning))
        val types = (listOf(inputType) + params.drop(1).map { it.type }).toTypedArray()
        val fn = FnJsonQueryOperators.JSON_VALUE.getInstance(types)!!
        return fn.invoke(params.toTypedArray())
    }

    private fun query(
        input: Datum,
        path: String,
        returning: PType? = null,
        wrapper: String = WITHOUT,
        quotes: String = KEEP,
        onEmpty: String = NULL,
        onError: String = NULL,
        args: List<Arg> = emptyList(),
    ): Datum {
        val params = listOf(input, Datum.string(path)) + passing(args) +
            listOf(Datum.string(wrapper), Datum.string(quotes), Datum.string(onEmpty), Datum.string(onError)) +
            listOfNotNull(returning?.let { Datum.nullValue(it) })
        val overload = if (returning == null) FnJsonQueryOperators.JSON_QUERY else FnJsonQueryOperators.JSON_QUERY_RETURNING
        return overload.getInstance(params.map { it.type }.toTypedArray())!!.invoke(params.toTypedArray())
    }

    private fun exists(input: Datum, path: String, onError: String = FALSE, args: List<Arg> = emptyList()): Datum {
        val params = listOf(input, Datum.string(path)) + passing(args) + listOf(Datum.string(onError))
        return FnJsonQueryOperators.JSON_EXISTS.getInstance(params.map { it.type }.toTypedArray())!!.invoke(params.toTypedArray())
    }

    private fun text(d: Datum): String = JsonTextWriter.write(d)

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
        assertEquals(LocalDate.of(2024, 1, 31), value(Datum.string("""{"d": "2024-01-31"}"""), "lax $.d", PType.date()).localDate)
        assertEquals(true, value(Datum.string("""{"b": " TRUE "}"""), "lax $.b", PType.bool()).boolean)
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
        assertTrue(value(Datum.string("""{"b": true}"""), "lax $.b", PType.integer()).isNull) // 2203G
        assertEquals("7", value(p, "lax $.id", PType.varchar(1)).string) // fits VARCHAR(1)
        assertTrue(value(Datum.string("""{"n": 12}"""), "lax $.n", PType.varchar(1)).isNull) // 22001
        assertEquals(PType.INTEGER, value(p, "lax $.note", PType.integer()).type.code())
    }

    @Test
    fun `JSON_VALUE DEFAULT ON EMPTY and ON ERROR`() {
        assertEquals(0, value(p, "lax $.age", PType.integer(), DEFAULT, Datum.integer(0)).int)
        // Strict mode: a missing member is an error, so ON ERROR applies, not ON EMPTY.
        assertEquals(2, value(p, "strict $.age", PType.integer(), DEFAULT, Datum.integer(1), DEFAULT, Datum.integer(2)).int)
        assertEquals(1, value(p, "lax $.age", PType.integer(), DEFAULT, Datum.integer(1), DEFAULT, Datum.integer(2)).int)
        // SQL:2023 9.48 GR 4c: a DEFAULT ON EMPTY that doesn't cast is a status, which ON ERROR handles.
        assertEquals(2, value(p, "lax $.age", PType.integer(), DEFAULT, Datum.string("x"), DEFAULT, Datum.integer(2)).int)
        // A default is used only when needed: one that doesn't cast is fine when the path finds an item.
        assertEquals(7, value(p, "lax $.id", PType.integer(), DEFAULT, Datum.string("x")).int)
        // 9.48 GR 5d raises it; raising isn't built yet.
        val e = assertThrows<PRuntimeException> { value(p, "lax $.customer", PType.integer(), onError = DEFAULT, errorDefault = Datum.string("x")) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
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
        val e = assertThrows<PRuntimeException> { value(Datum.integer(5), "lax $", inputType = PType.dynamic()) }
        assertEquals(PError.TYPE_UNEXPECTED, e.error.code())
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
    }

    @Test
    fun `JSON_EXISTS`() {
        assertEquals(true, exists(p, "lax $.note").boolean) // SQL/JSON null is found
        assertEquals(false, exists(p, "lax $.age").boolean)
        assertEquals(false, exists(p, "strict $.age").boolean)
        assertEquals(true, exists(p, "strict $.age", TRUE).boolean)
        assertTrue(exists(p, "strict $.age", UNKNOWN).isNull)
        assertEquals(false, exists(Datum.string("abc"), "lax $.a").boolean)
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
