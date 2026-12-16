package org.partiql.planner.internal.typer.functions

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.ast.Ast
import org.partiql.ast.DataType
import org.partiql.ast.Literal
import org.partiql.parser.PartiQLParser
import org.partiql.plan.Action
import org.partiql.plan.rex.RexCall
import org.partiql.plan.rex.RexLit
import org.partiql.planner.PartiQLPlanner
import org.partiql.planner.util.PErrorCollector
import org.partiql.spi.Context
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.Severity
import org.partiql.spi.types.PType
import kotlin.test.assertEquals

/**
 * Planning of `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS`: result types, the hidden functions' constant arguments,
 * and the compile errors the JSON type RFC gives, and those of the parts not built yet.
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
        // A compile error, whichever part of the compiler found it.
        assertEquals(PErrorKind.SEMANTIC, errors.single().kind.code(), "$query: $errors")
    }

    /** The constant arguments the call lowers to, after the input: each literal's value as text. */
    private fun constants(query: String): List<String> {
        val collector = PErrorCollector()
        val result = planner.plan(parser.parse(query).statements.single(), session, Context.of(collector))
        assertEquals(emptyList(), collector.problems, query)
        val call = (result.plan.action as Action.Query).rex as RexCall
        return call.args.drop(1).map { arg ->
            val d = (arg as? RexLit)?.datum ?: return@map "?"
            when {
                d.isNull -> "NULL:${d.type.code()}"
                d.type.code() == PType.STRING -> d.string
                d.type.code() == PType.INTEGER -> d.int.toString()
                d.type.code() == PType.ARRAY -> d.joinToString(",", "[", "]") { if (it.type.code() == PType.BOOL) it.boolean.toString() else it.string }
                else -> d.toString()
            }
        }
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

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('{\"a\": 1}', 'lax ' || '\$.a')", // SQL:2023 9.46: the path is a character string literal
            "SELECT JSON_QUERY(t.doc, t.path) FROM <<>> AS t",
            "json_exists('{}', CAST('lax \$' AS STRING))",
        ]
    )
    fun aPathThatIsNotALiteralIsReportedAsSuch(query: String) = assertError(query, PError.INVALID_JSON_PATH)

    @ParameterizedTest
    @ValueSource(strings = ["\"json_value\"('{\"a\": 1}', 'lax \$.a')", "\"JSON_VALUE\"('{\"a\": 1}', 'lax \$.a')"])
    fun aQuotedOperatorNameIsAnOrdinaryCall(query: String) = assertError(query, PError.FUNCTION_NOT_FOUND)

    @Test
    fun aQuotedPassingNameIsMatchedAsWritten() = assertType("JSON_VALUE('{}', 'lax \$FOO' PASSING 1 AS \"FOO\")", PType.STRING)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('{}', 'lax $' ERROR ON ERROR)",
            "JSON_VALUE('{}', 'lax $' ERROR ON EMPTY)",
            "JSON_QUERY('{}', 'lax $' ERROR ON EMPTY)",
            "JSON_EXISTS('{}', 'lax $' ERROR ON ERROR)",
            "JSON_VALUE('{}', 'lax $' DEFAULT 1 + 1 ON EMPTY)", // a DEFAULT that isn't a literal
            "JSON_VALUE('{}', 'lax $' DEFAULT MISSING ON ERROR)",
            "JSON_QUERY('{}', 'lax $' RETURNING JSON)",
            "JSON_VALUE('{}', 'lax $' PASSING 1 AS a, 2 AS a)",
        ]
    )
    fun notSupportedYet(query: String) = assertError(query, PError.FEATURE_NOT_SUPPORTED)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('{}', 'lax $' RETURNING BAG)",
            "JSON_QUERY('{}', 'lax $' RETURNING INT)",
            "JSON_VALUE('{}', 'lax $' RETURNING INTERVAL DAY)",
            "JSON_QUERY(JSON('{}'), 'lax $' OMIT QUOTES)", // 6.35 SR 3: the result would be JSON
        ]
    )
    fun aReturningTypeThatIsNotAllowedIsACompileError(query: String) = assertError(query, PError.TYPE_UNEXPECTED)

    @Test
    fun aSignedNumericLiteralIsALiteralDefault() = assertType("JSON_VALUE('{}', 'lax $.a' RETURNING INT DEFAULT -1 ON EMPTY)", PType.INTEGER)

    @Test
    @Suppress("DEPRECATION")
    fun aReturningTypeWithNoPTypeIsACompileError() {
        // BIT has no PType yet; the parser doesn't take it, but an AST can hold it.
        for (type in listOf(DataType.BIT(), DataType.BIT_VARYING())) {
            val ast = Ast.query(Ast.exprJsonValue(Ast.exprLit(Literal.string("{}")), "lax $", returning = type))
            val collector = PErrorCollector()
            planner.plan(ast, session, Context.of(collector))
            assertEquals(listOf(PError.TYPE_UNEXPECTED), errors(Planned(null, collector.problems)).map { it.code() }, "$type")
        }
    }

    @Test
    fun omitQuotesWithAStringResultIsFine() {
        assertType("JSON_QUERY('{}', 'lax $' OMIT QUOTES)", PType.STRING)
        assertType("JSON_QUERY(JSON('{}'), 'lax $' RETURNING STRING OMIT QUOTES)", PType.STRING)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('{}', 'lax $' RETURNING INT DEFAULT 'x' ON EMPTY)",
            "JSON_VALUE('{}', 'lax $' RETURNING BOOLEAN DEFAULT 'maybe' ON ERROR)",
        ]
    )
    fun aDefaultThatIsNotAValueOfTheTypeIsACompileError(query: String) = assertError(query, PError.INVALID_CHAR_VALUE_FOR_CAST)

    @Test
    fun aDefaultCastFailsAtCompileTime() {
        assertError("JSON_VALUE('{}', 'lax $' RETURNING TINYINT DEFAULT 300 ON EMPTY)", PError.NUMERIC_VALUE_OUT_OF_RANGE)
        assertError("JSON_VALUE('{}', 'lax $' RETURNING DATE DEFAULT '2024-01-01' ON EMPTY)", PError.UNDEFINED_CAST)
    }

    @Test
    fun aDefaultIsCastToTheReturningTypeWhenTheQueryCompiles() {
        // json_value(input, path, names, values, formats, onEmpty, emptyDefault, onError, errorDefault, returning)
        val c = constants("JSON_VALUE('{}', 'lax $.a' RETURNING INT DEFAULT -1 ON EMPTY DEFAULT TRUE ON ERROR)")
        assertEquals(listOf("lax $.a", "[]", "?", "[]", "DEFAULT", "-1", "DEFAULT", "1", "NULL:${PType.INTEGER}"), c)
    }

    @Test
    fun theWireNamesOfEveryBehaviorWrapperAndQuotes() {
        val value = mapOf("" to listOf("NULL", "NULL"), "NULL ON EMPTY NULL ON ERROR" to listOf("NULL", "NULL"))
        for ((clauses, names) in value) {
            val c = constants("JSON_VALUE('{}', 'lax $' $clauses)")
            assertEquals(names, listOf(c[4], c[6]), clauses)
        }
        val query = mapOf(
            "" to listOf("WITHOUT", "KEEP", "NULL", "NULL"),
            "WITHOUT WRAPPER KEEP QUOTES" to listOf("WITHOUT", "KEEP", "NULL", "NULL"),
            "WITH CONDITIONAL WRAPPER EMPTY ARRAY ON EMPTY EMPTY OBJECT ON ERROR" to listOf("CONDITIONAL", "KEEP", "EMPTY_ARRAY", "EMPTY_OBJECT"),
            "WITH UNCONDITIONAL WRAPPER EMPTY OBJECT ON EMPTY EMPTY ARRAY ON ERROR" to listOf("UNCONDITIONAL", "KEEP", "EMPTY_OBJECT", "EMPTY_ARRAY"),
            "OMIT QUOTES NULL ON EMPTY NULL ON ERROR" to listOf("WITHOUT", "OMIT", "NULL", "NULL"),
        )
        for ((clauses, names) in query) {
            assertEquals(names, constants("JSON_QUERY('{}', 'lax $' $clauses)").subList(4, 8), clauses)
        }
        val exists = mapOf("" to "FALSE", "FALSE ON ERROR" to "FALSE", "TRUE ON ERROR" to "TRUE", "UNKNOWN ON ERROR" to "UNKNOWN")
        for ((clause, name) in exists) {
            assertEquals(name, constants("JSON_EXISTS('{}', 'lax $' $clause)")[4], clause)
        }
        assertEquals(listOf("lax \$x", "[x]", "?", "[true]"), constants("JSON_EXISTS('{}', 'lax \$x' PASSING '1' FORMAT JSON AS x)").subList(0, 4))
    }
}
