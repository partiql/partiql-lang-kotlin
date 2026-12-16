package org.partiql.ast.expr;

import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.partiql.ast.AstEnum;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;

import java.util.Collections;
import java.util.List;

/**
 * An {@code ON EMPTY} or {@code ON ERROR} behavior of {@code JSON_VALUE}, {@code JSON_QUERY} or {@code JSON_EXISTS}
 * (SQL:2023 Subclauses 6.28, 6.35 and 8.23). {@code DEFAULT} carries its value expression; the other behaviors have none.
 * Which behaviors an operator takes is checked by the operator's node: {@code JSON_VALUE} takes {@code ERROR},
 * {@code NULL} and {@code DEFAULT}; {@code JSON_QUERY} takes {@code ERROR}, {@code NULL}, {@code EMPTY ARRAY} and
 * {@code EMPTY OBJECT}; {@code JSON_EXISTS} takes {@code TRUE}, {@code FALSE}, {@code UNKNOWN} and {@code ERROR}.
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@EqualsAndHashCode(callSuper = false)
public final class JsonBehavior extends AstEnum {
    /**
     * {@code ERROR}: raise the exception.
     */
    public static final int ERROR = 0;

    /**
     * {@code NULL}: the SQL null value.
     */
    public static final int NULL = 1;

    /**
     * {@code DEFAULT <value expression>}, in {@code JSON_VALUE}.
     */
    public static final int DEFAULT = 2;

    /**
     * {@code EMPTY ARRAY}, in {@code JSON_QUERY}.
     */
    public static final int EMPTY_ARRAY = 3;

    /**
     * {@code EMPTY OBJECT}, in {@code JSON_QUERY}.
     */
    public static final int EMPTY_OBJECT = 4;

    /**
     * {@code TRUE}, in {@code JSON_EXISTS}.
     */
    public static final int TRUE = 5;

    /**
     * {@code FALSE}, in {@code JSON_EXISTS}.
     */
    public static final int FALSE = 6;

    /**
     * {@code UNKNOWN}, in {@code JSON_EXISTS}.
     */
    public static final int UNKNOWN = 7;

    @NotNull
    public static JsonBehavior ERROR() {
        return new JsonBehavior(ERROR, null);
    }

    @NotNull
    public static JsonBehavior NULL() {
        return new JsonBehavior(NULL, null);
    }

    /**
     * {@code DEFAULT <value expression>}.
     * @param value the value expression.
     * @return the behavior.
     */
    @NotNull
    public static JsonBehavior DEFAULT(@NotNull Expr value) {
        return new JsonBehavior(DEFAULT, value);
    }

    @NotNull
    public static JsonBehavior EMPTY_ARRAY() {
        return new JsonBehavior(EMPTY_ARRAY, null);
    }

    @NotNull
    public static JsonBehavior EMPTY_OBJECT() {
        return new JsonBehavior(EMPTY_OBJECT, null);
    }

    @NotNull
    public static JsonBehavior TRUE() {
        return new JsonBehavior(TRUE, null);
    }

    @NotNull
    public static JsonBehavior FALSE() {
        return new JsonBehavior(FALSE, null);
    }

    @NotNull
    public static JsonBehavior UNKNOWN() {
        return new JsonBehavior(UNKNOWN, null);
    }

    private final int code;

    @Nullable
    private final Expr value;

    private JsonBehavior(int code, @Nullable Expr value) {
        if ((code == DEFAULT) != (value != null)) {
            throw new IllegalArgumentException("DEFAULT takes a value expression, and no other behavior does");
        }
        this.code = code;
        this.value = value;
    }

    /**
     * Checks that [behavior] is null or one an operator takes.
     * @throws IllegalArgumentException if it isn't.
     */
    static void check(@Nullable JsonBehavior behavior, @NotNull String clause, int... allowed) {
        if (behavior == null) return;
        for (int code : allowed) {
            if (behavior.code == code) return;
        }
        throw new IllegalArgumentException(behavior.name() + " is not a behavior of " + clause);
    }

    /**
     * @return the value expression of {@code DEFAULT}, or null for any other behavior.
     */
    @Nullable
    public Expr getValue() {
        return value;
    }

    @Override
    public int code() {
        return code;
    }

    @NotNull
    @Override
    public String name() {
        switch (code) {
            case ERROR: return "ERROR";
            case NULL: return "NULL";
            case DEFAULT: return "DEFAULT";
            case EMPTY_ARRAY: return "EMPTY_ARRAY";
            case EMPTY_OBJECT: return "EMPTY_OBJECT";
            case TRUE: return "TRUE";
            case FALSE: return "FALSE";
            case UNKNOWN: return "UNKNOWN";
            default: throw new IllegalStateException("Invalid JsonBehavior code: " + code);
        }
    }

    @NotNull
    @Override
    public List<AstNode> getChildren() {
        return value == null ? Collections.emptyList() : Collections.singletonList(value);
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return null;
    }
}
