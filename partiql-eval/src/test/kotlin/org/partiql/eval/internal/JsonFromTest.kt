package org.partiql.eval.internal

import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind
import kotlin.test.assertEquals

/**
 * `FROM` over a value of type `JSON`, as the JSON type RFC (partiql/partiql-lang#107, "`FROM`: iterating an SQL/JSON
 * array") specifies it: an SQL/JSON array gives one row per element, each of type `JSON`, with `AT` counting from 0;
 * any other JSON value follows PartiQL's rule for a value that is not a collection. Path steps and `UNPIVOT` on a JSON
 * value aren't implemented yet. Comparing JSON values isn't specified, so the tests read each item's kind and value.
 */
@Suppress("DEPRECATION")
class JsonFromTest {

    private fun eval(query: String, mode: Mode): Datum {
        val catalog = Catalog.builder().name("memory").build()
        val session = Session.builder().catalog("memory").catalogs(catalog).build()
        val statement = PartiQLParser.standard().parse(query).statements.single()
        val plan = PartiQLPlanner.standard().plan(statement, session).plan
        return DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, mode).execute())
    }

    private fun rows(query: String, mode: Mode): List<Datum> = eval(query, mode).iterator().asSequence().toList()

    private fun error(query: String, mode: Mode): PError =
        assertThrows<PRuntimeException>(query) { eval(query, mode) }.error

    private val modes = listOf(Mode.PERMISSIVE(), Mode.STRICT())

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE i FROM JSON('[10, \"a\", [1], {\"k\": 1}, null]') AS i"])
    fun `FROM iterates an SQL JSON array, one row per element of type JSON`(query: String) {
        for (mode in modes) {
            val items = rows(query, mode)
            assertEquals(listOf(JsonKind.SCALAR, JsonKind.SCALAR, JsonKind.ARRAY, JsonKind.OBJECT, JsonKind.NULL), items.map { it.jsonKind })
            items.forEach { assertEquals(PType.JSON, it.type.code()) }
            assertEquals(10, items[0].jsonScalar.int)
            assertEquals("a", items[1].jsonScalar.string)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE n FROM JSON('[10, 20, 30]') AS i AT n"])
    fun `AT counts from 0, as for a PartiQL array`(query: String) {
        for (mode in modes) {
            assertEquals(listOf(0L, 1L, 2L), rows(query, mode).map { it.long })
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE i FROM JSON('[]') AS i", "SELECT VALUE n FROM JSON('[]') AS i AT n"])
    fun `an empty SQL JSON array gives no rows`(query: String) {
        for (mode in modes) assertEquals(0, rows(query, mode).size, "$mode")
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE i FROM << {'v': '[1, 2]'}, {'v': '[3]'} >> AS o, JSON(o.v) AS i"])
    fun `FROM iterates each row's array in a lateral join`(query: String) {
        for (mode in modes) assertEquals(listOf(1, 2, 3), rows(query, mode).map { it.jsonScalar.int })
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSON('{\"a\": 1}')", "JSON('5')", "JSON('null')"])
    fun `a JSON value that isn't an array is one row in permissive mode and an error in strict mode`(json: String) {
        val query = "SELECT VALUE i FROM $json AS i"
        val items = rows(query, Mode.PERMISSIVE())
        assertEquals(1, items.size)
        assertEquals(PType.JSON, items.single().type.code())
        assertEquals(PError.TYPE_UNEXPECTED, error(query, Mode.STRICT()).code())
        assertEquals(PError.TYPE_UNEXPECTED, error("SELECT VALUE n FROM $json AS i AT n", Mode.STRICT()).code())
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE i FROM JSON(NULL) AS i", "SELECT VALUE i FROM MISSING AS i"])
    fun `SQL NULL and MISSING keep the existing FROM rules`(query: String) {
        // The rules for a value that isn't a collection: one row in permissive mode, an error in strict mode.
        assertEquals(1, rows(query, Mode.PERMISSIVE()).size)
        assertEquals(PError.TYPE_UNEXPECTED, error(query, Mode.STRICT()).code())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON('{\"a\": 1}').a", "JSON('{\"a\": 1}')['a']", "JSON('[1]')[0]", "(JSON('{\"a\": [1]}')).a",
            "SELECT VALUE i FROM JSON('{\"a\": [1]}').a AS i",
        ]
    )
    fun `a path step on a JSON value isn't implemented yet`(query: String) {
        // The simplified accessor (SQL:2023 §6.36). Until it is built, an error in both modes, not a wrong result.
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, error(query, mode).code(), "$mode")
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE x.a FROM << JSON('{\"a\": 1}'), 5 >> AS x", "SELECT VALUE x[0] FROM << JSON('[1]'), 5 >> AS x"])
    fun `a path step on a JSON value whose type isn't known until runtime isn't implemented yet either`(query: String) {
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, error(query, mode).code(), "$mode")
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT k, v FROM UNPIVOT JSON('{\"a\": 1}') AS v AT k"])
    fun `UNPIVOT of a JSON value isn't specified yet`(query: String) {
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, error(query, mode).code(), "$mode")
    }
}
