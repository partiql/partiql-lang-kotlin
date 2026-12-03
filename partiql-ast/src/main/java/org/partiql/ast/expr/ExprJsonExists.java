package org.partiql.ast.expr;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;

import java.util.ArrayList;
import java.util.List;

/**
 * Represents SQL's {@code JSON_EXISTS} (SQL:2023 Subclause 8.23), as the JSON type RFC (partiql/partiql-lang#107)
 * specifies it: whether a path finds anything in JSON. E.g. {@code JSON_EXISTS(p, 'lax $.note')}.
 * <p>
 * A missing {@code ON ERROR} clause is null, and means {@code FALSE ON ERROR}.
 * </p>
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@Builder(builderClassName = "Builder")
@EqualsAndHashCode(callSuper = false)
public final class ExprJsonExists extends Expr {
    @NotNull
    private final Expr input;

    @NotNull
    private final String path;

    @NotNull
    private final List<JsonPassing> passing;

    @Nullable
    private final JsonBehavior onError;

    /**
     * @param input the context item: a string that holds JSON text, or a value of type JSON
     * @param path the path string, in the SQL/JSON path language
     * @param passing the {@code PASSING} arguments, in order
     * @param onError the {@code ON ERROR} behavior ({@code TRUE}, {@code FALSE}, {@code UNKNOWN} or {@code ERROR}), or
     * null
     * @throws IllegalArgumentException for a behavior {@code JSON_EXISTS} doesn't take (SQL:2023 §8.23 Format)
     */
    public ExprJsonExists(@NotNull Expr input, @NotNull String path, @NotNull List<JsonPassing> passing, @Nullable JsonBehavior onError) {
        JsonBehavior.check(onError, "JSON_EXISTS ... ON ERROR", JsonBehavior.TRUE, JsonBehavior.FALSE, JsonBehavior.UNKNOWN, JsonBehavior.ERROR);
        this.input = input;
        this.path = path;
        this.passing = passing;
        this.onError = onError;
    }

    @Override
    @NotNull
    public List<AstNode> getChildren() {
        List<AstNode> kids = new ArrayList<>();
        kids.add(input);
        kids.addAll(passing);
        return kids;
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return visitor.visitExprJsonExists(this, ctx);
    }

    /**
     * @return the context item: a string that holds JSON text, or a value of type JSON
     */
    @NotNull
    public Expr getInput() {
        return this.input;
    }

    /**
     * @return the path string, in the SQL/JSON path language
     */
    @NotNull
    public String getPath() {
        return this.path;
    }

    /**
     * @return the {@code PASSING} arguments, in order
     */
    @NotNull
    public List<JsonPassing> getPassing() {
        return this.passing;
    }

    /**
     * @return the {@code ON ERROR} behavior, or null
     */
    @Nullable
    public JsonBehavior getOnError() {
        return this.onError;
    }
}
