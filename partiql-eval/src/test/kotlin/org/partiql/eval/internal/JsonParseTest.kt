package org.partiql.eval.internal

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Name
import org.partiql.spi.catalog.Session
import org.partiql.spi.catalog.Table
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Evaluation of `JSON(text [WITH UNIQUE KEYS])`: invalid text is MISSING in permissive mode and an error in type checking
 * mode (D15), a limit is an error in both, and a runtime value that isn't a string follows the same rule as invalid
 * text. Comparing values of type JSON isn't specified yet, so the tests read the result's kind and members.
 */
@Suppress("DEPRECATION")
class JsonParseTest {

    // t holds no schema, so the type of each value is only known at runtime.
    private val globals = mapOf(
        "t" to Datum.bagVararg(
            Datum.struct(org.partiql.spi.value.Field.of("v", Datum.string("{\"a\": [1, 2]}"))),
            Datum.struct(org.partiql.spi.value.Field.of("v", Datum.integer(7))),
        )
    )

    private fun eval(query: String, mode: Mode): Datum {
        val catalog = Catalog.builder().name("memory").apply {
            globals.forEach { (name, value) -> define(Table.standard(Name.of(name), PType.dynamic(), value)) }
        }.build()
        val session = Session.builder().catalog("memory").catalogs(catalog).build()
        val statement = PartiQLParser.standard().parse(query).statements.single()
        val plan = PartiQLPlanner.standard().plan(statement, session).plan
        return DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, mode).execute())
    }

    private fun bothModes(query: String): List<Datum> = listOf(eval(query, Mode.PERMISSIVE()), eval(query, Mode.STRICT()))

    private fun strictError(query: String): PError = assertThrows<PRuntimeException>(query) { eval(query, Mode.STRICT()) }.error

    @Test
    fun parsesAnObjectInBothModes() {
        bothModes("JSON('{\"id\": 7, \"tags\": [\"a\", \"b\"], \"note\": null}')").forEach { d ->
            assertEquals(PType.JSON, d.type.code())
            assertEquals(JsonKind.OBJECT, d.jsonKind)
            assertEquals(listOf("id", "tags", "note"), d.fields.asSequence().map { it.name }.toList())
        }
    }

    @Test
    fun keepsRepeatedKeysByDefault() {
        val d = eval("JSON('{\"a\": 1, \"a\": 2}')", Mode.STRICT())
        assertEquals(listOf(1, 2), d.fields.asSequence().map { it.value.jsonScalar.int }.toList())
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSON('abc')", "JSON('[1,]')", "JSON('1 2')", "JSON('{\"a\": 1, \"a\": 2}' WITH UNIQUE KEYS)"])
    fun invalidTextIsMissingInPermissiveModeAndAnErrorInStrictMode(query: String) {
        assertTrue(eval(query, Mode.PERMISSIVE()).isMissing, query)
        assertEquals(PError.INVALID_JSON_TEXT, strictError(query).code())
    }

    @Test
    fun aNumberTooLargeIsMissingInPermissiveModeAndAnErrorInStrictMode() {
        assertTrue(eval("JSON('1e400')", Mode.PERMISSIVE()).isMissing)
        assertEquals(PError.NUMERIC_VALUE_OUT_OF_RANGE, strictError("JSON('1e400')").code())
    }

    @Test
    fun aLimitIsAnErrorInBothModes() {
        val query = "JSON('" + "[".repeat(300) + "]".repeat(300) + "')"
        listOf(Mode.PERMISSIVE(), Mode.STRICT()).forEach { mode ->
            val e = assertThrows<PRuntimeException> { eval(query, mode) }
            assertEquals(PError.JSON_LIMIT_EXCEEDED, e.error.code())
        }
    }

    @Test
    fun aLoneSurrogateIsNotSupportedInBothModes() {
        listOf(Mode.PERMISSIVE(), Mode.STRICT()).forEach { mode ->
            val e = assertThrows<PRuntimeException> { eval("JSON('\"\\uD800\"')", mode) }
            assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
        }
    }

    @Test
    fun nullIsNullOfTypeJsonAndMissingIsMissing() {
        bothModes("JSON(NULL)").forEach { d ->
            assertTrue(d.isNull)
            assertEquals(PType.JSON, d.type.code())
        }
        bothModes("JSON(MISSING)").forEach { assertTrue(it.isMissing) }
    }

    @Test
    fun aValueWhoseTypeIsKnownOnlyAtRuntimeIsCheckedPerRow() {
        // The string row parses. The integer row is MISSING in permissive mode, and an error in type checking mode.
        val permissive = eval("SELECT VALUE JSON(r.v) FROM t AS r", Mode.PERMISSIVE()).toList()
        assertEquals(2, permissive.size)
        assertEquals(1, permissive.count { !it.isMissing && it.type.code() == PType.JSON })
        assertEquals(1, permissive.count { it.isMissing })
        assertThrows<PRuntimeException> { eval("SELECT VALUE JSON(r.v) FROM t AS r", Mode.STRICT()).toList() }
    }
}
