package org.partiql.spi.utils

import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [NumberUtils.castText]: `Double.toString`'s format, with the shortest digits on every JVM. */
class NumberUtilsCastTextTest {

    @Test
    fun `castText reads back, and is never longer or farther than Double toString`() {
        val random = Random(7)
        val powers = (-1074..1023).flatMap { e -> Math.scalb(1.0, e).let { listOf(it, Math.nextUp(it), Math.nextDown(it)) } }
        val samples = powers + List(50_000) { java.lang.Double.longBitsToDouble(random.nextLong()) } +
            listOf(1e-3, 1e7, 9999999.0, 0.001, 0.00099, 100.0, -0.5, 1e23)
        for (d in samples.filter { it.isFinite() }) {
            val text = NumberUtils.castText(d)
            assertEquals(d, text.toDouble(), text)
            val jdk = java.lang.Double.toString(d)
            // Before Java 19, Double.toString sometimes writes more digits than needed (1e23 is 9.999999999999999E22),
            // and of several spellings with the same digits it doesn't always pick the nearest. castText is never
            // longer, and with as many digits it is never farther from the exact value, as Java 19 and later do.
            assertTrue(digits(text) <= digits(jdk), "$text is longer than $jdk")
            if (digits(jdk) == digits(text)) {
                val exact = BigDecimal(d)
                assertTrue((BigDecimal(text) - exact).abs() <= (BigDecimal(jdk) - exact).abs(), "$text is farther than $jdk")
            }
        }
        assertEquals("1.0E23", NumberUtils.castText(1e23))
        assertEquals("1000.0", NumberUtils.castText(1e3))
        assertEquals("1.0E7", NumberUtils.castText(1e7))
        assertEquals("0.001", NumberUtils.castText(1e-3))
        assertEquals("-0.0", NumberUtils.castText(-0.0))
    }

    private fun digits(text: String): Int =
        text.substringBefore('E').filter { it.isDigit() }.trimStart('0').trimEnd('0').length
}
