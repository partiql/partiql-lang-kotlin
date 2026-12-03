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
 * Planning of `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS`: result types, and the compile errors the JSON type RFC and
 * the step 6 LLD give.
 */
class JsonQueryOperatorsTest {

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

    private fun assertType(query: String, code: Int) {
        val planned = plan(query)
        assertEquals(emptyList(), planned.problems, "$query: ${planned.problems}")
        assertEquals(code, planned.type?.code(), query)
    }

    private fun assertError(query: String, code: Int) {
        val errors = errors(plan(query))
        assertEquals(listOf(code), errors.map { it.code() }, "$query: $errors")
    }

    @Test
    fun resultTypes() {
        assertType("JSON_VALUE('{}', 'lax $.a')", PType.STRING) // ID074
        assertType("JSON_VALUE('{}', 'lax $.a' RETURNING INT DEFAULT 0 ON EMPTY)", PType.INTEGER)
        assertType("JSON_VALUE(JSON('{}'), 'lax $.a' RETURNING DECIMAL(5, 2))", PType.DECIMAL)
        assertType("JSON_QUERY(JSON('{}'), 'lax $.a')", PType.JSON) // 6.35 SR 1a
        assertType("JSON_QUERY('{}', 'lax $.a')", PType.STRING) // ID101
        assertType("JSON_QUERY(JSON('{}'), 'lax $.a' RETURNING VARCHAR(10))", PType.VARCHAR)
        assertType("JSON_EXISTS('{}', 'lax $.a ? (@ == \$x)' PASSING 1 AS x)", PType.BOOL)
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSON_VALUE(1, 'lax $')", "JSON_QUERY(DATE '2024-01-01', 'lax $')", "JSON_EXISTS(true, 'lax $')"])
    fun anInputOfAnotherKnownTypeIsACompileError(query: String) = assertError(query, PError.TYPE_UNEXPECTED)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('{}', 'lax $.')",
            "JSON_VALUE('{}', 'lax \$x')", // no PASSING argument named x
            "JSON_VALUE('{}', 'lax \$FOO' PASSING 1 AS foo)", // the name as written
            "SELECT JSON_EXISTS(t.x, 'lax $[') FROM <<>> AS t WHERE false", // reported even if no row reaches it
        ]
    )
    fun aBadPathIsACompileError(query: String) = assertError(query, PError.INVALID_JSON_PATH)

    @Test
    fun aQuotedPassingNameIsMatchedAsWritten() = assertType("JSON_VALUE('{}', 'lax \$FOO' PASSING 1 AS \"FOO\")", PType.STRING)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('{}', 'lax $' ERROR ON ERROR)",
            "JSON_VALUE('{}', 'lax $' ERROR ON EMPTY)",
            "JSON_QUERY('{}', 'lax $' ERROR ON EMPTY)",
            "JSON_EXISTS('{}', 'lax $' ERROR ON ERROR)",
            "JSON_VALUE('{}', 'lax $' DEFAULT 1 + 1 ON EMPTY)", // a DEFAULT that isn't a literal (T826)
            "JSON_QUERY('{}', 'lax $' RETURNING JSON)",
            "JSON_VALUE('{}', 'lax $' PASSING 1 AS a, 2 AS a)",
        ]
    )
    fun notSupportedYet(query: String) = assertError(query, PError.FEATURE_NOT_SUPPORTED)

    @ParameterizedTest
    @ValueSource(strings = ["JSON_VALUE('{}', 'lax $' RETURNING BAG)", "JSON_QUERY('{}', 'lax $' RETURNING INT)"])
    fun aReturningTypeThatIsNotAllowedIsACompileError(query: String) = assertError(query, PError.TYPE_UNEXPECTED)

    @Test
    fun aSignedNumericLiteralIsALiteralDefault() = assertType("JSON_VALUE('{}', 'lax $.a' RETURNING INT DEFAULT -1 ON EMPTY)", PType.INTEGER)
}
