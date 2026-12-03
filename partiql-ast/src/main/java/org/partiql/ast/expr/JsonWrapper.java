package org.partiql.ast.expr;

import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.partiql.ast.AstEnum;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;

import java.util.Collections;
import java.util.List;

/**
 * The wrapper behavior of {@code JSON_QUERY} (SQL:2023 Subclause 6.35): whether the items are wrapped in an array.
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@EqualsAndHashCode(callSuper = false)
public final class JsonWrapper extends AstEnum {
    /**
     * {@code WITHOUT [ARRAY] WRAPPER}.
     */
    public static final int WITHOUT = 0;

    /**
     * {@code WITH CONDITIONAL [ARRAY] WRAPPER}.
     */
    public static final int CONDITIONAL = 1;

    /**
     * {@code WITH [UNCONDITIONAL] [ARRAY] WRAPPER}.
     */
    public static final int UNCONDITIONAL = 2;

    @NotNull
    public static JsonWrapper WITHOUT() {
        return new JsonWrapper(WITHOUT);
    }

    @NotNull
    public static JsonWrapper CONDITIONAL() {
        return new JsonWrapper(CONDITIONAL);
    }

    @NotNull
    public static JsonWrapper UNCONDITIONAL() {
        return new JsonWrapper(UNCONDITIONAL);
    }

    private final int code;

    private JsonWrapper(int code) {
        this.code = code;
    }

    @Override
    public int code() {
        return code;
    }

    @NotNull
    @Override
    public String name() {
        switch (code) {
            case WITHOUT: return "WITHOUT";
            case CONDITIONAL: return "CONDITIONAL";
            case UNCONDITIONAL: return "UNCONDITIONAL";
            default: throw new IllegalStateException("Invalid JsonWrapper code: " + code);
        }
    }

    @NotNull
    @Override
    public List<AstNode> getChildren() {
        return Collections.emptyList();
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return null;
    }
}
