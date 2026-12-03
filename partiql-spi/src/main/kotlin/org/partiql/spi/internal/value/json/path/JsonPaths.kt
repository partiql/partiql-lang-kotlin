package org.partiql.spi.internal.value.json.path

import org.partiql.spi.errors.PError
import org.partiql.spi.function.builtins.internal.PErrors

/**
 * Compiles the path string of `JSON_VALUE`, `JSON_QUERY` or `JSON_EXISTS` with the names its `PASSING` clause binds,
 * checking SQL:2023 Subclause 9.46 Syntax Rules 3 and 4. The planner runs it when the query is compiled, through the
 * hidden `json_path_check` function, and each operator's function runs it again on its first row.
 */
internal object JsonPaths {

    /**
     * Reads [path] and checks that [names], the `PASSING` names as written, bind every named variable it uses.
     *
     * - A path that isn't a `<JSON path expression>` (Syntax Rule 3) raises [PError.INVALID_JSON_PATH] with the reason
     *   and the offset.
     * - A named variable that no `PASSING` argument binds (Syntax Rule 4) raises [PError.INVALID_JSON_PATH].
     * - A `PASSING` name is matched exactly as written: `AS foo` binds `$foo`, and `AS FOO` and `AS "FOO"` bind `$FOO`.
     *   SQL:2023 says a named variable "shall be equivalent to" the `<identifier>` without saying how a path name,
     *   which is case sensitive (NOTE 485), compares with an SQL identifier; the JSON type RFC says "`PASSING x AS i`
     *   binds the path variable `$i`", so the name binds the variable that has the same text.
     * - Two `PASSING` arguments with the same name raise [PError.FEATURE_NOT_SUPPORTED]: SQL:2023 has no rule for it,
     *   and the RFC doesn't decide it.
     *   Tracked in https://github.com/partiql/partiql-lang-kotlin/issues/2051.
     * - The reader's limits and the parts that aren't supported yet raise their own errors (see [JsonPathReader]).
     */
    fun compile(path: String, names: List<String>): JsonPath {
        names.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
            throw PErrors.featureNotSupportedException("two PASSING arguments named ${it.key}")
        }
        val compiled = try {
            JsonPathReader.read(path)
        } catch (e: JsonPathSyntaxException) {
            throw PErrors.invalidJsonPathException(e.reason, e.position.toLong())
        }
        compiled.variables.firstOrNull { it !in names }?.let {
            throw PErrors.invalidJsonPathException("no PASSING argument is named $it", null)
        }
        return compiled
    }
}
