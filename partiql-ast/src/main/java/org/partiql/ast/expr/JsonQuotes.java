package org.partiql.ast.expr;

import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.partiql.ast.AstEnum;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;

import java.util.Collections;
import java.util.List;

/**
 * The quotes behavior of {@code JSON_QUERY} (SQL:2023 Subclause 6.35): whether a single string result keeps its quotes.
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@EqualsAndHashCode(callSuper = false)
public final class JsonQuotes extends AstEnum {
    /**
     * {@code KEEP QUOTES}.
     */
    public static final int KEEP = 0;

    /**
     * {@code OMIT QUOTES}.
     */
    public static final int OMIT = 1;

    @NotNull
    public static JsonQuotes KEEP() {
        return new JsonQuotes(KEEP);
    }

    @NotNull
    public static JsonQuotes OMIT() {
        return new JsonQuotes(OMIT);
    }

    private final int code;

    private JsonQuotes(int code) {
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
            case KEEP: return "KEEP";
            case OMIT: return "OMIT";
            default: throw new IllegalStateException("Invalid JsonQuotes code: " + code);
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
