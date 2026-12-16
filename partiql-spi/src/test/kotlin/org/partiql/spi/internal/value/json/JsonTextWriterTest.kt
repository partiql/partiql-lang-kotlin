package org.partiql.spi.internal.value.json

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Tests for [JsonTextWriter]: compact text that parses back to the same kinds of item. */
class JsonTextWriterTest {

    private fun write(text: String) = write(JsonTextParser.parse(text, false))

    private fun write(item: Datum) = JsonTextWriter.write(item, Int.MAX_VALUE)!!

    @Test
    fun `writes compact text in stored order, repeated keys included`() {
        assertEquals("""{"b":1,"a":[true,false,null],"b":"x"}""", write("""{ "b": 1, "a": [true, false, null], "b": "x" }"""))
    }

    @Test
    fun `numbers keep their kind`() {
        assertEquals("[7,3000000000,10.50,1.0E3,0E0,-1.5E-7,123456789012345678901234567890]", write("[7, 3000000000, 10.50, 1e3, 0e0, -1.5e-7, 123456789012345678901234567890]"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["[7, 3000000000, 10.50, 1e3, 1.5e-7, 1e23]", """{"a": {"b": [1, "x\n\"y\\"]}}""", "\"\\u0001\\u001fé😀\""])
    fun `the text reads back as the same item`(text: String) {
        assertEquals(write(text), write(JsonTextParser.parse(write(text), false)))
    }

    @Test
    fun `strings escape quotes, backslashes and control characters`() {
        assertEquals("\"a\\\"b\\\\c\\n\\t\\u0001é\"", write(Datum.jsonScalar(Datum.string("a\"b\\c\n\t\u0001é"))))
    }

    @Test
    fun `a datetime has no JSON text`() {
        val item = Datum.jsonArray(listOf(Datum.jsonScalar(Datum.integer(1)), Datum.jsonObject(listOf(Field.of("d", Datum.jsonScalar(Datum.date(LocalDate.of(2024, 1, 1))))))))
        val e = assertThrows<PRuntimeException> { write(item) }
        assertEquals(PError.INVALID_JSON_TEXT, e.error.code())
    }

    @Test
    fun `a lone surrogate is not supported yet`() {
        val e = assertThrows<PRuntimeException> { write(Datum.jsonScalar(Datum.string("a\uD800"))) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
    }

    @Test
    fun `an item of any depth is written without recursion`() {
        var item = Datum.jsonArray(emptyList())
        repeat(20_000) { item = Datum.jsonArray(listOf(item)) }
        val text = write(item)
        assertEquals(40_002, text.length)
        val nested = Datum.jsonArray(listOf(Datum.jsonArray(listOf(Datum.jsonArray(emptyList())))))
        assertEquals("[[[]]]", write(nested))
    }

    @Test
    fun `writing stops past the limit`() {
        val item = JsonTextParser.parse("[1, 2, 3]", false)
        assertEquals("[1,2,3]", JsonTextWriter.write(item, 7))
        assertNull(JsonTextWriter.write(item, 6))
        assertNull(JsonTextWriter.write(Datum.jsonScalar(Datum.string("abc")), 4))
    }

    @Test
    fun `an interrupt stops writing`() {
        val item = Datum.jsonArray(List(100_000) { Datum.jsonScalar(Datum.integer(it)) })
        Thread.currentThread().interrupt()
        try {
            val e = assertThrows<PRuntimeException> { write(item) }
            assertEquals(PError.INTERRUPTED, e.error.code())
        } finally {
            Thread.interrupted()
        }
    }
}
