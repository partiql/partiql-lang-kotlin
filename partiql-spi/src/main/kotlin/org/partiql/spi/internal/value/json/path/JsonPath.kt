package org.partiql.spi.internal.value.json.path

import org.partiql.spi.value.Datum

/**
 * A parsed SQL/JSON path, `<JSON path expression>` in SQL:2023 Subclause 9.46: its mode and its expression.
 *
 * [JsonPathReader] builds it from the path string of a query operator once, at plan time. The AST is internal: in the
 * PartiQL AST and plan the path stays the string literal the query wrote.
 *
 * @property strict true for `strict` mode, false for `lax` mode.
 * @property expr the `<JSON path wff>`.
 * @property variables the names of the `<JSON path named variable>`s in the path, without their `$`. SQL:2023
 * Subclause 9.46 Syntax Rule 4 requires each to be a `PASSING` argument, which the query operator checks.
 */
internal class JsonPath(
    val strict: Boolean,
    val expr: PathExpr,
    val variables: Set<String>,
) {
    override fun toString(): String = JsonPathPrinter.print(this)
}

/**
 * An expression of the main path language: `<JSON path wff>` and the productions it contains, in SQL:2023 Subclause
 * 9.46. Parentheses, `<left paren> <JSON path wff> <right paren>`, leave no node: they only group.
 */
internal sealed interface PathExpr {

    /** `$`, the `<JSON path context variable>`. */
    object ContextVariable : PathExpr

    /** `@`, the current item of the innermost filter. Only inside a `<JSON path predicate>` (Syntax Rule 5). */
    object CurrentItem : PathExpr

    /** `last`, the `<JSON last subscript>`. Only inside a `<JSON subscript>` (Syntax Rule 6). */
    object LastSubscript : PathExpr

    /** `$name`, a `<JSON path named variable>`. [name] has no `$`. */
    data class NamedVariable(val name: String) : PathExpr

    /**
     * A `<JSON path literal>`: an SQL/JSON scalar or SQL/JSON null, a value of type `JSON`.
     *
     * Not a data class: [Datum] doesn't define value equality, so a generated `equals` would compare some literals by
     * value and others by identity. Two literals are equal only if they are the same object; compare paths by their
     * printed form, [JsonPathPrinter], instead.
     */
    class Literal(val item: Datum) : PathExpr

    /** `.key` or `."key"`, the `<JSON member accessor>`. */
    data class Member(val base: PathExpr, val key: String) : PathExpr

    /** `.*`, the `<JSON wildcard member accessor>`. */
    data class WildcardMember(val base: PathExpr) : PathExpr

    /** `[...]`, the `<JSON array accessor>`, with at least one subscript. */
    data class Elements(val base: PathExpr, val subscripts: List<Subscript>) : PathExpr

    /** `[*]`, the `<JSON wildcard array accessor>`. */
    data class WildcardElements(val base: PathExpr) : PathExpr

    /** `?( ... )`, the `<JSON filter expression>`. */
    data class Filter(val base: PathExpr, val predicate: PathPredicate) : PathExpr

    /** `.method(...)`, the `<JSON item method>`. */
    data class Method(val base: PathExpr, val method: ItemMethod) : PathExpr

    /** `+x` or `-x`, the `<JSON unary expression>`. */
    data class Unary(val op: UnaryOp, val operand: PathExpr) : PathExpr

    /** `x + y`, `x - y`, `x * y`, `x / y` or `x % y`, the additive and multiplicative expressions. */
    data class Binary(val op: BinaryOp, val left: PathExpr, val right: PathExpr) : PathExpr
}

/** A `<JSON subscript>`: one index, or the range [from] `to` [to]. */
internal data class Subscript(val from: PathExpr, val to: PathExpr?)

internal enum class UnaryOp { PLUS, MINUS }

internal enum class BinaryOp { ADD, SUBTRACT, MULTIPLY, DIVIDE, MODULO }

/** `<JSON path predicate>` and the productions it contains, in SQL:2023 Subclause 9.46. */
internal sealed interface PathPredicate {

    /** `exists ( ... )`, the `<JSON exists path predicate>`. */
    data class Exists(val expr: PathExpr) : PathPredicate

    /** `x == y` and the other `<JSON comp op>`s, the `<JSON comparison predicate>`. */
    data class Comparison(val op: CompOp, val left: PathExpr, val right: PathExpr) : PathPredicate

    /** `x starts with "s"` or `x starts with $v`, the `<JSON starts with predicate>`. */
    data class StartsWith(val whole: PathExpr, val initial: StartsWithInitial) : PathPredicate

    /** `( ... ) is unknown`, the `<JSON unknown predicate>`. */
    data class IsUnknown(val predicate: PathPredicate) : PathPredicate

    /** `! ( ... )`, the `<JSON boolean negation>`. */
    data class Not(val predicate: PathPredicate) : PathPredicate

    /** `p && q`, the `<JSON boolean conjunction>`. */
    data class And(val left: PathPredicate, val right: PathPredicate) : PathPredicate

    /** `p || q`, the `<JSON boolean disjunction>`. */
    data class Or(val left: PathPredicate, val right: PathPredicate) : PathPredicate
}

/** `<JSON starts with initial>`: a string literal or a named variable. */
internal sealed interface StartsWithInitial {
    data class Text(val value: String) : StartsWithInitial
    data class Variable(val name: String) : StartsWithInitial
}

/** `<JSON comp op>`. `!=` and `<>` are both [NE]. */
internal enum class CompOp { EQ, NE, LT, GT, LE, GE }

/** `<JSON method>`, other than `datetime`, which this implementation doesn't support yet. */
internal sealed interface ItemMethod {
    object Type : ItemMethod
    object Size : ItemMethod
    object Double : ItemMethod
    object Ceiling : ItemMethod
    object Floor : ItemMethod
    object Abs : ItemMethod
    object KeyValue : ItemMethod
    object BigInt : ItemMethod
    object Boolean : ItemMethod
    object Date : ItemMethod
    object Integer : ItemMethod
    object Number : ItemMethod
    object String : ItemMethod

    /** `decimal ( [ <precision> [ , <scale> ] ] )`. */
    data class Decimal(val precision: Int?, val scale: Int?) : ItemMethod

    /**
     * `time`, `time_tz`, `timestamp` or `timestamp_tz`, with an optional precision, as the grammar's
     * `#MethodDatetimePrecision`. Not `datetime`, which is the separate `.datetime([template])` method.
     */
    data class DatetimeWithPrecision(val kind: DatetimeKind, val precision: Int?) : ItemMethod
}

internal enum class DatetimeKind { TIME, TIME_TZ, TIMESTAMP, TIMESTAMP_TZ }
