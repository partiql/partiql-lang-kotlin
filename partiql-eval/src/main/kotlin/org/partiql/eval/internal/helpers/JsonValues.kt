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
     */
    fun isArray(value: Datum): Boolean =
        value.type.code() == PType.JSON && !value.isNull && !value.isMissing && value.jsonKind == JsonKind.ARRAY

    /**
     * A path step (`.key`, `['key']`, `[n]`) on a value of type `JSON` is SQL:2023's simplified accessor (§6.36,
     * the RFC's "Reading JSON with path steps"), which isn't implemented yet, so it raises `FEATURE_NOT_SUPPORTED` in
     * both modes rather than a result the RFC doesn't give. `JSON_QUERY`, `JSON_VALUE` and `JSON_EXISTS` read a
     * member: `JSON_QUERY(j, 'lax $.items')` is what `j.items` will mean.
     */
    fun rejectPathStep(input: Datum) {
        if (input.type.code() == PType.JSON) {
            throw PErrors.featureNotSupportedException("a path step on a value of type JSON (the simplified accessor)")
        }
    }

    /** `UNPIVOT` of a value of type `JSON`: the RFC doesn't specify it, so it raises `FEATURE_NOT_SUPPORTED`. */
    fun rejectUnpivot(input: Datum) {
        if (input.type.code() == PType.JSON) {
            throw PErrors.featureNotSupportedException("UNPIVOT of a value of type JSON")
        }
    }
}
