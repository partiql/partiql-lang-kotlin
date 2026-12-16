package org.partiql.spi.internal.value.json.path

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.FnJsonPathCheck
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import kotlin.test.assertEquals

/** Tests for [JsonPaths.compile] and the hidden `json_path_check` function the planner calls. */
class JsonPathsTest {

    private fun error(path: String, names: List<String> = emptyList()): PError =
        assertThrows<PRuntimeException>(path) { JsonPaths.compile(path, names) }.error

    @Test
    fun `a bad path is INVALID_JSON_PATH with its reason and offset`() {
        val e = error("lax $.")
        assertEquals(PError.INVALID_JSON_PATH, e.code())
        assertEquals(PErrorKind.SEMANTIC(), e.kind)
        assertEquals(6L, e.getOrNull("OFFSET", java.lang.Long::class.java)?.toLong())
        assertEquals("The path ends unexpectedly", e.getOrNull("REASON", String::class.java))
    }

    @Test
    fun `a PASSING name binds the variable with the same text`() {
        JsonPaths.compile("lax \$foo", listOf("foo"))
        JsonPaths.compile("lax \$FOO", listOf("FOO"))
        // SQL:2023 Syntax Rule 4: every named variable needs a PASSING argument.
        assertEquals(PError.INVALID_JSON_PATH, error("lax \$FOO", listOf("foo")).code())
        assertEquals(PError.INVALID_JSON_PATH, error("lax \$x").code())
    }

    @Test
    fun `two PASSING arguments with the same name are not supported yet`() {
        assertEquals(PError.FEATURE_NOT_SUPPORTED, error("lax $", listOf("a", "a")).code())
    }

    @Test
    fun `json_path_check returns true or raises the compile error`() {
        val fn = FnJsonPathCheck.getInstance(arrayOf(PType.string(), PType.array()))
        val names = Datum.array(listOf(Datum.string("i")))
        assertEquals(true, fn.invoke(arrayOf(Datum.string("lax $[\$i]"), names)).boolean)
        val e = assertThrows<PRuntimeException> { fn.invoke(arrayOf(Datum.string("lax $["), names)) }
        assertEquals(PError.INVALID_JSON_PATH, e.error.code())
    }
}
