package org.partiql.spi.function.builtins.internal

import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.errors.Severity
import org.partiql.spi.types.PType

internal object PErrors {
    /**
     * @see PError.INVALID_JSON_TEXT
     */
    fun invalidJsonTextException(reason: String, offset: Long?): PRuntimeException {
        val properties = mutableMapOf<String, Any>("REASON" to reason)
        if (offset != null && offset >= 0) properties["OFFSET"] = offset
        return PRuntimeException(PError(PError.INVALID_JSON_TEXT, Severity.ERROR(), PErrorKind.EXECUTION(), null, properties))
    }

    /**
     * @see PError.INVALID_JSON_PATH
     */
    fun invalidJsonPathException(reason: String, offset: Long?): PRuntimeException {
        val properties = mutableMapOf<String, Any>("REASON" to reason)
        if (offset != null && offset >= 0) properties["OFFSET"] = offset
        return PRuntimeException(PError(PError.INVALID_JSON_PATH, Severity.ERROR(), PErrorKind.SEMANTIC(), null, properties))
    }

    /**
     * @see PError.JSON_LIMIT_EXCEEDED
     */
    fun jsonLimitExceededException(limit: String, max: Long?): PRuntimeException {
        val properties = mutableMapOf<String, Any>("LIMIT" to limit)
        if (max != null) properties["MAX"] = max
        return PRuntimeException(PError(PError.JSON_LIMIT_EXCEEDED, Severity.ERROR(), PErrorKind.EXECUTION(), null, properties))
    }

    /**
     * @see PError.JSON_DUPLICATE_KEY
     */
    fun jsonDuplicateKeyException(offset: Long?): PRuntimeException {
        val properties = mutableMapOf<String, Any>()
        if (offset != null && offset >= 0) properties["OFFSET"] = offset
        return PRuntimeException(PError(PError.JSON_DUPLICATE_KEY, Severity.ERROR(), PErrorKind.EXECUTION(), null, properties))
    }

    /**
     * @see PError.FEATURE_NOT_SUPPORTED
     */
    fun featureNotSupportedException(featureName: String): PRuntimeException {
        return PRuntimeException(PError(PError.FEATURE_NOT_SUPPORTED, Severity.ERROR(), PErrorKind.EXECUTION(), null, mapOf("FEATURE_NAME" to featureName)))
    }

    /**
     * @see PError.INTERRUPTED
     */
    fun interruptedException(): PRuntimeException {
        return PRuntimeException(PError(PError.INTERRUPTED, Severity.ERROR(), PErrorKind.EXECUTION(), null, emptyMap()))
    }

    fun internalErrorException(cause: Throwable): PRuntimeException {
        return PRuntimeException(internalError(cause))
    }

    fun divisionByZeroException(dividend: Any, dividendType: PType): PRuntimeException {
        return PRuntimeException(
            PError(
                PError.DIVISION_BY_ZERO,
                Severity.ERROR(),
                PErrorKind.EXECUTION(),
                null,
                mapOf(
                    "DIVIDEND" to dividend.toString(),
                    "DIVIDEND_TYPE" to dividendType
                )
            )
        )
    }

    /**
     * @see PError.UNDEFINED_CAST
     */
    fun castUndefinedException(input: PType, target: PType): PRuntimeException = PRuntimeException(
        PError(PError.UNDEFINED_CAST, Severity.ERROR(), PErrorKind.EXECUTION(), null, mapOf("INPUT_TYPE" to input, "TARGET_TYPE" to target))
    )

    /**
     * @see PError.INVALID_CHAR_VALUE_FOR_CAST
     */
    fun invalidCharValueForCastException(value: String): PRuntimeException = PRuntimeException(
        PError(PError.INVALID_CHAR_VALUE_FOR_CAST, Severity.ERROR(), PErrorKind.EXECUTION(), null, mapOf("VALUE" to value))
    )

    fun numericValueOutOfRangeException(value: String, type: PType): PRuntimeException {
        return PRuntimeException(
            PError(
                PError.NUMERIC_VALUE_OUT_OF_RANGE,
                Severity.ERROR(),
                PErrorKind.EXECUTION(),
                null,
                mapOf(
                    "VALUE" to value,
                    "TYPE" to type
                )
            )
        )
    }

    fun unexpectedTypeException(actual: PType, expected: List<PType>): PRuntimeException {
        return PRuntimeException(unexpectedType(actual, expected))
    }

    fun cardinalityViolationException(actual: Int, expected: Int): PRuntimeException {
        return PRuntimeException(
            PError(
                PError.CARDINALITY_VIOLATION,
                Severity.ERROR(),
                PErrorKind.EXECUTION(),
                null,
                mapOf(
                    "ACTUAL" to actual,
                    "EXPECTED" to expected
                )
            )
        )
    }

    private fun internalError(cause: Throwable): PError {
        return PError(
            PError.INTERNAL_ERROR,
            Severity.ERROR(),
            PErrorKind.EXECUTION(),
            null,
            mapOf(
                "CAUSE" to cause
            )
        )
    }

    fun mapKeyNotFoundException(key: Any, mapType: PType): PRuntimeException {
        return PRuntimeException(
            PError(
                PError.MAP_KEY_NOT_FOUND,
                Severity.ERROR(),
                PErrorKind.EXECUTION(),
                null,
                mapOf(
                    "KEY" to key,
                    "MAP_TYPE" to mapType
                )
            )
        )
    }

    fun mapKeyTypeMismatchException(keyType: PType, mapKeyType: PType): PRuntimeException {
        return PRuntimeException(
            PError(
                PError.MAP_KEY_TYPE_MISMATCH,
                Severity.ERROR(),
                PErrorKind.EXECUTION(),
                null,
                mapOf(
                    "KEY_TYPE" to keyType,
                    "MAP_KEY_TYPE" to mapKeyType
                )
            )
        )
    }

    private fun unexpectedType(actual: PType, expected: List<PType>): PError {
        return PError(
            PError.TYPE_UNEXPECTED,
            Severity.ERROR(),
            PErrorKind.EXECUTION(),
            null,
            mapOf(
                "ACTUAL_TYPE" to actual.toString(),
                "EXPECTED_TYPES" to expected
            )
        )
    }
}
