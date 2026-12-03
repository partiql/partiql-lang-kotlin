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
 * Represents SQL's {@code JSON_QUERY} (SQL:2023 Subclause 6.35), as the JSON type RFC (partiql/partiql-lang#107)
 * specifies it: JSON read from JSON with a path. E.g. {@code JSON_QUERY(p, 'lax $.items' WITH CONDITIONAL WRAPPER)}.
 * <p>
 * {@code FORMAT JSON} on the input or the {@code RETURNING} type, and {@code ON SCALAR STRING} after the quotes
 * behavior, are not kept: they change nothing. A missing clause is null, and means SQL:2023's default.
 * </p>
 * @deprecated This feature is experimental and is subject to change.
 */
@Deprecated
@Builder(builderClassName = "Builder")
@EqualsAndHashCode(callSuper = false)
public final class ExprJsonQuery extends Expr {
    @NotNull
    private final Expr input;

    @NotNull
    private final String path;

    @NotNull
    private final List<JsonPassing> passing;

    @Nullable
    private final DataType returning;

    @Nullable
    private final JsonWrapper wrapper;

    @Nullable
    private final JsonQuotes quotes;

    @Nullable
    private final JsonBehavior onEmpty;

    @Nullable
    private final JsonBehavior onError;

    /**
     * @param input the context item: a string that holds JSON text, or a value of type JSON
     * @param path the path string, in the SQL/JSON path language
     * @param passing the {@code PASSING} arguments, in order
     * @param returning the {@code RETURNING} type, or null
     * @param wrapper the wrapper behavior, or null
     * @param quotes the quotes behavior, or null
     * @param onEmpty the {@code ON EMPTY} behavior, or null
     * @param onError the {@code ON ERROR} behavior, or null
     * @throws IllegalArgumentException for a behavior {@code JSON_QUERY} doesn't take ({@code ERROR}, {@code NULL},
     * {@code EMPTY ARRAY} and {@code EMPTY OBJECT}), or a quotes behavior with {@code WITH ... WRAPPER}
     * (SQL:2023 §6.35 Format and SR 8)
     */
    public ExprJsonQuery(@NotNull Expr input, @NotNull String path, @NotNull List<JsonPassing> passing, @Nullable DataType returning, @Nullable JsonWrapper wrapper, @Nullable JsonQuotes quotes, @Nullable JsonBehavior onEmpty, @Nullable JsonBehavior onError) {
        JsonBehavior.check(onEmpty, "JSON_QUERY ... ON EMPTY", JsonBehavior.ERROR, JsonBehavior.NULL, JsonBehavior.EMPTY_ARRAY, JsonBehavior.EMPTY_OBJECT);
        JsonBehavior.check(onError, "JSON_QUERY ... ON ERROR", JsonBehavior.ERROR, JsonBehavior.NULL, JsonBehavior.EMPTY_ARRAY, JsonBehavior.EMPTY_OBJECT);
        if (quotes != null && wrapper != null && wrapper.code() != JsonWrapper.WITHOUT) {
            throw new IllegalArgumentException("JSON_QUERY can't have a quotes behavior with WITH ... WRAPPER");
        }
        this.input = input;
        this.path = path;
        this.passing = passing;
        this.returning = returning;
        this.wrapper = wrapper;
        this.quotes = quotes;
        this.onEmpty = onEmpty;
        this.onError = onError;
    }

    @Override
    @NotNull
    public List<AstNode> getChildren() {
        List<AstNode> kids = new ArrayList<>();
        kids.add(input);
        kids.addAll(passing);
        if (returning != null) kids.add(returning);
        return kids;
    }

    @Override
    public <R, C> R accept(@NotNull AstVisitor<R, C> visitor, C ctx) {
        return visitor.visitExprJsonQuery(this, ctx);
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
     * @return the wrapper behavior, or null
     */
    @Nullable
    public JsonWrapper getWrapper() {
        return this.wrapper;
    }

    /**
     * @return the quotes behavior, or null
     */
    @Nullable
    public JsonQuotes getQuotes() {
        return this.quotes;
    }

    /**
     * @return the {@code ON EMPTY} behavior, or null
     */
    @Nullable
    public JsonBehavior getOnEmpty() {
        return this.onEmpty;
    }

    /**
     * @return the {@code ON ERROR} behavior, or null
     */
    @Nullable
    public JsonBehavior getOnError() {
        return this.onError;
    }
}
