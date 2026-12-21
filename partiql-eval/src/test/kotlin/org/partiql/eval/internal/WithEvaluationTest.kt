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

package org.partiql.eval.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Name
import org.partiql.spi.catalog.Session
import org.partiql.spi.catalog.Table
import org.partiql.spi.errors.PError
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field

/**
 * Evaluation of a WITH clause (RelWith) in a plan that keeps the WITH list elements, i.e. planned with
 * `forceInlineWithClause(false)`. [CteTests] and [RecursiveCteTests] run in both modes; these are the cases specific to
 * evaluating the elements, rather than inlining them.
 */
class WithEvaluationTest {

    @ParameterizedTest
    @MethodSource("successTestCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun successTests(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("failureTestCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun failureTests(tc: FailureTestCase) = tc.run()

    /**
     * An element is evaluated once, however many times it is referenced; when inlined, each reference evaluates it.
     */
    @Test
    fun anElementIsEvaluatedOnce() {
        val query = "WITH a AS (SELECT VALUE x FROM t AS x) SELECT VALUE [p, q, r] FROM a AS p, a AS q, a AS r"
        val (reads, result) = evaluateCountingReads(query, inlineWith = false)
        assertEquals(1, reads)
        assertEquals(8, result.toList().size)
        assertEquals(3, evaluateCountingReads(query, inlineWith = true).first)
    }

    /**
     * An element is evaluated once per binding of the enclosing query that it references.
     */
    @Test
    fun anElementReferencingAnEnclosingQueryIsEvaluatedOncePerBinding() {
        val query = """
            SELECT VALUE (
                WITH a AS (SELECT VALUE x + o FROM t AS x)
                SELECT VALUE [p, q] FROM a AS p, a AS q
            )
            FROM << 10, 20, 30 >> AS o
        """.trimIndent()
        assertEquals(3, evaluateCountingReads(query, inlineWith = false).first)
    }

    /**
     * Evaluates [query] in STRICT mode with the global `t`, a bag of two integers, and returns the number of times `t`
     * was read, and the result.
     */
    @Suppress("DEPRECATION") // forceInlineWithClause
    private fun evaluateCountingReads(query: String, inlineWith: Boolean): Pair<Int, Datum> {
        var reads = 0
        val values = listOf(Datum.integer(1), Datum.integer(2))
        val counting = object : Iterable<Datum> {
            override fun iterator(): Iterator<Datum> {
                reads++
                return values.iterator()
            }
        }
        val table = Table.standard(Name.of("t"), PType.bag(PType.integer()), Datum.bag(counting))
        val catalog = Catalog.builder().name("memory").define(table).build()
        val session = Session.builder().catalog("memory").catalogs(catalog).build()
        val statement = PartiQLParser.standard().parse(query).statements.single()
        val plan = PartiQLPlanner.builder().forceInlineWithClause(inlineWith).build().plan(statement, session).plan
        val result = DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, Mode.STRICT()).execute())
        return reads to result
    }

    companion object {

        private fun bagOfBags(vararg bags: List<Int>): Datum =
            Datum.bagVararg(*bags.map { bag -> Datum.bagVararg(*bag.map { Datum.integer(it) }.toTypedArray()) }.toTypedArray())

        private fun notInlined(name: String, input: String, expected: Datum) =
            SuccessTestCase(name = name, input = input, expected = expected, mode = Mode.STRICT(), inlineWith = false)

        // Both modes.
        private fun both(name: String, input: String, expected: Datum) = listOf(true, false).map {
            SuccessTestCase(name = name, input = input, expected = expected, mode = Mode.STRICT(), inlineWith = it)
        }

        @JvmStatic
        fun successTestCases() = listOf(
            // These cannot be inlined correctly (https://github.com/partiql/partiql-lang-kotlin/issues/2058).
            notInlined(
                name = "An element referencing an enclosing query",
                input = """
                    SELECT VALUE (WITH a AS (SELECT VALUE o.v FROM << 0 >> AS z) SELECT VALUE y FROM a AS y)
                    FROM << {'v': 5}, {'v': 6} >> AS o
                """.trimIndent(),
                expected = bagOfBags(listOf(5), listOf(6)),
            ),
            notInlined(
                name = "A lateral element (unnesting a value of an enclosing query)",
                input = """
                    SELECT VALUE (WITH a AS (SELECT VALUE e FROM o.xs AS e) SELECT VALUE y FROM a AS y)
                    FROM << {'xs': [1, 2]}, {'xs': [3]} >> AS o
                """.trimIndent(),
                expected = bagOfBags(listOf(1, 2), listOf(3)),
            ),
            notInlined(
                name = "An element referencing an enclosing query and a prior element",
                input = """
                    SELECT VALUE (
                        WITH a AS (SELECT VALUE x FROM << 1, 2 >> AS x), b AS (SELECT VALUE y * o FROM a AS y)
                        SELECT VALUE z FROM b AS z
                    )
                    FROM << 10, 100 >> AS o
                """.trimIndent(),
                expected = bagOfBags(listOf(10, 20), listOf(100, 200)),
            ),
        ) + both(
            name = "A self-join of an element",
            input = "WITH a AS (SELECT VALUE x FROM << 1, 2 >> AS x) SELECT VALUE p * 10 + q FROM a AS p, a AS q",
            expected = Datum.bagVararg(Datum.integer(11), Datum.integer(12), Datum.integer(21), Datum.integer(22)),
        ) + both(
            name = "An element referenced in a subquery and in the FROM clause",
            input = "WITH a AS (SELECT VALUE x FROM << 1, 2 >> AS x) SELECT VALUE (SELECT VALUE q FROM a AS q WHERE q > p) FROM a AS p",
            expected = bagOfBags(listOf(2), listOf()),
        ) + both(
            name = "The query of a WITH clause referencing an enclosing query",
            input = """
                SELECT VALUE (WITH a AS (SELECT VALUE x FROM << 1 >> AS x) SELECT VALUE o.v + y FROM a AS y)
                FROM << {'v': 5}, {'v': 6} >> AS o
            """.trimIndent(),
            expected = bagOfBags(listOf(6), listOf(7)),
        ) + both(
            name = "An element that is not referenced is not evaluated",
            input = "WITH a AS (SELECT VALUE 1 / 0 FROM << 1 >> AS x) SELECT VALUE 1 FROM << 0 >> AS z",
            expected = Datum.bagVararg(Datum.integer(1)),
        ) + both(
            // A non-lateral join: its RHS does not reference its LHS, but references the enclosing query.
            name = "A join whose RHS references an enclosing query",
            input = """
                SELECT VALUE (SELECT VALUE [a.x, b] FROM << {'x': 1} >> AS a INNER JOIN o.xs AS b ON true)
                FROM << {'xs': [7]} >> AS o
            """.trimIndent(),
            expected = Datum.bagVararg(Datum.bagVararg(Datum.array(listOf(Datum.integer(1), Datum.integer(7))))),
        ) + both(
            name = "A left join whose RHS references an enclosing query",
            input = """
                SELECT VALUE (SELECT VALUE [a.x, b] FROM << {'x': 1} >> AS a LEFT JOIN o.xs AS b ON b > 7)
                FROM << {'xs': [7, 8]} >> AS o
            """.trimIndent(),
            expected = Datum.bagVararg(Datum.bagVararg(Datum.array(listOf(Datum.integer(1), Datum.integer(8))))),
        ) + both(
            name = "A cross join whose RHS references an enclosing query",
            input = """
                SELECT VALUE (SELECT VALUE [a, b] FROM << 1 >> AS a, << 10, 20 >> AS b WHERE b > o.v)
                FROM << {'v': 15} >> AS o
            """.trimIndent(),
            expected = Datum.bagVararg(Datum.bagVararg(Datum.array(listOf(Datum.integer(1), Datum.integer(20))))),
        ) + listOf(
            SuccessTestCase(
                name = "A recursive element with a column list referencing a prior element",
                input = """
                    WITH RECURSIVE
                        lim(n) AS (SELECT 3 FROM << 0 >> AS z),
                        r(n) AS (SELECT 1 FROM << 0 >> AS z UNION ALL SELECT r.n + 1 FROM r, lim WHERE r.n < lim.n),
                        doubled(m) AS (SELECT r.n * 2 FROM r)
                    SELECT VALUE d.m FROM doubled AS d
                """.trimIndent(),
                expected = Datum.bagVararg(Datum.integer(2), Datum.integer(4), Datum.integer(6)),
                mode = Mode.STRICT(),
                inlineWith = false,
            ),
            SuccessTestCase(
                name = "An element with a column list in an ordered query",
                input = """
                    WITH RECURSIVE r(n) AS (SELECT x FROM << 2, 1 >> AS x)
                    SELECT VALUE r FROM r ORDER BY r.n
                """.trimIndent(),
                expected = Datum.array(
                    listOf(
                        Datum.struct(Field.of("n", Datum.integer(1))),
                        Datum.struct(Field.of("n", Datum.integer(2))),
                    )
                ),
                mode = Mode.STRICT(),
                inlineWith = false,
            ),
        )

        @JvmStatic
        fun failureTestCases() = listOf(true, false).flatMap { inline ->
            listOf(
                FailureTestCase(
                    name = "An error evaluating a referenced element",
                    input = "WITH a AS (SELECT VALUE 1 / x FROM << 0 >> AS x) SELECT VALUE y FROM a AS y",
                    expectedCode = PError.DIVISION_BY_ZERO,
                    inlineWith = inline,
                ),
                FailureTestCase(
                    name = "An error evaluating an element referenced twice",
                    input = "WITH a AS (SELECT VALUE 1 / x FROM << 0 >> AS x) SELECT VALUE [p, q] FROM a AS p, a AS q",
                    expectedCode = PError.DIVISION_BY_ZERO,
                    inlineWith = inline,
                ),
            )
        }
    }
}
