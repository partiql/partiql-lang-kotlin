package org.partiql.eval.internal.helpers

import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind

/**
 * How `FROM`, `UNPIVOT` and path steps treat a value of type `JSON`, from the JSON type RFC (partiql/partiql-lang#107).
 */
@Suppress("DEPRECATION")
internal object JsonValues {

    /**
     * Whether [value] is an SQL/JSON array, which `FROM` iterates: one row per element, each a value of type `JSON`,
     * with `AT` counting from 0 (RFC "`FROM`: iterating an SQL/JSON array"). Any other value of type `JSON` (an
     * object, a scalar, SQL/JSON null) follows PartiQL's rule for a value that is not a collection, as the RFC says.
     *
     * The planner rewrites a `[*]` path step into a scan too. It rejects one on a root typed JSON at compile time, and
     * wraps a root whose type is only known at runtime in the hidden `path_wildcard_check`, so a `[*]` on a value of
     * type JSON never reaches this check.
     */
    fun isArray(value: Datum): Boolean =
        value.type.code() == PType.JSON && !value.isNull && !value.isMissing && value.jsonKind == JsonKind.ARRAY

    /**
     * A path step (`.key`, `['key']`, `[n]`) on a value of type `JSON` is SQL:2023's simplified accessor (§6.36,
     * the RFC's "Reading JSON with path steps"), which isn't implemented yet, so it raises `FEATURE_NOT_SUPPORTED` in
     * both modes rather than a result the RFC doesn't give. That holds for an SQL `NULL` of type `JSON` too, as the
     * planner rejects a root typed `JSON` whatever its value. Until then, `JSON_QUERY`, `JSON_VALUE` and
     * `JSON_EXISTS` read a member; `j.items` will mean `JSON_QUERY(j, 'lax $.items' WITH CONDITIONAL ARRAY WRAPPER
     * NULL ON EMPTY NULL ON ERROR)`.
     */
    fun rejectPathStep(input: Datum) {
        if (input.type.code() == PType.JSON) throw PErrors.featureNotSupportedException(PATH_STEP)
    }

    /**
     * `UNPIVOT` of a value of type `JSON`, including an SQL `NULL` of type `JSON`: the RFC doesn't specify it, so it
     * raises `FEATURE_NOT_SUPPORTED`, as the planner does for an input typed `JSON`. A `.*` path step is rewritten
     * into an `UNPIVOT`, but its root is checked first, so it reports [PATH_STEP] instead.
     */
    fun rejectUnpivot(input: Datum) {
        if (input.type.code() == PType.JSON) throw PErrors.featureNotSupportedException(UNPIVOT)
    }

    // The planner's PlanTyper.JSON_PATH_STEP and JSON_UNPIVOT, and spi's FnPathWildcardCheck, report the
    // same names; the modules can't share an internal constant, so a test checks that they match.
    internal const val PATH_STEP = "a path step on a value of type JSON (the simplified accessor)"
    internal const val UNPIVOT = "UNPIVOT of a value of type JSON"
}
