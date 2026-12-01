package org.partiql.parser.internal

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.ast.Ast.exprJsonParse
import org.partiql.ast.Ast.exprLit
import org.partiql.ast.Ast.exprPath
import org.partiql.ast.Ast.exprPathStepField
import org.partiql.ast.Ast.exprVarRef
import org.partiql.ast.Ast.query
import org.partiql.ast.AstNode
import org.partiql.ast.Identifier
import org.partiql.ast.Identifier.Simple.regular
import org.partiql.ast.Literal.string
import org.partiql.ast.Query
import org.partiql.ast.expr.ExprCall
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * `JSON(text [FORMAT JSON] [WITH | WITHOUT UNIQUE [KEYS]])`, and the new words JSON, FORMAT and KEYS staying usable as
 * names (the JSON type RFC keeps them non-reserved).
 */
@Suppress("DEPRECATION")
class PartiQLParserJsonParseTests {

    private val parser = PartiQLParserDefault()

    private fun text() = exprLit(string("{}"))

    private fun json(uniqueKeys: Boolean = false): AstNode = query(exprJsonParse(text(), uniqueKeys))

    private fun assertExpression(input: String, expected: AstNode) {
        val result = parser.parse(input)
        assertEquals(1, result.statements.size)
        assertEquals(expected, result.statements[0])
    }

    @Test
    fun jsonParse() = assertExpression("JSON('{}')", json())

    @Test
    fun jsonParseInAnyCase() = assertExpression("json('{}')", json())

    @Test
    fun formatJsonChangesNothing() = assertExpression("JSON('{}' FORMAT JSON)", json())

    @Test
    fun withUniqueKeys() = assertExpression("JSON('{}' WITH UNIQUE KEYS)", json(uniqueKeys = true))

    @Test
    fun withUniqueWithoutKeys() = assertExpression("JSON('{}' WITH UNIQUE)", json(uniqueKeys = true))

    @Test
    fun withoutUniqueKeys() = assertExpression("JSON('{}' WITHOUT UNIQUE KEYS)", json())

    @Test
    fun withoutUniqueWithoutKeys() = assertExpression("JSON('{}' WITHOUT UNIQUE)", json())

    @Test
    fun formatJsonAndUniqueKeys() = assertExpression("JSON('{}' FORMAT JSON WITH UNIQUE KEYS)", json(uniqueKeys = true))

    @Test
    fun formatJsonAndWithoutUniqueKeys() = assertExpression("JSON('{}' FORMAT JSON WITHOUT UNIQUE KEYS)", json())

    @Test
    fun aPathStepDirectlyAfterJson() = assertExpression(
        "JSON('{}').customer",
        query(exprPath(exprJsonParse(text(), false), listOf(exprPathStepField(regular("customer")))))
    )

    @Test
    fun jsonFormatAndKeysAreStillNames() {
        listOf("json", "format", "keys", "JSON", "Keys").forEach { name ->
            assertExpression(name, query(exprVarRef(Identifier.of(regular(name)), isQualified = false)))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT t.json, t.format, t.keys FROM t",
            "SELECT 1 AS json, 2 AS format, 3 AS keys FROM t",
            "SELECT json.a FROM json",
            "SELECT \"JSON\" FROM t",
            "SELECT VALUE keys FROM t AS keys",
        ]
    )
    fun queriesUsingTheNewWordsAsNamesStillParse(input: String) {
        assertDoesNotThrow { parser.parse(input) }
    }

    // JSON is non-reserved, so a call that isn't the JSON(text ...) form, such as JSON() or JSON(a, b), parses as an
    // ordinary call of a function named json, which the planner then can't find.
    @ParameterizedTest
    @ValueSource(strings = ["JSON()", "JSON('{}', '{}')"])
    fun anotherShapeIsAnOrdinaryCall(input: String) {
        val statement = assertIs<Query>(parser.parse(input).statements[0])
        assertIs<ExprCall>(statement.expr, input)
    }

    // A host's own catalog function named json is still reachable with a delimited name.
    @Test
    fun aDelimitedNameIsAnOrdinaryCall() {
        val statement = assertIs<Query>(parser.parse("\"json\"('{}')").statements[0])
        assertIs<ExprCall>(statement.expr)
    }

    // FORMAT and JSON are now tokens, and they are still words in EXPLAIN's options.
    @ParameterizedTest
    @ValueSource(
        strings = [
            "EXPLAIN (FORMAT ion_sexp) SELECT 1 FROM t",
            "EXPLAIN (TYPE logical, FORMAT json) SELECT 1 FROM t",
            "EXPLAIN (format JSON) SELECT 1 FROM t",
        ]
    )
    fun explainOptionsStillTakeFormatAndJson(input: String) {
        assertDoesNotThrow { parser.parse(input) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSON('{}' FORMAT)", "JSON('{}' WITH KEYS)", "JSON('{}' UNIQUE KEYS)", "JSON('{}' FORMAT JSON FORMAT JSON)"])
    fun malformedJsonParseIsASyntaxError(input: String) {
        val e = assertThrows<PRuntimeException> { parser.parse(input) }
        assertEquals(PErrorKind.SYNTAX, e.error.kind.code(), "$input: ${e.error}")
    }
}
