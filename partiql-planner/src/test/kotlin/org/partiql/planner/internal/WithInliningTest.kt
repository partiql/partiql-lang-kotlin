/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package org.partiql.planner.internal

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.planner.util.PErrorCollector
import org.partiql.spi.Context
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.errors.PError
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests the inlining of WITH list elements (the default, see `PartiQLPlannerBuilder.forceInlineWithClause`).
 *
 * An element is inlined where it is referenced, and the variables of its definition are resolved relative to the scope
 * of its definition. An element that references a variable of an enclosing query (an outer reference) is therefore
 * only supported as a FROM source of the query of its WITH clause; elsewhere (within a subquery, the right operand of a
 * join, or the definition of another element), its variables would resolve in the wrong scope. An element containing a
 * lateral (correlated) join is not supported. See https://github.com/partiql/partiql-lang-kotlin/issues/2058.
 */
class WithInliningTest {

    private val parser = PartiQLParser.standard()

    private val session = Session.builder()
        .catalog("default")
        .catalogs(Catalog.builder().name("default").build())
        .build()

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsupported")
    fun `unsupported inlined WITH list elements are reported`(name: String, query: String, feature: String) {
        val errors = plan(query, PartiQLPlanner.standard())
        val features = errors.errors
            .filter { it.code() == PError.FEATURE_NOT_SUPPORTED }
            .map { it.getOrNull("FEATURE_NAME", String::class.java)!! }
            .distinct()
        assertEquals(listOf(feature), features, "Received: ${errors.problems}")
        assertTrue(errors.errors.none { it.code() == PError.INTERNAL_ERROR }, "Received: ${errors.problems}")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("supported")
    fun `supported inlined WITH list elements are planned`(name: String, query: String) {
        val errors = plan(query, PartiQLPlanner.standard())
        assertTrue(errors.errors.isEmpty(), "Received: ${errors.problems}")
    }

    @ParameterizedTest
    @MethodSource("unsupportedQueries")
    fun `WITH list elements that are not inlined are planned`(query: String) {
        val planner = PartiQLPlanner.builder().forceInlineWithClause(false).build()
        val errors = plan(query, planner)
        assertTrue(errors.errors.none { it.code() == PError.FEATURE_NOT_SUPPORTED }, "Received: ${errors.problems}")
    }

    private fun plan(query: String, planner: PartiQLPlanner): PErrorCollector {
        val statement = parser.parse(query).statements.single()
        val errors = PErrorCollector()
        planner.plan(statement, session, Context.of(errors))
        return errors
    }

    companion object {

        private const val OUTER_REFERENCE =
            "WITH list element referencing a variable of an enclosing query, referenced other than as a FROM source of the query of its WITH clause"
        private const val LATERAL = "WITH list element containing a lateral (correlated) join"

        // An element `a` referencing the variable `c` of the enclosing query.
        private const val A = "a AS (SELECT VALUE o FROM << 1, 2 >> AS o WHERE o > c.k)"

        private val unsupportedCases = listOf(
            Arguments.of(
                "outer reference, referenced within a subquery",
                "SELECT VALUE (WITH $A SELECT VALUE (SELECT VALUE COUNT(*) FROM a AS x) FROM << 0 >> AS q) FROM << { 'k': 1 } >> AS c",
                OUTER_REFERENCE,
            ),
            Arguments.of(
                "outer reference, referenced within a subquery of the WHERE clause",
                "SELECT VALUE (WITH $A SELECT VALUE q FROM << 2, 3 >> AS q WHERE q IN (SELECT VALUE x FROM a AS x)) FROM << { 'k': 1 } >> AS c",
                OUTER_REFERENCE,
            ),
            Arguments.of(
                "outer reference, referenced within a subquery where the variable is shadowed",
                "SELECT VALUE (WITH $A SELECT VALUE (SELECT VALUE COUNT(*) FROM a AS x) FROM << { 'k': 5 } >> AS c) FROM << { 'k': 1 } >> AS c",
                OUTER_REFERENCE,
            ),
            Arguments.of(
                "outer reference, referenced in the right operand of a join",
                "SELECT VALUE (WITH $A SELECT VALUE [q, x] FROM << 7 >> AS q, a AS x) FROM << { 'k': 1 } >> AS c",
                OUTER_REFERENCE,
            ),
            Arguments.of(
                "outer reference, referenced within the definition of another element",
                "SELECT VALUE (WITH $A, b AS (SELECT VALUE y FROM a AS y) SELECT VALUE COUNT(*) FROM b AS x) FROM << { 'k': 1 } >> AS c",
                OUTER_REFERENCE,
            ),
            Arguments.of(
                "lateral join",
                "WITH x AS (SELECT VALUE c FROM << { 'children': [1, 2] } >> AS p, p.children AS c) SELECT VALUE v FROM x AS v",
                LATERAL,
            ),
        )

        @JvmStatic
        fun unsupported() = unsupportedCases

        @JvmStatic
        fun unsupportedQueries() = unsupportedCases.map { it.get()[1] }

        @JvmStatic
        fun supported() = listOf(
            Arguments.of(
                "outer reference, referenced as a FROM source of the query of its WITH clause",
                "SELECT VALUE (WITH $A SELECT VALUE COUNT(*) FROM a AS x) FROM << { 'k': 1 } >> AS c",
            ),
            Arguments.of(
                "outer reference to a variable two queries out",
                "SELECT VALUE (SELECT VALUE (WITH $A SELECT VALUE COUNT(*) FROM a AS x) FROM << 0 >> AS q) FROM << { 'k': 1 } >> AS c",
            ),
            Arguments.of(
                "outer reference, referenced in the left operand of a join",
                "SELECT VALUE (WITH $A SELECT VALUE [x, q] FROM a AS x, << 7 >> AS q) FROM << { 'k': 1 } >> AS c",
            ),
            Arguments.of(
                "element without outer references, referenced within a subquery",
                "WITH x AS (SELECT VALUE o FROM << 1, 2 >> AS o) SELECT VALUE (SELECT VALUE COUNT(*) FROM x AS v) FROM << 0 >> AS q",
            ),
            Arguments.of(
                "element without outer references, referenced within the definition of another element",
                "WITH x AS (SELECT VALUE o FROM << 1, 2 >> AS o), y AS (SELECT VALUE v FROM x AS v) SELECT VALUE (SELECT VALUE COUNT(*) FROM y AS w) FROM << 0 >> AS q",
            ),
            Arguments.of(
                "element referencing an element of an enclosing WITH clause",
                "WITH x AS (SELECT VALUE z FROM << 1 >> AS z) SELECT VALUE (WITH y AS (SELECT VALUE v FROM x AS v) SELECT VALUE w FROM y AS w) FROM << 0 >> AS o",
            ),
            Arguments.of(
                "element referencing a variable of its own subquery",
                "WITH x AS (SELECT VALUE (SELECT VALUE z + y FROM << 1 >> AS y) FROM << 1 >> AS z) SELECT VALUE v FROM x AS v",
            ),
            Arguments.of(
                "element containing a join",
                "WITH x AS (SELECT a.n AS n FROM << { 'n': 1 } >> AS a INNER JOIN << { 'n': 1 } >> AS b ON a.n = b.n) SELECT VALUE v FROM x AS v",
            ),
            Arguments.of(
                "lateral join over an element",
                "WITH x AS (SELECT VALUE p FROM << { 'children': [1, 2] } >> AS p) SELECT VALUE c FROM x AS v, v.children AS c",
            ),
        )
    }
}
