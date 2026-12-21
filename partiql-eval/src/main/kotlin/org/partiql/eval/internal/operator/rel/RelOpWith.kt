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

package org.partiql.eval.internal.operator.rel

import org.partiql.eval.Environment
import org.partiql.eval.ExprRelation
import org.partiql.eval.ExprValue
import org.partiql.eval.Row
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum

/**
 * Evaluates a WITH clause (`RelWith`): its input, the query of the WITH clause, is evaluated in an environment whose
 * innermost frame holds the WITH list elements, by position. The planner resolves a reference to an element to a
 * variable of that frame, and types each element in the same frame, so an element also references the elements
 * before it, and the variables of the enclosing queries, by the same frame.
 *
 * Each element is evaluated at most once each time this is opened: when it is first referenced, or not at all if it
 * is not referenced. Since this is opened for each binding of an enclosing query, an element that references an
 * enclosing query is evaluated once per binding of that query.
 *
 * @property input the query of the WITH clause.
 * @property elements the representations of the WITH list elements, in order.
 */
internal class RelOpWith(
    private val input: ExprRelation,
    private val elements: List<ExprValue>,
) : ExprRelation {

    override fun open(env: Environment) {
        val values = Array<Datum>(elements.size) { Element(elements[it]) }
        val inner = env.push(Row(values))
        values.forEach { (it as Element).env = inner }
        input.open(inner)
    }

    override fun hasNext(): Boolean = input.hasNext()

    override fun next(): Row = input.next()

    override fun close() {
        input.close()
    }

    /**
     * The value of a WITH list element, evaluated the first time it is read by [force] (see
     * [org.partiql.eval.internal.operator.rex.ExprVar]). The result is materialized, so that every reference sees the
     * same rows and references can be iterated at the same time (e.g. a self-join). If the evaluation fails, every
     * read fails with the same exception.
     *
     * The other methods force the value too, so that this behaves as its value if it is read another way.
     */
    internal class Element(private val expr: ExprValue) : Datum {

        lateinit var env: Environment

        private var value: Datum? = null

        private var failure: Throwable? = null

        private var evaluating = false

        fun force(): Datum {
            value?.let { return it }
            failure?.let { throw it }
            // The planner resolves a reference to an element only within the elements after it, and the query.
            check(!evaluating) { "A WITH list element references itself" }
            evaluating = true
            return try {
                materialize(expr.eval(env)).also { value = it }
            } catch (t: Throwable) {
                failure = t
                throw t
            } finally {
                evaluating = false
            }
        }

        private fun materialize(datum: Datum): Datum = when (datum.type.code()) {
            PType.BAG -> Datum.bag(datum.toList())
            PType.ARRAY -> Datum.array(datum.toList())
            else -> datum
        }

        override fun getType(): PType = force().type

        override fun isNull(): Boolean = force().isNull

        override fun isMissing(): Boolean = force().isMissing

        override fun iterator(): MutableIterator<Datum> = force().iterator()

        override fun lower(): Datum = force().lower()

        override fun toString(): String = value?.toString() ?: "<WITH list element, not evaluated>"
    }
}
