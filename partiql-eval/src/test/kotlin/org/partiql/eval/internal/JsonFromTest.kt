package org.partiql.eval.internal

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.eval.Mode
import org.partiql.eval.PErrorCollector
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.eval.internal.helpers.JsonValues
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.Context
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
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

    private fun errorOf(query: String, mode: Mode): PError =
        assertThrows<PRuntimeException>(query) { eval(query, mode) }.error

    /** Plans with a listener that collects errors instead of throwing, then runs the plan. */
    private fun evalAfterCollect(query: String, mode: Mode): Pair<List<PError>, PError> {
        val catalog = Catalog.builder().name("memory").build()
        val session = Session.builder().catalog("memory").catalogs(catalog).build()
        val statement = PartiQLParser.standard().parse(query).statements.single()
        val collector = PErrorCollector()
        val plan = PartiQLPlanner.standard().plan(statement, session, Context.of(collector)).plan
        val run = assertThrows<PRuntimeException>(query) {
            DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, mode, Context.of(PErrorCollector())).execute())
        }
        return collector.errors to run.error
    }

    private fun PError.featureName(): String? = getOrNull("FEATURE_NAME", String::class.java)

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
    @ValueSource(
        strings = [
            "SELECT VALUE n FROM << {'v': 5}, {'v': [1, 2]} >> AS o, o.v AS i AT n", // not about JSON: the bug is older
            "SELECT VALUE n FROM << {'v': '{}'}, {'v': '[1, 2]'} >> AS o, JSON(o.v) AS i AT n",
        ]
    )
    fun `AT of a later row's array isn't turned off by an earlier row that isn't an array`(query: String) {
        val positions = rows(query, Mode.PERMISSIVE())
        assertEquals(3, positions.size)
        assert(positions[0].isMissing)
        assertEquals(listOf(0L, 1L), positions.drop(1).map { it.long })
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE e FROM JSON('[[1, 2], [3]]') AS i, i AS e"])
    fun `an element that is an SQL JSON array is iterated again in a lateral FROM`(query: String) {
        for (mode in modes) assertEquals(listOf(1, 2, 3), rows(query, mode).map { it.jsonScalar.int }, "$mode")
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE n FROM << JSON('[1, 2]'), [3] >> AS x, x AS i AT n"])
    fun `a source whose type isn't known until runtime iterates both a JSON array and a PartiQL array`(query: String) {
        for (mode in modes) assertEquals(listOf(0L, 1L, 0L), rows(query, mode).map { it.long }, "$mode")
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSON('{\"a\": 1}')", "JSON('5')", "JSON('null')"])
    fun `a JSON value that isn't an array is one row in permissive mode and an error in strict mode`(json: String) {
        val query = "SELECT VALUE i FROM $json AS i"
        val items = rows(query, Mode.PERMISSIVE())
        assertEquals(1, items.size)
        assertEquals(PType.JSON, items.single().type.code())
        assert(rows("SELECT VALUE n FROM $json AS i AT n", Mode.PERMISSIVE()).single().isMissing)
        assertEquals(PError.TYPE_UNEXPECTED, errorOf(query, Mode.STRICT()).code())
        assertEquals(PError.TYPE_UNEXPECTED, errorOf("SELECT VALUE n FROM $json AS i AT n", Mode.STRICT()).code())
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE i FROM JSON(NULL) AS i", "SELECT VALUE i FROM MISSING AS i"])
    fun `SQL NULL and MISSING keep the existing FROM rules`(query: String) {
        // The rules for a value that isn't a collection: one row in permissive mode, an error in strict mode.
        assertEquals(1, rows(query, Mode.PERMISSIVE()).size)
        assertEquals(PError.TYPE_UNEXPECTED, errorOf(query, Mode.STRICT()).code())
        val at = "$query AT n".replace("SELECT VALUE i", "SELECT VALUE n")
        assert(rows(at, Mode.PERMISSIVE()).single().isMissing)
        assertEquals(PError.TYPE_UNEXPECTED, errorOf(at, Mode.STRICT()).code())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON('{\"a\": 1}').a", "JSON('{\"a\": 1}')['a']", "JSON('[1]')[0]", "(JSON('{\"a\": [1]}')).a",
            "SELECT VALUE i FROM JSON('{\"a\": [1]}').a AS i", "JSON('[1, 2]')[*]", "JSON('{\"a\": 1}').*",
            "JSON('{\"a\": 1}')[CAST('a' AS STRING)]", "JSON('[1]')[1 + 0]", "JSON(NULL).a",
            "SELECT VALUE n FROM JSON('[1]') AS i, i.a AS n",
        ]
    )
    fun `a path step on a JSON value isn't implemented yet`(query: String) {
        // The simplified accessor (SQL:2023 §6.36). Until it is built, an error in both modes, not a wrong result.
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, errorOf(query, mode).code(), "$mode")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT VALUE x.a FROM << JSON('{\"a\": 1}'), 5 >> AS x", "SELECT VALUE x[0] FROM << JSON('[1]'), 5 >> AS x",
            "SELECT VALUE x['a'] FROM << JSON('{\"a\": 1}'), 5 >> AS x",
            "SELECT VALUE x[CAST('a' AS STRING)] FROM << JSON('{\"a\": 1}'), 5 >> AS x",
            "SELECT VALUE x[1 + 0] FROM << JSON('[1, 2]'), 5 >> AS x", "SELECT VALUE x.* FROM << JSON('{\"a\": 1}'), 5 >> AS x",
        ]
    )
    fun `a path step on a JSON value whose type isn't known until runtime isn't implemented yet either`(query: String) {
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, errorOf(query, mode).code(), "$mode")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT VALUE x[*] FROM << JSON('[1, 2]'), [3] >> AS x", "SELECT VALUE x.* FROM << JSON('{\"a\": 1}'), {'b': 2} >> AS x",
            "SELECT VALUE x[*] FROM << JSON(NULL), [3] >> AS x",
        ]
    )
    fun `a wildcard step on a JSON value whose type isn't known until runtime isn't implemented yet either`(query: String) {
        // The RFC leaves `[*]` and `.*` on JSON open, even after the accessor's first steps (T860).
        for (mode in modes) {
            val e = errorOf(query, mode)
            assertEquals(PError.FEATURE_NOT_SUPPORTED, e.code(), "$mode")
            assertEquals(JsonValues.PATH_STEP, e.featureName(), "$mode")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT VALUE x[*] FROM << [1, 2], <<3>>, 5, NULL, MISSING >> AS x"])
    fun `a wildcard step on other values whose type isn't known until runtime keeps its rules`(query: String) {
        assertEquals(5, rows(query, Mode.PERMISSIVE()).size)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT VALUE i FROM JSON('[1]')[*] AS i", "SELECT VALUE i FROM JSON('{\"a\": 1}').* AS i",
            "SELECT k FROM UNPIVOT JSON('{}') AS v AT k",
        ]
    )
    fun `an error the planner reports still fails at runtime when the listener doesn't throw`(query: String) {
        val (planned, run) = evalAfterCollect(query, Mode.STRICT())
        assertEquals(PError.FEATURE_NOT_SUPPORTED, planned.single { it.code() == PError.FEATURE_NOT_SUPPORTED }.code(), query)
        assertEquals(PError.FEATURE_NOT_SUPPORTED, run.code(), query)
    }

    @Test
    fun `the planner and the evaluator report the same feature names`() {
        // Each pair is the same query with the root typed JSON (a compile error) and typed only at runtime.
        val pairs = listOf(
            "JSON('{\"a\": 1}').a" to "SELECT VALUE x.a FROM << JSON('{\"a\": 1}'), 5 >> AS x",
            "JSON('[1]')[*]" to "SELECT VALUE x[*] FROM << JSON('[1]'), [5] >> AS x",
            "JSON('{\"a\": 1}').*" to "SELECT VALUE x.* FROM << JSON('{\"a\": 1}'), {'b': 5} >> AS x",
            "SELECT k FROM UNPIVOT JSON('{}') AS v AT k" to "SELECT k FROM << JSON('{}'), {'b': 5} >> AS x, UNPIVOT x AS v AT k",
        )
        for ((typed, dynamic) in pairs) {
            for (mode in modes) {
                val compile = errorOf(typed, mode)
                val runtime = errorOf(dynamic, mode)
                assertEquals(PErrorKind.SEMANTIC, compile.kind.code(), typed)
                assertEquals(PErrorKind.EXECUTION, runtime.kind.code(), dynamic)
                assertEquals(compile.featureName(), runtime.featureName(), "$typed / $dynamic")
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["SELECT i.* FROM JSON('[{\"a\": 1}]') AS i", "SELECT j.* FROM << {'v': 1} >> AS t, JSON('{}') AS j"])
    fun `SELECT x star on a value typed JSON isn't specified yet`(query: String) {
        // A value of type JSON whose type is only known at runtime still gets {'_1': x}: #2053.
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, errorOf(query, mode).code(), "$mode")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT k, v FROM UNPIVOT JSON('{\"a\": 1}') AS v AT k", "SELECT k, v FROM UNPIVOT JSON(NULL) AS v AT k",
            "SELECT k, v FROM << JSON('{\"a\": 1}'), {'b': 2} >> AS x, UNPIVOT x AS v AT k",
        ]
    )
    fun `UNPIVOT of a JSON value isn't specified yet`(query: String) {
        for (mode in modes) assertEquals(PError.FEATURE_NOT_SUPPORTED, errorOf(query, mode).code(), "$mode")
    }
}
