package org.partiql.eval.internal

import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.eval.Mode
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import java.time.LocalDate
import java.time.LocalDateTime

class AggregateTests {

    @ParameterizedTest
    @MethodSource("avgCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testAvg(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("sumCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testSum(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("minCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testMin(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("maxCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testMax(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("countCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testCount(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("anySomeCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testAnySome(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("everyCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testEvery(tc: SuccessTestCase) = tc.run()

    @ParameterizedTest
    @MethodSource("distinctCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun testDistinct(tc: SuccessTestCase) = tc.run()

    companion object {

        @JvmStatic
        fun avgCases() = listOf(
            SuccessTestCase(
                name = "AVG of Ion integer literals",
                input = "SELECT AVG(t.v) FROM << {'v': `1`}, {'v': `2`}, {'v': `3`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(2)))
                )
            ),
            SuccessTestCase(
                name = "AVG of PartiQL integer literals",
                input = "SELECT AVG(t.v) FROM << {'v': 1}, {'v': 2}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(2)))
                )
            ),
            SuccessTestCase(
                name = "AVG of mixed integer literals, result is integer",
                input = "SELECT AVG(t.v) FROM << {'v': `1`}, {'v': `2.0`}, {'v': `3e0`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(2)))
                )
            ),
            SuccessTestCase(
                name = "AVG of mixed integer literals, result is double",
                input = "SELECT AVG(t.v) FROM << {'v': `1`}, {'v': `2.3`}, {'v': `3e0`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.doublePrecision(2.1)))
                )
            ),
            SuccessTestCase(
                name = "AVG of mixed PartiQL and Ion integer literals",
                input = "SELECT AVG(t.v) FROM << {'v': 1}, {'v': `2`}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(2)))
                )
            ),
        )

        @JvmStatic
        fun sumCases() = listOf(
            SuccessTestCase(
                name = "SUM of Ion integer literals",
                input = "SELECT SUM(t.v) FROM << {'v': `1`}, {'v': `2`}, {'v': `3`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(6)))
                )
            ),
            SuccessTestCase(
                name = "SUM of mixed integer literals, result is integer",
                input = "SELECT SUM(t.v) FROM << {'v': `1`}, {'v': `2.0`}, {'v': `3e0`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(6)))
                )
            ),
            SuccessTestCase(
                name = "SUM of mixed integer literals, result is double",
                input = "SELECT SUM(t.v) FROM << {'v': `1`}, {'v': `2.1`}, {'v': `3e0`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.doublePrecision(6.1)))
                )
            ),
            SuccessTestCase(
                name = "SUM of PartiQL integer literals",
                input = "SELECT SUM(t.v) FROM << {'v': 1}, {'v': 2.0}, {'v': 3e0} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(6)))
                )
            ),
            SuccessTestCase(
                name = "SUM of mixed PartiQL and Ion integer literals",
                input = "SELECT SUM(t.v) FROM << {'v': 1}, {'v': `2`}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(6)))
                )
            ),
            SuccessTestCase(
                name = "SUM of statically typed BIGINT values",
                input = "SELECT SUM(CAST(t.v AS BIGINT)) FROM << {'v': 1}, {'v': 2}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(6)))
                )
            ),
            SuccessTestCase(
                name = "SUM of COUNT results",
                input = "SELECT SUM(v.c) FROM (SELECT COUNT(*) AS c FROM << {'g': 1}, {'g': 1}, {'g': 2} >> AS t GROUP BY t.g) AS v",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(3)))
                )
            ),
            SuccessTestCase(
                name = "SUM of statically typed DECIMAL values",
                input = "SELECT SUM(CAST(t.v AS DECIMAL(5, 2))) FROM << {'v': 1}, {'v': 2.5}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.doublePrecision(6.5)))
                )
            ),
        )

        @JvmStatic
        fun minCases() = listOf(
            SuccessTestCase(
                name = "MIN of Ion integer literals",
                input = "SELECT MIN(t.v) FROM << {'v': `3`}, {'v': `1`}, {'v': `2`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(1)))
                )
            ),
            SuccessTestCase(
                name = "MIN of PartiQL integer literals",
                input = "SELECT MIN(t.v) FROM << {'v': 3}, {'v': 1}, {'v': 2} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(1)))
                )
            ),
            SuccessTestCase(
                name = "MIN of mixed PartiQL and Ion integer literals",
                input = "SELECT MIN(t.v) FROM << {'v': 3}, {'v': `1`}, {'v': 2} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(1)))
                )
            ),
            SuccessTestCase(
                name = "MIN of strings",
                input = "SELECT MIN(t.v) FROM << {'v': 'b'}, {'v': 'a'}, {'v': 'c'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.string("a")))),
            ),
            SuccessTestCase(
                name = "MIN of CHAR(3)",
                input = "SELECT MIN(CAST(t.v AS CHAR(3))) FROM << {'v': 'b'}, {'v': 'a'}, {'v': 'c'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.character("a", 3)))),
            ),
            SuccessTestCase(
                name = "MIN of dates",
                input = "SELECT MIN(t.v) FROM << {'v': DATE '2021-01-01'}, {'v': DATE '2020-01-01'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.date(LocalDate.of(2020, 1, 1))))),
            ),
            SuccessTestCase(
                name = "MIN of timestamps",
                input = "SELECT MIN(t.v) FROM << {'v': TIMESTAMP '2021-06-01 12:30:00'}, {'v': TIMESTAMP '2020-01-01 08:15:00'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.timestamp(LocalDateTime.of(2020, 1, 1, 8, 15), 6)))),
            ),
            SuccessTestCase(
                name = "MIN of strings (strict)",
                input = "SELECT MIN(t.v) FROM << {'v': 'b'}, {'v': 'a'}, {'v': 'c'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.string("a")))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MIN of CHAR(3) (strict)",
                input = "SELECT MIN(CAST(t.v AS CHAR(3))) FROM << {'v': 'b'}, {'v': 'a'}, {'v': 'c'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.character("a", 3)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MIN of dates (strict)",
                input = "SELECT MIN(t.v) FROM << {'v': DATE '2021-01-01'}, {'v': DATE '2020-01-01'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.date(LocalDate.of(2020, 1, 1))))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MIN of timestamps (strict)",
                input = "SELECT MIN(t.v) FROM << {'v': TIMESTAMP '2021-06-01 12:30:00'}, {'v': TIMESTAMP '2020-01-01 08:15:00'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.timestamp(LocalDateTime.of(2020, 1, 1, 8, 15), 6)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MIN of day-time intervals",
                input = "SELECT MIN(t.v) FROM << {'v': INTERVAL '3' DAY}, {'v': INTERVAL '1' DAY}, {'v': INTERVAL '2' DAY} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.intervalDay(1, 2)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MIN of year-month intervals",
                input = "SELECT MIN(t.v) FROM << {'v': INTERVAL '2-3' YEAR TO MONTH}, {'v': INTERVAL '1-2' YEAR TO MONTH} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.intervalYearMonth(1, 2, 2)))),
                mode = Mode.STRICT(),
            )
        )

        @JvmStatic
        fun maxCases() = listOf(
            SuccessTestCase(
                name = "MAX of Ion integer literals",
                input = "SELECT MAX(t.v) FROM << {'v': `1`}, {'v': `3`}, {'v': `2`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(3)))
                )
            ),
            SuccessTestCase(
                name = "MAX of PartiQL integer literals",
                input = "SELECT MAX(t.v) FROM << {'v': 1}, {'v': 3}, {'v': 2} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(3)))
                )
            ),
            SuccessTestCase(
                name = "MAX of mixed PartiQL and Ion integer literals",
                input = "SELECT MAX(t.v) FROM << {'v': 1}, {'v': `3`}, {'v': 2} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(3)))
                )
            ),
            SuccessTestCase(
                name = "MAX of strings",
                input = "SELECT MAX(t.v) FROM << {'v': 'a'}, {'v': 'c'}, {'v': 'b'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.string("c")))),
            ),
            SuccessTestCase(
                name = "MAX of VARCHAR(5)",
                input = "SELECT MAX(CAST(t.v AS VARCHAR(5))) FROM << {'v': 'a'}, {'v': 'c'}, {'v': 'b'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.varchar("c", 5)))),
            ),
            SuccessTestCase(
                name = "MAX of timestamps",
                input = "SELECT MAX(t.v) FROM << {'v': TIMESTAMP '2020-01-01 00:00:00'}, {'v': TIMESTAMP '2021-06-01 12:30:00'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.timestamp(LocalDateTime.of(2021, 6, 1, 12, 30), 6)))),
            ),
            SuccessTestCase(
                name = "MAX of dates",
                input = "SELECT MAX(t.v) FROM << {'v': DATE '2020-01-01'}, {'v': DATE '2021-01-01'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.date(LocalDate.of(2021, 1, 1))))),
            ),
            SuccessTestCase(
                name = "MAX of booleans",
                input = "SELECT MAX(t.v) FROM << {'v': false}, {'v': true} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.bool(true)))),
            ),
            SuccessTestCase(
                name = "MAX of strings (strict)",
                input = "SELECT MAX(t.v) FROM << {'v': 'a'}, {'v': 'c'}, {'v': 'b'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.string("c")))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of VARCHAR(5) (strict)",
                input = "SELECT MAX(CAST(t.v AS VARCHAR(5))) FROM << {'v': 'a'}, {'v': 'c'}, {'v': 'b'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.varchar("c", 5)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of timestamps (strict)",
                input = "SELECT MAX(t.v) FROM << {'v': TIMESTAMP '2020-01-01 00:00:00'}, {'v': TIMESTAMP '2021-06-01 12:30:00'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.timestamp(LocalDateTime.of(2021, 6, 1, 12, 30), 6)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of dates (strict)",
                input = "SELECT MAX(t.v) FROM << {'v': DATE '2020-01-01'}, {'v': DATE '2021-01-01'} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.date(LocalDate.of(2021, 1, 1))))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of booleans (strict)",
                input = "SELECT MAX(t.v) FROM << {'v': false}, {'v': true} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.bool(true)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of dates grouped",
                input = "SELECT t.k AS k, MAX(t.v) AS m FROM << {'k': 1, 'v': DATE '2020-01-01'}, {'k': 1, 'v': DATE '2021-01-01'}, {'k': 2, 'v': DATE '2019-01-01'} >> AS t GROUP BY t.k",
                expected = Datum.bagVararg(Datum.struct(Field.of("k", Datum.integer(1)), Field.of("m", Datum.date(LocalDate.of(2021, 1, 1)))), Datum.struct(Field.of("k", Datum.integer(2)), Field.of("m", Datum.date(LocalDate.of(2019, 1, 1))))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of all-NULL dates",
                input = "SELECT MAX(t.v) FROM << {'v': CAST(NULL AS DATE)}, {'v': CAST(NULL AS DATE)} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.nullValue()))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX window over dates",
                input = "SELECT VALUE MAX(t.v) OVER (PARTITION BY t.k) FROM << {'k': 1, 'v': DATE '2020-01-01'}, {'k': 1, 'v': DATE '2021-01-01'} >> AS t",
                expected = Datum.bagVararg(Datum.date(LocalDate.of(2021, 1, 1)), Datum.date(LocalDate.of(2021, 1, 1))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of day-time intervals",
                input = "SELECT MAX(t.v) FROM << {'v': INTERVAL '1' DAY}, {'v': INTERVAL '3' DAY}, {'v': INTERVAL '2' DAY} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.intervalDay(3, 2)))),
                mode = Mode.STRICT(),
            ),
            SuccessTestCase(
                name = "MAX of year-month intervals",
                input = "SELECT MAX(t.v) FROM << {'v': INTERVAL '1-2' YEAR TO MONTH}, {'v': INTERVAL '2-3' YEAR TO MONTH} >> AS t",
                expected = Datum.bagVararg(Datum.struct(Field.of("_1", Datum.intervalYearMonth(2, 3, 2)))),
                mode = Mode.STRICT(),
            )
        )

        @JvmStatic
        fun countCases() = listOf(
            SuccessTestCase(
                name = "COUNT of Ion integer literals",
                input = "SELECT COUNT(t.v) FROM << {'v': `1`}, {'v': `2`}, {'v': `3`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bigint(3)))
                )
            ),
            SuccessTestCase(
                name = "COUNT of PartiQL integer literals",
                input = "SELECT COUNT(t.v) FROM << {'v': 1}, {'v': 2}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bigint(3)))
                )
            ),
            SuccessTestCase(
                name = "COUNT of mixed PartiQL and Ion integer literals",
                input = "SELECT COUNT(t.v) FROM << {'v': 1}, {'v': `2`}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bigint(3)))
                )
            ),
            SuccessTestCase(
                name = "COUNT with nulls excluded",
                input = "SELECT COUNT(t.v) FROM << {'v': 1}, {'v': NULL}, {'v': `3`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bigint(2)))
                )
            ),
        )

        @JvmStatic
        fun anySomeCases() = listOf(
            SuccessTestCase(
                name = "ANY with all true",
                input = "SELECT ANY(t.v) FROM << {'v': true}, {'v': true} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(true)))
                )
            ),
            SuccessTestCase(
                name = "ANY with one true",
                input = "SELECT ANY(t.v) FROM << {'v': false}, {'v': true} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(true)))
                )
            ),
            SuccessTestCase(
                name = "ANY with all false",
                input = "SELECT ANY(t.v) FROM << {'v': false}, {'v': false} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(false)))
                )
            ),
            SuccessTestCase(
                name = "SOME with one true",
                input = "SELECT SOME(t.v) FROM << {'v': false}, {'v': true} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(true)))
                )
            ),
        )

        @JvmStatic
        fun everyCases() = listOf(
            SuccessTestCase(
                name = "EVERY with all true",
                input = "SELECT EVERY(t.v) FROM << {'v': true}, {'v': true} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(true)))
                )
            ),
            SuccessTestCase(
                name = "EVERY with one false",
                input = "SELECT EVERY(t.v) FROM << {'v': true}, {'v': false} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(false)))
                )
            ),
            SuccessTestCase(
                name = "EVERY with all false",
                input = "SELECT EVERY(t.v) FROM << {'v': false}, {'v': false} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bool(false)))
                )
            ),
        )

        @JvmStatic
        fun distinctCases() = listOf(
            SuccessTestCase(
                name = "SUM DISTINCT of Ion integer literals with duplicates",
                input = "SELECT SUM(DISTINCT t.v) FROM << {'v': `1`}, {'v': `1`}, {'v': `3`} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(4)))
                )
            ),
            SuccessTestCase(
                name = "SUM DISTINCT of mixed PartiQL and Ion integer literals",
                input = "SELECT SUM(DISTINCT t.v) FROM << {'v': 1}, {'v': `1`}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(4)))
                )
            ),
            SuccessTestCase(
                name = "AVG DISTINCT of PartiQL integer literals with duplicates",
                input = "SELECT AVG(DISTINCT t.v) FROM << {'v': 1}, {'v': 1}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.integer(2)))
                )
            ),
            SuccessTestCase(
                name = "COUNT DISTINCT of mixed PartiQL and Ion integer literals",
                input = "SELECT COUNT(DISTINCT t.v) FROM << {'v': 1}, {'v': `1`}, {'v': 3} >> AS t",
                expected = Datum.bagVararg(
                    Datum.struct(Field.of("_1", Datum.bigint(2)))
                )
            ),
        )
    }
}
