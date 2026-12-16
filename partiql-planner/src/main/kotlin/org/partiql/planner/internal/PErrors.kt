package org.partiql.planner.internal

import org.partiql.spi.SourceLocation
import org.partiql.spi.catalog.Identifier
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.errors.Severity
import org.partiql.spi.function.FnOverload
import org.partiql.spi.types.PType

internal object PErrors {

    /**
     * @param location see [PError.location]
     * @return an error representing [PError.ALWAYS_MISSING]
     */
    internal fun alwaysMissing(
        location: SourceLocation?
    ): PError {
        return PError(
            PError.ALWAYS_MISSING,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            null
        )
    }

    /**
     * @param location see [PError.location]
     * @param inputType  see [PError.UNDEFINED_CAST]
     * @param targetType  see [PError.UNDEFINED_CAST]
     * @return an error representing [PError.UNDEFINED_CAST]
     */
    internal fun castUndefined(
        location: SourceLocation?,
        inputType: PType?,
        targetType: PType?
    ): PError {
        return PError(
            PError.UNDEFINED_CAST,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf(
                "INPUT_TYPE" to inputType,
                "TARGET_TYPE" to targetType
            )
        )
    }

    /**
     * @param reason see [PError.INVALID_JSON_PATH]
     * @return an error representing [PError.INVALID_JSON_PATH], with no offset
     */
    internal fun invalidJsonPath(reason: String): PError {
        return PError(PError.INVALID_JSON_PATH, Severity.ERROR(), PErrorKind.SEMANTIC(), null, mapOf("REASON" to reason))
    }

    /**
     * @param location see [PError.location]
     * @param fnId see [PError.FUNCTION_NOT_FOUND]
     * @param argTypes see [PError.FUNCTION_NOT_FOUND]
     * @return an error representing [PError.FUNCTION_NOT_FOUND]
     */
    internal fun functionNotFound(
        location: SourceLocation?,
        fnId: Identifier?,
        argTypes: List<PType?>?
    ): PError {
        return PError(
            PError.FUNCTION_NOT_FOUND,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf(
                "FN_ID" to fnId,
                "ARG_TYPES" to argTypes
            )
        )
    }

    /**
     * @param location see [PError.location]
     * @param fnId see [PError.FUNCTION_TYPE_MISMATCH]
     * @param argTypes see [PError.FUNCTION_TYPE_MISMATCH]
     * @return an error representing [PError.FUNCTION_TYPE_MISMATCH]
     */
    internal fun functionTypeMismatch(
        location: SourceLocation?,
        fnId: Identifier?,
        argTypes: List<PType?>?,
        candidates: List<FnOverload?>?
    ): PError {
        return PError(
            PError.FUNCTION_TYPE_MISMATCH,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf(
                "FN_ID" to fnId,
                "ARG_TYPES" to argTypes,
                "CANDIDATES" to candidates
            )
        )
    }

    /**
     * @param location see [PError.location]
     * @param fnId see [PError.FUNCTION_AMBIGUOUS]
     * @param candidates see [PError.FUNCTION_AMBIGUOUS]
     * @return an error representing [PError.FUNCTION_AMBIGUOUS]
     */
    internal fun functionAmbiguous(
        location: SourceLocation?,
        fnId: Identifier?,
        candidates: List<String>?,
    ): PError {
        return PError(
            PError.FUNCTION_AMBIGUOUS,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf(
                "FN_ID" to fnId,
                "CANDIDATES" to candidates,
            ),
        )
    }

    /**
     * @param location see [PError.location]
     * @return an error representing [PError.PATH_INDEX_NEVER_SUCCEEDS]
     */
    internal fun pathIndexNeverSucceeds(
        location: SourceLocation?
    ): PError {
        return PError(
            PError.PATH_INDEX_NEVER_SUCCEEDS,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            null
        )
    }

    /**
     * @param location see [PError.location]
     * @return an error representing [PError.PATH_KEY_NEVER_SUCCEEDS]
     */
    internal fun pathKeyNeverSucceeds(
        location: SourceLocation?
    ): PError {
        return PError(
            PError.PATH_KEY_NEVER_SUCCEEDS,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            null
        )
    }

    internal fun mapKeyTypeMismatch(
        location: SourceLocation?,
        keyType: PType,
        mapKeyType: PType
    ): PError {
        return PError(
            PError.MAP_KEY_TYPE_MISMATCH,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf(
                "KEY_TYPE" to keyType,
                "MAP_KEY_TYPE" to mapKeyType
            )
        )
    }

    /**
     * @param location see [PError.location]
     * @return an error representing [PError.PATH_SYMBOL_NEVER_SUCCEEDS]
     */
    internal fun pathSymbolNeverSucceeds(
        location: SourceLocation?
    ): PError {
        return PError(
            PError.PATH_SYMBOL_NEVER_SUCCEEDS,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            null
        )
    }

    /**
     * @param location see [PError.location]
     * @param actualType see [PError.TYPE_UNEXPECTED]
     * @param expectedTypes see [PError.TYPE_UNEXPECTED]
     * @return an error representing [PError.TYPE_UNEXPECTED]
     */
    internal fun typeUnexpected(
        location: SourceLocation?,
        actualType: PType?,
        expectedTypes: List<PType?>?,
        severity: Severity = Severity.WARNING(),
    ): PError {
        return PError(
            PError.TYPE_UNEXPECTED,
            severity,
            PErrorKind.SEMANTIC(),
            location,
            mapOf("ACTUAL_TYPE" to actualType, "EXPECTED_TYPES" to expectedTypes)
        )
    }

    /**
     * @param location see [PError.location]
     * @param id see [PError.VAR_REF_NOT_FOUND]
     * @param locals see [PError.VAR_REF_NOT_FOUND]
     * @return an error representing [PError.VAR_REF_NOT_FOUND]
     */
    internal fun varRefNotFound(
        location: SourceLocation?,
        id: Identifier?,
        locals: List<String?>?
    ): PError {
        return PError(
            PError.VAR_REF_NOT_FOUND,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("ID" to id, "LOCALS" to locals)
        )
    }

    internal fun varRefAmbiguous(
        location: SourceLocation?,
        id: Identifier?,
    ): PError {
        return PError(
            PError.VAR_REF_AMBIGUOUS,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("ID" to id)
        )
    }

    /**
     * @param location see [PError.location]
     * @param id see [PError.VAR_REF_AMBIGUOUS]
     * @param candidates see [PError.VAR_REF_AMBIGUOUS]
     * @return an error representing [PError.VAR_REF_AMBIGUOUS]
     */
    internal fun varRefAmbiguous(
        location: SourceLocation?,
        id: org.partiql.ast.Identifier?,
        candidates: List<String?>?
    ): PError {
        return PError(
            PError.VAR_REF_AMBIGUOUS,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("ID" to id, "CANDIDATES" to candidates)
        )
    }

    /**
     * @param path see [PError.INVALID_EXCLUDE_PATH]
     * @return an error representing [PError.INVALID_EXCLUDE_PATH]
     */
    internal fun invalidExcludePath(
        path: String
    ): PError {
        return PError(
            PError.INVALID_EXCLUDE_PATH,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            null,
            mapOf("PATH" to path)
        )
    }

    internal fun internalErrorException(cause: Throwable): PRuntimeException {
        return PRuntimeException(internalError(cause))
    }

    internal fun featureNotSupported(feature: String, location: SourceLocation? = null): PError {
        return PError(
            PError.FEATURE_NOT_SUPPORTED,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("FEATURE_NAME" to feature),
        )
    }

    internal fun experimental(feature: String, location: SourceLocation? = null): PError {
        return PError(
            PError.EXPERIMENTAL,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("FEATURE" to feature),
        )
    }

    internal fun degreeViolationScalarSubquery(actual: Int, location: SourceLocation? = null): PError {
        return PError(
            PError.DEGREE_VIOLATION_SCALAR_SUBQUERY,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("ACTUAL" to actual),
        )
    }

    internal fun internalError(cause: Throwable): PError = PError(
        PError.INTERNAL_ERROR,
        Severity.ERROR(),
        PErrorKind.SEMANTIC(),
        null,
        mapOf("CAUSE" to cause),
    )

    internal fun setOpSchemaIncompatible(
        message: String,
        location: SourceLocation? = null
    ): PError {
        return PError(
            PError.SET_OP_SCHEMA_INCOMPATIBLE,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("MESSAGE" to message)
        )
    }

    /**
     * @param fnName the name of the window function (e.g. `RANK`).
     * @param reason a description of the violated rule, completing "Window function [fnName] ..." (e.g.
     * `RelConverter.REASON_WINDOW_ORDER_REQUIRED`).
     * @param severity the severity; a missing window ORDER BY is reported as a warning for backward compatibility.
     * @see PError.INVALID_WINDOW_FUNCTION
     */
    internal fun invalidWindowFunction(
        fnName: String,
        reason: String,
        severity: Severity,
        location: SourceLocation? = null,
    ): PError {
        return PError(
            PError.INVALID_WINDOW_FUNCTION,
            severity,
            PErrorKind.SEMANTIC(),
            location,
            mapOf("FN_NAME" to fnName, "REASON" to reason),
        )
    }

    /**
     * Reports a WINDOW clause definition that no window function uses, and that violates a syntax rule of SQL:2023
     * Subclause 7.15, "<window clause>". A violation by a window definition that a window function uses is reported for
     * that function with [invalidWindowFunction].
     * @param windowName the name of the window (e.g. `w`).
     * @param reason a description of the violated rule, completing "Window [windowName] ...".
     * @see PError.INVALID_WINDOW_FUNCTION
     */
    internal fun invalidWindowDefinition(
        windowName: String,
        reason: String,
        severity: Severity,
        location: SourceLocation? = null,
    ): PError {
        return PError(
            PError.INVALID_WINDOW_FUNCTION,
            severity,
            PErrorKind.SEMANTIC(),
            location,
            mapOf("WINDOW_NAME" to windowName, "REASON" to reason),
        )
    }

    internal fun invalidRecursiveQuery(
        name: String,
        message: String,
        location: SourceLocation? = null
    ): PError {
        return PError(
            PError.INVALID_RECURSIVE_QUERY,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("NAME" to name, "MESSAGE" to message)
        )
    }

    internal fun notImplemented(
        feature: String,
        location: SourceLocation? = null
    ): PError {
        return PError(
            PError.NOT_IMPLEMENTED,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            location,
            mapOf("FEATURE" to feature)
        )
    }
}
