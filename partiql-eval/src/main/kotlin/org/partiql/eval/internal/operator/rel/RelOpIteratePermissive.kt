package org.partiql.eval.internal.operator.rel

import org.partiql.eval.Environment
import org.partiql.eval.ExprRelation
import org.partiql.eval.ExprValue
import org.partiql.eval.Row
import org.partiql.eval.internal.helpers.DatumUtils.lowerSafe
import org.partiql.eval.internal.helpers.JsonValues
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum

internal class RelOpIteratePermissive(
    private val expr: ExprValue
) : ExprRelation {

    private lateinit var iterator: Iterator<Datum>
    private var index: Long = 0
    private var isIndexable: Boolean = true

    override fun open(env: Environment) {
        val r = expr.eval(env.push(Row())).lowerSafe()
        index = 0
        // Reset on every open: a lateral FROM reopens this operator for each outer row, and an earlier row that wasn't
        // an array must not turn off AT for a later one.
        isIndexable = true
        iterator = when (r.type.code()) {
            PType.BAG -> {
                isIndexable = false
                r.iterator()
            }
            PType.ARRAY -> r.iterator()
            else -> if (JsonValues.isArray(r)) r.iterator() else {
                isIndexable = false
                iterator { yield(r) }
            }
        }
    }

    override fun hasNext(): Boolean {
        return iterator.hasNext()
    }

    override fun next(): Row {
        val v = iterator.next()
        return when (isIndexable) {
            true -> {
                val i = index
                index += 1
                Row(arrayOf(v, Datum.bigint(i)))
            }
            false -> Row(arrayOf(v, Datum.missing()))
        }
    }

    override fun close() {}
}
