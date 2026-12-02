package org.partiql.ast.expr;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.partiql.ast.AstNode;
import org.partiql.ast.AstVisitor;
import org.partiql.ast.DataType;

import java.util.ArrayList;
import java.util.List;

/**
 * Represents SQL's {@code JSON_VALUE} (SQL:2023 Subclause 6.28), as the JSON type RFC (partiql/partiql-lang#107)
 * specifies it: one SQL value read from JSON with a path. E.g.
 * {@code JSON_VALUE(payload, 'lax $.id' RETURNING INT DEFAULT 0 ON EMPTY)}.
 * <p>
 * {@code FORMAT JSON} on the input is not kept: it is the default, so it changes nothing. A missing clause is null, and
 * means SQL:2023's default ({@code RETURNING STRING}, {@code NULL ON EMPTY}, {@code NULL ON ERROR}).
 * </p>
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@Builder(builderClassName = "Builder")
@EqualsAndHashCode(callSuper = false)
public final class ExprJsonValue extends Expr {
    @NotNull
    private final Expr input;

    @NotNull
    private final String path;

    @NotNull
    private final List<JsonPassing> passing;

    @Nullable
    private final DataType returning;

    @Nullable
    private final JsonBehavior onEmpty;

    @Nullable
    private final Expr onEmptyDefault;

    @Nullable
    private final JsonBehavior onError;

    @Nullable
    private final Expr onErrorDefault;

    /**
     * @param input the context item: a string that holds JSON text, or a value of type JSON
     * @param path the path string, in the SQL/JSON path language
     * @param passing the {@code PASSING} arguments, in order
     * @param returning the {@code RETURNING} type, or null
     * @param onEmpty the {@code ON EMPTY} behavior, or null
     * @param onEmptyDefault the value of {@code DEFAULT ... ON EMPTY}, or null
     * @param onError the {@code ON ERROR} behavior, or null
     * @param onErrorDefault the value of {@code DEFAULT ... ON ERROR}, or null
     */
    public ExprJsonValue(@NotNull Expr input, @NotNull String path, @NotNull List<JsonPassing> passing, @Nullable DataType returning, @Nullable JsonBehavior onEmpty, @Nullable Expr onEmptyDefault, @Nullable JsonBehavior onError, @Nullable Expr onErrorDefault) {
        this.input = input;
        this.path = path;
        this.passing = passing;
        this.returning = returning;
        this.onEmpty = onEmpty;
        this.onEmptyDefault = onEmptyDefault;
        this.onError = onError;
        this.onErrorDefault = onErrorDefault;
    }

    @Override
    @NotNull
    public List<AstNode> getChildren() {
        List<AstNode> kids = new ArrayList<>();
        kids.add(input);
        kids.addAll(passing);
        if (returning != null) kids.add(returning);
        if (onEmptyDefault != null) kids.add(onEmptyDefault);
        if (onErrorDefault != null) kids.add(onErrorDefault);
        return kids;
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return visitor.visitExprJsonValue(this, ctx);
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
     * @return the {@code RETURNING} type, or null
     */
    @Nullable
    public DataType getReturning() {
        return this.returning;
    }

    /**
     * @return the {@code ON EMPTY} behavior, or null
     */
    @Nullable
    public JsonBehavior getOnEmpty() {
        return this.onEmpty;
    }

    /**
     * @return the value of {@code DEFAULT ... ON EMPTY}, or null
     */
    @Nullable
    public Expr getOnEmptyDefault() {
        return this.onEmptyDefault;
    }

    /**
     * @return the {@code ON ERROR} behavior, or null
     */
    @Nullable
    public JsonBehavior getOnError() {
        return this.onError;
    }

    /**
     * @return the value of {@code DEFAULT ... ON ERROR}, or null
     */
    @Nullable
    public Expr getOnErrorDefault() {
        return this.onErrorDefault;
    }
}
