package org.partiql.spi.types;

import java.util.Objects;

/**
 * Relevant to only {@link PType#DECIMAL} and {@link PType#NUMERIC}.
 */
class PTypeDecimal extends PType {
    final int _precision;
    final int _scale;

    PTypeDecimal(int code, int precision, int scale) {
        super(code);
        // SQL:2023 Part 2 (Foundation):
        // - 4.5: precision P is a positive integer and scale S is a non-negative integer.
        // - 6.1 Syntax Rule 23: <precision> shall be greater than 0.
        // - 6.1 Syntax Rule 25: <scale> shall not be greater than <precision>.
        if (precision < 1) {
            throw new IllegalArgumentException(
                name() + " precision (" + precision + ") must be greater than 0."
            );
        }
        if (scale < 0 || scale > precision) {
            throw new IllegalArgumentException(
                name() + " scale (" + scale + ") must be between 0 and precision (" + precision + "), inclusive."
            );
        }
        _precision = precision;
        _scale = scale;
    }

    public int getPrecision() {
        return _precision;
    }

    @Override
    public int getScale() {
        return _scale;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PType)) return false;
        return ((PType) o).code() == code() && _precision == ((PType) o).getPrecision() && _scale == ((PType) o).getScale();
    }

    @Override
    public String toString() {
        return name() + "(" + _precision + ", " + _scale + ")";
    }

    @Override
    public int hashCode() {
        return Objects.hash(PType.DECIMAL, _precision, _scale);
    }
}
