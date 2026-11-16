package org.partiql.spi.errors;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.partiql.spi.Enum;
import org.partiql.spi.SourceLocation;
import org.partiql.spi.UnsupportedCodeException;
import org.partiql.spi.catalog.Identifier;
import org.partiql.spi.function.FnOverload;
import org.partiql.spi.types.PType;
import org.partiql.spi.value.Datum;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static java.util.stream.Collectors.toList;

/**
 * Represents an error/warning in the PartiQL ecosystem.
 * <br><br>
 * Errors consist of an error code and a collection of (nullable) properties. The error code can be found by invoking
 * {@link PError#code()}. Before attempting to invoke any of the get methods
 * (i.e. {@link PError#getOrNull(String, Class)}, etc.), please read the error code's Javadocs to see what properties
 * are potentially available.
 * <br><br>
 * All error codes are defined as static final integers in {@link PError}.
 * <br><br>
 * <b>WARNING</b>: The available properties are subject to change without prior notice. The property's values are also
 * subject to change without prior notice. Your application <b>MUST</b> be able to handle these scenarios.
 * @see PError#code()
 * @see PError#kind
 * @see PError#severity
 * @see PError#getOrNull(String, Class)
 * @see PError#getListOrNull(String, Class)
 * @see PErrorListener
 * @see PRuntimeException
 */
public final class PError extends Enum {
    // NOTE: This is named PError to not be confused with java.lang.Error

    /**
     * The classification associated with this error.
     */
    @NotNull
    public PErrorKind kind;

    /**
     * The severity associated with this error.
     */
    @NotNull
    public Severity severity;

    /**
     * The (potentially absent) location of this error in the user's input.
     */
    @Nullable
    public SourceLocation location;

    @NotNull
    private final Map<String, Object> properties;

    ///
    ///
    /// CONSTRUCTORS
    ///
    ///

    /**
     * To be used by the public static methods.
     * @param code see {@link PError#code()}
     * @param severity see {@link PError#severity}
     * @param kind see {@link PError#kind}
     * @param location see {@link PError#location}
     * @param properties the set of available properties. These should match the properties identified in
     * each {@link PError#code()}.
     */
    public PError(
            int code,
            @NotNull Severity severity,
            @NotNull PErrorKind kind,
            @Nullable SourceLocation location,
            @Nullable Map<String, Object> properties
    ) {
        super(code);
        this.kind = kind;
        this.severity = severity;
        this.location = location;
        if (properties != null) {
            this.properties = properties;
        } else {
            this.properties = new HashMap<>();
        }
    }

    ///
    ///
    /// PUBLIC METHODS
    ///
    ///

    /**
     * Returns the error's property with the corresponding {@code key}.
     * Users should read the documentation for each error code to determine the potentially applicable properties
     * that may be present in this error as well as the expected type of the property.
     * <br>
     * <b>NOTE</b>: It is recommended to use {@link PError#getOrNull(String, Class)} instead.
     * @param key the key of the property to retrieve. See the error code's documentation for available properties.
     * @param clazz the class that this will be cast to.
     * @param <T> the expected type of the property.
     * @return a property that may provide additional information about the error; {@code null} if the property does not exist.
     * @throws ClassCastException when the property's value cannot be cast to {@code T}.
     */
    @Nullable
    public <T> T get(@NotNull String key, @NotNull Class<T> clazz) throws ClassCastException {
        Object value = properties.get(key);
        if (value == null) {
            return null;
        }
        return clazz.cast(value);
    }

    /**
     * Users should read the documentation for each error code to determine the potentially applicable properties
     * that may be present in this error as well as the expected type of the property.
     * <br>
     * <b>NOTE</b>: It is recommended to use {@link PError#getListOrNull(String, Class)} instead.
     * @param key the key of the property to retrieve. See the error code's documentation for available properties.
     * @param clazz the expected type of the property's elements. See the Javadocs for the expected property's types.
     * @return a list containing {@code T}; {@code null} if the property does not exist.
     * @param <T> the expected type of the property's elements.
     * @throws ClassCastException when the property's value is not a list, or if any of the list's elements cannot be
     * cast to {@code clazz}.
     */
    @Nullable
    public <T> List<T> getList(@NotNull String key, @NotNull Class<T> clazz) throws ClassCastException {
        List<?> values = get(key, List.class);
        if (values == null) {
            return null;
        }
        return values.stream().map(clazz::cast).collect(toList());
    }

    /**
     * This is a type-safe way to get a property that is expected to be a {@link List} whose elements are of type
     * {@code clazz}.
     * @param key the key of the property to retrieve. See the error code's documentation for available properties.
     * @param clazz the expected type of the property's elements. See the Javadocs for the expected property's types.
     * @return a list containing {@code T}; {@code null} if the property does not exist, or if a property cannot be
     * cast to a {@link List} of {@code clazz}.
     * @param <T> the expected type of the property's elements.
     */
    @Nullable
    public <T> List<T> getListOrNull(@NotNull String key, @NotNull Class<T> clazz) {
        try {
            return getList(key, clazz);
        } catch (ClassCastException ex) {
            return null;
        }
    }

    /**
     * Returns the error's property with the corresponding {@code key}.
     * Users should read the documentation for each error code to determine the potentially applicable properties
     * that may be present in this error as well as the expected type of the property.
     * @param key the key of the property to retrieve. See the error code's documentation for available properties.
     * @param clazz the class that this will be cast to.
     * @param <T> the expected type of the property.
     * @return a property that may provide additional information about the error; {@code null} if the property does
     * not exist, or if the property cannot be cast to {@code clazz}.
     */
    @Nullable
    public <T> T getOrNull(@NotNull String key, @NotNull Class<T> clazz) {
        try {
            return get(key, clazz);
        } catch (ClassCastException ex) {
            return null;
        }
    }

    /**
     * Returns a new error with the same code, severity, kind, location and properties. The properties are copied into a
     * new map (the values themselves are shared), so changing the copy's fields or properties does not change this error.
     * @return a copy of this error.
     */
    @NotNull
    public PError copy() {
        return new PError(code(), severity, kind, location, new HashMap<>(properties));
    }

    @NotNull
    @Override
    public String name() throws UnsupportedCodeException {
        int code = code();
        switch (code) {
            case INTERNAL_ERROR:
                return "INTERNAL_ERROR";
            case UNRECOGNIZED_TOKEN:
                return "UNRECOGNIZED_TOKEN";
            case UNEXPECTED_TOKEN:
                return "UNEXPECTED_TOKEN";
            case PATH_KEY_NEVER_SUCCEEDS:
                return "PATH_KEY_NEVER_SUCCEEDS";
            case PATH_SYMBOL_NEVER_SUCCEEDS:
                return "PATH_SYMBOL_NEVER_SUCCEEDS";
            case PATH_INDEX_NEVER_SUCCEEDS:
                return "PATH_INDEX_NEVER_SUCCEEDS";
            case FEATURE_NOT_SUPPORTED:
                return "FEATURE_NOT_SUPPORTED";
            case UNDEFINED_CAST:
                return "UNDEFINED_CAST";
            case FUNCTION_NOT_FOUND:
                return "FUNCTION_NOT_FOUND";
            case FUNCTION_TYPE_MISMATCH:
                return "FUNCTION_TYPE_MISMATCH";
            case FUNCTION_AMBIGUOUS:
                return "FUNCTION_AMBIGUOUS";
            case INVALID_RECURSIVE_QUERY:
                return "INVALID_RECURSIVE_QUERY";
            case VAR_REF_NOT_FOUND:
                return "VAR_REF_NOT_FOUND";
            case VAR_REF_AMBIGUOUS:
                return "VAR_REF_AMBIGUOUS";
            case TYPE_UNEXPECTED:
                return "TYPE_UNEXPECTED";
            case ALWAYS_MISSING:
                return "ALWAYS_MISSING";
            case INVALID_EXCLUDE_PATH:
                return "INVALID_EXCLUDE_PATH";
            case CARDINALITY_VIOLATION:
                return "CARDINALITY_VIOLATION";
            case NUMERIC_VALUE_OUT_OF_RANGE:
                return "NUMERIC_VALUE_OUT_OF_RANGE";
            case INVALID_CHAR_VALUE_FOR_CAST:
                return "INVALID_CHAR_VALUE_FOR_CAST";
            case DIVISION_BY_ZERO:
                return "DIVISION_BY_ZERO";
            case DEGREE_VIOLATION_SCALAR_SUBQUERY:
                return "DEGREE_VIOLATION_SCALAR_SUBQUERY";
            case EXPERIMENTAL:
                return "EXPERIMENTAL";
            case SET_OP_SCHEMA_INCOMPATIBLE:
                return "SET_OP_SCHEMA_INCOMPATIBLE";
            case NOT_IMPLEMENTED:
                return "NOT_IMPLEMENTED";
            case INTERRUPTED:
                return "INTERRUPTED";
            case MAP_KEY_NOT_FOUND:
                return "MAP_KEY_NOT_FOUND";
            case MAP_KEY_TYPE_MISMATCH:
                return "MAP_KEY_TYPE_MISMATCH";
            case MAP_DUPLICATE_KEY:
                return "MAP_DUPLICATE_KEY";
            case INVALID_WINDOW_FUNCTION:
                return "INVALID_WINDOW_FUNCTION";
            case INVALID_JSON_TEXT:
                return "INVALID_JSON_TEXT";
            case JSON_LIMIT_EXCEEDED:
                return "JSON_LIMIT_EXCEEDED";
            case JSON_DUPLICATE_KEY:
                return "JSON_DUPLICATE_KEY";
            case INVALID_JSON_PATH:
                return "INVALID_JSON_PATH";
            default:
                throw new UnsupportedCodeException(code);
        }
    }

    /**
     * The value returned may change without prior notice. Consumers of this method should not depend on this.
     * @return a string representation of an error, for debugging purposes only.
     */
    @Override
    public String toString() {
        String name;
        try {
            name = name();
        } catch (UnsupportedCodeException e) {
            name = String.valueOf(code());
        }
        return "PError{" +
                "code=" + name +
                ", severity=" + severity +
                ", kind=" + kind +
                ", location=" + location +
                ", properties=" + properties +
                '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PError)) return false;
        PError pError = (PError) o;
        return Objects.equals(kind, pError.kind) && Objects.equals(severity, pError.severity) && Objects.equals(location, pError.location) && Objects.equals(properties, pError.properties);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, severity, location, properties);
    }

    //
    //
    // PUBLIC STATIC METHODS
    //
    //

    /**
     * @param kind see {@link PError#kind}
     * @param location see {@link PError#location}
     * @param cause see {@link PError#INTERNAL_ERROR}
     * @return an error representing {@link PError#INTERNAL_ERROR}
     */
    public static PError INTERNAL_ERROR(@NotNull PErrorKind kind, @Nullable SourceLocation location, @Nullable Throwable cause) {
        // Since this is used across multiple components, this is exposed as a static method as an easy-to-use API.
        return new PError(
                INTERNAL_ERROR,
                Severity.ERROR(),
                kind,
                location,
                new HashMap<String, Object>() {{
                    put("CAUSE", cause);
                }}
        );
    }

    //
    //
    // PUBLIC STATIC FIELDS AND METHODS
    //
    //

    /**
     * An internal error occurred during the evaluation of this expression. This error code is non-recoverable and
     * indicates a bug in the implementation of this library. The properties exposed by this error are for debugging
     * purposes only and should not be rendered to external customers.
     * <br>
     * Potentially available properties:
     * <ul>
     * <li><b>CAUSE</b> ({@link Throwable}): The cause of the internal error.</li>
     * </ul>
     * <br>
     * Example error message: <code>Internal error occurred.</code>
     */
    public static final int INTERNAL_ERROR = 1;

    /**
     * This is a lexing error, where a token was unable to be produced by the available input.
     * <br>
     * Potentially available properties:
     * <ul>
     * <li><b>CONTENT</b> ({@link String}): The unrecognized token's content.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Could not tokenize input: "[token_content]"</code>
     */
    public static final int UNRECOGNIZED_TOKEN = 2;

    /**
     * This is a parsing error, where a token was unexpected.
     * <br>
     * Potentially available properties:
     * <ul>
     * <li><b>TOKEN_NAME</b> ({@link String}): The token's name in the grammar.</li>
     * <li><b>EXPECTED_TOKENS</b> ({@link List} of {@link String}): The expected token's names.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Unexpected token: [name]. Expected to find one of: [expected].</code>
     */
    public static final int UNEXPECTED_TOKEN = 3;

    /**
     * This is a semantic warning, where the path-key ({@code some_struct."k"} or {@code some_struct['k']}) expression
     * is statically known to always return the missing value. In strict
     * mode, this will result in a failure. In permissive mode, excessive computation may occur if this warning is
     * left unheeded.
     * <br>
     * Example error message: <code>[location]: Pathing expression always returns missing.</code>
     */
    public static final int PATH_KEY_NEVER_SUCCEEDS = 4;

    /**
     * This is a semantic warning, where the path-symbol ({@code some_struct.k}) expression is statically known to
     * always return the missing value. In strict
     * mode, this will result in a failure. In permissive mode, excessive computation may occur if this warning is
     * left unheeded.
     * <br>
     * Example error message: <code>[location]: Pathing expression always returns missing.</code>
     */
    public static final int PATH_SYMBOL_NEVER_SUCCEEDS = 5;

    /**
     * This is a semantic warning, where the path-index ({@code some_array[5]}) expression is statically known to
     * always return the missing value. In strict
     * mode, this will result in a failure. In permissive mode, excessive computation may occur if this warning is
     * left unheeded.
     * <br>
     * Example error message: <code>[location]: Index expression always returns missing.</code>
     */
    public static final int PATH_INDEX_NEVER_SUCCEEDS = 6;

    /**
     * This is an error, where some aspect of the user's input is not supported.
     * <br>
     * Potentially available properties:
     * <ul>
     * <li><b>FEATURE_NAME</b> ({@link String}): The name of the feature that is not yet supported.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: This database implementation does not yet support: [feature_name]</code>
     */
    public static final int FEATURE_NOT_SUPPORTED = 7;

    /**
     * This is a semantic warning or runtime error, where the input expression cannot be cast to the specified type.
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>INPUT_TYPE</b> ({@link PType}): The input type of the cast.</li>
     * <li><b>TARGET_TYPE</b> ({@link PType}): The target type of the cast.</li>
     * </ul>
     * <br>
     * Example error message:
     * <code>[location]: Cannot cast input ([input_type]) to type: [target_type]</code>
     */
    public static final int UNDEFINED_CAST = 8;

    /**
     * This is a semantic warning or runtime error, where a function invocation does not have any potential candidates
     * (no functions with matching name and same number of parameters).
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>FN_ID</b> ({@link Identifier}): Represents the user-specified identifier of the function invocation.</li>
     * <li><b>ARG_TYPES</b> ({@link List} of {@link PType}): Represents the user-specified identifier of the function invocation.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Function not found: [fn_id]([arg_types]).</code>
     */
    public static final int FUNCTION_NOT_FOUND = 9;

    /**
     * This is a semantic warning or runtime error, where a function invocation cannot resolve to a candidate function
     * due to the invocation's arguments not matching any of the available candidate's parameters.
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>FN_ID</b> ({@link Identifier}): Represents the user-specified identifier of the function invocation.</li>
     * <li><b>ARG_TYPES</b> ({@link List} of {@link PType}): Types of the arguments.</li>
     * <li><b>CANDIDATES</b> ({@link List} of {@link FnOverload}): The candidate functions</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Function reference ([fn_id]([arg_types])) cannot resolve to one of: [candidates].</code>
     */
    public static final int FUNCTION_TYPE_MISMATCH = 10;

    /**
     * This is a semantic error, where the input expression refers to a variable that does not exist.
     * <br>
     * Potentially available properties:
     * <ul>
     * <li><b>ID</b> ({@link Identifier}): Represents the user-specified identifier that could not be resolved.</li>
     * <li><b>LOCALS</b> ({@link List} of {@link String}): These are locally-defined variables that the user has access to.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Could not resolve [id] in the database environment or in the set of available locals: [locals].</code>
     */
    public static final int VAR_REF_NOT_FOUND = 11;

    /**
     * This is a semantic error, where a variable reference is ambiguous. For example:
     * <br>
     * {@code SELECT name FROM orders o JOIN customers c ON o.customer_id = c.id;}
     * <br>
     * Above, {@code name} is ambiguous because it could refer to either the {@code name} column in the {@code orders}
     * table or the {@code name} column in the {@code customers} table.
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>ID</b> ({@link Identifier}): Represents the user-specified identifier was ambiguous.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Ambiguous reference: [id]</code>
     */
    public static final int VAR_REF_AMBIGUOUS = 12;

    /**
     * This is a semantic error, where the type of an expression does not match what was expected.
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>EXPECTED_TYPES</b> ({@link List} of {@link PType}): The allowable types of the expression.</li>
     * <li><b>ACTUAL_TYPE</b> ({@link PType}): The actual type of the expression.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Unexpected type encountered: [actual_type]. Allowed types: [expected_types].</code>
     */
    public static final int TYPE_UNEXPECTED = 13;

    /**
     * This is a semantic warning, where an expression is statically known to
     * always return the missing value. For example: {@code 1 + MISSING}.
     * <br>
     * Example error message: <code>[location]: Expression always returns missing.</code>
     */
    public static final int ALWAYS_MISSING = 14;

    /**
     * This is a semantic warning, where an exclude path is statically known to
     * not exist. For example: {@code SELECT * EXCLUDE some_struct."k" FROM << { 'a': 1 } >> AS some_struct }
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>PATH</b> ({@link String}): A string representing the invalid path.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Expression always returns null.</code>
     */
    public static final int INVALID_EXCLUDE_PATH = 15;

    /**
     * <p>
     * This is a semantic/evaluation error, where a cardinality violation occurs.
     * </p>
     * <p>
     * From SQL:1999:
     * > If the cardinality of a {@code <row subquery>} is greater than 1 (one), then an exception condition is raised: cardinality violation.
     * > If the cardinality of SS {@code <scalar subquery>} is greater than 1 (one), then an exception condition is raised: cardinality violation.
     * </p>
     * <p>
     * Example error message: <code>[location]: Cardinality violation.</code>
     * </p>
     */
    public static final int CARDINALITY_VIOLATION = 16;

    /**
     * <p>
     * This is a data exception, where a numeric value is out of range.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>VALUE</b> ({@link String}): The value/operation (in string form) that is out of range.</li>
     * <li><b>TYPE</b> ({@link PType}): The type that could not fit the value.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Numeric value out of range for [type]: [value].</code>
     * </p>
     */
    public static final int NUMERIC_VALUE_OUT_OF_RANGE = 17;

    /**
     * <p>
     * This is equivalent to SQL:1999's {@code data exception — invalid character value for cast}, which is seen during
     * the execution of a cast from a character string to another type.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>VALUE</b> ({@link String}): The value that is invalid.</li>
     * <li><b>TYPE</b> ({@link PType}): The type that could not hold the value.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Invalid character value "[value]" for cast to [type].</code>
     * </p>
     */
    public static final int INVALID_CHAR_VALUE_FOR_CAST = 18;

    /**
     * <p>
     * This is a runtime/compilation/planning error, where a numeric value is divided by zero.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>DIVIDEND</b> ({@link String}): The value that is being divided by zero.</li>
     * <li><b>DIVIDEND_TYPE</b> ({@link PType}): The type of the value that is being divided by zero.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Cannot divide [dividend] ([dividend_type]) by zero.</code>
     * </p>
     */
    public static final int DIVISION_BY_ZERO = 19;

    /**
     * <p>
     * This is a runtime/compilation/planning error emitted when the degree of a scalar subquery is not 1 (one).
     * </p>
     * <p>
     * Potentially  available properties:
     * <ul>
     * <li><b>ACTUAL</b> ({@link Integer}): The actual degree of the scalar subquery.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Degree of scalar subquery must be 1 (one). Actual degree: [actual].</code>
     * </p>
     */
    public static final int DEGREE_VIOLATION_SCALAR_SUBQUERY = 20;

    /**
     * <p>
     * This is a runtime/compilation/planning warning indicating that the particular feature is experimental, and the
     * result/api is subject to change.
     * </p>
     * <p>
     * Potentially  available properties:
     * <ul>
     * <li><b>FEATURE</b> ({@link String}): The name of the feature that is experimental.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Feature ([feature]) is experimental and is subject to change.</code>
     * </p>
     */
    public static final int EXPERIMENTAL = 21;

    /**
     * <p>
     * This is a semantic error, where the left and right operands of a set operation (UNION, INTERSECT, EXCEPT)
     * are not compatible — either the number of columns differs or the column types are not compatible.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>MESSAGE</b> ({@link String}): A description of the incompatibility.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Incompatible operands for set operation.</code>
     * </p>
     */
    public static final int SET_OP_SCHEMA_INCOMPATIBLE = 22;

    /**
     * <p>
     * This is a semantic/compilation/runtime error indicating that a particular feature or code path
     * has not yet been implemented.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>FEATURE</b> ({@link String}): A description of the unimplemented feature.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Not implemented: [feature].</code>
     * </p>
     */
    public static final int NOT_IMPLEMENTED = 23;

    /**
     * <p>
     * This is a runtime error indicating that the current thread was interrupted during query processing.
     * This supports cooperative query cancellation via {@link Thread#interrupt()}.
     * </p>
     */
    public static final int INTERRUPTED = 24;

    /**
     * <p>
     * This is a runtime error indicating that a key lookup on a MAP value failed because the key does not exist.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>KEY</b> ({@link Datum}): The key that was not found.</li>
     * <li><b>MAP_TYPE</b> ({@link PType}): The type of the map.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>Key not found in MAP.</code>
     * </p>
     */
    public static final int MAP_KEY_NOT_FOUND = 25;

    /**
     * <p>
     * This is a runtime error indicating that a MAP key lookup was attempted with an incompatible key type.
     * The lookup key type is not in the same coercion family as the MAP's declared key type.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>KEY_TYPE</b> ({@link String}): The type of the lookup key.</li>
     * <li><b>MAP_KEY_TYPE</b> ({@link String}): The declared key type of the MAP.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>MAP key type mismatch: cannot use STRING key to access MAP&lt;INTEGER, STRING&gt;.</code>
     * </p>
     */
    public static final int MAP_KEY_TYPE_MISMATCH = 26;

    /**
     * <p>
     * A duplicate key was encountered during MAP construction in strict mode.
     * </p>
     * <p>
     * Properties:
     * <ul>
     * <li><b>KEY</b> ({@link Datum}): The duplicate key.</li>
     * </ul>
     * </p>
     */
    public static final int MAP_DUPLICATE_KEY = 27;

    /**
     * This is a semantic error where a routine invocation matches multiple catalog bindings or routine kinds.
     * <br><br>
     * Potentially available properties:
     * <ul>
     * <li><b>FN_ID</b> ({@link Identifier}): The user-specified routine identifier.</li>
     * <li><b>CANDIDATES</b> ({@link List} of {@link String}): Descriptions of the conflicting candidates.</li>
     * </ul>
     * <br>
     * Example error message: <code>[location]: Function reference [fn_id] is ambiguous: [candidates].</code>
     */
    public static final int FUNCTION_AMBIGUOUS = 28;

    /**
     * <p>
     * This is a semantic error or warning where a window function violates a syntax rule of SQL:2023
     * (ISO/IEC 9075-2) Subclause 9.23, "Evaluation and transformation of &lt;window function&gt;". For example,
     * RANK, DENSE_RANK, PERCENT_RANK, CUME_DIST, LEAD, and LAG require a window ordering clause (Syntax Rule 5a);
     * for backward compatibility, a missing window ordering clause is reported as a warning. It is also reported for a
     * WINDOW clause definition that no window function uses and that violates a syntax rule of Subclause 7.15,
     * "&lt;window clause&gt;"; such an error has the WINDOW_NAME property instead of FN_NAME.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>FN_NAME</b> ({@link String}): The name of the window function.</li>
     * <li><b>WINDOW_NAME</b> ({@link String}): The name of the window, for a WINDOW clause definition.</li>
     * <li><b>REASON</b> ({@link String}): A description of the violated rule.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Window function [fn_name] [reason].</code>, or
     * <code>[location]: Window [window_name] [reason].</code> for a WINDOW clause definition, e.g.
     * <code>Window function RANK requires an ORDER BY clause in its OVER specification. Without one, its result is the same for
     * every row or depends on the order in which rows are read. Add an ORDER BY to the window.</code>
     * </p>
     */
    public static final int INVALID_WINDOW_FUNCTION = 29;

    /**
     * <p>
     * This is a runtime error where a string that should hold JSON text does not, as SQL:2023 (ISO/IEC 9075-2)
     * Subclause 9.42, "Parsing JSON text", and RFC 8259 define it (data exception 22032, invalid JSON text). A
     * repeated key when the parse asks for unique keys is {@link #JSON_DUPLICATE_KEY} instead. In permissive mode it
     * gives MISSING.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>REASON</b> ({@link String}): What is wrong with the text.</li>
     * <li><b>OFFSET</b> ({@link Long}): The character offset in the text where the problem was found, starting at 0.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>Invalid JSON text at offset [offset]: [reason].</code>
     * </p>
     */
    public static final int INVALID_JSON_TEXT = 30;

    /**
     * <p>
     * This is an error where JSON text, or an SQL/JSON path, goes over one of the implementation's limits, such as
     * a nesting depth or the length of a string (SQL:2023 leaves these to the implementation). It is an error in
     * both modes, because it is a resource limit, not bad data. For JSON text it is raised at runtime. For a path,
     * a limit on the path string itself is raised when the query is compiled, and a limit on the items a path
     * produces when it runs.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>LIMIT</b> ({@link String}): Which limit was exceeded, such as "nesting depth". The name of a limit of
     * an SQL/JSON path starts with "path", such as "path nesting".</li>
     * <li><b>MAX</b> ({@link Long}): The limit's value.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>JSON text exceeds the [limit] limit of [max].</code>
     * </p>
     */
    public static final int JSON_LIMIT_EXCEEDED = 31;

    /**
     * <p>
     * This is a runtime error where JSON text repeats a key in an object, and the parse asks for unique keys, as with
     * {@code JSON(text WITH UNIQUE KEYS)} (SQL:2023 Subclause 9.42, data exception 22037, non-unique keys in a JSON
     * object). In permissive mode it gives MISSING, like invalid JSON text.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>OFFSET</b> ({@link Long}): The character offset in the text of the repeated key, starting at 0.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>JSON text repeats a key at offset [offset], which WITH UNIQUE KEYS does not allow.</code>
     * </p>
     */
    public static final int JSON_DUPLICATE_KEY = 32;

    /**
     * <p>
     * This is a compile-time error where the path string of {@code JSON_VALUE}, {@code JSON_QUERY} or
     * {@code JSON_EXISTS} is not a valid SQL/JSON path (SQL:2023 Subclause 9.46, Syntax Rule 3), names a variable
     * that the {@code PASSING} clause doesn't bind (Syntax Rule 4), or is not a character string literal
     * ({@code <JSON path specification>}). It is an error in both modes.
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>REASON</b> ({@link String}): What is wrong with the path.</li>
     * <li><b>OFFSET</b> ({@link Long}): The character (code point) offset in the path string where the problem was
     * found, starting at 0.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>Invalid SQL/JSON path at offset [offset]: [reason].</code>
     * </p>
     */
    public static final int INVALID_JSON_PATH = 33;

    /**
     * <p>
     * This is a semantic error, where a recursive WITH list element (recursive common table expression) does not
     * satisfy the restrictions on recursive queries. For example, the element is missing its column list, it is not of
     * the form {@code seed UNION [ALL] recursive}, or it references itself more than once or from a disallowed
     * position (e.g. a subquery, an aggregation, or the null-producing side of an outer join).
     * </p>
     * <p>
     * Potentially available properties:
     * <ul>
     * <li><b>NAME</b> ({@link String}): The name of the WITH list element.</li>
     * <li><b>MESSAGE</b> ({@link String}): A description of the violated restriction.</li>
     * </ul>
     * </p>
     * <p>
     * Example error message: <code>[location]: Invalid recursive query [name]: [message].</code>
     * </p>
     */
    public static final int INVALID_RECURSIVE_QUERY = 34;
}
