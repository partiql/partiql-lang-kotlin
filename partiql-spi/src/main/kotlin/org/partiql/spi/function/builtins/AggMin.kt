// ktlint-disable filename
@file:Suppress("ClassName")

package org.partiql.spi.function.builtins

import org.partiql.spi.function.Aggregation
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.builtins.internal.AccumulatorMin
import org.partiql.spi.function.builtins.internal.AggOverloadSameType
import org.partiql.spi.types.PType

internal val Agg_MIN__INT8__INT8 = Aggregation.overload(
    name = "min",
    returns = PType.tinyint(),
    parameters = arrayOf(
        Parameter("value", PType.tinyint()),
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__INT16__INT16 = Aggregation.overload(
    name = "min",
    returns = PType.smallint(),
    parameters = arrayOf(
        Parameter("value", PType.smallint()),
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__INT32__INT32 = Aggregation.overload(
    name = "min",
    returns = PType.integer(),
    parameters = arrayOf(
        Parameter("value", PType.integer()),
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__INT64__INT64 = Aggregation.overload(
    name = "min",
    returns = PType.bigint(),
    parameters = arrayOf(
        Parameter("value", PType.bigint()),
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__INT__INT = Aggregation.overload(
    name = "min",
    returns = DefaultNumeric.NUMERIC,
    parameters = arrayOf(
        Parameter("value", DefaultNumeric.NUMERIC), // TODO: Rewrite aggregations using new function modeling.
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__DECIMAL_ARBITRARY__DECIMAL_ARBITRARY = Aggregation.overload(
    name = "min",
    returns = PType.decimal(38, 19),
    parameters = arrayOf(
        Parameter("value", PType.decimal(38, 19)), // TODO: Rewrite aggregations using new function modeling.
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__FLOAT32__FLOAT32 = Aggregation.overload(
    name = "min",
    returns = PType.real(),
    parameters = arrayOf(
        Parameter("value", PType.real()),
    ),
    accumulator = ::AccumulatorMin,
)

internal val Agg_MIN__FLOAT64__FLOAT64 = Aggregation.overload(
    name = "min",
    returns = PType.doublePrecision(),
    parameters = arrayOf(
        Parameter("value", PType.doublePrecision()),
    ),
    accumulator = ::AccumulatorMin,
)

// SQL:2023 Subclause 10.9: the declared type of MIN/MAX is the declared type of the argument.

internal val Agg_MIN__CHAR__CHAR = AggOverloadSameType("min", PType.character(), ::AccumulatorMin)

internal val Agg_MIN__VARCHAR__VARCHAR = AggOverloadSameType("min", PType.varchar(), ::AccumulatorMin)

internal val Agg_MIN__STRING__STRING = AggOverloadSameType("min", PType.string(), ::AccumulatorMin)

internal val Agg_MIN__BOOL__BOOL = AggOverloadSameType("min", PType.bool(), ::AccumulatorMin)

internal val Agg_MIN__DATE__DATE = AggOverloadSameType("min", PType.date(), ::AccumulatorMin)

internal val Agg_MIN__TIME__TIME = AggOverloadSameType("min", PType.time(), ::AccumulatorMin)

internal val Agg_MIN__TIMEZ__TIMEZ = AggOverloadSameType("min", PType.timez(), ::AccumulatorMin)

internal val Agg_MIN__TIMESTAMP__TIMESTAMP = AggOverloadSameType("min", PType.timestamp(), ::AccumulatorMin)

internal val Agg_MIN__TIMESTAMPZ__TIMESTAMPZ = AggOverloadSameType("min", PType.timestampz(), ::AccumulatorMin)

internal val Agg_MIN__INTERVAL_YM__INTERVAL_YM = AggOverloadSameType("min", PType.intervalYearMonth(2), ::AccumulatorMin)

internal val Agg_MIN__INTERVAL_DT__INTERVAL_DT = AggOverloadSameType("min", PType.intervalDaySecond(2, 6), ::AccumulatorMin)

internal val Agg_MIN__ANY__ANY = Aggregation.overload(
    name = "min",
    returns = PType.dynamic(),
    parameters = arrayOf(
        Parameter("value", PType.dynamic()),
    ),
    accumulator = ::AccumulatorMin,
)
