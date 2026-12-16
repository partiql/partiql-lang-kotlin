package org.partiql.spi.value;

import org.jetbrains.annotations.NotNull;
import org.partiql.spi.types.PType;

/**
 * This shall always be package-private (internal).
 */
class DatumString implements Datum {

    @NotNull
    private final String _value;

    @NotNull
    private final PType _type;

    DatumString(@NotNull String value, @NotNull PType type) {
        _value = value;
        _type = type;
    }

    @Override
    @NotNull
    public String getString() {
        return _value;
    }

    @NotNull
    @Override
    public PType getType() {
        return _type;
    }

    @Override
    public String toString() {
        return "DatumString{" +
                "_type=" + _type +
                ", _value='" + _value + '\'' +
                '}';
    }

    /**
     * The first {@code n} characters of {@code value}, counted as code points, so a supplementary character, such as
     * an emoji, counts once and is never split.
     */
    @NotNull
    static String firstCodePoints(@NotNull String value, int n) {
        if (value.length() <= n || value.codePointCount(0, value.length()) <= n) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, n));
    }
}
