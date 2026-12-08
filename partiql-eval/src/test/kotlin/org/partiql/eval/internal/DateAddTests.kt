package org.partiql.eval.internal

import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.partiql.spi.value.Datum
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset

/**
 * DATE_ADD returns a value of the datetime argument's type, keeping its precision and time zone.
 */
class DateAddTests {

    @ParameterizedTest
    @MethodSource("dateAddCases")
    @Execution(ExecutionMode.CONCURRENT)
    fun dateAdd(tc: SuccessTestCase) = tc.run()

    companion object {

        private val OFFSET: ZoneOffset = ZoneOffset.ofHoursMinutes(1, 30)
        private const val NANO = 100_000_000 // 0.1

        @JvmStatic
        fun dateAddCases() = listOf(
            SuccessTestCase(
                input = "DATE_ADD(DAY, 1, DATE '2025-01-01')",
                expected = Datum.date(LocalDate.of(2025, 1, 2)),
            ),
            SuccessTestCase(
                input = "DATE_ADD(HOUR, 1, CAST(TIMESTAMP '2025-01-01 01:01:01.1' AS TIMESTAMP(3)))",
                expected = Datum.timestamp(LocalDateTime.of(2025, 1, 1, 2, 1, 1, NANO), 3),
            ),
            SuccessTestCase(
                input = "DATE_ADD(MONTH, 1, TIMESTAMP WITH TIME ZONE '2025-01-01 01:01:01.1+01:30')",
                expected = Datum.timestampz(OffsetDateTime.of(2025, 2, 1, 1, 1, 1, NANO, OFFSET), 6),
            ),
            SuccessTestCase(
                input = "DATE_ADD(SECOND, CAST(1 AS BIGINT), TIMESTAMP WITH TIME ZONE '2025-01-01 01:01:01.1+01:30')",
                expected = Datum.timestampz(OffsetDateTime.of(2025, 1, 1, 1, 1, 2, NANO, OFFSET), 6),
            ),
            SuccessTestCase(
                input = "DATE_ADD(MINUTE, 1, CAST(TIME '01:01:01.1' AS TIME(2)))",
                expected = Datum.time(LocalTime.of(1, 2, 1, NANO), 2),
            ),
            SuccessTestCase(
                input = "DATE_ADD(HOUR, 1, TIME WITH TIME ZONE '01:01:01.1+01:30')",
                expected = Datum.timez(OffsetTime.of(2, 1, 1, NANO, OFFSET), 6),
            ),
        )
    }
}
