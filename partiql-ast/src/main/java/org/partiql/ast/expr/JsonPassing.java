package org.partiql.ast.expr;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;
import org.partiql.ast.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * One argument of the {@code PASSING} clause of {@code JSON_VALUE}, {@code JSON_QUERY} or {@code JSON_EXISTS}
 * (SQL:2023 Subclause 10.14): {@code value [FORMAT JSON] AS name}, which binds the path variable {@code $name}.
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@Builder(builderClassName = "Builder")
@EqualsAndHashCode(callSuper = false)
public final class JsonPassing extends AstNode {
    @NotNull
    private final Expr value;

    private final boolean formatJson;

    @NotNull
    private final Identifier.Simple name;

    /**
     * @param value the value
     * @param formatJson true for {@code FORMAT JSON}: a string value is JSON text
     * @param name the name, as written
     */
    public JsonPassing(@NotNull Expr value, boolean formatJson, @NotNull Identifier.Simple name) {
        this.value = value;
        this.formatJson = formatJson;
        this.name = name;
    }

    @Override
    @NotNull
    public List<AstNode> getChildren() {
        List<AstNode> kids = new ArrayList<>();
        kids.add(value);
        kids.add(name);
        return kids;
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return visitor.visitJsonPassing(this, ctx);
    }

    /**
     * @return the value
     */
    @NotNull
    public Expr getValue() {
        return this.value;
    }

    /**
     * @return true for {@code FORMAT JSON}: a string value is JSON text
     */
    public boolean isFormatJson() {
        return this.formatJson;
    }

    /**
     * @return the name, as written
     */
    @NotNull
    public Identifier.Simple getName() {
        return this.name;
    }
}
