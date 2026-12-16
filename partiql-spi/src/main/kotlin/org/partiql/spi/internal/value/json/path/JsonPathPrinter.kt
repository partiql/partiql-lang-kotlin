package org.partiql.spi.internal.value.json.path

import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.JsonKind

/**
 * Prints a [JsonPath] as an S-expression, such as `(lax (member $ "a"))`, for tests and debugging. Each node
 * prints as its kind followed by its parts, so the grouping that the parser chose is explicit.
 */
internal object JsonPathPrinter {

    fun print(path: JsonPath): String = buildString {
        append(if (path.strict) "(strict " else "(lax ")
        expr(path.expr)
        append(')')
    }

    private fun StringBuilder.expr(e: PathExpr) {
        when (e) {
            PathExpr.ContextVariable -> append("$")
            PathExpr.CurrentItem -> append("@")
            PathExpr.LastSubscript -> append("last")
            is PathExpr.NamedVariable -> append('$').append(e.name)
            is PathExpr.Literal -> literal(e.item)
            is PathExpr.Member -> {
                append("(member ")
                expr(e.base)
                append(' ')
                quoted(e.key)
                append(')')
            }
            is PathExpr.WildcardMember -> {
                append("(member ")
                expr(e.base)
                append(" *)")
            }
            is PathExpr.WildcardElements -> {
                append("(elements ")
                expr(e.base)
                append(" *)")
            }
            is PathExpr.Elements -> {
                append("(elements ")
                expr(e.base)
                for (s in e.subscripts) {
                    append(' ')
                    if (s.to == null) {
                        expr(s.from)
                    } else {
                        append("(to ")
                        expr(s.from)
                        append(' ')
                        expr(s.to)
                        append(')')
                    }
                }
                append(')')
            }
            is PathExpr.Filter -> {
                append("(filter ")
                expr(e.base)
                append(' ')
                predicate(e.predicate)
                append(')')
            }
            is PathExpr.Method -> {
                append("(method ")
                expr(e.base)
                append(' ').append(method(e.method)).append(')')
            }
            is PathExpr.Unary -> {
                append(if (e.op == UnaryOp.PLUS) "(+ " else "(- ")
                expr(e.operand)
                append(')')
            }
            is PathExpr.Binary -> {
                val op = when (e.op) {
                    BinaryOp.ADD -> "+"
                    BinaryOp.SUBTRACT -> "-"
                    BinaryOp.MULTIPLY -> "*"
                    BinaryOp.DIVIDE -> "/"
                    BinaryOp.MODULO -> "%"
                }
                append('(').append(op).append(' ')
                expr(e.left)
                append(' ')
                expr(e.right)
                append(')')
            }
        }
    }

    private fun StringBuilder.predicate(p: PathPredicate) {
        when (p) {
            is PathPredicate.Exists -> {
                append("(exists ")
                expr(p.expr)
                append(')')
            }
            is PathPredicate.Comparison -> {
                val op = when (p.op) {
                    CompOp.EQ -> "=="
                    CompOp.NE -> "!="
                    CompOp.LT -> "<"
                    CompOp.GT -> ">"
                    CompOp.LE -> "<="
                    CompOp.GE -> ">="
                }
                append('(').append(op).append(' ')
                expr(p.left)
                append(' ')
                expr(p.right)
                append(')')
            }
            is PathPredicate.StartsWith -> {
                append("(starts_with ")
                expr(p.whole)
                append(' ')
                when (val i = p.initial) {
                    is StartsWithInitial.Text -> quoted(i.value)
                    is StartsWithInitial.Variable -> append('$').append(i.name)
                }
                append(')')
            }
            is PathPredicate.IsUnknown -> {
                append("(is_unknown ")
                predicate(p.predicate)
                append(')')
            }
            is PathPredicate.Not -> {
                append("(! ")
                predicate(p.predicate)
                append(')')
            }
            is PathPredicate.And -> {
                append("(&& ")
                predicate(p.left)
                append(' ')
                predicate(p.right)
                append(')')
            }
            is PathPredicate.Or -> {
                append("(|| ")
                predicate(p.left)
                append(' ')
                predicate(p.right)
                append(')')
            }
        }
    }

    private fun method(m: ItemMethod): String = when (m) {
        ItemMethod.Type -> "type"
        ItemMethod.Size -> "size"
        ItemMethod.Double -> "double"
        ItemMethod.Ceiling -> "ceiling"
        ItemMethod.Floor -> "floor"
        ItemMethod.Abs -> "abs"
        ItemMethod.KeyValue -> "keyvalue"
        ItemMethod.BigInt -> "bigint"
        ItemMethod.Boolean -> "boolean"
        ItemMethod.Date -> "date"
        ItemMethod.Integer -> "integer"
        ItemMethod.Number -> "number"
        ItemMethod.String -> "string"
        is ItemMethod.Decimal -> "decimal" + listOfNotNull(m.precision, m.scale).joinToString(",", "(", ")")
        is ItemMethod.DatetimeWithPrecision -> m.kind.name.lowercase() + "(" + (m.precision?.toString() ?: "") + ")"
    }

    /** A literal prints as its type and value, such as `(decimal(2, 1) 1.5)` or `(string "a")`. */
    private fun StringBuilder.literal(item: Datum) {
        if (item.jsonKind == JsonKind.NULL) {
            append("null")
            return
        }
        val v = item.jsonScalar
        append('(').append(v.type.toString().lowercase()).append(' ')
        when (v.type.code()) {
            PType.STRING -> quoted(v.string)
            PType.BOOL -> append(v.boolean)
            PType.INTEGER -> append(v.int)
            PType.BIGINT -> append(v.long)
            PType.DOUBLE -> append(v.double)
            PType.DECIMAL -> append(v.bigDecimal.toPlainString())
            else -> error("unexpected literal type ${v.type}")
        }
        append(')')
    }

    private fun StringBuilder.quoted(s: String) {
        append('"')
        for (c in s) {
            when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' || c.code in 0x7F..0x9F || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }
}
