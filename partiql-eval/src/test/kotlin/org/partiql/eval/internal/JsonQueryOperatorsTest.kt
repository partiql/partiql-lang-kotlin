package org.partiql.eval.internal

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.partiql.eval.Mode
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Name
import org.partiql.spi.catalog.Session
import org.partiql.spi.catalog.Table
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.Field
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Evaluation of `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` end to end, as the JSON type RFC (partiql/partiql-lang#107,
 * "Querying JSON") specifies them: errors inside an operator go to its ON EMPTY or ON ERROR behavior in both modes, and
 * an input whose type is only known at runtime and isn't a string or JSON is MISSING in permissive mode.
 */
@Suppress("DEPRECATION")
class JsonQueryOperatorsTest {

    private val payload = """{"id": 7, "customer": {"name": "Bob", "Tier": "gold"}, "items": [{"sku": "A1", "price": 10.5}, {"sku": "B2", "price": 4}], "note": null}"""

    // t holds no schema, so each value's type is only known at runtime.
    private val globals = mapOf(
        "t" to Datum.bagVararg(
            Datum.struct(Field.of("v", Datum.string(payload))),
            Datum.struct(Field.of("v", Datum.integer(5))),
            Datum.struct(Field.of("v", Datum.ion("{id: 7}"))),
        ),
    )

    private fun bothModes(query: String): List<Datum> = listOf(eval(query, Mode.PERMISSIVE()), eval(query, Mode.STRICT()))

    private val p = "'${payload.replace("'", "''")}'"

    @ParameterizedTest
    @MethodSource("rfcExamples")
    fun theRfcExamples(query: String, expected: String) {
        bothModes(query).forEach { assertEquals(expected, show(it), query) }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "JSON_VALUE('abc', 'lax $.a')",
            "JSON_VALUE(PAYLOAD, 'lax $.customer')",
            "JSON_VALUE(PAYLOAD, 'lax $.items[*].sku')",
            "JSON_VALUE('{\"n\": 3000000000}', 'lax $.n' RETURNING INT)",
            "JSON_VALUE('{\"n\": \"nan\"}', 'lax $.n' RETURNING INT)", // PartiQL's CAST reads NaN, which no integer type holds
            "JSON_VALUE('{\"n\": 1e400}', 'lax $.n')", // a number too large for DOUBLE PRECISION is invalid text
            "JSON_VALUE('{}', 'lax \$j' PASSING '[1e400]' FORMAT JSON AS j)",
            "JSON_VALUE('{\"d\": \"2024-01-31\"}', 'lax $.d' RETURNING DATE)", // PartiQL's CAST has no string to DATE
            "JSON_QUERY(PAYLOAD, 'lax $.items[*].price')",
            "JSON_QUERY(PAYLOAD, 'lax $.customer' RETURNING VARCHAR(5))", // the text doesn't fit
        ]
    )
    fun errorsGoToOnErrorInBothModes(query: String) {
        bothModes(query.replace("PAYLOAD", p)).forEach { assertTrue(it.isNull, query) }
    }

    @Test
    fun nullAndMissing() {
        listOf(
            "JSON_VALUE(NULL, 'lax $.a')",
            "JSON_VALUE(CAST(NULL AS STRING), 'lax $.a' RETURNING INT)",
            "JSON_QUERY(NULL, 'lax $.a')",
            "JSON_EXISTS(NULL, 'lax $.a')",
            "JSON_VALUE('{}', 'lax \$x' PASSING NULL AS x)", // SQL NULL is SQL/JSON null, which is SQL NULL
            "JSON_VALUE('{}', 'lax $.a' DEFAULT NULL ON EMPTY)",
            "JSON_VALUE('{\"a\": null}', 'lax $.a' RETURNING INT)",
        ).forEach { query -> bothModes(query).forEach { assertTrue(it.isNull, query) } }
        listOf("JSON_VALUE(MISSING, 'lax $.a')", "JSON_QUERY(MISSING, 'lax $.a')", "JSON_EXISTS(MISSING, 'lax $.a')")
            .forEach { query -> bothModes(query).forEach { assertTrue(it.isMissing, query) } }
        // SQL NULL with FORMAT JSON is the empty sequence.
        bothModes("JSON_EXISTS('{}', 'lax \$x' PASSING NULL FORMAT JSON AS x)").forEach { assertEquals(false, it.boolean) }
        // The RFC doesn't say yet what PASSING MISSING gives.
        listOf(Mode.PERMISSIVE(), Mode.STRICT()).forEach { mode ->
            val e = assertThrows<PRuntimeException> { eval("JSON_VALUE('{}', 'lax \$x' PASSING MISSING AS x)", mode) }
            assertEquals(PError.FEATURE_NOT_SUPPORTED, e.error.code())
        }
    }

    @Test
    fun anInputOfAnotherTypeAtRuntimeIsMissingInPermissiveMode() {
        // An INTEGER and an Ion value: the RFC hasn't specified an Ion value's JSON form.
        val query = "SELECT VALUE JSON_VALUE(x.v, 'lax $.id') FROM t AS x"
        assertEquals(listOf("7", "MISSING", "MISSING"), eval(query, Mode.PERMISSIVE()).map { show(it) })
        val e = assertThrows<PRuntimeException> { eval(query, Mode.STRICT()) }
        assertEquals(PError.TYPE_UNEXPECTED, e.error.code())
        assertEquals("MISSING", show(eval("JSON_VALUE(`{id: 7}`, 'lax $.id')", Mode.PERMISSIVE())))
    }

    @Test
    fun aDefaultIsCastWhenTheQueryCompiles() {
        bothModes("JSON_VALUE($p, 'lax $.age' RETURNING INT DEFAULT -1 ON EMPTY)").forEach { assertEquals(-1, it.int) }
        bothModes("JSON_VALUE($p, 'lax $.age' RETURNING INT DEFAULT TRUE ON EMPTY)").forEach { assertEquals(1, it.int) }
        bothModes("JSON_VALUE($p, 'lax $.customer' DEFAULT DATE '2024-01-31' ON ERROR)").forEach { assertEquals("2024-01-31", it.string) }
        // A literal that can't be cast fails on every row that uses it, so it is a compile error, even when no row does.
        val e = assertThrows<PRuntimeException> { eval("JSON_VALUE($p, 'lax $.id' RETURNING INT DEFAULT 'x' ON EMPTY)", Mode.PERMISSIVE()) }
        assertEquals(PError.INVALID_CHAR_VALUE_FOR_CAST, e.error.code())
        assertEquals(PErrorKind.SEMANTIC, e.error.kind.code())
    }

    /**
     * The RFC casts a `JSON_VALUE` item "with an ordinary `CAST`": `JSON_VALUE` with `RETURNING T` of an item must be
     * `CAST(v AS T)` of the value `v` it holds, and an error must be SQL `NULL` (`NULL ON ERROR`). Each case passes a
     * value as a `PASSING` argument, so it becomes an SQL/JSON item of that value, and compares the two. A few cases
     * differ on purpose, where `CastTable` fails in a way that isn't a cast rule ([DIVERGENCES]).
     */
    @ParameterizedTest
    @MethodSource("castCases")
    fun jsonValueIsCast(literal: String, type: String) {
        val key = "$literal AS $type"
        for (mode in listOf(Mode.PERMISSIVE(), Mode.STRICT())) {
            val fromJson = outcome { eval("JSON_VALUE('{}', 'lax \$v' PASSING $literal AS v RETURNING $type)", mode) }
            val fromCast = outcome { eval("CAST($literal AS $type)", mode) }
            val expected = DIVERGENCES[key] ?: if (type == "CLOB(3)") clob3(literal, mode) else if (fromCast == ERROR) "NULL" else fromCast
            assertEquals(expected, fromJson, "$key in $mode (CAST gives $fromCast)")
        }
    }

    /**
     * `CLOB(3)`, where `CAST` differs in two ways: the planner rejects `CAST` of a number or a boolean to `CLOB`, which
     * `CastTable` defines, and `CastTable` keeps every byte of a string, more than a `CLOB(3)` holds. `JSON_VALUE`
     * casts the `STRING` text and keeps at most 3 bytes of whole code points. A datetime has no `CAST` to `CLOB`.
     */
    private fun clob3(literal: String, mode: Mode): String {
        if (literal.startsWith("DATE") || literal.startsWith("TIME")) return "NULL"
        val text = outcome { eval("CAST($literal AS STRING)", mode) }
        val bytes = text.toByteArray(Charsets.UTF_8)
        var end = minOf(3, bytes.size)
        while (end in 1 until bytes.size && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return "CLOB(3):" + String(bytes.copyOf(end), Charsets.UTF_8)
    }

    companion object {

        private const val ERROR = "ERROR"

        private val globalsForParity = emptyMap<String, Datum>()

        @JvmStatic
        fun rfcExamples(): List<Arguments> {
            val payload = """{"id": 7, "customer": {"name": "Bob", "Tier": "gold"}, "items": [{"sku": "A1", "price": 10.5}, {"sku": "B2", "price": 4}], "note": null}"""
            val p = "'${payload.replace("'", "''")}'"
            return listOf(
                "JSON_VALUE($p, 'lax $.customer.name')" to "Bob",
                "JSON_VALUE(JSON($p), 'lax $.id')" to "7",
                "JSON_VALUE($p, 'lax $.id' RETURNING INT)" to "INTEGER:7",
                "JSON_VALUE($p, 'lax $.age' RETURNING INT DEFAULT 0 ON EMPTY)" to "INTEGER:0",
                "JSON_QUERY($p, 'lax $.customer')" to """{"name":"Bob","Tier":"gold"}""",
                "JSON_QUERY($p, 'lax $.id' WITH CONDITIONAL ARRAY WRAPPER)" to "[7]",
                "JSON_QUERY(JSON($p), 'lax $.customer.name' RETURNING STRING OMIT QUOTES)" to "Bob",
                "JSON_VALUE(JSON($p), 'lax $.items[\$i].sku' PASSING 1 AS i)" to "B2",
                "JSON_EXISTS($p, 'lax $.note')" to "BOOL:true",
                "JSON_EXISTS($p, 'strict $.age')" to "BOOL:false",
                // .string() inside a path writes SQL's text; RETURNING STRING writes CAST's.
                "JSON_VALUE('[1e3]', 'lax $[0].string()')" to "1.0E3",
                "JSON_VALUE('[1e3]', 'lax $[0]')" to "1000.0",
            ).map { (q, e) -> Arguments.of(q, e) }
        }

        /** Every `RETURNING` type, as SQL writes it. */
        private val TYPES = listOf(
            "STRING", "VARCHAR(3)", "CHAR(3)", "CLOB(3)", "TINYINT", "SMALLINT", "INT", "BIGINT", "DECIMAL(5, 2)", "REAL", "DOUBLE PRECISION",
            "BOOLEAN", "DATE", "TIME", "TIME WITH TIME ZONE", "TIMESTAMP", "TIMESTAMP WITH TIME ZONE",
        )

        /** A value of each kind an SQL/JSON scalar holds, as PartiQL literals. */
        private val LITERALS = listOf(
            "1", "-7", "300", "40000", "2147483648", "10.50", "0.0", "-12345678901234567890.5",
            "1e3", "-2.5e0", "1.5e-10", "3.5e38", "2e-3",
            "true", "false",
            "'1'", "'0x10'", "'1_000'", "'abc'", "'true'", "' TRUE '", "'1e3'", "'2024-01-31'", "'😀😀😀😀'",
            "DATE '2024-01-31'", "TIME '12:34:56.789'", "TIME WITH TIME ZONE '12:34:56+01:00'",
            "TIMESTAMP '2024-01-31 12:34:56.789'", "TIMESTAMP WITH TIME ZONE '2024-01-31 12:34:56+01:00'",
        )

        /**
         * Before Java 19, `Double.toString` doesn't always write the shortest digits (JDK-4511638): it writes `2.0E-3`
         * as `0.0020`. `CAST` uses it, and `JSON_VALUE` writes the shortest digits on every JVM, so these differ on
         * Java 11 and 17 only, and are skipped there.
         */
        private val NOT_SHORTEST_BEFORE_JAVA_19 = setOf("2e-3")

        /**
         * Where `JSON_VALUE` gives the result the cast rule implies, and `CastTable` doesn't; see `JsonValueCast` in
         * partiql-spi. Each is a `CAST` bug.
         */
        private val DIVERGENCES: Map<String, String> = mapOf(
            // CastTable compares the exact zero with its scale, so 0.0 is true.
            "0.0 AS BOOLEAN" to "BOOL:false",
            // CastTable rejects every negative double for REAL.
            "-2.5e0 AS REAL" to "REAL:-2.5",
            // CastTable gives TIMESTAMP(0) whatever precision is asked for; TIMESTAMP is TIMESTAMP(6).
            "DATE '2024-01-31' AS TIMESTAMP" to "TIMESTAMP(6):2024-01-31T00:00",
            "DATE '2024-01-31' AS TIMESTAMP WITH TIME ZONE" to "TIMESTAMPZ(6):2024-01-31T00:00Z",
        )

        @JvmStatic
        fun castCases(): List<Arguments> {
            val modern = Runtime.version().feature() >= 19
            return LITERALS.flatMap { literal ->
                TYPES.mapNotNull { type ->
                    if (!modern && literal in NOT_SHORTEST_BEFORE_JAVA_19 && (type.startsWith("STRING") || type.startsWith("VARCHAR") || type.startsWith("CHAR") || type.startsWith("DECIMAL"))) {
                        null
                    } else {
                        Arguments.of(literal, type)
                    }
                }
            }
        }

        private fun outcome(block: () -> Datum): String = try {
            val d = block()
            if (d.isMissing) ERROR else show(d)
        } catch (e: PRuntimeException) {
            ERROR
        }

        /** A value as text, with its type, so two results are equal only if both match. */
        fun show(d: Datum): String {
            if (d.isMissing) return "MISSING"
            if (d.isNull) return "NULL"
            val v = when (d.type.code()) {
                PType.STRING, PType.VARCHAR, PType.CHAR -> d.string
                PType.CLOB -> String(d.bytes, Charsets.UTF_8)
                PType.BOOL -> d.boolean.toString()
                PType.TINYINT -> d.byte.toString()
                PType.SMALLINT -> d.short.toString()
                PType.INTEGER -> d.int.toString()
                PType.BIGINT -> d.long.toString()
                PType.DECIMAL, PType.NUMERIC -> d.bigDecimal.toString()
                PType.REAL -> d.float.toString()
                PType.DOUBLE -> d.double.toString()
                PType.DATE -> d.localDate.toString()
                PType.TIME -> d.localTime.toString()
                PType.TIMEZ -> d.offsetTime.toString()
                PType.TIMESTAMP -> d.localDateTime.toString()
                PType.TIMESTAMPZ -> d.offsetDateTime.toString()
                PType.JSON -> return d.toString()
                else -> d.toString()
            }
            return if (d.type.code() == PType.STRING) v else "${d.type}:$v"
        }

        fun eval(query: String, mode: Mode, globals: Map<String, Datum> = globalsForParity): Datum {
            val catalog = Catalog.builder().name("memory").apply {
                globals.forEach { (name, value) -> define(Table.standard(Name.of(name), PType.dynamic(), value)) }
            }.build()
            val session = Session.builder().catalog("memory").catalogs(catalog).build()
            val statement = PartiQLParser.standard().parse(query).statements.single()
            val plan = PartiQLPlanner.standard().plan(statement, session).plan
            return DatumMaterialize.materialize(PartiQLCompiler.standard().prepare(plan, mode).execute())
        }
    }

    private fun eval(query: String, mode: Mode): Datum = Companion.eval(query, mode, globals)
}
