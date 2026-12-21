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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.plan.Action
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.types.PType
import java.math.BigDecimal

/**
 * Unary `+`/`-`, `ABS`, `SUM`, `AVG`, `MIN` and `MAX` over `DECIMAL(p, s)` compute their result type from `p` and `s`
 * rather than declaring `DECIMAL(38, 19)`, and the value they return at run time has the declared type.
 */
class DecimalResultTypeTest {

    data class Case(
        val query: String,
        val precision: Int,
        val scale: Int,
        val value: String?,
    ) {
        override fun toString(): String = query
    }

    @ParameterizedTest
    @MethodSource("cases")
    fun resultHasTheComputedType(case: Case) {
        val statement = PartiQLParser.standard().parse(case.query).statements.single()
        val plan = PartiQLPlanner.standard().plan(statement, session).plan
        val expected = PType.decimal(case.precision, case.scale)

        // Static type: queries are either a scalar expression or `SELECT VALUE` over a single row.
        var static = (plan.action as Action.Query).rex.type.pType
        if (static.code() == PType.BAG) static = static.typeParameter
        assertEquals(expected, static, "static type")

        // Runtime value and type.
        var actual = DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, Mode.STRICT()).execute())
        if (actual.type.code() == PType.BAG) actual = actual.iterator().next()
        when (case.value) {
            null -> assertTrue(actual.isNull, "expected NULL but was $actual")
            else -> {
                assertEquals(expected, actual.type, "runtime type")
                assertEquals(BigDecimal(case.value), actual.bigDecimal, "value")
            }
        }
    }

    companion object {

        private val session = Session.builder()
            .catalog("memory")
            .catalogs(Catalog.builder().name("memory").build())
            .build()

        private const val D = "CAST(1.5 AS DECIMAL(5, 2))"

        private const val ROWS = "<< CAST(1 AS DECIMAL(5, 2)), CAST(2 AS DECIMAL(5, 2)), CAST(2 AS DECIMAL(5, 2)) >>"

        @JvmStatic
        fun cases() = listOf(
            // Unary operators and ABS have the type of their operand (SQL:2023 Subclauses 6.29 and 6.31).
            Case("-$D", 5, 2, "-1.50"),
            Case("+$D", 5, 2, "1.50"),
            Case("ABS(-$D)", 5, 2, "1.50"),
            Case("-(-$D)", 5, 2, "1.50"),
            // MIN and MAX have the type of their argument (SQL:2023 Subclause 10.9).
            Case("SELECT VALUE MIN(v) FROM $ROWS AS v", 5, 2, "1.00"),
            Case("SELECT VALUE MAX(v) FROM $ROWS AS v", 5, 2, "2.00"),
            // SUM(DECIMAL(p, s)) is DECIMAL(max(38, p), s); SUM(BIGINT) is DECIMAL(38, 0).
            Case("SELECT VALUE SUM(v) FROM $ROWS AS v", 38, 2, "5.00"),
            Case("SELECT VALUE SUM(v) FROM << CAST(1 AS BIGINT), CAST(2 AS BIGINT) >> AS v", 38, 0, "3"),
            // AVG(DECIMAL(p, s)) is DECIMAL(38, max(s, 6)), rounded half up, while the integer digits fit.
            Case("SELECT VALUE AVG(v) FROM $ROWS AS v", 38, 6, "1.666667"),
            Case("SELECT VALUE AVG(v) FROM << CAST(1 AS DECIMAL(10, 8)), CAST(2 AS DECIMAL(10, 8)) >> AS v", 38, 8, "1.50000000"),
            Case("SELECT VALUE AVG(v) FROM << CAST(1 AS DECIMAL(36, 0)), CAST(2 AS DECIMAL(36, 0)) >> AS v", 38, 2, "1.50"),
            Case("SELECT VALUE AVG(v) FROM << CAST(1 AS DECIMAL(38, 0)), CAST(2 AS DECIMAL(38, 0)) >> AS v", 38, 0, "2"),
            // No rows: NULL of the declared type.
            Case("SELECT VALUE AVG(v) FROM $ROWS AS v WHERE false", 38, 6, null),
            Case("SELECT VALUE SUM(v) FROM $ROWS AS v WHERE false", 38, 2, null),
        )
    }
}
