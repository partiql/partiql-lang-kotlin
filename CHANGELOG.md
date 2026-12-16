# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

For release notes for `0.x`, see [archive/CHANGELOG-0.x.md](./archive/CHANGELOG-0.x.md).

## [1.11.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.11.0) - 2026-12-15

### Added

- **EXPERIMENTAL**: Added `SqlPrecedence`, the precedence levels of PartiQL expressions, for printers that need to know when to add parentheses.

### Fixed

- Fixed `SqlDialect` and `partiql fmt` dropping parentheses, `ROW`, and `DATE_ADD`/`DATE_DIFF` names, so their output parses back to the same query ([#2066](https://github.com/partiql/partiql-lang-kotlin/issues/2066)).

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.10.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.10.0) - 2026-12-09

### Added

- **EXPERIMENTAL**: Added support for recursive common table expressions (`WITH RECURSIVE`) of the form `<non-recursive query> UNION [ALL] <recursive query>`, and the `PError.INVALID_RECURSIVE_QUERY` error code.
- **EXPERIMENTAL**: Added the `RelRecursiveUnion` and `RexWorkingTable` plan operators, and `WithListElement.getColumns()`.

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.9.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.9.0) - 2026-12-03

### Added

- **EXPERIMENTAL**: Added `PError.INVALID_JSON_TEXT` and `PError.JSON_LIMIT_EXCEEDED`, for invalid JSON text and for a JSON text or SQL/JSON path past a limit. `partiql-spi` now depends on `jackson-core` 2.17.3.
- **EXPERIMENTAL**: Added `JSON(text [FORMAT JSON] [WITH | WITHOUT UNIQUE [KEYS]])`, which parses JSON text into a value of type `JSON`. An unqualified one-argument `json(x)` now means this operator.
- **EXPERIMENTAL**: Added `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS`. An unqualified `json_value`, `json_query` or `json_exists` call with a literal path is now that operator.
- **EXPERIMENTAL**: Added `PError.INVALID_JSON_PATH`, the compile error for an invalid SQL/JSON path.
- **EXPERIMENTAL**: Added iteration over an SQL/JSON array in `FROM`, one row per element of type `JSON`, with `AT` counting from 0.

### Changed

- Changed `partiql-spi` to bundle the ANTLR 4.10.1 runtime, shaded under `org.partiql.spi.thirdparty.antlr` so it can't conflict with an application's ANTLR, which adds about 290 KB to the jar.
- **EXPERIMENTAL**: Changed `Datum.jsonScalar` to reject an infinite or `NaN` `DOUBLE`, which JSON has no number for.
- **EXPERIMENTAL**: Changed a path step or `UNPIVOT` on a value of type `JSON`, and `SELECT x.*` on a value typed `JSON`, to raise `FEATURE_NOT_SUPPORTED` in both modes; the plan of a `[*]` or `.*` whose root type is only known at runtime now calls a hidden `path_wildcard_check`.

### Fixed

- Fixed `Datum.varchar` and `Datum.character`, and so `CAST` to `VARCHAR(n)` and `CHAR(n)`, to count characters as code points, so they no longer split an emoji and pad `CHAR(n)` to `n` characters ([#2049](https://github.com/partiql/partiql-lang-kotlin/issues/2049)).
- Fixed `AT` in a permissive lateral `FROM` giving `MISSING` for every row after one whose value wasn't an array.

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.8.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.8.0) - 2026-11-30

### Added

- **EXPERIMENTAL**: Added the `JSON` type and its value API in `partiql-spi`, following the JSON type RFC ([partiql-lang#107](https://github.com/partiql/partiql-lang/pull/107)): `PType.JSON` and `PType.json()`; `Datum.jsonNull()`, `Datum.jsonScalar(Datum)`, `Datum.jsonArray(Iterable<Datum>)` and `Datum.jsonObject(Iterable<Field>)`; `Datum.getJsonKind()` and `Datum.getJsonScalar()`; and `JsonKind`. An SQL/JSON array's elements come from `iterator()`, and an object's members from `getFields()`. Comparing a value of type `JSON` with `Datum.comparator()` raises a `PRuntimeException` with `PError.FEATURE_NOT_SUPPORTED`, because how JSON compares is not specified yet. No built-in operator or function produces or reads a JSON value yet, and the CLI can't print one.
- **EXPERIMENTAL**: The CLI reads values of type `JSON` from Ion input annotated with `$json`, in environment files (`-e`) and data (`-f ion:partiql`), following the rules in partiql-tests' `docs/partiql-tests-schema-proposal.md`. It prints a value of type `JSON` as PartiQL that builds it again, such as `JSON('{"a": 1}')`. An item that holds a datetime has no JSON text, so it is printed with `JSON_SCALAR`, `JSON_ARRAY` and `JSON_OBJECT` instead.

### Fixed

- Fixed `AstVisitor` infinite recursion when visiting rank-style window function types (`RANK`, `DENSE_RANK`, `PERCENT_RANK`, `CUME_DIST`, `ROW_NUMBER`) without overrides ([#1971](https://github.com/partiql/partiql-lang-kotlin/issues/1971)).
- An exact numeric literal with more than 38 digits, such as `1234567890123456789012345678901234567890.5`, now keeps every digit, as SQL:2023 §5.3 Syntax Rule 29 requires. It used to be rounded to 38 digits without an error. A literal of 38 digits or fewer gets the same type as before. Arithmetic whose result needs more than 38 digits, such as `1234567890123456789012345678901234567890.5 * 2`, now raises NUMERIC_VALUE_OUT_OF_RANGE in STRICT mode and gives MISSING in PERMISSIVE mode, where it used to return a rounded value.
- `ABS` on a `DECIMAL` now has the type of its input, as SQL:2023 §6.31 Syntax Rule 11 requires. It used to report `DECIMAL(38, 0)` whatever the value. `SUM` and `AVG` over `DECIMAL` values no longer round a sum past 38 digits: they raise NUMERIC_VALUE_OUT_OF_RANGE, as `+` does. Fixes #2023.
- The CLI checks that an environment file holds a struct, or an Ion literal that holds one such as `` `{orders: [1, 2, 3]}` ``, before loading its fields as tables, and reports "The environment file must contain a struct with table definitions" for any other value, including a null struct, `MISSING` and a value of type `JSON`. Before, it read the fields of any value that answered `getFields()`, so a JSON object would have loaded as tables.
- Implemented runtime evaluation of `CURRENT_DATE` and `CURRENT_USER`. `CURRENT_DATE` returns the date pinned when `execute()` starts; `CURRENT_USER` returns the planning session identity from `Session.getIdentity()` (default `"unknown"`). Fixes [#1974](https://github.com/partiql/partiql-lang-kotlin/issues/1974).
- Fixed `CAST` to `VARCHAR` (and `CHARACTER VARYING`) without a length treating it as `VARCHAR(1)` and truncating the value. Fixes [#1973](https://github.com/partiql/partiql-lang-kotlin/issues/1973).
- Fixed `ExprQuerySet.getChildren()` omitting the `WITH` clause, so default AST traversal skipped CTE bodies. Fixes [#1972](https://github.com/partiql/partiql-lang-kotlin/issues/1972).
- `CAST(x AS ARRAY)` now works like `CAST(x AS LIST)` instead of failing with `INTERNAL_ERROR`, and a parameterized `ARRAY<T>` or `STRUCT<...>` as a `CAST` or `IS` type is reported as a `FEATURE_NOT_SUPPORTED` syntax error.
- The CLI prints `TIME` and `TIMESTAMP` values as literals the parser reads back, such as `TIMESTAMP '2024-01-01 00:00:00+00:00'`: a space between date and time, seconds always written, and UTC as `+00:00`. It used to print forms such as `TIME '05:02'` and `TIMESTAMP '2024-01-01T00:00Z'`, which the parser rejects. This also applies to a datetime inside a value of type `JSON`.
- Fixed `MIN` and `MAX` over character string, `BOOL`, datetime, and interval arguments being typed as `DYNAMIC`; they now return the argument's type ([#2016](https://github.com/partiql/partiql-lang-kotlin/issues/2016)).

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH
- @Cestercian
- @xd1313113

## [1.7.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.7.0) - 2026-11-16

### Added

- **EXPERIMENTAL**: Added support for the `PERCENT_RANK` and `CUME_DIST` window functions.
- Added the `PError.INVALID_WINDOW_FUNCTION` error code, with the `FN_NAME`, `WINDOW_NAME`, and `REASON` properties. It is reported as a warning for a missing window `ORDER BY`, and as an error for `DISTINCT` with a window `ORDER BY` or for an outer reference or a subquery in a window function or `WINDOW` clause definition (SQL:2023 Subclause 9.23, Syntax Rule 3).
- `RexError.create(PError)` and `RexError.getError()` in `partiql-plan`, and `Operators.error(PType, PError)`, so an error node keeps the problem the planner reported. `getError()` returns a copy, and is `null` for a node made with `RexError.create()`.
- `PError.copy()` in `partiql-spi`, which returns a new error with the same code, severity, kind, location and properties.
- **EXPERIMENTAL**: Added support for the aggregates `COUNT`, `SUM`, `AVG`, `MIN`, and `MAX` as window functions.
- **EXPERIMENTAL**: Added `OperatorRewriter.visitWindowFunction`, `visitWindowPartition`, and `visitMapEntry`, and `Operators.window`.
- Added `date_trunc` and `to_char` to the `partiql-function-extensions` artifact.

### Changed

- Java classes that implement `Operators` directly must implement the new `error(PType, PError)` and `window(...)` methods; Kotlin implementations inherit the defaults.
- Aggregate window functions resolve to the built-in aggregate when the session has the default system catalog, even if a catalog on the session path defines an aggregate with the same name.
- The planner now reports an `INVALID_WINDOW_FUNCTION` warning for `RANK`, `DENSE_RANK`, `PERCENT_RANK`, `CUME_DIST`, `LEAD`, and `LAG` over a window without an `ORDER BY` clause (SQL:2023 Subclause 9.23, Syntax Rule 5a). Such queries still plan and run.
- **BREAKING**: For the _experimental_ window functions, removed support for an outer reference or a subquery in a window function, including its `OVER` specification and `WINDOW` clause definition (SQL:2023 Subclause 9.23, Syntax Rule 3). Such queries now fail to plan with `INVALID_WINDOW_FUNCTION`.

### Fixed

- Fixed `OperatorRewriter` not rewriting a `RelWindow` (its input, window function arguments, partitions, and collations), a `RexMap`, a `RexMapDynamic`, or a sort key ([#2007](https://github.com/partiql/partiql-lang-kotlin/issues/2007)).
  - Rewriters built on `OperatorRewriter` now also visit `RelWindow` subtrees, `RexMap`/`RexMapDynamic` entries, and every `Collation` column, including `ORDER BY` keys. A rewriter that relied on these being skipped can override the visit to return the node unchanged.
- Fixed `SqlDialect` dropping the `PARTITION BY`/`ORDER BY` of a window that refines a named window, e.g. `OVER (w ORDER BY y)` printed as `OVER w`, and printing `WINDOW w2 AS (w1)` without parentheses.
- Fixed incorrect window ordering-group (peer group) bounds passed to window functions.
- Supported `IGNORE NULLS` for `LAG` and `LEAD` window functions; previously it was rejected by the planner and ignored by the evaluator.
- Fixed a re-opened window operator emitting a stale row from a previous, partially consumed run.
- Fixed `SUM` failing on statically typed `BIGINT` arguments.
- Fixed path index on `VARIANT` always failing ([#1983](https://github.com/partiql/partiql-lang-kotlin/issues/1983)). An Ion list or S-expression is now indexed like an array: ``` `[1, 2]`[0] ``` returns `1` instead of `MISSING` in permissive mode or an error in strict mode. A `VARIANT` index also works, as in ``` [10, 20][`1`] ```.
  - Results change for queries that index Ion data and relied on `MISSING`.
  - A null element is returned as an Ion null, the same as ``` `{a: null}`.a ```, so ``` `[null]`[0] IS NULL ``` is now false. [#1994](https://github.com/partiql/partiql-lang-kotlin/issues/1994) tracks `IS NULL` on Ion nulls.
- Fixed an error in an `ORDER BY` key, including a window `ORDER BY` key, failing the query in permissive mode ([#1982](https://github.com/partiql/partiql-lang-kotlin/issues/1982)). It now evaluates to `MISSING`, as it does in a projection. Strict mode still fails. This covers every data error in a sort key, such as a failed `CAST`, a path that fails, and a `MAP` index whose key is missing or of the wrong type (`MAP_KEY_NOT_FOUND`, `MAP_KEY_TYPE_MISMATCH`). A path index is now wrapped for permissive mode in every position, like a path key or symbol.
- Fixed a `BIGINT` path index being narrowed to 32 bits, which returned the wrong element: `[10, 20][4294967296]` returned `10`. It is now out of range: `MISSING` in permissive mode, `PATH_INDEX_NEVER_SUCCEEDS` in strict mode. An index that is not an integer at runtime now also fails with `PATH_INDEX_NEVER_SUCCEEDS` instead of `TYPE_UNEXPECTED`.
- Fixed indexing a null array, such as `CAST(NULL AS LIST)[0]`, failing with an internal `NullPointerException` in both modes. A null array, including Ion `null.list` and `null.sexp`, now gives `NULL` (SQL:2023 section 6.25).
- Fixed strict mode raising `INTERNAL_ERROR` for an expression the planner proved will fail ([#1988](https://github.com/partiql/partiql-lang-kotlin/issues/1988)). It now raises the planner's error code, such as `PATH_SYMBOL_NEVER_SUCCEEDS`, `PATH_KEY_NEVER_SUCCEEDS`, `PATH_INDEX_NEVER_SUCCEEDS`, `FUNCTION_TYPE_MISMATCH` or `TYPE_UNEXPECTED`, with the planner's location and properties. The error has severity `ERROR` and kind `EXECUTION`, like errors from checks that run only at runtime. Permissive mode is unchanged.
  - Hosts that match on `INTERNAL_ERROR` for these queries now see the specific code.
- Fixed a non-numeric `OFFSET` being planned as a second `LIMIT`.

### Contributors

- Thank you to all who have contributed!
- @xd1313113
- @XuechunHHH

## [1.6.1](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.6.1) - 2026-09-03

### Added

- Added support for a (non-recursive) `WITH` list element (CTE) referencing sibling elements defined earlier. See [#1868](https://github.com/partiql/partiql-lang-kotlin/issues/1868).

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.6.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.6.0) - 2026-09-01

### Added

- Added `RoutineProvider`, `MemRoutineProvider`, `RoutineBinding`, and `RoutineCatalog` APIs for explicit scalar and aggregate routine registration with exact catalog-local lookup.
- Added the separately published `partiql-function-extensions` artifact with executable `contains`, `date_add`, `utcnow`, `to_unixtime`, `pow`, and `hex_to_bigint` functions.
- Added namespace-aware scalar and aggregate routine resolution with configurable session paths, qualified catalog names, ambiguity diagnostics, and canonical `RoutineRef` plan identity.

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.5.1](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.5.1) - 2026-08-18

### Added

- Added the `REPLACE` and `SPLIT` string functions
- Added `CHAR` and `VARCHAR` support to the built-in text functions: `BIT_LENGTH`, `CHAR_LENGTH`, `OCTET_LENGTH`, `POSITION`, `SUBSTRING`, `TRIM` (and its `LEADING`/`TRAILING`/character-set variants), `LOWER`, `UPPER`, and `||`.
- Added Ion timestamp support to `IonDatumReader`.

### Changed

- `VARCHAR(n)` values are no longer space-padded to their declared length; a value shorter than `n` keeps its own length (only `CHAR(n)` pads). Values longer than `n` are still truncated.
- The result length of the "shrink-only" text functions (`TRIM` and its `LEADING`/`TRAILING`/character-set variants, `SUBSTRING`, and `SPLIT` elements) now preserves the input's declared length, since these functions can only remove characters: `CHAR(n)`/`VARCHAR(n)` -> `VARCHAR(n)`, `CLOB(n)` -> `CLOB(n)`.
- `REPLACE` now returns an unbounded result type (`VARCHAR`/`CLOB` of maximum length), because its result may be longer than the input and its length is not computable at plan time. Previously it defaulted to `VARCHAR(255)` and silently truncated longer results.
- `||` (`concat`) now clamps the result length of the variable-length result types (`VARCHAR`/`CLOB`) to the maximum length instead of raising an overflow error when `L1 + L2` exceeds it; fixed-length `CHAR` results still raise. This also lets `CLOB || CLOB` and concatenation of an unbounded function result (such as `REPLACE`) resolve rather than fail.

### Fixed

- Fixed `NullPointerException` during AST traversal by guarding nullable child fields in `getChildren()` for `WindowFunctionType.Lead`/`.Lag`, `AttributeConstraint`, and `TableConstraint.Unique`.
- Fixed writing `CLOB` values in the CLI text-pretty output as `CAST('<value>' AS CLOB)` until `CLOB` literal is defined.
- Fixed the built-in text functions failing to resolve (returning `MISSING`, with an `Undefined function` warning) when an argument is an untyped `NULL`/`MISSING`, instead of propagating `NULL`/`MISSING`. Affects `BIT_LENGTH`, `CHAR_LENGTH`, `OCTET_LENGTH`, `POSITION`, `SUBSTRING`, `TRIM` (and its `LEADING`/`TRAILING`/character-set variants), `LOWER`, `UPPER`, `LIKE`, `LIKE ... ESCAPE ...`, and `||`.
- Fixed `LIKE` and `LIKE ... ESCAPE ...` rejecting `CLOB` arguments.
- Fixed `||` throwing `Operation "getString" is not valid for type CLOB(n)` when either operand is a `CLOB`.
- Fixed decimal division precision and scale reduction when computed precision exceeds 38, preventing invalid result types and missing projected fields
- Fixed `VARCHAR` casts padding values shorter than the declared maximum length.

### Contributors

- Thank you to all who have contributed!
- @xd1313113
- @XuechunHHH

## [1.5.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.5.0) - 2026-07-01

### Added

- Added SqlDialect support for MAP expression and type serialization
- Added MAP functions: map_contains_key, map_get, map_keys, map_values, map_entries, size, exists, cardinality and `IS MAP<K, V>
- Added implicit cast for `MAP` lookup key type if needed for bracket notation, map_contains_key function and map_get function.
- Added MAP type operation support: CAST and UNPIVOT
- Added `MAP` type parsing in DatumIonReader for CLI and Conformance tests
- Added Support for correlated Join.

### Fixed

- Fixed NullPointerException in RelOpUnpivot when UNPIVOT encounters a typed null value
- Fixed SELECT * with UNPIVOT to use named aliases instead of positional names

### Contributors

- Thank you to all who have contributed!
- @xd1313113
- @yliuuuu

## [1.4.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.4.0) - 2026-06-05

### Added

- Added `fmt` subcommand to the CLI (`partiql fmt`) for pretty-printing PartiQL statements with width-aware formatting.
- **EXPERIMENTAL** Add interfaces to support `MAP` data type
- Added thread-safe, cacheable execution plans via `PartiQLVM` and `ExecutionPlan`. Plans compiled with `PartiQLCompiler.compile(plan, mode)` use integer-referenced table nodes (`RexTableRef`) resolved lazily through user-provided `ExecutionCatalog` instances. Each `PartiQLVM.execute()` call builds a fresh operator tree with no shared mutable state.
- Added `ExecutionCatalog` interface (single method: `getTable(int id)`) for providing table data at execution time.
- Added `SymbolTable` to planner results, mapping plan-assigned integer IDs to catalog/table names.
- Added `PartiQLPlanner.builder().useRefs()` to opt into ref-based table nodes for thread-safe plans.
- Added `Strategy.applyFactory()` for thread-safe custom operator strategies that return `Supplier<Expr>`.

### Changed

- `StandardCompiler` now uses a unified internal compilation path (`PlanToExecTransform` + `OperatorCompiler`) for all plans.

### Deprecated

- `Statement` — use `PartiQLVM.execute()` with `ExecutionPlan` for thread-safe execution.
- `PartiQLCompiler.prepare(plan, mode)` — use `compile(plan, mode)` + `PartiQLVM` instead.
- `RexTable` — use `RexTableRef` with `useRefs()` for thread-safe plans.
- `Strategy.apply()` — override `applyFactory()` for thread-safe strategies.

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH
- @xd1313113

## [1.3.14](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.14) - 2026-05-26

### Added

- Re-applied thread interruption support for the V1 evaluation engine, added `PError.INTERRUPTED` error code for identifying query cancellation via `Thread.interrupt()`

### Contributors

- Thank you to all who have contributed!
- @AugustineFu

## [1.3.13](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.13) - 2026-05-07

### Changed

- Reverted [Add interruption check for V1](https://github.com/partiql/partiql-lang-kotlin/pull/1908) due to wrong exception handling

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.3.12](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.12) - 2026-05-05

### Added

- Added thread interruption support to the V1 evaluation engine, planner, and compiler for cooperative query cancellation

### Changed

- Route `NULLIF` and `COALESCE` to standard function call when parsing; 
this change enables SLL parsing, allowing us to see significant performance improvement when parsing complicated `NULLIF`/`COALESCE` call.

### Contributors

- Thank you to all who have contributed!
- @yliuuuu
- @AugustineFu

## [1.3.11](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.11) - 2026-04-21

### Added

- Implemented `--dir` CLI option to load a directory of data files (.ion, .json, .csv, .tsv, .pql, .parquet) as tables with lazy loading

### Fixed

- Fixed path expression on missing field causing errors in permissive mode instead of returning MISSING
- Fixed extraneous struct materialization in plan when `UNION/INTERSECT/EXCEPT` requires type coercion
- Fixed when `WITH` statement is present, the relproject is omitted in OperatorRewriter
- Fixed path expression on missing field
- Fixed parameter type mismatch for `BETWEEN` `AND` statement

### Contributors

- Thank you to all who have contributed!
- @austnwil
- @AugustineFu
- @xd1313113
- @johnedquinn

## [1.3.10](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.10) - 2026-04-01

### Changed

- Reverted: Redefine DATE_ADD and DATE_DIFF to be special syntax for the standard SQL datetime arithmetic operators. See [#1819](https://github.com/partiql/partiql-lang-kotlin/pull/1819).

## [1.3.9](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.9) - 2026-03-20

### Fixed

- Fixed the issue that Set Op throws "Not Implemented error" SELECT DISTINCT

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.3.8](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.8) - 2026-03-19

### Changed

- Relax type match check for set operations `UNION/INTERSECT/EXCEPT`

### Fixed

- Fixed `AVG` and `SUM` aggregation functions throwing IllegalStateException on VARIANT-typed inputs
- Fixed path navigation errors for `COALESCE` and `NULLIF` function

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.3.7](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.7) - 2026-03-09

### Fixed

- Fixed the `--format` flag in partiql-cli, which was non-functional
- Removed coercion of root expressions when applying wildcard path expressions
- Fixed in-predicate behavior when RHS is a SQL-style SFW query
g

### Contributors

- Thank you to all who have contributed!
- @jobarr-amzn
- @johnedquinn

## [1.3.6](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.6) - 2026-03-05

### Fixed

- Fixed comparison operators returning wrong type when one argument is NULL/MISSING, breaking boolean expressions.

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.3.5](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.5) - 2026-03-04

### Fixed

- Incorrectly throwing errors in PERMISSIVE mode
- String functions unexpectedly fail with evaluation errors

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.3.4](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.4) - 2026-02-16

### Fixed

- Fixed `SIZE` function compilation to properly handle `SELECT` expressions instead of coercing them to scalars

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.3.3](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.3) - 2026-01-16

### Added

- Added ExprError AST node and error handling for datetime field keywords (YEAR, MONTH, DAY, HOUR, MINUTE, SECOND) used in expression contexts

### Contributors

- Thank you to all who have contributed!
- @XuechunHHH

## [1.3.2](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.2) - 2025-11-19

### Added

- Add auto cast support for `TIME` ↔ `TIME WITH TIME ZONE`, `DATE` ↔ `TIMESTAMP` ↔ `TIMESTAMP WITH TIME ZONE`
- Implement DATE_DIFF function
- Add `TIME WITH TIME ZONE` and `TIMESTAMP WITH TIME ZONE` support to some datetime operators `+` and `-`.

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.3.1](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.1) - 2025-11-06

### Added

- Support aggregation function calls in the `ORDER BY` and `HAVING` clause
- Add Support to transcribe `Overlaps` function
- Add planner support to compare DATE and TIMESTAMP(Z)

### Contributors

- Thank you to all who have contributed!
- @xd1313113

## [1.3.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.3.0) - 2025-10-13

### Added

- **EXPERIMENTAL**: Adds end-to-end support for window functions including RANK, DENSE_RANK, LAG, LEAD, and ROW_NUMBER functions alongside the WINDOW clause.
- `UPPER`, `LOWER`, `TRIM` functions support for `CHAR/VARCHAR`
- `LIKE` and `LIKE_ESCAPE` functions support for `CHAR/VARCHAR/CLOB/STRING` with dynamic type coercion
- `CLOB/BLOB` now supports length parameters with `CLOB(max_length)/BLOB(max_length)` syntax

### Changed

- Formalize `UPPER`, `LOWER`, `TRIM` and `CONCAT` length and type handling on string types

### Deprecated

- Deprecated previous modeling of window functions.

### Fixed

- Datum return type for `LOWER` on a CLOB value

### Contributors

- Thank you to all who have contributed!
- @johnedquinn
- @XuechunHHH

## [1.2.3](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.2.3) - 2025-09-29

### Added

- partiql-ast: add `With` and `WithListElement` to `AstVisitor` and `SqlDialect`
- **EXPERIMENTAL** partiql-plan: add representation of `RelWith` and `WithListElement` to the plan and the
`OperatorVisitor`
- **EXPERIMENTAL** partiql-planner: add planner builder function to control whether `With` table references are
rewritten to their query representation
  - **NOTE** evaluating plans without the inlined `With` rewrite will not work as expected. Users trying to evaluate
  `With` should use the default planner.
- Signed `INTERVAL` literals support
- Metas attached to `INTERVAL` `PType`s if an `INTERVAL` has an unspecified precision or fractional precision
- `EXTRACT` function support on `INTERVAL` datum
- `ABS` function support on `INTERVAL` values
- Support for `OVERLAPS` predicate
- Add cli option -e to load PartiQL literal data as default catalog data
- Add toString() support for all datum types
- Add optional `distinguishNullMissing` parameter to `Datum.comparator()` to control whether `null` and `missing` are treated as equivalent or distinct in comparisons
- Remove the extra non-character Unicode in the function name when displaying cli errors
- **EXPERIMENTAL** Add `Datum.getTotalMonths` to retrieve the total number of months from a year-month `Datum`
- **EXPERIMENTAL** Add `Datum.getTotalSeconds` to retrieve the total number of seconds from a day-time `Datum`
- fix the parsing of DATE_ADD/DATE_DIFF with an uncapitalized datetime field argument.
- fix that wrong offset is set when parsing Ion timestamp with time zone into Datum.
- Fix ORDER BY statement does not recognize alias from SELECT statement

### Fixed

- Specify the correct qualifier for `INTERVAL` datum with `MINUTE TO SECOND`
- Handle the formatting when the nanoseconds of `INTERVAL` datum underflow
- CLI printing of negative interval literals
- Fix alias collision problem when multiple table references need auto-generated aliases
- Display of `Ion` in PartiQL CLI output
- Support `INTERVAL` times and divide with numerics
- Prioritize `missing` propagation when both `null` and `missing` exist in function args
- Return `missing` instead of `null` for `NULLIF(MISSING, MISSING)`
- CLI printing of mixed sign literals
- Parsing of `TIMESTAMP` and `TIME` literals with timezone offsets
- Variable resolution for qualified references with `GROUP BY`

### Contributors

- Thank you to all who have contributed!
- @zyfy29
- @alancai98
- @XuechunHHH
- @xd1313113

## [1.2.2](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.2.2) - 2025-06-26

### Added

- **EXPERIMENTAL** add `metas` map for `PType`
- partiql-planner: `ROW` or collection types with excluded fields resulting from `RelExclude` will include a meta
`CONTAINS_EXCLUDED_FIELD` mapping to `true`
- Static factories for creating `PType.decimal` and `PType.numeric` types with a precision and default scale
- Metas attached to `PType`s indicating if a parameter (e.g. precision, scale, length) was specified

### Fixed

- `BETWEEN` operator function overloads in the partiql-planner
- Mistyping of some Rex plan nodes
- `OperatorRewriter` omitting types for rewritten nodes
- fixed Aggregation function lookup so that custom overloads from `Catalog` are found
- `SqlDialect` printing of AST literal string single quotes
- Parsing of `LIMIT`, `OFFSET`, and `ORDER BY` on set operators

### Contributors

- Thank you to all who have contributed!
- @alancai98

## [1.2.1](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.2.1) - 2025-05-07

### Added

- added missing `NotNull` annotation for `RexPathIndex`'s `getIndex` function

### Fixed

- fixed plan typing of function arguments which were previously typed the same as the function's return type
- fixed pretty-printing of `TRIM` and binary operator parens
- fixed the AST to plan conversion of `PathStep.Field` case-sensitivity
- fixed the AST to plan resolving of `IS <type>` functions for `<type>`s with parameters
- fixed redundant `CAST`s being added for `CASE WHEN` branches

### Contributors

- Thank you to all who have contributed!
- @alancai98

## [1.2.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.2.0) - 2025-03-12

### Added

- Added parsing, planning, and execution of the interval type and interval values.
- Added multiple operations involving datetime and interval values.
- Added planning and evaluation of the LET clause

### Contributors

- Thank you to all who have contributed!
- @johnedquinn
- @lucaxchen
- @mrugeshgharat

## [1.1.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.1.0) - 2025-02-14

### Added

- Added parsing, planning, and execution of basic Common Table Expressions (CTEs). These CTEs do not
  allow for the planning/execution of RECURSIVE nor the planning/execution of the column list. This addition
  also does not support the ability to reference CTEs from other CTEs. These may be added in a subsequent release.

### Fixed

- Fixed the parsing of select statements and bag operations as they pertain to the expression tree.
- Properly returns properties from `Session`

### Contributors

- Thank you to all who have contributed!
- @johnedquinn
- @jpschorr

**Full Changelog**: [v1.0.0...v1.1.0](https://github.com/partiql/partiql-lang-kotlin/compare/v1.0.0...v1.1.0)

## [1.0.0](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.0.0) - 2025-01-23

### Added

- This is our biggest release yet, and we are incredibly excited to announce 1.0. Please refer to the [1.0 documentation](https://partiql.org/plk/1.0/) for more information.

### Contributors

- Thank you to all who have contributed!
- @alancai98
- @am357
- @johnedquinn
- @rchowell
- @yliuuuu

**Full Changelog**: [v0.14.9...v1.0.0](https://github.com/partiql/partiql-lang-kotlin/compare/v0.14.9...v1.0.0)

## [1.0.0-rc.3](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.0.0-rc.3) - 2024-12-10

## [1.0.0-rc.2](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.0.0-rc.2) - 2024-11-04

## [1.0.0-rc.1](https://github.com/partiql/partiql-lang-kotlin/releases/tag/v1.0.0-rc.1) - 2024-10-02

