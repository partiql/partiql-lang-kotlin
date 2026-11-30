// ktlint-disable filename
@file:Suppress("ClassName")

package org.partiql.spi.function.builtins

import org.partiql.spi.function.Aggregation
import org.partiql.spi.function.Parameter
import org.partiql.spi.function.builtins.internal.AccumulatorMax
import org.partiql.spi.function.builtins.internal.AggOverloadSameType
import org.partiql.spi.types.PType

internal val Agg_MAX__INT8__INT8 = Aggregation.overload(

    name = "max",
    returns = PType.tinyint(),
    parameters = arrayOf(
        Parameter("value", PType.tinyint()),
    ),
    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__INT16__INT16 = Aggregation.overload(

    name = "max",
    returns = PType.smallint(),
    parameters = arrayOf(
        Parameter("value", PType.smallint()),
    ),
    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__INT32__INT32 = Aggregation.overload(

    name = "max",
    returns = PType.integer(),
    parameters = arrayOf(
        Parameter("value", PType.integer()),
    ),
    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__INT64__INT64 = Aggregation.overload(

    name = "max",
    returns = PType.bigint(),
    parameters = arrayOf(
        Parameter("value", PType.bigint()),
    ),
    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__NUMERIC__NUMERIC = Aggregation.overload(

    name = "max",
    returns = DefaultNumeric.NUMERIC,
    parameters = arrayOf(
        Parameter("value", DefaultNumeric.NUMERIC),
    ),
    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__DECIMAL_ARBITRARY__DECIMAL_ARBITRARY = Aggregation.overload(

    name = "max",
    returns = PType.decimal(38, 19),
    parameters = arrayOf(
        Parameter("value", PType.decimal(38, 19)), // TODO: Rewrite aggregations using new function modeling.
    ),

    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__FLOAT32__FLOAT32 = Aggregation.overload(

    name = "max",
    returns = PType.real(),
    parameters = arrayOf(
        Parameter("value", PType.real()),
    ),
    accumulator = ::AccumulatorMax,
)

internal val Agg_MAX__FLOAT64__FLOAT64 = Aggregation.overload(

    name = "max",
    returns = PType.doublePrecision(),
    parameters = arrayOf(
        Parameter("value", PType.doublePrecision()),
    ),
    accumulator = ::AccumulatorMax,
)

// SQL:2023 Subclause 10.9: the declared type of MIN/MAX is the declared type of the argument.

internal val Agg_MAX__CHAR__CHAR = AggOverloadSameType("max", PType.character(), ::AccumulatorMax)

internal val Agg_MAX__VARCHAR__VARCHAR = AggOverloadSameType("max", PType.varchar(), ::AccumulatorMax)

internal val Agg_MAX__STRING__STRING = AggOverloadSameType("max", PType.string(), ::AccumulatorMax)

internal val Agg_MAX__BOOL__BOOL = AggOverloadSameType("max", PType.bool(), ::AccumulatorMax)

internal val Agg_MAX__DATE__DATE = AggOverloadSameType("max", PType.date(), ::AccumulatorMax)

internal val Agg_MAX__TIME__TIME = AggOverloadSameType("max", PType.time(), ::AccumulatorMax)

internal val Agg_MAX__TIMEZ__TIMEZ = AggOverloadSameType("max", PType.timez(), ::AccumulatorMax)

internal val Agg_MAX__TIMESTAMP__TIMESTAMP = AggOverloadSameType("max", PType.timestamp(), ::AccumulatorMax)

internal val Agg_MAX__TIMESTAMPZ__TIMESTAMPZ = AggOverloadSameType("max", PType.timestampz(), ::AccumulatorMax)

internal val Agg_MAX__INTERVAL_YM__INTERVAL_YM = AggOverloadSameType("max", PType.intervalYearMonth(2), ::AccumulatorMax)

internal val Agg_MAX__INTERVAL_DT__INTERVAL_DT = AggOverloadSameType("max", PType.intervalDaySecond(2, 6), ::AccumulatorMax)

internal val Agg_MAX__ANY__ANY = Aggregation.overload(

    name = "max",
    returns = PType.dynamic(),
    parameters = arrayOf(
        Parameter("value", PType.dynamic()),
    ),
    accumulator = ::AccumulatorMax,
)
