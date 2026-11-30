package org.partiql.cli.io

import org.junit.jupiter.api.Test
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Session
import org.partiql.spi.value.Datum
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import kotlin.test.assertEquals

/**
 * The CLI prints a datetime as a literal that the parser reads back as the same value (#2028).
 */
class DatetimeRoundTripTest {

    private fun print(datum: Datum): String = StringBuilder().also { DatumWriterTextPretty(it).write(datum) }.toString()

    private fun eval(text: String): Datum {
        val statement = PartiQLParser.standard().parse(text).statements[0]
        val session = Session.builder().catalog("default").catalogs(Catalog.builder().name("default").build()).build()
        val plan = PartiQLPlanner.standard().plan(statement, session).plan
        return PartiQLCompiler.standard().prepare(plan, Mode.STRICT()).execute()
    }

    @Test
    fun eachDatetimeReadsBackAsTheSameValue() {
        val utc = ZoneOffset.UTC
        val plus8 = ZoneOffset.ofHours(8)
        val values = listOf(
            Datum.time(LocalTime.of(5, 2), 0),
            Datum.time(LocalTime.of(5, 2, 3, 500_000_000), 3),
            Datum.timez(OffsetTime.of(LocalTime.of(5, 2), plus8), 0),
            Datum.timez(OffsetTime.of(LocalTime.of(12, 0), utc), 0),
            Datum.timestamp(LocalDateTime.of(2024, 1, 1, 5, 2), 0),
            Datum.timestampz(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, utc), 0),
            Datum.timestampz(OffsetDateTime.of(2024, 1, 1, 5, 2, 3, 0, plus8), 0),
            Datum.date(LocalDate.of(2024, 1, 1)),
        )
        for (value in values) {
            val text = print(value)
            val back = eval(text)
            assertEquals(0, Datum.comparator().compare(value, back), "$text read back as $back")
            assertEquals(value.type.code(), back.type.code(), "$text read back with type ${back.type}")
        }
    }

    @Test
    fun utcIsWrittenAsAnOffsetNotZ() {
        assertEquals("TIMESTAMP '2024-01-01 00:00:00+00:00'", print(Datum.timestampz(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC), 0)))
    }
}
