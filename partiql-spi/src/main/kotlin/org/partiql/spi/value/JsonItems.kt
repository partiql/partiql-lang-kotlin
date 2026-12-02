package org.partiql.spi.value

/** Access to SQL/JSON items that [Datum] doesn't offer, for code in this module. */
internal object JsonItems {

    /**
     * The elements of an array item, as a list. An item that [Datum.jsonArray] made is read without a copy, so a
     * subscript costs O(1); any other array is copied.
     */
    fun elements(array: Datum): List<Datum> =
        if (array is DatumJson) array.elements() else array.iterator().asSequence().toList()
}
