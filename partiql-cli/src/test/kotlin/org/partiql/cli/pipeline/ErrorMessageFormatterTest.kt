/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package org.partiql.cli.pipeline

import org.junit.jupiter.api.Test
import org.partiql.spi.catalog.Identifier
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.Severity
import org.partiql.spi.types.PType
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ErrorMessageFormatterTest {

    @Test
    fun `formats ambiguous function candidates`() {
        val error = PError(
            PError.FUNCTION_AMBIGUOUS,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            null,
            mapOf(
                "FN_ID" to Identifier.regular("demo", "echo"),
                "CANDIDATES" to listOf(
                    "scalar demo.echo",
                    "aggregate demo.echo",
                ),
            ),
        )

        val message = ErrorMessageFormatter.message(error)

        assertContains(message, "Ambiguous function")
        assertContains(message, "scalar demo.echo")
        assertContains(message, "aggregate demo.echo")
    }

    @Test
    fun `formats ambiguous function without candidates`() {
        listOf(
            mapOf<String, Any>("FN_ID" to Identifier.regular("demo", "echo")),
            mapOf<String, Any>(
                "FN_ID" to Identifier.regular("demo", "echo"),
                "CANDIDATES" to emptyList<String>(),
            ),
        ).forEach { properties ->
            val error = PError(
                PError.FUNCTION_AMBIGUOUS,
                Severity.ERROR(),
                PErrorKind.SEMANTIC(),
                null,
                properties,
            )

            assertEquals(
                "e: [semantic] Ambiguous function demo.echo.",
                ErrorMessageFormatter.message(error),
            )
        }
    }

    @Test
    fun `formats invalid window function warning`() {
        val error = PError(
            PError.INVALID_WINDOW_FUNCTION,
            Severity.WARNING(),
            PErrorKind.SEMANTIC(),
            null,
            mapOf("FN_NAME" to "PERCENT_RANK", "REASON" to "requires an ORDER BY clause in its OVER specification. Without one, its result is the same for every row or depends on the order in which rows are read. Add an ORDER BY to the window"),
        )

        assertEquals(
            "w: [semantic] Window function PERCENT_RANK requires an ORDER BY clause in its OVER specification. Without one, its result is the same for every row or depends on the order in which rows are read. Add an ORDER BY to the window.",
            ErrorMessageFormatter.message(error),
        )
    }

    @Test
    fun `formats invalid window function without reason or name`() {
        listOf(
            mapOf("FN_NAME" to "RANK") to "w: [semantic] Window function RANK is invalid.",
            emptyMap<String, Any>() to "w: [semantic] Window function is invalid.",
        ).forEach { (properties, expected) ->
            val error = PError(
                PError.INVALID_WINDOW_FUNCTION,
                Severity.WARNING(),
                PErrorKind.SEMANTIC(),
                null,
                properties,
            )
            assertEquals(expected, ErrorMessageFormatter.message(error))
        }
    }

    @Test
    fun `formats invalid JSON text`() {
        listOf(
            mapOf("REASON" to "there is more text after the value", "OFFSET" to 2L) to "e: [runtime] Invalid JSON text at offset 2: there is more text after the value.",
            mapOf("REASON" to "unexpected end of input") to "e: [runtime] Invalid JSON text: unexpected end of input.",
            emptyMap<String, Any>() to "e: [runtime] Invalid JSON text.",
        ).forEach { (properties, expected) ->
            val error = PError(PError.INVALID_JSON_TEXT, Severity.ERROR(), PErrorKind.EXECUTION(), null, properties)
            assertEquals(expected, ErrorMessageFormatter.message(error))
        }
    }

    @Test
    fun `formats an exceeded JSON limit`() {
        listOf(
            mapOf("LIMIT" to "nesting depth", "MAX" to 255L) to "e: [runtime] JSON text exceeds the nesting depth limit of 255.",
            mapOf("LIMIT" to "number length") to "e: [runtime] JSON text exceeds the number length limit.",
            mapOf("LIMIT" to "path sequence length", "MAX" to 10L) to "e: [runtime] The SQL/JSON path exceeds the sequence length limit of 10.",
        ).forEach { (properties, expected) ->
            val error = PError(PError.JSON_LIMIT_EXCEEDED, Severity.ERROR(), PErrorKind.EXECUTION(), null, properties)
            assertEquals(expected, ErrorMessageFormatter.message(error))
        }
    }

    @Test
    fun `formats an invalid SQL JSON path`() {
        listOf(
            mapOf("REASON" to "Unexpected ']'", "OFFSET" to 7L) to "e: [semantic] Invalid SQL/JSON path at character 8 of the path: Unexpected ']'.",
            emptyMap<String, Any>() to "e: [semantic] Invalid SQL/JSON path.",
        ).forEach { (properties, expected) ->
            val error = PError(PError.INVALID_JSON_PATH, Severity.ERROR(), PErrorKind.SEMANTIC(), null, properties)
            assertEquals(expected, ErrorMessageFormatter.message(error))
        }
    }

    @Test
    fun `formats a repeated JSON key`() {
        listOf(
            mapOf("OFFSET" to 9L) to "e: [runtime] JSON text repeats a key at offset 9, which WITH UNIQUE KEYS does not allow.",
            emptyMap<String, Any>() to "e: [runtime] JSON text repeats a key, which WITH UNIQUE KEYS does not allow.",
        ).forEach { (properties, expected) ->
            val error = PError(PError.JSON_DUPLICATE_KEY, Severity.ERROR(), PErrorKind.EXECUTION(), null, properties)
            assertEquals(expected, ErrorMessageFormatter.message(error))
        }
    }

    @Test
    fun `formats an invalid recursive query`() {
        listOf(
            mapOf("NAME" to "cnt", "MESSAGE" to "a column list is required for each element of a WITH RECURSIVE clause") to
                "e: [semantic] Invalid recursive query cnt: a column list is required for each element of a WITH RECURSIVE clause.",
            mapOf("MESSAGE" to "LIMIT is not allowed") to "e: [semantic] Invalid recursive query: LIMIT is not allowed.",
            emptyMap<String, Any>() to "e: [semantic] Invalid recursive query.",
        ).forEach { (properties, expected) ->
            val error = PError(PError.INVALID_RECURSIVE_QUERY, Severity.ERROR(), PErrorKind.SEMANTIC(), null, properties)
            assertEquals(expected, ErrorMessageFormatter.message(error))
        }
    }

    @Test
    fun `lists expected string types without their default length`() {
        val error = PError(
            PError.TYPE_UNEXPECTED,
            Severity.ERROR(),
            PErrorKind.SEMANTIC(),
            null,
            mapOf(
                "EXPECTED_TYPES" to listOf(PType.character(), PType.varchar(), PType.clob(), PType.string(), PType.numeric(38, 0)),
                "ACTUAL_TYPE" to PType.integer(),
            ),
        )

        assertEquals(
            "e: [semantic] Type mismatch. Expected types: [CHAR, VARCHAR, CLOB, STRING, NUMERIC(38, 0)]. Received: INTEGER.",
            ErrorMessageFormatter.message(error),
        )
    }
}
