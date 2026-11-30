package org.partiql.parser.internal

import org.junit.jupiter.api.Test
import org.partiql.spi.Context
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PErrorListener
import kotlin.test.assertEquals

/**
 * Parameterized ARRAY and STRUCT types are not supported as a CAST target or in an IS predicate. They should be
 * reported as a syntax error, not an INTERNAL_ERROR.
 *
 * See https://github.com/partiql/partiql-lang-kotlin/issues/1992
 */
class PartiQLParserTypeParameterTests {

    private val parser = PartiQLParserDefault()

    private fun errorsFor(query: String): List<PError> {
        val errors = mutableListOf<PError>()
        parser.parse(query, Context.of(PErrorListener { errors.add(it) }))
        return errors
    }

    private fun assertFeatureNotSupported(query: String, feature: String) {
        val errors = errorsFor(query)
        assertEquals(1, errors.size, "Expected exactly one error for: $query, got $errors")
        val error = errors[0]
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error.code())
        assertEquals(PErrorKind.SYNTAX, error.kind.code())
        assertEquals(feature, error.getOrNull("FEATURE_NAME", String::class.java))
    }

    @Test
    fun castAsParameterizedArray() =
        assertFeatureNotSupported("CAST([1] AS ARRAY<INT>)", "parameterized ARRAY as type parameter")

    @Test
    fun isParameterizedArray() =
        assertFeatureNotSupported("[1] IS ARRAY<INT>", "parameterized ARRAY as type parameter")

    @Test
    fun castAsParameterizedStruct() =
        assertFeatureNotSupported("CAST({'a': 1} AS STRUCT<a: INT>)", "parameterized STRUCT as type parameter")

    @Test
    fun castAsArrayHasNoErrors() {
        assertEquals(emptyList(), errorsFor("CAST([1] AS ARRAY)"))
    }

    @Test
    fun castAsStructHasNoErrors() {
        assertEquals(emptyList(), errorsFor("CAST({'a': 1} AS STRUCT)"))
    }
}
