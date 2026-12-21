package org.partiql.eval.internal

import org.partiql.eval.Mode
import org.partiql.eval.PTestCase
import org.partiql.eval.PartiQLVM
import org.partiql.eval.compiler.PartiQLCompiler
import org.partiql.parser.PartiQLParser
import org.partiql.plan.Plan
import org.partiql.planner.PartiQLPlanner
import org.partiql.spi.catalog.Catalog
import org.partiql.spi.catalog.Name
import org.partiql.spi.catalog.Session
import org.partiql.spi.catalog.Table
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.DatumReader
import org.partiql.types.StaticType
import org.partiql.types.fromStaticType
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * @property value is a serialized Ion value.
 */
class Global(
    val name: String,
    val value: Datum,
    val type: PType = PType.dynamic(),
) {
    constructor(
        name: String,
        value: String,
        type: StaticType = StaticType.ANY,
    ) : this(name, DatumReader.ion(value.byteInputStream()).next()!!, fromStaticType(type))
}

public class SuccessTestCase(
    val name: String,
    val input: String,
    val expected: Datum,
    val mode: Mode = Mode.PERMISSIVE(),
    val globals: List<Global> = emptyList(),
    val jvmEquality: Boolean = false,
    val identity: String? = null,
    val inlineWith: Boolean = true,
) : PTestCase {

    constructor(
        input: String,
        expected: Datum,
        mode: Mode = Mode.PERMISSIVE(),
        globals: List<Global> = emptyList(),
        jvmEquality: Boolean = false,
        identity: String? = null,
    ) : this("no_name", input, expected, mode, globals, jvmEquality, identity)

    /**
     * This test case, with the WITH list elements inlined or not; see [planners].
     */
    fun inlineWith(inline: Boolean): SuccessTestCase =
        SuccessTestCase(name, input, expected, mode, globals, jvmEquality, identity, inline)

    private val compiler = PartiQLCompiler.standard()
    private val parser = PartiQLParser.standard()
    private val planner = planners(inlineWith).first
    private val refPlanner = planners(inlineWith).second
    private val vm = PartiQLVM.standard()

    override fun run() {
        val parseResult = parser.parse(input)
        assertEquals(1, parseResult.statements.size)
        val statement = parseResult.statements[0]
        val catalog = Catalog.builder()
            .name("memory")
            .apply {
                globals.forEach {
                    val table = Table.standard(
                        name = Name.of(it.name),
                        schema = it.type,
                        datum = it.value
                    )
                    define(table)
                }
            }
            .build()
        val session = session(catalog)
        // Old path
        val plan = planner.plan(statement, session).plan
        val result = DatumMaterialize.materialize(compiler.prepare(plan, mode).execute())
        val comparison = when (jvmEquality) {
            true -> expected == result
            false -> Datum.comparator(true, true).compare(expected, result) == 0
        }
        assert(comparison) {
            comparisonString(expected, result, plan)
        }
        // New VM path — execute through the thread-safe path and assert same result
        val refResult = refPlanner.plan(statement, session)
        val execPlan = compiler.compile(refResult.plan, mode)
        val catalogs = buildExecutionCatalogs(refResult.symbols, session)
        val vmResult = DatumMaterialize.materialize(vm.execute(execPlan, catalogs))
        val vmComparison = when (jvmEquality) {
            true -> expected == vmResult
            false -> Datum.comparator(true, true).compare(expected, vmResult) == 0
        }
        assert(vmComparison) {
            buildString {
                appendLine("[VM PATH]")
                appendLine(comparisonString(expected, vmResult, refResult.plan))
            }
        }
    }

    private fun comparisonString(expected: Datum, actual: Datum, plan: Plan): String {
        return buildString {
            // TODO pretty-print V1 plans!
            appendLine(plan)
            // TODO: Add DatumWriter
            appendLine("Expected : $expected")
            appendLine("Actual   : $actual")
        }
    }

    override fun toString(): String {
        return "$name ($mode${if (inlineWith) "" else ", not inlined"}): $input"
    }

    private fun session(catalog: Catalog): Session {
        val builder = Session.builder()
            .catalog("memory")
            .catalogs(catalog)
        if (identity != null) {
            builder.identity(identity)
        }
        return builder.build()
    }
}

public class FailureTestCase(
    val name: String,
    val input: String,
    val mode: Mode = Mode.STRICT(), // default to run in STRICT mode
    val globals: List<Global> = emptyList(),
    val expectedCode: Int? = null, // when set, the thrown error must be a PRuntimeException with this PError code
    val inlineWith: Boolean = true,
) : PTestCase {

    constructor(
        input: String,
        mode: Mode = Mode.STRICT(),
        globals: List<Global> = emptyList()
    ) : this("no_name", input, mode, globals)

    /**
     * This test case, with the WITH list elements inlined or not; see [planners].
     */
    fun inlineWith(inline: Boolean): FailureTestCase = FailureTestCase(name, input, mode, globals, expectedCode, inline)

    private val compiler = PartiQLCompiler.standard()
    private val parser = PartiQLParser.standard()
    private val planner = planners(inlineWith).first
    private val refPlanner = planners(inlineWith).second
    private val vm = PartiQLVM.standard()

    override fun run() {
        val parseResult = parser.parse(input)
        assertEquals(1, parseResult.statements.size)
        val statement = parseResult.statements[0]
        val catalog = Catalog.builder()
            .name("memory")
            .apply {
                globals.forEach {
                    val table = Table.standard(
                        name = Name.of(it.name),
                        schema = it.type,
                        datum = it.value
                    )
                    define(table)
                }
            }
            .build()
        val session = Session.builder()
            .catalog("memory")
            .catalogs(catalog)
            .build()
        // Old path
        var thrown: Throwable? = null
        val plan = planner.plan(statement, session).plan
        val actual: Datum = try {
            DatumMaterialize.materialize(compiler.prepare(plan, mode).execute())
        } catch (t: Throwable) {
            thrown = t
            Datum.nullValue()
        }
        if (thrown == null) {
            val message = buildString {
                appendLine("Expected error to be thrown but none was thrown.")
                appendLine("Actual Result: $actual")
            }
            error(message)
        }
        assertCode(thrown, "OLD PATH")
        // New VM path — also expect failure
        var vmThrown: Throwable? = null
        try {
            val refResult = refPlanner.plan(statement, session)
            val execPlan = compiler.compile(refResult.plan, mode)
            val catalogs = buildExecutionCatalogs(refResult.symbols, session)
            DatumMaterialize.materialize(vm.execute(execPlan, catalogs))
        } catch (t: Throwable) {
            vmThrown = t
        }
        if (vmThrown == null) {
            error("[VM PATH] Expected error to be thrown but none was thrown for: $input")
        }
        assertCode(vmThrown, "VM PATH")
    }

    override fun toString(): String {
        return "$name ($mode${if (inlineWith) "" else ", not inlined"}): $input"
    }

    private fun assertCode(thrown: Throwable, path: String) {
        val code = expectedCode ?: return
        assertTrue(thrown is PRuntimeException && thrown.error.code() == code, "[$path] Expected PError code $code but got: $thrown")
    }
}

/**
 * The planner and the planner of integer-referenced plans (see `useRefs`), with the WITH list elements inlined (the
 * default) or not, in which case the evaluator evaluates the RelWith.
 */
@Suppress("DEPRECATION") // forceInlineWithClause
private fun planners(inlineWith: Boolean): Pair<PartiQLPlanner, PartiQLPlanner> = Pair(
    PartiQLPlanner.builder().forceInlineWithClause(inlineWith).build(),
    PartiQLPlanner.builder().forceInlineWithClause(inlineWith).useRefs().build(),
)
