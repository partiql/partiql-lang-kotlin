package org.partiql.eval.internal

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
import org.partiql.spi.value.Field
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Evaluation of `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` end to end, as the JSON type RFC (partiql/partiql-lang#107,
 * "Querying JSON") specifies them: errors inside an operator go to its ON EMPTY or ON ERROR behavior in both modes, and
 * an input whose type is only known at runtime and isn't a string or JSON is MISSING in permissive mode.
 */
@Suppress("DEPRECATION")
class JsonQueryOperatorsTest {

    private val payload = """{"id": 7, "customer": {"name": "Bob", "Tier": "gold"}, "items": [{"sku": "A1", "price": 10.5}, {"sku": "B2", "price": 4}], "note": null}"""

    // t holds no schema, so each value's type is only known at runtime.
    private val globals = mapOf(
        "t" to Datum.bagVararg(
            Datum.struct(Field.of("v", Datum.string(payload))),
            Datum.struct(Field.of("v", Datum.integer(5))),
        ),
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

    private val p = "'${payload.replace("'", "''")}'"

    @Test
    fun theRfcExamples() {
        mapOf(
            "JSON_VALUE($p, 'lax $.customer.name')" to "Bob",
            "JSON_VALUE(JSON($p), 'lax $.id')" to "7",
            "JSON_QUERY($p, 'lax $.customer')" to """{"name":"Bob","Tier":"gold"}""",
            "JSON_QUERY($p, 'lax $.id' WITH CONDITIONAL ARRAY WRAPPER)" to "[7]",
            "JSON_QUERY(JSON($p), 'lax $.customer.name' RETURNING STRING OMIT QUOTES)" to "Bob",
            "JSON_VALUE(JSON($p), 'lax $.items[\$i].sku' PASSING 1 AS i)" to "B2",
        ).forEach { (query, expected) ->
            bothModes(query).forEach { assertEquals(expected, it.string, query) }
        }
        bothModes("JSON_VALUE($p, 'lax $.id' RETURNING INT)").forEach { assertEquals(7, it.int) }
        bothModes("JSON_VALUE($p, 'lax $.age' RETURNING INT DEFAULT 0 ON EMPTY)").forEach { assertEquals(0, it.int) }
        bothModes("JSON_EXISTS($p, 'lax $.note')").forEach { assertEquals(true, it.boolean) }
        bothModes("JSON_EXISTS($p, 'strict $.age')").forEach { assertEquals(false, it.boolean) }
        bothModes("JSON_QUERY(JSON($p), 'lax $.customer')").forEach { assertEquals(PType.JSON, it.type.code()) }
    }

    @Test
    fun errorsGoToOnErrorInBothModes() {
        listOf(
            "JSON_VALUE('abc', 'lax $.a')",
            "JSON_VALUE($p, 'lax $.customer')",
            "JSON_VALUE($p, 'lax $.items[*].sku')",
            "JSON_VALUE('{\"n\": 3000000000}', 'lax $.n' RETURNING INT)",
            "JSON_QUERY($p, 'lax $.items[*].price')",
            "JSON_VALUE(NULL, 'lax $.a')",
        ).forEach { query -> bothModes(query).forEach { assertTrue(it.isNull, query) } }
    }

    @Test
    fun anInputOfAnotherTypeAtRuntimeIsMissingInPermissiveMode() {
        val query = "SELECT VALUE JSON_VALUE(x.v, 'lax $.id') FROM t AS x"
        assertEquals(listOf("7", "MISSING"), eval(query, Mode.PERMISSIVE()).map { if (it.isMissing) "MISSING" else it.string })
        val e = assertThrows<PRuntimeException> { eval(query, Mode.STRICT()) }
        assertEquals(PError.TYPE_UNEXPECTED, e.error.code())
    }

    @Test
    fun aDefaultIsCastOnlyWhenUsed() {
        // The path finds 7, so the DEFAULT, which doesn't cast to INT, isn't used.
        bothModes("JSON_VALUE($p, 'lax $.id' RETURNING INT DEFAULT 'x' ON EMPTY)").forEach { assertEquals(7, it.int) }
    }
}
