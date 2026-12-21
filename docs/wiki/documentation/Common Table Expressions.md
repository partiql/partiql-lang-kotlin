# PartiQL Common Table Expressions (WITH)

A common table expression (CTE) names a query so that it can be referenced, like a table, by the rest of the query. CTEs are defined by a `WITH` clause, which precedes a query (SQL:2023 Part 2, Subclause 7.17, `<query expression>`).

```
WITH [RECURSIVE] <name> [(<column>, ...)] AS (<query>) [, <name> [(<column>, ...)] AS (<query>) ...]
<query>
```

This implementation supports:

| Kind | Example | Support |
|---|---|---|
| Non-recursive CTE | `WITH a AS (...) SELECT ... FROM a` | Supported |
| Chained CTEs (a CTE references an earlier one) | `WITH a AS (...), b AS (SELECT ... FROM a) ...` | Supported |
| CTE within a subquery | `SELECT (WITH a AS (...) SELECT ...) FROM ...` | Supported |
| Self-recursive CTE | `WITH RECURSIVE r(n) AS (seed UNION ALL SELECT ... FROM r) ...` | Supported |
| Non-recursive CTEs within `WITH RECURSIVE`, in any order | `WITH RECURSIVE a(n) AS (SELECT ... FROM b), b(n) AS (...) ...` | Supported |
| Column list on a non-recursive `WITH` | `WITH a(x, y) AS (...)` | Not supported |
| Mutually recursive CTEs | `WITH RECURSIVE a(n) AS (... FROM b ...), b(n) AS (... FROM a ...)` | Not supported |
| `SEARCH` and `CYCLE` clauses | `WITH RECURSIVE r(n) AS (...) SEARCH DEPTH FIRST BY n SET ord ...` | Not supported (syntax error) |

The examples below use the following data:

```
orders: <<
    { 'id': 1, 'customer': 'a', 'amount': 10 },
    { 'id': 2, 'customer': 'a', 'amount': 30 },
    { 'id': 3, 'customer': 'b', 'amount': 5 }
>>

employees: <<
    { 'id': 1, 'name': 'Ana', 'manager': NULL },
    { 'id': 2, 'name': 'Bo', 'manager': 1 },
    { 'id': 3, 'name': 'Cy', 'manager': 1 },
    { 'id': 4, 'name': 'Di', 'manager': 2 }
>>

-- 1 -> 2 -> 3 -> 1 is a cycle, and 4 -> 5 is unreachable from 1.
edges: <<
    { 'src': 1, 'dst': 2 },
    { 'src': 2, 'dst': 3 },
    { 'src': 3, 'dst': 1 },
    { 'src': 4, 'dst': 5 }
>>
```

## Non-recursive CTEs

A CTE is referenced as a `FROM` source, like a table.

```sql
WITH big AS (
    SELECT o.id, o.amount FROM orders AS o WHERE o.amount > 8
)
SELECT VALUE b.id FROM big AS b
-- <<1, 2>>
```

### Chained CTEs

A CTE may reference any CTE defined before it in the same `WITH` clause, to build the query in steps.

```sql
WITH totals AS (
    SELECT o.customer AS customer, SUM(o.amount) AS total FROM orders AS o GROUP BY o.customer
),
top AS (
    SELECT t.customer FROM totals AS t WHERE t.total > 20
)
SELECT VALUE t.customer FROM top AS t
-- <<'a'>>
```

A CTE may be referenced more than once, including from a subquery:

```sql
WITH a AS (SELECT o.customer AS c, o.amount AS amt FROM orders AS o)
SELECT VALUE x.c FROM a AS x WHERE x.amt > (SELECT AVG(y.amt) AS m FROM a AS y)
-- <<'a'>>
```

A subquery may have its own `WITH` clause.

### Rules and limitations

* **Scope**: a CTE is visible to the CTEs that follow it, and to the query of the `WITH` clause (SQL:2023 Subclause 7.17, Syntax Rule 3.i.i). A reference to a later CTE is not resolved (`VAR_REF_NOT_FOUND`); use `WITH RECURSIVE` (see below) for any order.
* **Column list**: a column list (`WITH a(x, y) AS (...)`) is only supported with `WITH RECURSIVE`; otherwise, it is reported as `FEATURE_NOT_SUPPORTED`. Rename the columns in the select list instead, e.g. `WITH a AS (SELECT o.id AS x ...)`.
* **Duplicate names**: in a non-recursive `WITH` clause, duplicate CTE names are not reported; the first definition is used ([#2057](https://github.com/partiql/partiql-lang-kotlin/issues/2057)).
* **Inlining**: by default (see `PartiQLPlannerBuilder.forceInlineWithClause`), each reference to a CTE is replaced by its query, which is evaluated once per reference. A CTE that contains a lateral join (e.g. `FROM t AS p, p.children AS c`), or that references a variable of an enclosing query from a deeper scope, may fail or give a wrong result ([#2058](https://github.com/partiql/partiql-lang-kotlin/issues/2058)).
* **Plans without inlining**: planning with `forceInlineWithClause(false)` keeps the CTEs as named elements of the plan (`RelWith`), as consumers such as transpilers need to reproduce the `WITH` clause. The evaluator evaluates such a plan: each CTE is evaluated once, when it is first referenced (a CTE that is not referenced is not evaluated), and once per row of an enclosing query that it references. This also evaluates the CTEs that cannot be inlined, such as a lateral CTE ([#2058](https://github.com/partiql/partiql-lang-kotlin/issues/2058)).
* **Deprecated option**: `forceInlineWithClause` is deprecated. The default will change to not inlining, as with `forceInlineWithClause(false)` today, and then the option will be removed ([#2063](https://github.com/partiql/partiql-lang-kotlin/issues/2063)).

## Recursive CTEs (WITH RECURSIVE)

A recursive CTE references itself, to traverse a hierarchy or a graph, or to generate a sequence. It has the form:

```
WITH RECURSIVE <name>(<column>, ...) AS (
    <non-recursive query>      -- the seed (anchor), evaluated once
    UNION [ALL]
    <recursive query>          -- references <name>, evaluated repeatedly
)
<query>
```

```sql
WITH RECURSIVE cnt(n) AS (
    SELECT 1 FROM << 0 >> AS z
    UNION ALL
    SELECT c.n + 1 FROM cnt AS c WHERE c.n < 5
)
SELECT VALUE c.n FROM cnt AS c
-- <<1, 2, 3, 4, 5>>
```

### Evaluation

The result is computed as specified by SQL:2023 (Subclause 7.17, General Rule 2.c): starting from the rows of the seed, the recursive query is evaluated over the rows produced by the previous iteration (the *working table*), until an iteration produces no new rows.

* `UNION ALL` keeps every row produced. `UNION` (`UNION DISTINCT`) removes duplicates, including rows produced by earlier iterations, so a traversal of a cyclic graph terminates.
* There is no iteration limit. As in SQL:2023 (NOTE 322), a recursion that keeps producing rows does not terminate; e.g. a `UNION ALL` traversal of a cyclic graph, or a sequence without a stopping condition. Such a query can be cancelled by interrupting the thread that evaluates it.
* Each iteration is held in memory, so a recursion that produces many rows (e.g. one that doubles its rows each iteration) can exhaust the heap before it is interrupted. An application that evaluates untrusted queries should enforce a timeout and a memory limit; an opt-in limit on the iterations is tracked by [#2059](https://github.com/partiql/partiql-lang-kotlin/issues/2059).

A hierarchy, with the depth of each employee:

```sql
WITH RECURSIVE reports(id, name, depth) AS (
    SELECT e.id, e.name, 0 FROM employees AS e WHERE e.manager IS NULL
    UNION ALL
    SELECT e.id, e.name, r.depth + 1 FROM employees AS e INNER JOIN reports AS r ON e.manager = r.id
)
SELECT r.name, r.depth FROM reports AS r ORDER BY r.depth, r.name
-- [ {'name': 'Ana', 'depth': 0}, {'name': 'Bo', 'depth': 1}, {'name': 'Cy', 'depth': 1}, {'name': 'Di', 'depth': 2} ]
```

The nodes reachable from node 1, in a graph with a cycle (`UNION` stops at the nodes already found):

```sql
WITH RECURSIVE reach(node) AS (
    SELECT 1 FROM << 0 >> AS z
    UNION
    SELECT e.dst FROM edges AS e INNER JOIN reach AS r ON e.src = r.node
)
SELECT VALUE r.node FROM reach AS r
-- <<1, 2, 3>>
```

### Rules

* **Column list**: every CTE of a `WITH RECURSIVE` clause, recursive or not, must have a column list (Syntax Rule 3.j.i). It renames the columns of the rows by position, and it may not contain duplicate names (an unquoted name is case-insensitive). In STRICT mode, a row lacking a column (e.g. one whose value is MISSING) is an error (`PATH_KEY_NEVER_SUCCEEDS`), as each column is read to rename it ([#2056](https://github.com/partiql/partiql-lang-kotlin/issues/2056)).
* **Any order**: a CTE may reference any CTE of the clause, including one defined after it (Syntax Rule 3.i.ii). The CTEs are evaluated in the order of their dependencies.

  ```sql
  WITH RECURSIVE evens(n) AS (SELECT VALUE {'n': x.n} FROM nums AS x WHERE x.n % 2 = 0),
                 nums(n) AS (SELECT 1 FROM << 0 >> AS z UNION ALL SELECT x.n + 1 FROM nums AS x WHERE x.n < 6)
  SELECT VALUE e.n FROM evens AS e
  -- <<2, 4, 6>>
  ```
* **Basic form**: a recursive CTE is a `UNION ALL` or `UNION` (`UNION DISTINCT`) of one non-recursive query (the seed), followed by one recursive query. The recursive query must come second, as SQL engines require (SQL:2023 allows either order); otherwise, the query is reported as `INVALID_RECURSIVE_QUERY`. Several non-recursive or recursive queries, e.g. `seed1 UNION ALL seed2 UNION ALL recursive`, are valid SQL:2023 but are reported as `FEATURE_NOT_SUPPORTED`, as SQL engines differ on them: e.g. Redshift supports one of each, and Trino a single recursive query.
* **Column types**: every column has the type of the corresponding column of the seed. The rows of the recursive query are cast to it (General Rule 3.b) if the type of the recursive query column is the same or narrower (e.g. `INT` for a `BIGINT` seed column), so that the cast does not lose information, or if it is dynamic (e.g. a column of schemaless data). A dynamic value is cast at evaluation, which may round (e.g. `2.5` to `2` for an `INT` seed column) or fail (a value out of the range of the seed column type is an error in STRICT mode, and MISSING in PERMISSIVE mode). A recursive query column of a wider type is reported as `FEATURE_NOT_SUPPORTED`; cast the seed column to the wider type:

  ```sql
  -- FEATURE_NOT_SUPPORTED: recursive operand column 'n' of type INTEGER, which is not the type
  -- of the non-recursive operand (SMALLINT) or narrower
  WITH RECURSIVE r(n) AS (SELECT CAST(1 AS SMALLINT) FROM << 0 >> AS z UNION ALL SELECT x.n + 1 FROM r AS x WHERE x.n < 3)
  SELECT VALUE x.n FROM r AS x

  -- Supported: <<1, 2, 3>>
  WITH RECURSIVE r(n) AS (SELECT CAST(1 AS INT) FROM << 0 >> AS z UNION ALL SELECT x.n + 1 FROM r AS x WHERE x.n < 3)
  SELECT VALUE x.n FROM r AS x
  ```

  SQL:2023 also accepts a wider recursive query column (Syntax Rule 19.b.ii.2), casting a value derived from the working table to the narrower seed type, which may truncate a string or overflow, and widening any other column. Reporting it instead ensures that every supported query with statically typed columns has the result specified by SQL:2023.

### Restrictions

A query violating the restrictions of SQL:2023 on recursive queries, or the order of the operands that PartiQL requires, is reported as `INVALID_RECURSIVE_QUERY`:

| Restriction | Example | SQL:2023 Subclause 7.17 |
|---|---|---|
| Every CTE of `WITH RECURSIVE` has a column list | `WITH RECURSIVE r AS (...)` | Syntax Rule 3.j.i |
| CTE names are distinct | `WITH RECURSIVE r(n) AS (...), r(m) AS (...)` | Syntax Rule 3.c |
| The column list has distinct names, one per column | `r(n, N)`, or `r(n, m)` over one column | Syntax Rule 3.d.ii |
| No `WITH RECURSIVE` within a CTE of `WITH RECURSIVE` | | Syntax Rule 3.h |
| A recursive CTE is a `UNION` with a non-recursive (seed) query | `WITH RECURSIVE r(n) AS (SELECT x.n + 1 FROM r AS x)` | Syntax Rule 3.j.vii |
| The non-recursive query comes before the recursive query | `WITH RECURSIVE r(n) AS (SELECT x.n + 1 FROM r AS x WHERE x.n < 3 UNION ALL SELECT 1 FROM t)` | PartiQL (SQL:2023 allows either order) |
| The recursive query references the CTE at most once (linear recursion) | `FROM r AS a, r AS b` | Syntax Rules 3.j.ix.2, 3.j.x |
| No `LIMIT` on the CTE, the recursive query, or a query over the reference | `... UNION ALL SELECT x.n + 1 FROM r AS x LIMIT 3` | Syntax Rules 3.j.ix.3, 3.j.ix.4 |
| The reference is not within a subquery | `WHERE EXISTS (SELECT * FROM r AS x)` | Syntax Rule 3.j.ix.5.B |
| No aggregate or window functions in the recursive query, and it is not a `PIVOT` query | `SELECT MAX(x.n) + 1 FROM r AS x` | Syntax Rule 3.j.ix.5.C |
| The reference is not within `INTERSECT ALL` or `EXCEPT ALL`, or right of `EXCEPT` | | Syntax Rules 3.j.ix.5.D, 3.j.ix.5.E |
| The reference is not on the null-producing side of an outer join | `FROM t LEFT JOIN r AS x ON ...` | Syntax Rules 3.j.ix.5.F, 3.j.ix.5.G |

The recursive CTE name is only recognized as a reference when it is a `FROM` source, e.g. `FROM r AS x` or `FROM r.children AS c`; elsewhere (e.g. `WHERE EXISTS(r)`), it is not resolved (`VAR_REF_NOT_FOUND`); see [#2056](https://github.com/partiql/partiql-lang-kotlin/issues/2056).

### Not supported

Recursive queries that are valid, but use the following, are reported as `FEATURE_NOT_SUPPORTED`:

* mutually recursive CTEs, e.g. `a` references `b`, and `b` references `a`;
* several non-recursive or several recursive queries, e.g. `seed1 UNION ALL seed2 UNION ALL recursive` (see [Basic form](#rules));
* `ORDER BY` or `OFFSET` on a recursive CTE or its recursive query;
* a `WITH` clause within a recursive CTE;
* a recursive CTE whose top-level set operator is not `UNION` (e.g. `(seed UNION ALL recursive) EXCEPT t`), or that mixes `UNION ALL` and `UNION`, or is an `OUTER UNION`;
* a recursive query that is itself a set operation, or references the CTE within a derived table, e.g. `FROM (SELECT x.n FROM r AS x) AS d`;
* `GROUP BY`, `HAVING`, or `WINDOW` (without aggregate or window functions) in the recursive query;
* a path with wildcard steps over the reference, e.g. `FROM r[*].a[*]`;
* a column list over rows whose columns are not statically known, or have duplicate names;
* when inlined (the default), a recursive CTE that references a variable of an enclosing query, or that contains a lateral join, e.g. `FROM r AS n, n.children AS c` ([#2058](https://github.com/partiql/partiql-lang-kotlin/issues/2058));
* a recursive query column of a type wider than the seed column (see [Column types](#rules)).

The `SEARCH` and `CYCLE` clauses (SQL:2023 Subclause 7.18) are not parsed, and are reported as syntax errors. These limitations are tracked by [#2056](https://github.com/partiql/partiql-lang-kotlin/issues/2056).
