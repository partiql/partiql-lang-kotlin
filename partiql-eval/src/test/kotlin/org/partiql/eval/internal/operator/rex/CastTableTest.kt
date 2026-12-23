package org.partiql.eval.internal.operator.rex

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import kotlin.test.assertEquals

class CastTableTest {
    @Test
    fun printCastTable() {
        println(CastTable)
    }

    @Test
    fun nanToAnIntegerTypeIsOutOfRange() {
        val sources = listOf(Datum.string("nan"), Datum.doublePrecision(Double.NaN), Datum.real(Float.NaN))
        for (source in sources) {
            for (target in listOf(PType.tinyint(), PType.smallint(), PType.integer(), PType.bigint())) {
                assertOutOfRange(source, target)
            }
        }
    }

    @Test
    fun doubleToSmallintChecksTheRange() {
        for (value in listOf(32768.0, -32769.0, 40000.0, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertOutOfRange(Datum.doublePrecision(value), PType.smallint())
        }
        for (value in listOf(32767.0, -32768.0, -1.5)) {
            assertEquals(value.toInt().toShort(), CastTable.cast(Datum.doublePrecision(value), PType.smallint()).short)
        }
    }

    private fun assertOutOfRange(source: Datum, target: PType) {
        val e = assertThrows<PRuntimeException>("$source to $target") { CastTable.cast(source, target) }
        assertEquals(PError.NUMERIC_VALUE_OUT_OF_RANGE, e.error.code(), "$source to $target")
    }
}
