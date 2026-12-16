package org.partiql.planner.internal.typer.functions

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.parser.PartiQLParser
import org.partiql.plan.Action
import org.partiql.planner.PartiQLPlanner
import org.partiql.planner.util.PErrorCollector
import org.partiql.spi.Context
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.Severity
import org.partiql.spi.types.PType
import kotlin.test.assertEquals

/**
 * Typing of `JSON(text [WITH UNIQUE KEYS])`. The text must be a string: an argument of another known type is a compile
 * error, as the JSON type RFC (partiql/partiql-lang#107, "Parsing JSON text") says.
 */
class JsonParseTest {

    private val parser = PartiQLParser.standard()
    private val planner = PartiQLPlanner.standard()
    private val session = Session.builder()
        .catalog("default")
        .catalogs(Catalog.builder().name("default").build())
        .build()

    private class Planned(val type: PType?, val problems: List<PError>)

    private fun plan(query: String): Planned {
        val collector = PErrorCollector()
        val result = planner.plan(parser.parse(query).statements.single(), session, Context.of(collector))
        val type = (result.plan.action as? Action.Query)?.rex?.type?.pType
        return Planned(type, collector.problems)
    }

    private fun errors(planned: Planned) = planned.problems.filter { it.severity.code() == Severity.ERROR }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON('{}')",
            "JSON('{}' WITH UNIQUE KEYS)",
            "JSON(CAST('{}' AS VARCHAR(10)))",
            "JSON(CAST('{}' AS CHAR(2)))",
            "JSON(CAST('{}' AS CLOB))",
            "JSON(NULL)",
        ]
    )
    @Suppress("DEPRECATION")
    fun aStringArgumentTypesAsJson(query: String) {
        val planned = plan(query)
        assertEquals(emptyList(), planned.problems, "Problems: ${planned.problems}")
        assertEquals(PType.JSON, planned.type?.code())
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSON(42)", "JSON(DATE '2024-01-01')", "JSON(true)", "JSON([1, 2])", "JSON(42 WITH UNIQUE KEYS)"])
    fun anArgumentOfAnotherKnownTypeIsACompileError(query: String) {
        val errors = errors(plan(query))
        assertEquals(listOf(PError.TYPE_UNEXPECTED), errors.map { it.code() }, "Errors: $errors")
        // The error names the types JSON(...) accepts, not the hidden function it lowers to.
        val expected = errors.single().getListOrNull("EXPECTED_TYPES", PType::class.java)!!.map { it.code() }
        assertEquals(listOf(PType.CHAR, PType.VARCHAR, PType.CLOB, PType.STRING), expected)
    }

    @Test
    fun otherFunctionsKeepTheirWarning() {
        val planned = plan("UPPER(42)")
        assertEquals(emptyList(), errors(planned), "Errors: ${planned.problems}")
        assertEquals(
            listOf(PError.FUNCTION_TYPE_MISMATCH to Severity.WARNING),
            planned.problems.map { it.code() to it.severity.code() },
        )
    }
}
