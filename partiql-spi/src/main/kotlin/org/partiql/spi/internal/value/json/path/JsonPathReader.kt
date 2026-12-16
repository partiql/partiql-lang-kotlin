package org.partiql.spi.internal.value.json.path

import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer
import org.antlr.v4.runtime.Token
import org.antlr.v4.runtime.misc.Interval
import org.partiql.spi.errors.PError
import org.partiql.spi.errors.PErrorKind
import org.partiql.spi.errors.PRuntimeException
import org.partiql.spi.function.builtins.internal.PErrors
import org.partiql.spi.internal.value.json.JsonTextParser
import org.partiql.spi.internal.value.json.path.antlr.JsonPathLexer
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.AccessorBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.AccessorExprContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.AccessorStepContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.AdditiveBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.AdditiveBinaryContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.AdditiveExprContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ArrayAccessorContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.BooleanConjunctionContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.BooleanDisjunctionContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.BooleanNegationContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ComparisonPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ConjunctionAndContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ConjunctionBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.DelimitedPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.DisjunctionBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.DisjunctionOrContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ExistsPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.FilterExpressionContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ItemMethodContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.KeyNameContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LikeRegexPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralFalseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralHexNumberContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralNullContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralNumberContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralStringContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.LiteralTrueContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MemberAccessorKeyContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MemberAccessorStringContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MethodContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MethodDatetimeContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MethodDatetimePrecisionContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MethodDecimalContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MethodNoArgsContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MultiplicativeBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MultiplicativeBinaryContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.MultiplicativeExprContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.NegationBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.NegationNotContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.NonDelimitedPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.ParenthesizedPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PathPrimaryContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PathWffContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PredicateDelimitedContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PredicateNonDelimitedContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PredicatePrimaryContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PrimaryAtSignContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PrimaryContextVariableContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PrimaryLastContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PrimaryLiteralContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PrimaryNamedVariableContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.PrimaryParenthesizedContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.StartsWithPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.SubscriptContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.UnaryBaseContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.UnaryExprContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.UnaryPrefixContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.UnknownPredicateContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.WildcardArrayAccessorContext
import org.partiql.spi.internal.value.json.path.antlr.JsonPathParser.WildcardMemberAccessorContext
import org.partiql.spi.utils.IntervalUtils
import org.partiql.spi.value.Datum
import java.math.BigInteger

/**
 * Reads an SQL/JSON path string into a [JsonPath], following SQL:2023 Subclauses 9.45 and 9.46.
 *
 * The grammar is `src/main/antlr/JsonPath.g4`. This reader runs it and turns the parse tree into the AST, checking the
 * rules a context-free grammar can't state (see the grammar's header).
 *
 * Errors:
 * - A path that isn't a `<JSON path expression>` raises [JsonPathSyntaxException], with the position of the problem.
 * - A path nested deeper than [MAX_NESTING], with an AST deeper than [MAX_DEPTH], or with a numeric literal longer
 *   than [JsonTextParser.MAX_NUMBER_LENGTH], raises a [PRuntimeException] with [PError.JSON_LIMIT_EXCEEDED].
 * - `like_regex` and `.datetime(...)` raise a [PRuntimeException] with [PError.FEATURE_NOT_SUPPORTED] (see [read]), and
 *   so do a string literal with a lone surrogate, such as `"\uD800"`, as in JSON text, and the later ECMAScript forms
 *   of [laterEdition].
 *
 * A path string is read when the query is planned, so every [PRuntimeException] it raises has
 * [PErrorKind.SEMANTIC], not [PErrorKind.EXECUTION]. The query operators turn both kinds of error into a compile
 * error at the path string.
 */
internal object JsonPathReader {

    /**
     * The deepest nesting of parentheses, brackets and prefix operators (`+`, `-`, `!`) a path may have. A path that
     * nests deeper raises [PError.JSON_LIMIT_EXCEEDED], in both modes, when the query is planned.
     *
     * SQL:2023 sets no limit; this is a resource limit of PartiQL's, like the JSON text parser's
     * [JsonTextParser.MAX_DEPTH], and the JSON type RFC makes such limits an error in both modes.
     *
     * Why 64: the reader checks nesting on the tokens, before ANTLR parses, because the generated parser and the
     * evaluator recurse once per level, and a [StackOverflowError] would reach the host as an `Error`, not a
     * [PError]. Each level of `(` or `[` costs about eight frames of the generated parser. Measured on JDK 17, a
     * 512 KB thread stack (a common `-Xss` for thread pools) fits 236 levels of parentheses and 248 of brackets, and a
     * 256 KB stack fits 96 levels of brackets, so 255, the JSON text limit, overflowed. 64 leaves room for the
     * evaluator and for the frames the caller already has on its stack. A real path nests a few levels.
     *
     * Raising it needs the parse and the evaluation to run on a thread with a bigger stack, or a parser that doesn't
     * recurse per level. The tests run paths at the limit on a 512 KB thread.
     */
    internal const val MAX_NESTING = 64

    /** The `LIMIT` of a numeric literal in a path longer than [JsonTextParser.MAX_NUMBER_LENGTH]. */
    private const val PATH_NUMBER_LENGTH = "path number length"

    /**
     * The deepest AST a path may have. A chain of steps, such as `$.a.b.c`, or of operators, such as `1 + 2 + 3`, is
     * one level deeper per step or operator. A deeper path raises [PError.JSON_LIMIT_EXCEEDED], in both modes, when
     * the query is planned. SQL:2023 sets no limit; like [MAX_NESTING], it is a resource limit of PartiQL's.
     *
     * Why 256: the reader builds the AST with loops, and checks its depth with its own stack, but the printer
     * (`toString`) and the evaluator walk it recursively, one or more frames per level. Measured on JDK 17, a path
     * 999 levels deep ran on a 512 KB thread stack but overflowed a 256 KB one in both. 256 levels run on a 256 KB
     * stack, so on a 512 KB thread pool stack half is left for the caller, as with [MAX_NESTING]. A real path has a
     * few dozen steps at most.
     *
     * Raising it needs walks that don't recurse per level. The tests run a path at the limit on a 256 KB thread.
     */
    internal const val MAX_DEPTH = 256

    /** The largest precision of PartiQL's `DECIMAL`, for `.decimal(p, s)`. */
    internal const val MAX_DECIMAL_PRECISION = 38

    /** The most fractional-second digits a PartiQL datetime holds (nanoseconds), for `.time(p)` and the others. */
    internal const val MAX_FRACTIONAL_SECONDS_PRECISION = IntervalUtils.NANO_MAX_PRECISION

    /**
     * Reads [text], a path string such as `'lax $.items[0].sku'`.
     *
     * IA223: SQL:2023 Subclause 9.46 Syntax Rule 9 lets an implementation reject a path that its own analysis proves
     * would always raise an exception, such as `strict $[last + 1]`. This reader rejects no such path: it fails when it
     * runs, and the query operator's `ON ERROR` clause handles it like any other path error, so a result doesn't depend
     * on how much the compiler can prove.
     *
     * Two parts of the language are recognized but not supported yet, and raise [PError.FEATURE_NOT_SUPPORTED]:
     * - **`like_regex`.** SQL:2023 defines its patterns as XQuery regular expressions (Subclause 9.28), which differ
     *   from Java's (for example in `\d`, `\w`, `.`, `$` and character class subtraction), so it waits for a
     *   matcher that follows XQuery. The JSON type RFC keeps it in the language (feature T837), to be implemented
     *   later: https://github.com/partiql/partiql-lang-kotlin/issues/2042.
     * - **`.datetime()` and `.datetime(template)`.** The template form needs SQL:2023's datetime templates
     *   (Subclause 9.52), which PartiQL doesn't have yet, and both forms will be built with them. The JSON type RFC
     *   keeps them in the language (feature T832): https://github.com/partiql/partiql-lang-kotlin/issues/2043.
     */
    fun read(text: String): JsonPath = try {
        readPath(text)
    } catch (e: PRuntimeException) {
        // The shared helpers, such as JsonTextParser.numberOf, build EXECUTION errors; a path is read at plan time.
        // PRuntimeException.getCause() is always null, so the original, with its stack trace, is kept as suppressed.
        throw PRuntimeException(e.error.copy().also { it.kind = PErrorKind.SEMANTIC() }).apply { addSuppressed(e) }
    }

    private fun readPath(text: String): JsonPath {
        // A path string can be as long as the query allows, so the lexer and the parser check for a thread interrupt,
        // as JsonTextParser and partiql-parser do: planning is cancelled by interrupting the thread.
        val lexer = object : JsonPathLexer(CharStreams.fromString(text)) {
            private var count = 0
            override fun nextToken(): Token {
                if (++count % JsonTextParser.INTERRUPT_CHECK_INTERVAL == 0 && Thread.interrupted()) {
                    throw PErrors.interruptedException()
                }
                return super.nextToken()
            }
        }
        lexer.removeErrorListeners()
        val tokens = CommonTokenStream(lexer)
        tokens.fill()
        checkTokens(tokens.tokens)
        val parser = object : JsonPathParser(tokens) {
            override fun enterRule(localctx: ParserRuleContext?, state: Int, ruleIndex: Int) {
                if (Thread.interrupted()) throw PErrors.interruptedException()
                super.enterRule(localctx, state, ruleIndex)
            }
        }
        parser.removeErrorListeners()
        parser.addErrorListener(ErrorListener)
        val tree = parser.path()
        val builder = Builder()
        val path = JsonPath(
            strict = tree.pathMode.type == JsonPathLexer.STRICT,
            expr = builder.wff(tree.pathWff()),
            variables = builder.variables,
        )
        checkDepth(path.expr)
        // Only a path that passes every syntax rule and limit reports a part that isn't supported yet, so the error
        // doesn't depend on where in the path the unsupported part is.
        builder.unsupported?.let { throw it }
        return path
    }

    /**
     * IA039: SQL:2023 Subclause 9.45 Syntax Rule 2a leaves to the implementation whether lexical features of
     * ECMAScript editions after 5.1 are supported. The JSON type RFC doesn't decide it, so these raise
     * [PError.FEATURE_NOT_SUPPORTED] rather than a syntax error, and a later version can accept them:
     * - numeric literals: binary and octal (`0b101`, `0o17`), BigInt (`10n`) and separators (`1_000`), from editions
     *   6, 11 and 12;
     * - string literals: a raw U+2028 or U+2029 (edition 10) and the `\u{...}` escape (edition 6);
     * - identifiers: the `\u{...}` escape, and letters outside the Basic Multilingual Plane, such as U+1D400 (edition 6).
     *
     * Edition 6 also added to identifiers the dozen characters of Unicode's Other_ID_Start and Other_ID_Continue
     * properties, such as U+2118; they are not recognized, and are syntax errors.
     */
    private fun laterEdition(feature: String): PRuntimeException =
        PErrors.featureNotSupportedException("$feature in an SQL/JSON path (a later ECMAScript edition than 5.1)")

    /**
     * The numeric literal forms of [laterEdition], each with its description. Each follows its edition's grammar, so
     * a form that no edition accepts, such as `0b12`, `1_` or `1__0`, stays a syntax error. A separator `_` stands
     * only between two digits.
     */
    private val LATER_NUMBERS = run {
        val digits = "[0-9](_?[0-9])*"
        val integer = "(0|[1-9](_?[0-9])*)"
        val hex = "0[xX][0-9a-fA-F](_?[0-9a-fA-F])*"
        val exponent = "([eE][+-]?$digits)?"
        listOf(
            Regex("(0[bB][01](_?[01])*|0[oO][0-7](_?[0-7])*)n?") to "a binary or octal numeric literal",
            Regex("(0[xX][0-9a-fA-F]+|0|[1-9][0-9]*)n") to "a BigInt literal",
            Regex("(?=.*_)(($hex|$integer)n?|$integer\\.($digits)?$exponent|\\.$digits$exponent|$integer$exponent)") to
                "a numeric separator",
        )
    }

    /**
     * Rejects the tokens that the lexer makes only to report them, and nesting beyond [MAX_NESTING], before the
     * parser runs.
     */
    private fun checkTokens(tokens: List<Token>) {
        var depth = 0
        var prefixRun = 0
        var previous: Token? = null
        var beforePrevious: Token? = null
        for (t in tokens) {
            when (t.type) {
                JsonPathLexer.UNRECOGNIZED -> {
                    val c = t.text
                    if (c == "\"" || c == "'") {
                        throw JsonPathSyntaxException("An unterminated string literal starts", t.startIndex)
                    }
                    if (c == "\\" && t.inputStream.getText(Interval.of(t.startIndex, t.startIndex + 2)) == "\\u{") {
                        throw laterEdition("a \\u{...} escape in an identifier")
                    }
                    throw JsonPathSyntaxException("Unexpected character ${quote(c)}", t.startIndex)
                }
                JsonPathLexer.INVALID_NUMBER -> {
                    // Before the regexes, which recurse per repeated group: a long "1_1_1..." could overflow the stack.
                    JsonTextParser.checkNumberLength(t.text, PATH_NUMBER_LENGTH)
                    LATER_NUMBERS.firstOrNull { (form, _) -> form.matches(t.text) }?.let { throw laterEdition(it.second) }
                    throw JsonPathSyntaxException(
                        "A numeric literal can't be followed by a letter or digit, as in ${quote(t.text)},",
                        t.startIndex
                    )
                }
                JsonPathLexer.LEFT_PAREN, JsonPathLexer.LEFT_BRACKET -> depth++
                JsonPathLexer.RIGHT_PAREN, JsonPathLexer.RIGHT_BRACKET -> depth = maxOf(0, depth - 1)
            }
            // A "+", "-" or "!" is a prefix operator unless it follows the end of an operand. The mode is not one.
            val prefix = (t.type == JsonPathLexer.PLUS || t.type == JsonPathLexer.MINUS || t.type == JsonPathLexer.EXCLAMATION_MARK) &&
                (previous == null || previous === tokens[0] || !endsOperand(previous, beforePrevious))
            prefixRun = if (prefix) prefixRun + 1 else 0
            if (depth + prefixRun > MAX_NESTING) {
                throw PErrors.jsonLimitExceededException("path nesting", MAX_NESTING.toLong())
            }
            beforePrevious = previous
            previous = t
        }
    }

    /** Whether [t], after [before], ends an operand, so a `+` or `-` after it is binary. */
    private fun endsOperand(t: Token, before: Token?): Boolean = when (t.type) {
        JsonPathLexer.RIGHT_PAREN, JsonPathLexer.RIGHT_BRACKET, JsonPathLexer.NUMBER, JsonPathLexer.HEX_NUMBER,
        JsonPathLexer.STRING, JsonPathLexer.DOLLAR, JsonPathLexer.NAMED_VARIABLE, JsonPathLexer.AT_SIGN,
        JsonPathLexer.IDENTIFIER -> true
        // "*" ends an operand in ".*" (and "[*]", though "]" follows it); otherwise it is multiplication.
        JsonPathLexer.ASTERISK -> before?.type == JsonPathLexer.PERIOD
        // A key word ends an operand when it is a key name, a literal or "last". "to" comes before an operand.
        JsonPathLexer.TO -> false
        else -> t.type in KEY_WORDS
    }

    /** The token types of the key words, which JsonPath.g4 keeps in one block from ABS to WITH. */
    internal val KEY_WORDS = JsonPathLexer.ABS..JsonPathLexer.WITH

    /** Rejects an AST deeper than [MAX_DEPTH]. It walks the AST with its own stack. */
    private fun checkDepth(root: PathExpr) {
        val stack = ArrayDeque<Pair<Any, Int>>()
        stack.addLast(root to 1)
        while (stack.isNotEmpty()) {
            val (node, depth) = stack.removeLast()
            if (depth > MAX_DEPTH) {
                throw PErrors.jsonLimitExceededException("path depth", MAX_DEPTH.toLong())
            }
            val children = when (node) {
                is PathExpr -> children(node)
                is PathPredicate -> children(node)
                is Subscript -> listOfNotNull(node.from, node.to)
                else -> error("unexpected node ${node.javaClass.simpleName}")
            }
            children.forEach { stack.addLast(it to depth + 1) }
        }
    }

    // The two `when`s are exhaustive, so a new kind of node can't be skipped by mistake.
    private fun children(node: PathExpr): List<Any> = when (node) {
        PathExpr.ContextVariable, PathExpr.CurrentItem, PathExpr.LastSubscript -> emptyList()
        is PathExpr.NamedVariable, is PathExpr.Literal -> emptyList()
        is PathExpr.Member -> listOf(node.base)
        is PathExpr.WildcardMember -> listOf(node.base)
        is PathExpr.Elements -> listOf(node.base) + node.subscripts
        is PathExpr.WildcardElements -> listOf(node.base)
        is PathExpr.Filter -> listOf(node.base, node.predicate)
        is PathExpr.Method -> listOf(node.base)
        is PathExpr.Unary -> listOf(node.operand)
        is PathExpr.Binary -> listOf(node.left, node.right)
    }

    private fun children(node: PathPredicate): List<Any> = when (node) {
        is PathPredicate.Exists -> listOf(node.expr)
        is PathPredicate.Comparison -> listOf(node.left, node.right)
        is PathPredicate.StartsWith -> listOf(node.whole)
        is PathPredicate.IsUnknown -> listOf(node.predicate)
        is PathPredicate.Not -> listOf(node.predicate)
        is PathPredicate.And -> listOf(node.left, node.right)
        is PathPredicate.Or -> listOf(node.left, node.right)
    }

    private object ErrorListener : BaseErrorListener() {
        override fun syntaxError(
            recognizer: Recognizer<*, *>?,
            offendingSymbol: Any?,
            line: Int,
            charPositionInLine: Int,
            msg: String?,
            e: RecognitionException?,
        ) {
            val token = offendingSymbol as? Token
            if (token == null) throw JsonPathSyntaxException(msg ?: "Invalid path", charPositionInLine)
            if (token.type == Token.EOF) throw JsonPathSyntaxException("The path ends unexpectedly", token.startIndex)
            throw JsonPathSyntaxException("Unexpected ${quote(token.text)}", token.startIndex)
        }
    }

    /** `$` spelled as an escape, which ECMAScript 5.1 section 7.6 allows in an identifier. */
    private const val DOLLAR_ESCAPE = "\\u0024"

    /**
     * Quotes a piece of the path for an error message. The path comes from the query and the message may end up in a
     * host's logs, so only a preview of [JsonTextParser.MAX_NUMBER_PREVIEW_LENGTH] characters is kept, as JSON text
     * errors do, and `'`, `\\` and characters that aren't printable are escaped. The error's offset says where it is.
     */
    private fun quote(s: String): String {
        val preview = JsonTextParser.numberPreview(s)
        val out = StringBuilder("'")
        for (c in preview) {
            when {
                c == '\'' || c == '\\' -> out.append('\\').append(c)
                Character.isISOControl(c) || Character.getType(c) in NOT_PRINTABLE -> out.append("\\u%04X".format(c.code))
                else -> out.append(c)
            }
        }
        return out.append("'").toString()
    }

    private val NOT_PRINTABLE = setOf(
        Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(), Character.FORMAT.toInt(),
        Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt(),
    )

    /**
     * Builds the AST. Chains of steps and of binary operators form left-deep parse trees, so they are walked with a
     * loop rather than recursion.
     */
    private class Builder {

        val variables = LinkedHashSet<String>()

        /** The first part of the path that isn't supported yet, raised after the whole path is checked. */
        var unsupported: PRuntimeException? = null

        private fun unsupported(feature: String) {
            if (unsupported == null) unsupported = PErrors.featureNotSupportedException(feature)
        }

        /** How many `<JSON path predicate>`s enclose the current node (Syntax Rule 5). */
        private var predicates = 0

        /** How many `<JSON subscript>`s enclose the current node (Syntax Rule 6). */
        private var subscripts = 0

        fun wff(ctx: PathWffContext): PathExpr = additive(ctx.additiveExpr())

        private fun additive(ctx: AdditiveExprContext): PathExpr {
            val ops = ArrayList<AdditiveBinaryContext>()
            var c = ctx
            while (c is AdditiveBinaryContext) {
                ops.add(c)
                c = c.additiveExpr()
            }
            var expr = multiplicative((c as AdditiveBaseContext).multiplicativeExpr())
            for (op in ops.asReversed()) {
                val kind = when (op.op.type) {
                    JsonPathLexer.PLUS -> BinaryOp.ADD
                    JsonPathLexer.MINUS -> BinaryOp.SUBTRACT
                    else -> error("unexpected additive operator ${op.op.text}")
                }
                expr = PathExpr.Binary(kind, expr, multiplicative(op.multiplicativeExpr()))
            }
            return expr
        }

        private fun multiplicative(ctx: MultiplicativeExprContext): PathExpr {
            val ops = ArrayList<MultiplicativeBinaryContext>()
            var c = ctx
            while (c is MultiplicativeBinaryContext) {
                ops.add(c)
                c = c.multiplicativeExpr()
            }
            var expr = unary((c as MultiplicativeBaseContext).unaryExpr())
            for (op in ops.asReversed()) {
                val kind = when (op.op.type) {
                    JsonPathLexer.ASTERISK -> BinaryOp.MULTIPLY
                    JsonPathLexer.SOLIDUS -> BinaryOp.DIVIDE
                    JsonPathLexer.PERCENT -> BinaryOp.MODULO
                    else -> error("unexpected multiplicative operator ${op.op.text}")
                }
                expr = PathExpr.Binary(kind, expr, unary(op.unaryExpr()))
            }
            return expr
        }

        private fun unary(ctx: UnaryExprContext): PathExpr = when (ctx) {
            is UnaryPrefixContext -> PathExpr.Unary(
                when (ctx.op.type) {
                    JsonPathLexer.PLUS -> UnaryOp.PLUS
                    JsonPathLexer.MINUS -> UnaryOp.MINUS
                    else -> error("unexpected prefix operator ${ctx.op.text}")
                },
                unary(ctx.unaryExpr())
            )
            else -> accessor((ctx as UnaryBaseContext).accessorExpr())
        }

        private fun accessor(ctx: AccessorExprContext): PathExpr {
            val steps = ArrayList<AccessorStepContext>()
            var c = ctx
            while (c is AccessorStepContext) {
                steps.add(c)
                c = c.accessorExpr()
            }
            var expr = primary((c as AccessorBaseContext).pathPrimary())
            for (step in steps.asReversed()) {
                expr = when (val op = step.accessorOp()) {
                    is MemberAccessorKeyContext -> PathExpr.Member(expr, keyName(op.keyName()))
                    is MemberAccessorStringContext -> PathExpr.Member(expr, string(op.STRING().symbol))
                    is WildcardMemberAccessorContext -> PathExpr.WildcardMember(expr)
                    is ArrayAccessorContext -> PathExpr.Elements(expr, op.subscript().map { subscript(it) })
                    is WildcardArrayAccessorContext -> PathExpr.WildcardElements(expr)
                    is FilterExpressionContext -> {
                        predicates++
                        val p = predicate(op.pathPredicate().booleanDisjunction())
                        predicates--
                        PathExpr.Filter(expr, p)
                    }
                    is ItemMethodContext -> PathExpr.Method(expr, method(op.method()))
                    else -> error("unexpected accessor op ${op.javaClass.simpleName}")
                }
            }
            return expr
        }

        private fun subscript(ctx: SubscriptContext): Subscript {
            subscripts++
            val s = Subscript(wff(ctx.from), ctx.to?.let { wff(it) })
            subscripts--
            return s
        }

        private fun primary(ctx: PathPrimaryContext): PathExpr = when (ctx) {
            is PrimaryLiteralContext -> PathExpr.Literal(literal(ctx.literal()))
            is PrimaryContextVariableContext -> PathExpr.ContextVariable
            is PrimaryNamedVariableContext -> PathExpr.NamedVariable(variable(ctx.NAMED_VARIABLE().symbol))
            is PrimaryAtSignContext -> {
                if (predicates == 0) {
                    throw JsonPathSyntaxException("'@' is allowed only inside a filter", ctx.start.startIndex)
                }
                PathExpr.CurrentItem
            }
            is PrimaryLastContext -> {
                if (subscripts == 0) {
                    throw JsonPathSyntaxException("'last' is allowed only inside an array subscript", ctx.start.startIndex)
                }
                PathExpr.LastSubscript
            }
            is PrimaryParenthesizedContext -> wff(ctx.pathWff())
            else -> error("unexpected primary ${ctx.javaClass.simpleName}")
        }

        private fun literal(ctx: LiteralContext): Datum = when (ctx) {
            is LiteralNullContext -> Datum.jsonNull()
            is LiteralTrueContext -> Datum.jsonScalar(Datum.bool(true))
            is LiteralFalseContext -> Datum.jsonScalar(Datum.bool(false))
            is LiteralStringContext -> Datum.jsonScalar(Datum.string(string(ctx.STRING().symbol)))
            is LiteralNumberContext -> Datum.jsonScalar(number(ctx.NUMBER().symbol))
            is LiteralHexNumberContext -> {
                // T840. The value is the integer the hex digits write, typed as an integer literal of that size.
                val t = ctx.HEX_NUMBER().symbol
                JsonTextParser.checkNumberLength(t.text, PATH_NUMBER_LENGTH) // the "0x" counts
                Datum.jsonScalar(JsonTextParser.integerOf(BigInteger(t.text.substring(2), 16)))
            }
            else -> error("unexpected literal ${ctx.javaClass.simpleName}")
        }

        /**
         * General Rule 1a of Subclause 9.45: the value of a numeric literal is the value of the SQL literal written
         * the same way, so it is typed as `JSON(...)` types a JSON number. An approximate literal too large for its
         * type is a syntax error (Subclause 5.3, Syntax Rule 30 and NOTE 130).
         */
        private fun number(t: Token): Datum = try {
            JsonTextParser.checkNumberLength(t.text, PATH_NUMBER_LENGTH)
            JsonTextParser.numberOf(t.text)
        } catch (e: PRuntimeException) {
            if (e.error.code() != PError.NUMERIC_VALUE_OUT_OF_RANGE) throw e
            throw JsonPathSyntaxException("The numeric literal ${quote(t.text)} is out of range for DOUBLE PRECISION", t.startIndex)
        }

        private fun keyName(ctx: KeyNameContext): String {
            val id = ctx.IDENTIFIER() ?: return ctx.text // a key word used as a key name (9.45 Syntax Rule 2d)
            return identifier(id.symbol.text, id.symbol.startIndex)
        }

        private fun variable(t: Token): String {
            val prefix = if (t.text.startsWith("$")) 1 else DOLLAR_ESCAPE.length // "$" or its escape
            // <JSON path named variable> ::= <dollar sign> <JSON path identifier>, so the name is an identifier too:
            // "$a" and "$$" are named variables, "$1" is not. SQL:2023 reads two ways here: 9.45 Syntax Rule 4b calls
            // any identifier that begins with "$" a named variable, and in ECMAScript 5.1 "$1" is one such identifier.
            // The BNF is the more specific rule, so "$1" is a syntax error. Accepting it later stays compatible.
            val name = identifier(t.text.substring(prefix), t.startIndex + prefix)
            variables.add(name)
            return name
        }

        private fun method(ctx: MethodContext): ItemMethod = when (ctx) {
            is MethodNoArgsContext -> when (ctx.name.type) {
                JsonPathLexer.TYPE -> ItemMethod.Type
                JsonPathLexer.SIZE -> ItemMethod.Size
                JsonPathLexer.DOUBLE -> ItemMethod.Double
                JsonPathLexer.CEILING -> ItemMethod.Ceiling
                JsonPathLexer.FLOOR -> ItemMethod.Floor
                JsonPathLexer.ABS -> ItemMethod.Abs
                JsonPathLexer.KEYVALUE -> ItemMethod.KeyValue
                JsonPathLexer.BIGINT -> ItemMethod.BigInt
                JsonPathLexer.BOOLEAN -> ItemMethod.Boolean
                JsonPathLexer.DATE -> ItemMethod.Date
                JsonPathLexer.INTEGER -> ItemMethod.Integer
                JsonPathLexer.NUMBER_KW -> ItemMethod.Number
                JsonPathLexer.STRING_KW -> ItemMethod.String
                else -> error("unexpected method ${ctx.name.text}")
            }
            is MethodDatetimeContext -> {
                unsupported("the .datetime() item method in an SQL/JSON path")
                ItemMethod.Type // a stand-in, so the rest of the path is still checked
            }
            is MethodDecimalContext -> {
                val p = ctx.precision?.let { unsignedInteger(it, 1..MAX_DECIMAL_PRECISION) }
                ItemMethod.Decimal(p, ctx.scale?.let { unsignedInteger(it, 0..p!!) })
            }
            is MethodDatetimePrecisionContext -> ItemMethod.DatetimeWithPrecision(
                when (ctx.name.type) {
                    JsonPathLexer.TIME -> DatetimeKind.TIME
                    JsonPathLexer.TIME_TZ -> DatetimeKind.TIME_TZ
                    JsonPathLexer.TIMESTAMP -> DatetimeKind.TIMESTAMP
                    JsonPathLexer.TIMESTAMP_TZ -> DatetimeKind.TIMESTAMP_TZ
                    else -> error("unexpected method ${ctx.name.text}")
                },
                ctx.precision?.let { unsignedInteger(it, 0..MAX_FRACTIONAL_SECONDS_PRECISION) },
            )
            else -> error("unexpected method ${ctx.javaClass.simpleName}")
        }

        /**
         * `<precision>`, `<scale>`, `<time precision>` and `<timestamp precision>` are SQL `<unsigned integer>`s, in
         * the [range] that the SQL type they name allows (Subclause 6.1, Syntax Rules 20 to 22 and 36).
         */
        private fun unsignedInteger(t: Token, range: IntRange): Int {
            if (!t.text.all { it in '0'..'9' }) {
                throw JsonPathSyntaxException("Expected an unsigned integer, not ${quote(t.text)},", t.startIndex)
            }
            val n = t.text.toIntOrNull()
            if (n == null || n !in range) {
                throw JsonPathSyntaxException("Expected an integer from ${range.first} to ${range.last}, not ${quote(t.text)},", t.startIndex)
            }
            return n
        }

        fun predicate(ctx: BooleanDisjunctionContext): PathPredicate {
            val ors = ArrayList<DisjunctionOrContext>()
            var c = ctx
            while (c is DisjunctionOrContext) {
                ors.add(c)
                c = c.booleanDisjunction()
            }
            var p = conjunction((c as DisjunctionBaseContext).booleanConjunction())
            for (or in ors.asReversed()) {
                p = PathPredicate.Or(p, conjunction(or.booleanConjunction()))
            }
            return p
        }

        private fun conjunction(ctx: BooleanConjunctionContext): PathPredicate {
            val ands = ArrayList<ConjunctionAndContext>()
            var c = ctx
            while (c is ConjunctionAndContext) {
                ands.add(c)
                c = c.booleanConjunction()
            }
            var p = negation((c as ConjunctionBaseContext).booleanNegation())
            for (and in ands.asReversed()) {
                p = PathPredicate.And(p, negation(and.booleanNegation()))
            }
            return p
        }

        private fun negation(ctx: BooleanNegationContext): PathPredicate = when (ctx) {
            is NegationNotContext -> PathPredicate.Not(delimited(ctx.delimitedPredicate()))
            else -> primaryPredicate((ctx as NegationBaseContext).predicatePrimary())
        }

        private fun primaryPredicate(ctx: PredicatePrimaryContext): PathPredicate = when (ctx) {
            is PredicateDelimitedContext -> delimited(ctx.delimitedPredicate())
            else -> nonDelimited((ctx as PredicateNonDelimitedContext).nonDelimitedPredicate())
        }

        private fun delimited(ctx: DelimitedPredicateContext): PathPredicate = when (ctx) {
            is ExistsPredicateContext -> PathPredicate.Exists(wff(ctx.pathWff()))
            else -> predicate((ctx as ParenthesizedPredicateContext).pathPredicate().booleanDisjunction())
        }

        private fun nonDelimited(ctx: NonDelimitedPredicateContext): PathPredicate = when (ctx) {
            is ComparisonPredicateContext -> PathPredicate.Comparison(compOp(ctx.compOp().start), wff(ctx.left), wff(ctx.right))
            is LikeRegexPredicateContext -> {
                unsupported("like_regex in an SQL/JSON path")
                PathPredicate.Exists(wff(ctx.pathWff())) // a stand-in, so the rest of the path is still checked
            }
            is StartsWithPredicateContext -> PathPredicate.StartsWith(
                wff(ctx.pathWff()),
                if (ctx.initial.type == JsonPathLexer.STRING) {
                    StartsWithInitial.Text(string(ctx.initial))
                } else {
                    StartsWithInitial.Variable(variable(ctx.initial))
                }
            )
            is UnknownPredicateContext -> PathPredicate.IsUnknown(predicate(ctx.pathPredicate().booleanDisjunction()))
            else -> error("unexpected predicate ${ctx.javaClass.simpleName}")
        }

        private fun compOp(t: Token): CompOp = when (t.type) {
            JsonPathLexer.DOUBLE_EQUALS -> CompOp.EQ
            JsonPathLexer.NOT_EQUALS, JsonPathLexer.ALTERNATIVE_NOT_EQUALS -> CompOp.NE
            JsonPathLexer.LESS_THAN -> CompOp.LT
            JsonPathLexer.GREATER_THAN -> CompOp.GT
            JsonPathLexer.LESS_THAN_OR_EQUALS -> CompOp.LE
            JsonPathLexer.GREATER_THAN_OR_EQUALS -> CompOp.GE
            else -> error("unexpected comparison operator ${t.text}")
        }

        /** An identifier: a key name, or the name of a named variable. */
        private fun identifier(text: String, position: Int): String = identifierPart(text, position, start = true)

        /**
         * Decodes the `\uXXXX` escapes of an identifier, and checks each character as ECMAScript 5.1 section 7.6 does:
         * a letter (Lu, Ll, Lt, Lm, Lo, Nl), `$` or `_` first, and then also Mn, Mc, Nd, Pc, U+200C and U+200D.
         * ECMAScript 5.1 reads source text as UTF-16 code units, so a letter outside the BMP is only allowed from
         * edition 6 on (see [laterEdition]).
         */
        private fun identifierPart(text: String, position: Int, start: Boolean): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                val from = i
                val c: Int
                if (text[i] == '\\') {
                    c = text.substring(i + 2, i + 6).toInt(16)
                    i += 6
                } else {
                    c = text.codePointAt(i)
                    i += Character.charCount(c)
                }
                val first = start && out.isEmpty()
                if (!isIdentifierChar(c, first)) {
                    val what = if (first) "start" else "be part of"
                    // The offset is counted only here, so reading a long identifier stays linear.
                    val at = position + text.codePointCount(0, from)
                    throw JsonPathSyntaxException("The character U+%04X can't $what an identifier".format(c), at)
                }
                if (c > 0xFFFF) throw laterEdition("a character outside the Basic Multilingual Plane in an identifier")
                out.appendCodePoint(c)
            }
            return out.toString()
        }

        private fun isIdentifierChar(c: Int, first: Boolean): Boolean {
            if (c == '$'.code || c == '_'.code) return true
            val letter = when (Character.getType(c)) {
                Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(), Character.TITLECASE_LETTER.toInt(),
                Character.MODIFIER_LETTER.toInt(), Character.OTHER_LETTER.toInt(), Character.LETTER_NUMBER.toInt() -> true
                else -> false
            }
            if (letter || first) return letter
            return when (Character.getType(c)) {
                Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
                Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.CONNECTOR_PUNCTUATION.toInt() -> true
                else -> c == 0x200C || c == 0x200D
            }
        }

        /**
         * Decodes a string literal, as ECMAScript 5.1 section 7.8.4 does: the single escape characters
         * (`\' \" \\ \b \f \n \r \t \v`), `\0` not followed by a digit, `\xHH`, `\uHHHH`, a backslash before a line
         * terminator (a line continuation, which adds nothing), and a backslash before any other character but a digit,
         * `x` or `u`, which stands for that character.
         */
        fun string(t: Token): String {
            val text = t.text
            val body = text.substring(1, text.length - 1)
            val out = StringBuilder(body.length)
            var i = 0
            while (i < body.length) {
                val ch = body[i]
                if (ch == '\u2028' || ch == '\u2029') throw laterEdition("a raw U+2028 or U+2029 in a string literal")
                if (ch != '\\') {
                    out.append(ch)
                    i++
                    continue
                }
                // The offset is counted only when an error needs it, so reading a long string stays linear.
                val start = i
                val at = { t.startIndex + 1 + body.codePointCount(0, start) }
                val e = body[i + 1]
                i += 2
                when (e) {
                    '\'' -> out.append('\'')
                    '"' -> out.append('"')
                    '\\' -> out.append('\\')
                    'b' -> out.append('\u0008')
                    'f' -> out.append('\u000C')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'v' -> out.append('\u000B')
                    '0' -> {
                        if (i < body.length && body[i] in '0'..'9') {
                            throw JsonPathSyntaxException("The escape \\0 can't be followed by a digit", at())
                        }
                        out.append('\u0000')
                    }
                    'x' -> {
                        out.append(hex(body, i, 2, at, "\\x"))
                        i += 2
                    }
                    'u' -> {
                        if (i < body.length && body[i] == '{') throw laterEdition("a \\u{...} escape in a string literal")
                        out.append(hex(body, i, 4, at, "\\u"))
                        i += 4
                    }
                    '\r' -> if (i < body.length && body[i] == '\n') i++ // a line continuation, "\" CR LF
                    '\n', '\u2028', '\u2029' -> Unit // a line continuation
                    in '1'..'9' -> throw JsonPathSyntaxException("The escape \\$e isn't allowed", at())
                    else -> out.append(e) // a non-escape character stands for itself
                }
            }
            return out.toString().also { JsonTextParser.checkSurrogates(it, "an SQL/JSON path string literal") }
        }

        private fun hex(s: String, from: Int, n: Int, at: () -> Int, escape: String): Char {
            val digits = if (from + n <= s.length) s.substring(from, from + n) else ""
            if (digits.length != n || !digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                throw JsonPathSyntaxException("The escape $escape needs $n hex digits", at())
            }
            return digits.toInt(16).toChar()
        }
    }
}

/**
 * A path string that isn't a `<JSON path expression>` (SQL:2023 Subclause 9.46, Syntax Rule 3). The query operators
 * report it as a compile error, at the path string ([JsonPaths.compile]).
 *
 * @property reason what is wrong with the path.
 * @property position the 0-based character (code point) offset in the path string; its length when the path ends too
 * early.
 */
internal class JsonPathSyntaxException(val reason: String, val position: Int) :
    RuntimeException("$reason at character ${position + 1} of the SQL/JSON path")
