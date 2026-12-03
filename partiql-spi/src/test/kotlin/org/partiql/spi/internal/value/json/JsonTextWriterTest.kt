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

/** Tests for [JsonTextWriter]: compact text that parses back to the same kinds of item. */
class JsonTextWriterTest {

    private fun write(text: String) = JsonTextWriter.write(JsonTextParser.parse(text, false))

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
        assertEquals(write(text), JsonTextWriter.write(JsonTextParser.parse(write(text), false)))
    }

    @Test
    fun `strings escape quotes, backslashes and control characters`() {
        assertEquals("\"a\\\"b\\\\c\\n\\t\\u0001é\"", JsonTextWriter.write(Datum.jsonScalar(Datum.string("a\"b\\c\n\t\u0001é"))))
    }

    @Test
    fun `a datetime has no JSON text`() {
        val item = Datum.jsonArray(listOf(Datum.jsonScalar(Datum.integer(1)), Datum.jsonObject(listOf(Field.of("d", Datum.jsonScalar(Datum.date(LocalDate.of(2024, 1, 1))))))))
        val e = assertThrows<PRuntimeException> { JsonTextWriter.write(item) }
        assertEquals(PError.INVALID_JSON_TEXT, e.error.code())
    }

    @Test
    fun `a lone surrogate is not supported yet`() {
        val e = assertThrows<PRuntimeException> { JsonTextWriter.write(Datum.jsonScalar(Datum.string("a\uD800"))) }
        assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
    }
}
