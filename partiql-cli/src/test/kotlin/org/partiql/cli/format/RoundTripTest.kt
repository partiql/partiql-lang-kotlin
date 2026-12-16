/*
 * Copyright Amazon.com, Inc. or its affiliates.  All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 *  You may not use this file except in compliance with the License.
 * A copy of the License is located at:
 *
 *      http://aws.amazon.com/apache2.0/
 *
 *  or in the "license" file accompanying this file. This file is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific
 *  language governing permissions and limitations under the License.
 */

package org.partiql.cli.format

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.ast.Statement
import org.partiql.ast.sql.sql
import org.partiql.parser.PartiQLParser

/**
 * Checks that both printers, [sql] and the `partiql fmt` formatter, print text that parses back to the same AST:
 * parse, print, parse again, and compare.
 *
 * The printer writes COUNT(*) and the window aggregates in upper case, which changes the text of a regular identifier
 * but not its meaning, so those inputs are written in upper case here.
 */
class RoundTripTest {

    private val parser = PartiQLParser.standard()

    @ParameterizedTest
    @MethodSource("queries")
    fun sqlDialect(input: String) = assertRoundTrip(input) { it.sql() }

    @ParameterizedTest
    @MethodSource("queries")
    fun formatter(input: String) {
        assertRoundTrip(input) { it.pretty() }
        // A narrow width forces every line break.
        assertRoundTrip(input) { it.pretty(width = 1) }
    }

    private fun assertRoundTrip(input: String, print: (Statement) -> String) {
        val ast = parser.parse(input).statements.single()
        val printed = print(ast)
        val reparsed = parser.parse(printed).statements.single()
        assertEquals(ast, reparsed, "`$input` printed as `$printed`, which parses to a different AST")
    }

    companion object {

        private const val Q = "(SELECT a FROM T)"

        /**
         * A query expression in every position that takes an expression.
         */
        private val subqueries = listOf(
            "SELECT abs($Q) FROM T",
            "SELECT f($Q, $Q) FROM T",
            "SELECT COALESCE($Q, 0) FROM T",
            "SELECT NULLIF($Q, 0) FROM T",
            "SELECT max($Q) FROM T",
            "SELECT count(DISTINCT $Q) FROM T",
            "SELECT DATE_ADD(DAY, $Q, d) FROM T",
            "SELECT DATE_DIFF(DAY, $Q, d) FROM T",
            "SELECT [$Q, 1] FROM T",
            "SELECT <<$Q>> FROM T",
            "SELECT ($Q, 1) FROM T",
            "SELECT ROW($Q) FROM T",
            "SELECT {'k': $Q} FROM T",
            "SELECT 1 + $Q FROM T",
            "SELECT -$Q FROM T",
            "SELECT NOT $Q FROM T",
            "SELECT $Q AND b FROM T",
            "SELECT a IN $Q FROM T",
            "SELECT a LIKE $Q FROM T",
            "SELECT a BETWEEN $Q AND $Q FROM T",
            "SELECT $Q IS NULL FROM T",
            "SELECT $Q IS TRUE FROM T",
            "SELECT $Q.b FROM T",
            "SELECT $Q[0] FROM T",
            "SELECT x[$Q] FROM T",
            "SELECT CASE $Q WHEN $Q THEN $Q ELSE $Q END FROM T",
            "SELECT CAST($Q AS INT) FROM T",
            "SELECT SUBSTRING($Q FROM $Q FOR $Q) FROM T",
            "SELECT TRIM(BOTH $Q FROM $Q) FROM T",
            "SELECT EXTRACT(YEAR FROM $Q) FROM T",
            "SELECT POSITION($Q IN $Q) FROM T",
            "SELECT OVERLAY($Q PLACING $Q FROM 1) FROM T",
            "SELECT LAG($Q) OVER (ORDER BY a) FROM T",
            "SELECT LAG(x, 1, $Q) OVER (ORDER BY a) FROM T",
            "SELECT LEAD($Q, 1, $Q) OVER (ORDER BY a) FROM T",
            "SELECT SUM($Q) OVER (PARTITION BY b ORDER BY $Q) FROM T",
            "SELECT * FROM T WHERE $Q",
            "SELECT * FROM T JOIN U ON $Q",
            "SELECT * FROM T LEFT JOIN U ON a = $Q",
            "SELECT * FROM $Q AS t",
            "SELECT * FROM T GROUP BY $Q",
            "SELECT COUNT(*) FROM T GROUP BY a HAVING $Q",
            "SELECT * FROM T ORDER BY $Q",
            "SELECT * FROM T LIMIT $Q OFFSET $Q",
            "SELECT VALUE $Q FROM T",
            "PIVOT $Q AT $Q FROM T",
            "SELECT * FROM T LET $Q AS x",
            "WITH w AS (SELECT a FROM T) SELECT * FROM w",
        )

        /**
         * An expression of each precedence level as the operand of each operator, and as the root of a path.
         */
        private val precedence = listOf(
            "SELECT (a + b).c FROM T",
            "SELECT (a + b)[0] FROM T",
            "SELECT (a + b).* FROM T",
            "SELECT (a OR b).* FROM T",
            "SELECT (-a).c FROM T",
            "SELECT (a || b).c FROM T",
            "SELECT (NOT a).c FROM T",
            "SELECT (a AND b).c FROM T",
            "SELECT (a OR b).c FROM T",
            "SELECT (a = b).c FROM T",
            "SELECT (a LIKE b).c FROM T",
            "SELECT (a BETWEEN b AND c).d FROM T",
            "SELECT (a IN b).c FROM T",
            "SELECT (a IS NULL).c FROM T",
            "SELECT (a IS MISSING).c FROM T",
            "SELECT (a IS INT).c FROM T",
            "SELECT (a IS TRUE).c FROM T",
            "SELECT (-1).c FROM T",
            "SELECT (CASE WHEN a THEN b END).c FROM T",
            "SELECT (CAST(a AS INT)).c FROM T",
            "SELECT (abs(a)).c FROM T",
            "SELECT ({'k': 1}).k FROM T",
            "SELECT ([1, 2])[0] FROM T",
            "SELECT (a OR b) AND c FROM T",
            "SELECT a AND (b OR c) FROM T",
            "SELECT (a AND b) AND c FROM T",
            "SELECT a AND (b AND c) FROM T",
            "SELECT a OR (b OR c) FROM T",
            "SELECT (NOT a) AND b FROM T",
            "SELECT NOT (a OR b) FROM T",
            "SELECT (NOT a) = b FROM T",
            "SELECT (NOT a) IS TRUE FROM T",
            "SELECT (a IS TRUE) IS FALSE FROM T",
            "SELECT (a IS TRUE) IS NULL FROM T",
            "SELECT (a IS NULL) = b FROM T",
            "SELECT (a = b) = c FROM T",
            "SELECT a = (b = c) FROM T",
            "SELECT (a < b) IN c FROM T",
            "SELECT a IN (b = c) FROM T",
            "SELECT a LIKE (b = c) FROM T",
            "SELECT (a LIKE b ESCAPE c) OR d FROM T",
            "SELECT (a LIKE b ESCAPE c) = d FROM T",
            "SELECT d AND (a LIKE b ESCAPE c) OR e FROM T",
            "SELECT a BETWEEN (b = c) AND d FROM T",
            "SELECT a BETWEEN b AND (c AND d) FROM T",
            "SELECT (a BETWEEN b AND c) = d FROM T",
            "SELECT (a + b) * c FROM T",
            "SELECT a - (b - c) FROM T",
            "SELECT a / (b * c) FROM T",
            "SELECT (a || b) + c FROM T",
            "SELECT a || (b || c) FROM T",
            "SELECT -(a + b) FROM T",
            "SELECT -(-a) FROM T",
            "SELECT -(-1) FROM T",
            "SELECT ~~(-1) FROM T",
            "SELECT ~~(-a) FROM T",
            "SELECT ~~(a || b) FROM T",
            "SELECT 2 * -1 FROM T",
            "SELECT a - -1 FROM T",
            "SELECT (a = b) || c FROM T",
            "SELECT NOT (a = b) FROM T",
            "SELECT (a LIKE b) = c FROM T",
            "SELECT ((a, b) OVERLAPS (c, d)).x FROM T",
            "SELECT ((a, b) OVERLAPS (c, d)) = e FROM T",
            "SELECT (a, b) OVERLAPS (c, d) AND e FROM T",
        )

        /**
         * Nested set operations and set-operation operands with clauses of their own.
         */
        private val setOperations = listOf(
            "SELECT a FROM T UNION SELECT a FROM U",
            "SELECT a FROM T UNION (SELECT a FROM U UNION SELECT a FROM V)",
            "SELECT a FROM T UNION SELECT a FROM U UNION SELECT a FROM V",
            "(SELECT a FROM T LIMIT 1) UNION SELECT a FROM U",
            "SELECT a FROM T UNION (SELECT a FROM U ORDER BY a)",
            "SELECT a FROM T UNION SELECT a FROM U INTERSECT SELECT a FROM V",
            "(SELECT a FROM T UNION SELECT a FROM U) INTERSECT SELECT a FROM V",
            "SELECT a FROM T EXCEPT (SELECT a FROM U EXCEPT SELECT a FROM V)",
            "SELECT a FROM T INTERSECT (SELECT a FROM U INTERSECT SELECT a FROM V)",
            "SELECT a FROM T UNION (WITH w AS (SELECT a FROM U) SELECT a FROM w)",
        )

        /**
         * Constructors and functions with a source form of their own.
         */
        private val forms = listOf(
            "SELECT ROW(1, 2) FROM T",
            "SELECT ROW(1) FROM T",
            "SELECT (1, 2) FROM T",
            "VALUES ROW(1, 2)",
            "VALUES (1, 2), (3, 4)",
            "SELECT * FROM T WHERE (a, b) IN ((1, 2))",
            "SELECT x FROM U WHERE x IN ROW($Q)",
            "SELECT * FROM (VALUES (1, 2), (3, 4)) AS t",
            "SELECT f((VALUES (1), (2)), 3) FROM T",
            "SELECT DATE_ADD(DAY, 1, d) FROM T",
            "SELECT DATE_ADD(MONTH, -1, d) FROM T",
            "SELECT DATE_DIFF(YEAR, a, b) FROM T",
            "SELECT DATE_ADD(DAY, 1, d).x FROM T",
            "SELECT COUNT(*) FROM T",
        )

        @JvmStatic
        fun queries(): List<String> = subqueries + precedence + setOperations + forms
    }
}
