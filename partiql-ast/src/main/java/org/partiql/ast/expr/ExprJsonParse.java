package org.partiql.ast.expr;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;

import java.util.ArrayList;
import java.util.List;

/**
 * Represents SQL's JSON parse special form, {@code JSON(text [FORMAT JSON] [WITH | WITHOUT UNIQUE [KEYS]])}
 * (SQL:2023, Subclause 6.40), as the JSON type RFC (partiql/partiql-lang#107) specifies it. It turns JSON text into a
 * value of type JSON. E.g. {@code JSON('{"a": 1}' WITH UNIQUE KEYS)}.
 * <p>
 * {@code FORMAT JSON} is not kept: it is the default and only format, so it changes nothing. An input clause that
 * does change something, such as {@code ENCODING} for a binary input, will be added as its own field once the RFC
 * specifies it.
 * </p>
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@Builder(builderClassName = "Builder")
@EqualsAndHashCode(callSuper = false)
public final class ExprJsonParse extends Expr {
    @NotNull
    private final Expr value;

    private final boolean uniqueKeys;

    /**
     * @param value the expression that gives the JSON text
     * @param uniqueKeys true for {@code WITH UNIQUE KEYS}, false for {@code WITHOUT UNIQUE KEYS} or no clause
     */
    public ExprJsonParse(@NotNull Expr value, boolean uniqueKeys) {
        this.value = value;
        this.uniqueKeys = uniqueKeys;
    }

    @Override
    @NotNull
    public List<AstNode> getChildren() {
        List<AstNode> kids = new ArrayList<>();
        kids.add(value);
        return kids;
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return visitor.visitExprJsonParse(this, ctx);
    }

    /**
     * @return the expression that gives the JSON text
     */
    @NotNull
    public Expr getValue() {
        return this.value;
    }

    /**
     * @return true for {@code WITH UNIQUE KEYS}: a repeated key in any object makes the text invalid
     */
    public boolean isUniqueKeys() {
        return this.uniqueKeys;
    }
}
