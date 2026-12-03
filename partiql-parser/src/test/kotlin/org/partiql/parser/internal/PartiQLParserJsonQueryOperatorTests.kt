package org.partiql.parser.internal

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.ast.Ast.exprJsonExists
import org.partiql.ast.Ast.exprJsonQuery
import org.partiql.ast.Ast.exprJsonValue
import org.partiql.ast.Ast.exprLit
import org.partiql.ast.Ast.exprVarRef
import org.partiql.ast.Ast.jsonPassing
import org.partiql.ast.Ast.query
import org.partiql.ast.AstNode
import org.partiql.ast.DataType
import org.partiql.ast.Identifier
import org.partiql.ast.Identifier.Simple.delimited
import org.partiql.ast.Identifier.Simple.regular
import org.partiql.ast.Literal.intNum
import org.partiql.ast.Query
import org.partiql.ast.expr.ExprCall
import org.partiql.ast.expr.JsonBehavior
import org.partiql.ast.expr.JsonQuotes
import org.partiql.ast.expr.JsonWrapper
import org.partiql.ast.sql.sql
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` (SQL:2023 Subclauses 6.28, 6.35 and 8.23), as the JSON type RFC
 * specifies them, and their new words staying usable as names (the RFC keeps them non-reserved).
 */
@Suppress("DEPRECATION")
class PartiQLParserJsonQueryOperatorTests {

    private val parser = PartiQLParserDefault()

    private fun p() = exprVarRef(Identifier.of(regular("p")), isQualified = false)

    private fun assertExpression(input: String, expected: AstNode) {
        val result = parser.parse(input)
        assertEquals(1, result.statements.size)
        assertEquals(expected, result.statements[0], input)
    }

    @Test
    fun jsonValue() = assertExpression("JSON_VALUE(p, 'lax \$.a')", query(exprJsonValue(p(), "lax \$.a")))

    @Test
    fun jsonValueWithEveryClause() = assertExpression(
        "json_value(p FORMAT JSON, 'lax \$.a[\$i]' PASSING 1 AS i RETURNING INT DEFAULT 0 ON EMPTY NULL ON ERROR)",
        query(
            exprJsonValue(
                p(), "lax \$.a[\$i]", listOf(jsonPassing(exprLit(intNum(1)), false, regular("i"))), DataType.INT(),
                JsonBehavior.DEFAULT(exprLit(intNum(0))), JsonBehavior.NULL(),
            )
        )
    )

    @Test
    fun jsonQueryWithEveryClause() = assertExpression(
        "JSON_QUERY(p, 'lax \$.a' PASSING p FORMAT JSON AS \"Q\" RETURNING STRING FORMAT JSON OMIT QUOTES ON SCALAR STRING EMPTY ARRAY ON EMPTY EMPTY OBJECT ON ERROR)",
        query(
            exprJsonQuery(
                p(), "lax \$.a", listOf(jsonPassing(p(), true, delimited("Q"))), DataType.STRING(),
                null, JsonQuotes.OMIT(), JsonBehavior.EMPTY_ARRAY(), JsonBehavior.EMPTY_OBJECT(),
            )
        )
    )

    @Test
    fun jsonQueryWrappers() {
        mapOf(
            "WITHOUT WRAPPER" to JsonWrapper.WITHOUT(),
            "WITHOUT ARRAY WRAPPER" to JsonWrapper.WITHOUT(),
            "WITH WRAPPER" to JsonWrapper.UNCONDITIONAL(),
            "WITH UNCONDITIONAL ARRAY WRAPPER" to JsonWrapper.UNCONDITIONAL(),
            "WITH CONDITIONAL WRAPPER" to JsonWrapper.CONDITIONAL(),
            "WITH CONDITIONAL ARRAY WRAPPER" to JsonWrapper.CONDITIONAL(),
        ).forEach { (clause, wrapper) ->
            assertExpression("JSON_QUERY(p, 'lax \$' $clause)", query(exprJsonQuery(p(), "lax \$", wrapper = wrapper)))
        }
    }

    @Test
    fun jsonExists() {
        assertExpression("JSON_EXISTS(p, 'lax \$.a')", query(exprJsonExists(p(), "lax \$.a")))
        mapOf("TRUE" to JsonBehavior.TRUE(), "FALSE" to JsonBehavior.FALSE(), "UNKNOWN" to JsonBehavior.UNKNOWN(), "ERROR" to JsonBehavior.ERROR())
            .forEach { (clause, behavior) ->
                assertExpression("JSON_EXISTS(p, 'lax \$' $clause ON ERROR)", query(exprJsonExists(p(), "lax \$", onError = behavior)))
            }
    }

    // SqlDialect prints each form so that it reads back as the same AST.
    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE(p, 'lax \$.a' PASSING 1 AS i, 'x' FORMAT JSON AS \"S\" RETURNING DECIMAL(5, 2) DEFAULT 1.5 ON EMPTY ERROR ON ERROR)",
            "JSON_QUERY(p, 'strict \$.a' WITH CONDITIONAL ARRAY WRAPPER NULL ON EMPTY EMPTY ARRAY ON ERROR)",
            "JSON_QUERY(p, 'lax \$.a' RETURNING VARCHAR(10) KEEP QUOTES)",
            "JSON_EXISTS(p, 'lax \$.a ? (@ == \"it''s\")' UNKNOWN ON ERROR)",
            // Every clause value.
            "JSON_VALUE(p, 'lax \$' NULL ON EMPTY DEFAULT -1 ON ERROR)",
            "JSON_VALUE(p, 'lax \$' ERROR ON EMPTY NULL ON ERROR)",
            "JSON_VALUE(p, 'lax \$' DEFAULT x || 'y' ON EMPTY DEFAULT NULL ON ERROR)",
            "JSON_QUERY(p, 'lax \$' WITHOUT WRAPPER OMIT QUOTES ON SCALAR STRING ERROR ON EMPTY EMPTY OBJECT ON ERROR)",
            "JSON_QUERY(p, 'lax \$' WITH UNCONDITIONAL ARRAY WRAPPER EMPTY OBJECT ON EMPTY NULL ON ERROR)",
            "JSON_QUERY(p, 'lax \$' PASSING x AS a, y FORMAT JSON AS b RETURNING CLOB(5) EMPTY ARRAY ON EMPTY ERROR ON ERROR)",
            "JSON_EXISTS(p, 'lax \$' TRUE ON ERROR)",
            "JSON_EXISTS(p, 'lax \$' FALSE ON ERROR)",
            "JSON_EXISTS(p, 'lax \$' ERROR ON ERROR)",
            "JSON_EXISTS(p, 'lax \$' PASSING 1 AS a)",
        ]
    )
    fun printsBackToTheSameAst(input: String) {
        val ast = parser.parse(input).statements[0]
        val printed = ast.sql()
        assertEquals(ast, parser.parse(printed).statements[0], printed)
    }

    @Test
    fun theNewWordsAreStillNames() {
        listOf("json_value", "json_query", "json_exists", "passing", "wrapper", "conditional", "unconditional", "keep", "omit", "quotes", "scalar", "empty", "error", "object")
            .forEach { name -> assertExpression(name, query(exprVarRef(Identifier.of(regular(name)), isQualified = false))) }
        assertDoesNotThrow { parser.parse("SELECT t.error, t.empty AS object FROM t AS passing") }
    }

    // The words are non-reserved, so a call that isn't one of the forms, such as one whose path isn't a string literal,
    // parses as an ordinary call of a function with that name, which the planner then can't find.
    @ParameterizedTest
    @ValueSource(strings = ["JSON_VALUE(p, x)", "JSON_VALUE(p)", "JSON_QUERY()", "JSON_EXISTS(p, 'lax \$', 1)"])
    fun anotherShapeIsAnOrdinaryCall(input: String) {
        val statement = parser.parse(input).statements[0] as Query
        assertEquals(true, statement.expr is ExprCall, input)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE(p, 'lax \$' NULL ON ERROR NULL ON EMPTY)", // the order SQL:2023 gives
            "JSON_VALUE(p, 'lax \$' EMPTY ARRAY ON EMPTY)",
            "JSON_QUERY(p, 'lax \$' WITH WRAPPER OMIT QUOTES)", // 6.35 SR 8
            "JSON_QUERY(p, 'lax \$' WITH CONDITIONAL WRAPPER KEEP QUOTES)",
            "JSON_QUERY(p, 'lax \$' OMIT QUOTES WITH WRAPPER)",
            "JSON_QUERY(p, 'lax \$' DEFAULT 1 ON EMPTY)",
            "JSON_EXISTS(p, 'lax \$' NULL ON ERROR)",
            "JSON_EXISTS(p, 'lax \$' TRUE ON EMPTY)",
            "JSON_VALUE(p, 'lax \$' PASSING 1)",
        ]
    )
    fun malformedOperatorsAreSyntaxErrors(input: String) {
        val e = assertThrows<PRuntimeException>(input) { parser.parse(input).statements.single() as Query }
        assertEquals(PErrorKind.SYNTAX, e.error.kind.code(), "$input: ${e.error}")
        // A syntax error with a position, not an INTERNAL_ERROR of kind SYNTAX.
        assertEquals(PError.UNEXPECTED_TOKEN, e.error.code(), "$input: ${e.error}")
        assertNotNull(e.error.location, "$input: ${e.error}")
    }
}
