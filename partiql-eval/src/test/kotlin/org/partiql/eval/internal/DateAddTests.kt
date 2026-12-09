package org.partiql.eval.internal

import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * DATE_ADD returns a value of the datetime argument's type, keeping its precision and time zone.
 */
class DateAddTests {

    @ParameterizedTest
    @MethodSource("dateAddCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun dateAdd(tc: SuccessTestCase) {
        tc.run()
        assertTypeAndOffset(tc.expected, eval(tc.input, tc.mode))
    }

    /**
     * The default comparator of [SuccessTestCase] ignores the precision and the time zone offset, so assert both here.
     */
    private fun assertTypeAndOffset(expected: Datum, actual: Datum) {
        assertEquals(expected.isMissing, actual.isMissing, "isMissing")
        if (expected.isMissing) return
        assertEquals(expected.type.code(), actual.type.code(), "type: ${actual.type}")
        assertEquals(expected.isNull, actual.isNull, "isNull")
        when (expected.type.code()) {
            PType.TIME, PType.TIMESTAMP -> assertEquals(expected.type.precision, actual.type.precision, "precision")
            PType.TIMEZ -> {
                assertEquals(expected.type.precision, actual.type.precision, "precision")
                if (!expected.isNull) assertEquals(expected.offsetTime.offset, actual.offsetTime.offset, "offset")
            }
            PType.TIMESTAMPZ -> {
                assertEquals(expected.type.precision, actual.type.precision, "precision")
                if (!expected.isNull) assertEquals(expected.offsetDateTime.offset, actual.offsetDateTime.offset, "offset")
            }
            else -> assertTrue(expected.type.code() == PType.DATE, "unexpected type: ${expected.type}")
        }
    }

    private fun eval(input: String, mode: Mode): Datum {
        val statement = PartiQLParser.standard().parse(input).statements.single()
        val session = Session.builder()
            .catalog("memory")
            .catalogs(Catalog.builder().name("memory").build())
            .build()
        val plan = PartiQLPlanner.standard().plan(statement, session).plan
        return DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, mode).execute())
    }

    companion object {

        private val OFFSET: ZoneOffset = ZoneOffset.ofHoursMinutes(1, 30)
        private val OFFSET_MINUS_5: ZoneOffset = ZoneOffset.ofHours(-5)
        private const val NANO = 100_000_000 // 0.1

        @JvmStatic
        fun dateAddCases() = listOf(Mode.PERMISSIVE(), Mode.STRICT()).flatMap { mode ->
            listOf(
                SuccessTestCase(
                    input = "DATE_ADD(DAY, 1, DATE '2025-01-01')",
                    expected = Datum.date(LocalDate.of(2025, 1, 2)),
                    mode = mode,
                ),
                SuccessTestCase(
                    input = "DATE_ADD(HOUR, 1, CAST(TIMESTAMP '2025-01-01 01:01:01.1' AS TIMESTAMP(3)))",
                    expected = Datum.timestamp(LocalDateTime.of(2025, 1, 1, 2, 1, 1, NANO), 3),
                    mode = mode,
                ),
                SuccessTestCase(
                    input = "DATE_ADD(MONTH, 1, TIMESTAMP WITH TIME ZONE '2025-01-01 01:01:01.1+01:30')",
                    expected = Datum.timestampz(OffsetDateTime.of(2025, 2, 1, 1, 1, 1, NANO, OFFSET), 6),
                    mode = mode,
                ),
                SuccessTestCase(
                    input = "DATE_ADD(SECOND, CAST(1 AS BIGINT), TIMESTAMP WITH TIME ZONE '2025-01-01 01:01:01.1+01:30')",
                    expected = Datum.timestampz(OffsetDateTime.of(2025, 1, 1, 1, 1, 2, NANO, OFFSET), 6),
                    mode = mode,
                ),
                SuccessTestCase(
                    input = "DATE_ADD(MINUTE, 1, CAST(TIME '01:01:01.1' AS TIME(2)))",
                    expected = Datum.time(LocalTime.of(1, 2, 1, NANO), 2),
                    mode = mode,
                ),
                SuccessTestCase(
                    input = "DATE_ADD(HOUR, 1, TIME WITH TIME ZONE '01:01:01.1+01:30')",
                    expected = Datum.timez(OffsetTime.of(2, 1, 1, NANO, OFFSET), 6),
                    mode = mode,
                ),
                // Wraps past midnight and keeps the offset.
                SuccessTestCase(
                    input = "DATE_ADD(HOUR, 23, TIME WITH TIME ZONE '23:00:00-05:00')",
                    expected = Datum.timez(OffsetTime.of(22, 0, 0, 0, OFFSET_MINUS_5), 6),
                    mode = mode,
                ),
                // Typed NULL: the result is a NULL of the argument's type.
                SuccessTestCase(
                    input = "DATE_ADD(DAY, 1, CAST(NULL AS TIMESTAMP(3) WITH TIME ZONE))",
                    expected = Datum.nullValue(PType.timestampz(3)),
                    mode = mode,
                ),
                // Ion timestamp: dispatched at runtime on the argument's type.
                SuccessTestCase(
                    input = "DATE_ADD(HOUR, 1, `2025-01-01T01:01:01.1+01:30`)",
                    expected = Datum.timestampz(OffsetDateTime.of(2025, 1, 1, 2, 1, 1, NANO, OFFSET), 9),
                    mode = mode,
                ),
            )
        } + listOf(
            // MISSING propagates in PERMISSIVE mode.
            SuccessTestCase(
                input = "DATE_ADD(DAY, 1, CAST(MISSING AS TIMESTAMP(3) WITH TIME ZONE))",
                expected = Datum.missing(),
            ),
            // MISSING also propagates in STRICT mode, as it does without the DATE_ADD wrapper.
            SuccessTestCase(
                input = "DATE_ADD(DAY, 1, CAST(MISSING AS TIMESTAMP(3) WITH TIME ZONE))",
                expected = Datum.missing(),
                mode = Mode.STRICT(),
            ),
        )
    }
}
