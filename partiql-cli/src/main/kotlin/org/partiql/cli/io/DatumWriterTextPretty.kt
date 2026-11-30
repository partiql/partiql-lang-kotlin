package org.partiql.cli.io

import org.joda.time.DateTimeConstants.SECONDS_PER_HOUR
import org.joda.time.DateTimeConstants.SECONDS_PER_MINUTE
import org.partiql.spi.types.IntervalCode
import org.partiql.spi.types.PType
import org.partiql.spi.value.Datum
import org.partiql.spi.value.DatumWriter
import org.partiql.spi.value.JsonKind
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.math.absoluteValue

class DatumWriterTextPretty(
    private val stream: Appendable,
    private val indent: String = INDENT
) : DatumWriter {

    private val out = IndentStream(stream)

    companion object {
        private const val INDENT = "  "
        private val DATETIME_CODES = setOf(PType.DATE, PType.TIME, PType.TIMEZ, PType.TIMESTAMP, PType.TIMESTAMPZ)
    }

    override fun close() {}

    /**
     * Text format
     *
     * @param indent Index prefix
     * @param prefix Prefix to print before each line
     * @param ignoreNext Ignore printing the next line's prefix
     */
    private data class Format(
        val indent: String = INDENT,
        val prefix: String = "",
        var ignoreNext: Boolean = false
    ) {
        fun nest() = copy(prefix = prefix + indent, ignoreNext = false)
        fun nest(ignoreFirstLine: Boolean) = copy(prefix = prefix + indent, ignoreNext = ignoreFirstLine)
    }

    override fun write(datum: Datum?): DatumWriter {
        val format = Format(indent)
        if (datum == null) {
            return this
        }
        write(datum, format)
        return this
    }

    private fun write(datum: Datum, format: Format?) {
        // NULL
        if (datum.isNull) {
            format(format) { writeScalar("null") }
            return
        }

        // MISSING
        if (datum.isMissing) {
            format(format) { writeScalar("missing") }
            return
        }

        // Print data according to type
        val dType = datum.type
        when (val dTypeCode = dType.code()) {
            PType.DYNAMIC -> error("The dynamic type should never be encountered at runtime.")
            PType.BOOL -> format(format) { writeScalar(datum.boolean) }
            PType.TINYINT -> format(format) { writeScalar(datum.byte) }
            PType.SMALLINT -> format(format) { writeScalar(datum.short) }
            PType.INTEGER -> format(format) { writeScalar(datum.int) }
            PType.BIGINT -> format(format) { writeScalar(datum.long) }
            PType.NUMERIC, PType.DECIMAL -> format(format) { writeScalar(datum.bigDecimal) }
            PType.REAL -> format(format) { writeScalar(datum.float) }
            PType.DOUBLE -> format(format) { writeScalar(datum.double) }
            PType.CHAR, PType.VARCHAR, PType.STRING -> format(format) { writeString(datum.string) }
            PType.BLOB -> format(format) { writeBlob(datum) } // TODO: What is the correct way to write these?
            PType.CLOB -> format(format) { writeClob(datum) } // TODO: What is the correct way to write these?
            PType.DATE -> format(format) { writeDate(datum) }
            PType.TIME -> format(format) { writeTime(datum) }
            PType.TIMEZ -> format(format) { writeTimez(datum) }
            PType.TIMESTAMP -> format(format) { writeTimestamp(datum) }
            PType.TIMESTAMPZ -> format(format) { writeTimestampz(datum) }
            PType.ARRAY -> writeCollection(datum, format, "[", "]")
            PType.BAG -> writeCollection(datum, format, "<<", ">>")
            PType.ROW, PType.STRUCT -> writeStructure(datum, format)
            PType.MAP -> writeMap(datum, format)
            PType.UNKNOWN -> error("The unknown type should not be encountered here.")
            PType.VARIANT -> format(format) { writeVariant(datum) }
            PType.INTERVAL_YM, PType.INTERVAL_DT -> format(format) { writeInterval(datum) }
            @Suppress("DEPRECATION") PType.JSON -> format(format) { writeJson(datum) }
            else -> error("Unknown type: $dTypeCode")
        }
    }

    private fun format(format: Format?, block: () -> Unit) {
        if (format != null) {
            if (format.ignoreNext) {
                format.ignoreNext = false
            } else {
                this.out.print(format.prefix)
            }
        }
        block.invoke()
    }

    private fun writeTime(datum: Datum) {
        this.out.print("TIME '")
        this.out.print(timeText(datum.localTime))
        this.out.print("'")
    }

    private fun writeTimez(datum: Datum) {
        this.out.print("TIME '")
        this.out.print(timeText(datum.offsetTime.toLocalTime()) + offsetText(datum.offsetTime.offset))
        this.out.print("'")
    }

    private fun writeTimestamp(datum: Datum) {
        this.out.print("TIMESTAMP '")
        this.out.print(datum.localDateTime.toLocalDate().toString() + " " + timeText(datum.localDateTime.toLocalTime()))
        this.out.print("'")
    }

    private fun writeVariant(datum: Datum) {
        this.out.print("`")
        this.out.print(String(datum.pack(Charsets.UTF_8), Charsets.UTF_8))
        this.out.print("`")
    }

    private fun writeTimestampz(datum: Datum) {
        this.out.print("TIMESTAMP '")
        val t = datum.offsetDateTime
        this.out.print(t.toLocalDate().toString() + " " + timeText(t.toLocalTime()) + offsetText(t.offset))
        this.out.print("'")
    }

    /**
     * A time as the parser reads it back. `LocalTime.toString()` leaves out zero seconds, as in `05:02`, which the
     * parser rejects, so the seconds are always written.
     */
    private fun timeText(time: LocalTime): String = time.toString().let { if (time.second == 0 && time.nano == 0) "$it:00" else it }

    /** An offset as `+hh:mm`. `ZoneOffset.toString()` writes UTC as `Z`, which the parser rejects. */
    private fun offsetText(offset: ZoneOffset): String = if (offset == ZoneOffset.UTC) "+00:00" else offset.toString()

    private fun writeDate(datum: Datum) {
        this.out.print("DATE '")
        this.out.print(datum.localDate.toString())
        this.out.print("'")
    }

    private fun writeScalar(value: Any) {
        this.out.print(value.toString())
    }

    private fun writeBlob(datum: Datum) {
        this.out.print("BLOB '")
        this.out.print(datum.bytes.toString(Charsets.UTF_8))
        this.out.print("'")
    }

    private fun writeClob(datum: Datum) {
        // There is no CLOB literal in PartiQL, so emit a CAST over a string literal, which round-trips.
        // CLOB is byte-backed; decode the UTF-8 bytes to get the character content.
        this.out.print("CAST(")
        writeString(datum.bytes.toString(Charsets.UTF_8))
        this.out.print(" AS CLOB)")
    }

    private fun writeString(value: String) {
        this.out.print("'")
        this.out.print(value.replace("'", "''"))
        this.out.print("'")
    }

    /**
     * Writes a value of type JSON as PartiQL that builds it again: `JSON('...')` with its JSON text. JSON text can't
     * hold a datetime, so an item that holds one is written with JSON_SCALAR, JSON_ARRAY and JSON_OBJECT instead,
     * which keep each datetime, null and repeated key.
     */
    @Suppress("DEPRECATION")
    private fun writeJson(datum: Datum) {
        if (!holdsDatetime(datum)) {
            this.out.print("JSON(")
            writeString(StringBuilder().also { appendJsonText(it, datum) }.toString())
            this.out.print(")")
            return
        }
        when (datum.jsonKind) {
            JsonKind.SCALAR -> {
                this.out.print("JSON_SCALAR(")
                write(datum.jsonScalar, null)
                this.out.print(")")
            }
            JsonKind.ARRAY -> {
                this.out.print("JSON_ARRAY(")
                datum.forEachIndexed { i, e ->
                    if (i > 0) this.out.print(", ")
                    writeJson(e)
                }
                this.out.print(" NULL ON NULL RETURNING JSON)") // NULL ON NULL keeps an SQL/JSON null element
            }
            JsonKind.OBJECT -> {
                this.out.print("JSON_OBJECT(")
                datum.fields.asSequence().forEachIndexed { i, f ->
                    if (i > 0) this.out.print(", ")
                    writeString(f.name)
                    this.out.print(" : ")
                    writeJson(f.value)
                }
                this.out.print(" RETURNING JSON)")
            }
            else -> error("An SQL/JSON null holds no datetime")
        }
    }

    @Suppress("DEPRECATION")
    private fun holdsDatetime(datum: Datum): Boolean = when (datum.jsonKind) {
        JsonKind.SCALAR -> datum.jsonScalar.type.code() in DATETIME_CODES
        JsonKind.ARRAY -> datum.any { holdsDatetime(it) }
        JsonKind.OBJECT -> datum.fields.asSequence().any { holdsDatetime(it.value) }
        else -> false
    }

    /**
     * The JSON text of an item that holds no datetime. A number of type DOUBLE PRECISION gets an exponent, so it reads
     * back as DOUBLE PRECISION and not as an exact number.
     */
    @Suppress("DEPRECATION")
    private fun appendJsonText(sb: StringBuilder, datum: Datum) {
        when (datum.jsonKind) {
            JsonKind.NULL -> sb.append("null")
            JsonKind.ARRAY -> {
                sb.append('[')
                datum.forEachIndexed { i, e ->
                    if (i > 0) sb.append(", ")
                    appendJsonText(sb, e)
                }
                sb.append(']')
            }
            JsonKind.OBJECT -> {
                sb.append('{')
                datum.fields.asSequence().forEachIndexed { i, f ->
                    if (i > 0) sb.append(", ")
                    appendJsonString(sb, f.name)
                    sb.append(": ")
                    appendJsonText(sb, f.value)
                }
                sb.append('}')
            }
            else -> {
                val v = datum.jsonScalar
                when (v.type.code()) {
                    PType.BOOL -> sb.append(v.boolean)
                    PType.TINYINT -> sb.append(v.byte)
                    PType.SMALLINT -> sb.append(v.short)
                    PType.INTEGER -> sb.append(v.int)
                    PType.BIGINT -> sb.append(v.long)
                    PType.NUMERIC, PType.DECIMAL -> sb.append(v.bigDecimal.toPlainString())
                    PType.REAL, PType.DOUBLE -> {
                        val d = v.double.toString()
                        sb.append(if ('E' in d) d else d + "e0")
                    }
                    PType.CHAR, PType.VARCHAR, PType.STRING -> appendJsonString(sb, v.string)
                    else -> error("Unexpected SQL/JSON scalar type: ${v.type}")
                }
            }
        }
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    private fun writeCollection(datum: Datum, format: Format?, prefix: String, postfix: String) {
        // Print prefix
        format(format) {
            this.out.print(prefix)
        }
        // Get element data, and print postfix if empty (and return)
        val iterator = datum.iterator()
        if (!iterator.hasNext()) {
            this.out.print(postfix)
            return
        }
        this.out.println()
        // Print elements and postfix
        val newFormat = format?.nest()
        var hasNext = iterator.hasNext()
        while (hasNext) {
            write(iterator.next(), newFormat)
            hasNext = iterator.hasNext()
            if (hasNext) {
                this.out.print(",")
            }
            this.out.println()
        }
        format(format) {
            this.out.print(postfix)
        }
    }

    private fun writeStructure(datum: Datum, format: Format?) {
        // Print prefix
        format(format) {
            this.out.print("{")
        }
        // Get fields data, and print postfix if empty (and return)
        if (!datum.fields.hasNext()) {
            this.out.print("}")
            return
        }
        this.out.println()
        // Print fields and postfix
        val iterator = datum.fields
        val fieldFormat = format?.nest(false)
        while (iterator.hasNext()) {
            val field = iterator.next()
            format(fieldFormat) {
                this.out.print("'")
                this.out.print(field.name)
                this.out.print("'")
                this.out.print(": ")
                val valueFormat = format?.nest(true)
                write(field.value, valueFormat)
                val separator = if (iterator.hasNext()) "," else ""
                this.out.println(separator)
            }
        }
        format(format) {
            this.out.print("}")
        }
    }

    private fun writeMap(datum: Datum, format: Format?) {
        format(format) {
            this.out.print("MAP {")
        }
        if (!datum.entries.hasNext()) {
            this.out.print("}")
            return
        }
        this.out.println()
        val iterator = datum.entries
        val fieldFormat = format?.nest(false)
        while (iterator.hasNext()) {
            val entry = iterator.next()
            format(fieldFormat) {
                val keyFormat = format?.nest(true)
                write(entry.key, keyFormat)
                this.out.print(": ")
                val valueFormat = format?.nest(true)
                write(entry.value, valueFormat)
                val separator = if (iterator.hasNext()) "," else ""
                this.out.println(separator)
            }
        }
        format(format) {
            this.out.print("}")
        }
    }

    private fun writeInterval(datum: Datum) {
        this.out.print("INTERVAL ")
        val type = datum.type
        when (type.intervalCode) {
            IntervalCode.YEAR -> {
                this.out.print("'")
                this.out.print(datum.years)
                this.out.print("' YEAR (")
                this.out.print(type.precision)
                this.out.print(")")
            }
            IntervalCode.MONTH -> {
                this.out.print("'")
                this.out.print(datum.totalMonths)
                this.out.print("' MONTH (")
                this.out.print(type.precision)
                this.out.print(")")
            }
            IntervalCode.DAY -> {
                this.out.print("'")
                this.out.print(datum.days)
                this.out.print("' DAY (")
                this.out.print(type.precision)
                this.out.print(")")
            }
            IntervalCode.HOUR -> {
                this.out.print("'")
                this.out.print(datum.totalSeconds / SECONDS_PER_HOUR)
                this.out.print("' HOUR (")
                this.out.print(type.precision)
                this.out.print(")")
            }
            IntervalCode.MINUTE -> {
                this.out.print("'")
                this.out.print(datum.totalSeconds / SECONDS_PER_MINUTE)
                this.out.print("' MINUTE (")
                this.out.print(type.precision)
                this.out.print(")")
            }
            IntervalCode.SECOND -> {
                this.out.print("'")
                if (datum.totalSeconds < 0 || datum.nanos < 0) {
                    this.out.print("-")
                }
                this.out.print(datum.totalSeconds.absoluteValue)
                this.out.print(fractionalSeconds(datum.nanos.absoluteValue, type.fractionalPrecision))
                this.out.print("' SECOND (")
                this.out.print(type.precision)
                this.out.print(", ")
                this.out.print(type.fractionalPrecision)
                this.out.print(")")
            }
            IntervalCode.YEAR_MONTH -> {
                this.out.print("'")
                if (datum.totalMonths < 0) {
                    this.out.print("-")
                }
                this.out.print(datum.years.absoluteValue)
                this.out.print("-")
                this.out.print(datum.months.absoluteValue)
                this.out.print("' YEAR (")
                this.out.print(type.precision)
                this.out.print(") TO MONTH")
            }
            IntervalCode.DAY_HOUR -> {
                this.out.print("'")
                if (datum.totalSeconds < 0) {
                    this.out.print("-")
                }
                this.out.print(datum.days.absoluteValue)
                this.out.print(" ")
                this.out.print(datum.hours.absoluteValue)
                this.out.print("' DAY (")
                this.out.print(type.precision)
                this.out.print(") TO HOUR")
            }
            IntervalCode.DAY_MINUTE -> {
                this.out.print("'")
                if (datum.totalSeconds < 0) {
                    this.out.print("-")
                }
                this.out.print(datum.days.absoluteValue)
                this.out.print(" ")
                this.out.print(datum.hours.absoluteValue)
                this.out.print(":")
                this.out.print(datum.minutes.absoluteValue)
                this.out.print("' DAY (")
                this.out.print(type.precision)
                this.out.print(") TO MINUTE")
            }
            IntervalCode.DAY_SECOND -> {
                this.out.print("'")
                if (datum.totalSeconds < 0 || datum.nanos < 0) {
                    this.out.print("-")
                }
                this.out.print(datum.days.absoluteValue)
                this.out.print(" ")
                this.out.print(datum.hours.absoluteValue)
                this.out.print(":")
                this.out.print(datum.minutes.absoluteValue)
                this.out.print(":")
                this.out.print(datum.seconds.absoluteValue)
                this.out.print(fractionalSeconds(datum.nanos.absoluteValue, type.fractionalPrecision))
                this.out.print("' DAY (")
                this.out.print(type.precision)
                this.out.print(") TO SECOND (")
                this.out.print(type.fractionalPrecision)
                this.out.print(")")
            }
            IntervalCode.HOUR_MINUTE -> {
                this.out.print("'")
                if (datum.totalSeconds < 0) {
                    this.out.print("-")
                }
                this.out.print((datum.totalSeconds / SECONDS_PER_HOUR).absoluteValue)
                this.out.print(":")
                this.out.print(datum.minutes.absoluteValue)
                this.out.print("' HOUR (")
                this.out.print(type.precision)
                this.out.print(") TO MINUTE")
            }
            IntervalCode.HOUR_SECOND -> {
                this.out.print("'")
                if (datum.totalSeconds < 0 || datum.nanos < 0) {
                    this.out.print("-")
                }
                this.out.print((datum.totalSeconds / SECONDS_PER_HOUR).absoluteValue)
                this.out.print(":")
                this.out.print(datum.minutes.absoluteValue)
                this.out.print(":")
                this.out.print(datum.seconds.absoluteValue)
                this.out.print(fractionalSeconds(datum.nanos.absoluteValue, type.fractionalPrecision))
                this.out.print("' HOUR (")
                this.out.print(type.precision)
                this.out.print(") TO SECOND (")
                this.out.print(type.fractionalPrecision)
                this.out.print(")")
            }
            IntervalCode.MINUTE_SECOND -> {
                this.out.print("'")
                if (datum.totalSeconds < 0 || datum.nanos < 0) {
                    this.out.print("-")
                }
                this.out.print((datum.totalSeconds / SECONDS_PER_MINUTE).absoluteValue)
                this.out.print(":")
                this.out.print(datum.seconds.absoluteValue)
                this.out.print(fractionalSeconds(datum.nanos.absoluteValue, type.fractionalPrecision))
                this.out.print("' MINUTE (")
                this.out.print(type.precision)
                this.out.print(") TO SECOND (")
                this.out.print(type.fractionalPrecision)
                this.out.print(")")
            }
            else -> throw IllegalArgumentException("Unsupported interval descriptor: ${type.intervalCode}")
        }
    }

    private fun fractionalSeconds(value: Int, scale: Int): String {
        val nanoLength = 9
        return buildString {
            append(".")
            if (scale == 0) {
                return@buildString
            }
            val paddedValue = value.toString().padStart(nanoLength, '0')
            append(paddedValue.substring(0, minOf(scale, paddedValue.length)))
        }
    }

    private class IndentStream(private val out: Appendable) {
        fun print(value: Any?) {
            this.out.append(value.toString())
        }

        fun println() {
            this.out.appendLine()
        }

        fun println(value: Any?) {
            this.out.appendLine(value.toString())
        }
    }
}
