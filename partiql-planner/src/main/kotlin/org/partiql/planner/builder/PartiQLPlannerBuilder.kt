package org.partiql.planner.builder

import org.partiql.planner.PartiQLPlanner
import org.partiql.planner.PartiQLPlannerPass
import org.partiql.planner.internal.PlannerFlag
import org.partiql.planner.internal.SqlPlanner

/**
 * PartiQLPlannerBuilder is used to programmatically construct a [PartiQLPlanner] implementation.
 *
 * Usage:
 * ```
 * PartiQLPlanner.builder()
 *               .signal()
 *               .addPass(myPass)
 *               .build()
 * ```
 */
public class PartiQLPlannerBuilder {

    private val flags: MutableSet<PlannerFlag> = mutableSetOf(PlannerFlag.FORCE_INLINE_WITH_CLAUSE)
    private val passes: MutableList<PartiQLPlannerPass> = mutableListOf()

    /**
     * Build the builder, return an implementation of a [PartiQLPlanner].
     */
    public fun build(): PartiQLPlanner {
        return SqlPlanner(passes, flags)
    }

    /**
     * Java style method for adding a planner pass to this planner builder.
     *
     * @param pass
     * @return
     */
    public fun addPass(pass: PartiQLPlannerPass): PartiQLPlannerBuilder {
        this.passes.add(pass)
        return this
    }

    /**
     * Kotlin style method for adding a list of planner passes to this planner builder.
     *
     * @param passes
     * @return
     */
    public fun addPasses(vararg passes: PartiQLPlannerPass): PartiQLPlannerBuilder {
        this.passes.addAll(passes)
        return this
    }

    /**
     * Java style method for setting the planner to signal mode.
     */
    public fun signal(signal: Boolean = true): PartiQLPlannerBuilder {
        if (signal) {
            flags.add(PlannerFlag.SIGNAL_MODE)
        } else {
            flags.remove(PlannerFlag.SIGNAL_MODE)
        }
        return this
    }

    /**
     * **NOTE** This is experimental and subject to change without prior notice!
     *
     * Experimental planner mode to control whether WITH variable references are replaced with their definitions.
     * Without inlining, the plan keeps the WITH list elements in a `RelWith`, which the evaluator evaluates: each
     * element is evaluated once, when it is first referenced, rather than once per reference.
     *
     * Inlining applies at typing time. It may fail for an element that is lateral or references an enclosing query
     * (https://github.com/partiql/partiql-lang-kotlin/issues/2058), and an element referenced N times is evaluated
     * N times.
     *
     * @param replaceWith denotes whether to replace WITH variable references with their definitions.
     * @return
     * @deprecated This option will be removed. The default will change to keeping the WITH list elements in a
     * `RelWith`, as `forceInlineWithClause(false)` does, and then the option will be removed
     * (https://github.com/partiql/partiql-lang-kotlin/issues/2063).
     */
    @Deprecated(
        message = "This option will be removed. The default will change to keeping the WITH list elements in a " +
            "RelWith, as forceInlineWithClause(false) does, and then the option will be removed " +
            "(https://github.com/partiql/partiql-lang-kotlin/issues/2063)."
    )
    public fun forceInlineWithClause(replaceWith: Boolean = true): PartiQLPlannerBuilder {
        if (replaceWith) {
            flags.add(PlannerFlag.FORCE_INLINE_WITH_CLAUSE)
        } else {
            flags.remove(PlannerFlag.FORCE_INLINE_WITH_CLAUSE)
        }
        return this
    }

    /**
     * Enable integer-referenced plan nodes for thread-safe, cacheable plans.
     *
     * When enabled, the planner emits reference-based nodes (RexTableRef, RexCallRef, RexDispatchRef)
     * instead of embedding live objects. These plans are executable via [org.partiql.eval.PartiQLVM].
     */
    public fun useRefs(enable: Boolean = true): PartiQLPlannerBuilder {
        if (enable) {
            flags.add(PlannerFlag.USE_REFS)
        } else {
            flags.remove(PlannerFlag.USE_REFS)
        }
        return this
    }
}
