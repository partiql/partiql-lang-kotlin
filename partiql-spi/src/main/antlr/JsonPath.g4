/*
 * The SQL/JSON path language, written from SQL:2023 (ISO/IEC 9075-2:2023):
 *   - Subclause 9.45, "SQL/JSON path language: lexical elements", which adopts the lexical rules of ECMAScript 5.1
 *     (sections 6 and 7) with the modifications listed there.
 *   - Subclause 9.46, "SQL/JSON path language: syntax and semantics", Format.
 *
 * Each parser rule names the BNF production it implements. Where the BNF is left-recursive, ANTLR's left recursion
 * keeps the same associativity. A few rules of 9.45 and 9.46 can't be stated in a context-free grammar; the visitor
 * (JsonPathReader) checks them:
 *   - 9.45 SR 4: a "$" alone is the context variable, an identifier starting with "$" is a named variable, any other
 *     identifier is a key name. The lexer makes these three tokens.
 *   - ECMAScript 5.1 7.8.3: the character after a numeric literal is neither an identifier start nor a digit
 *     (INVALID_NUMBER), and 7.8.4: the escape sequences of a string literal (checked while decoding).
 *   - ECMAScript 5.1 7.6: identifiers are made of BMP characters, and an escape in an identifier must stand for a
 *     character allowed there.
 *   - 9.46 SR 5 and SR 6: "@" only inside a filter, and "last" only inside a subscript.
 *   - <precision>, <scale>, <time precision> and <timestamp precision> are SQL unsigned integers.
 *
 * Key words are not reserved (9.45 SR 2d): rule keyName accepts every key word as a key name. They are case
 * sensitive (9.45 NOTE 485).
 */
grammar JsonPath;

// <JSON path expression> ::= <JSON path mode> <JSON path wff>
// <JSON path mode> ::= strict | lax
path
    : pathMode=( STRICT | LAX ) pathWff EOF
    ;

// <JSON path wff> ::= <JSON additive expression>
pathWff
    : additiveExpr
    ;

// <JSON additive expression> ::= <JSON multiplicative expression>
//   | <JSON additive expression> <plus sign> <JSON multiplicative expression>
//   | <JSON additive expression> <minus sign> <JSON multiplicative expression>
additiveExpr
    : multiplicativeExpr                                              # AdditiveBase
    | additiveExpr op=( PLUS | MINUS ) multiplicativeExpr             # AdditiveBinary
    ;

// <JSON multiplicative expression> ::= <JSON unary expression>
//   | <JSON multiplicative expression> { <asterisk> | <solidus> | <percent> } <JSON unary expression>
multiplicativeExpr
    : unaryExpr                                                       # MultiplicativeBase
    | multiplicativeExpr op=( ASTERISK | SOLIDUS | PERCENT ) unaryExpr  # MultiplicativeBinary
    ;

// <JSON unary expression> ::= <JSON accessor expression>
//   | <plus sign> <JSON unary expression> | <minus sign> <JSON unary expression>
unaryExpr
    : accessorExpr                                                    # UnaryBase
    | op=( PLUS | MINUS ) unaryExpr                                   # UnaryPrefix
    ;

// <JSON accessor expression> ::= <JSON path primary> | <JSON accessor expression> <JSON accessor op>
accessorExpr
    : pathPrimary                                                     # AccessorBase
    | accessorExpr accessorOp                                         # AccessorStep
    ;

// <JSON accessor op> ::= <JSON member accessor> | <JSON wildcard member accessor> | <JSON array accessor>
//   | <JSON wildcard array accessor> | <JSON filter expression> | <JSON item method>
accessorOp
    : PERIOD keyName                                                  # MemberAccessorKey       // <JSON member accessor>
    | PERIOD STRING                                                   # MemberAccessorString    // <JSON member accessor>
    | PERIOD ASTERISK                                                 # WildcardMemberAccessor  // <JSON wildcard member accessor>
    | LEFT_BRACKET subscript ( COMMA subscript )* RIGHT_BRACKET       # ArrayAccessor           // <JSON array accessor>, <JSON subscript list>
    | LEFT_BRACKET ASTERISK RIGHT_BRACKET                             # WildcardArrayAccessor   // <JSON wildcard array accessor>
    | QUESTION_MARK LEFT_PAREN pathPredicate RIGHT_PAREN              # FilterExpression        // <JSON filter expression>
    | PERIOD method                                                   # ItemMethod              // <JSON item method>
    ;

// <JSON subscript> ::= <JSON path wff 1> | <JSON path wff 2> to <JSON path wff 3>
subscript
    : from=pathWff ( TO to=pathWff )?
    ;

// <JSON path primary> ::= <JSON path literal> | <JSON path variable> | <left paren> <JSON path wff> <right paren>
// <JSON path variable> ::= <JSON path context variable> | <JSON path named variable> | <at sign> | <JSON last subscript>
pathPrimary
    : literal                                                         # PrimaryLiteral
    | DOLLAR                                                          # PrimaryContextVariable  // <JSON path context variable>
    | NAMED_VARIABLE                                                  # PrimaryNamedVariable    // <JSON path named variable>
    | AT_SIGN                                                         # PrimaryAtSign
    | LAST                                                            # PrimaryLast             // <JSON last subscript>
    | LEFT_PAREN pathWff RIGHT_PAREN                                  # PrimaryParenthesized
    ;

// <JSON path literal>: ECMAScript 5.1 Literal (9.45 Table 19): NullLiteral, BooleanLiteral, NumericLiteral, StringLiteral
literal
    : NULL                                                            # LiteralNull
    | TRUE                                                            # LiteralTrue
    | FALSE                                                           # LiteralFalse
    | NUMBER                                                          # LiteralNumber
    | HEX_NUMBER                                                      # LiteralHexNumber        // HexIntegerLiteral, T840
    | STRING                                                          # LiteralString
    ;

// <JSON method> ::= type () | size () | double () | ceiling () | floor () | abs () | datetime ( [ <JSON datetime template> ] )
//   | keyvalue () | bigint () | boolean () | date () | decimal ( [ <precision> [ , <scale> ] ] ) | integer () | number ()
//   | string () | time ( [ <time precision> ] ) | time_tz ( [ <time precision> ] )
//   | timestamp ( [ <timestamp precision> ] ) | timestamp_tz ( [ <timestamp precision> ] )
method
    : name=TYPE LEFT_PAREN RIGHT_PAREN                                                        # MethodNoArgs
    | name=SIZE LEFT_PAREN RIGHT_PAREN                                                        # MethodNoArgs
    | name=DOUBLE LEFT_PAREN RIGHT_PAREN                                                      # MethodNoArgs
    | name=CEILING LEFT_PAREN RIGHT_PAREN                                                     # MethodNoArgs
    | name=FLOOR LEFT_PAREN RIGHT_PAREN                                                       # MethodNoArgs
    | name=ABS LEFT_PAREN RIGHT_PAREN                                                         # MethodNoArgs
    | name=KEYVALUE LEFT_PAREN RIGHT_PAREN                                                    # MethodNoArgs
    | name=BIGINT LEFT_PAREN RIGHT_PAREN                                                      # MethodNoArgs
    | name=BOOLEAN LEFT_PAREN RIGHT_PAREN                                                     # MethodNoArgs
    | name=DATE LEFT_PAREN RIGHT_PAREN                                                        # MethodNoArgs
    | name=INTEGER LEFT_PAREN RIGHT_PAREN                                                     # MethodNoArgs
    | name=NUMBER_KW LEFT_PAREN RIGHT_PAREN                                                   # MethodNoArgs
    | name=STRING_KW LEFT_PAREN RIGHT_PAREN                                                   # MethodNoArgs
    | DATETIME LEFT_PAREN template=STRING? RIGHT_PAREN                                        # MethodDatetime          // <JSON datetime template>
    | DECIMAL LEFT_PAREN ( precision=NUMBER ( COMMA scale=NUMBER )? )? RIGHT_PAREN            # MethodDecimal
    | name=( TIME | TIME_TZ | TIMESTAMP | TIMESTAMP_TZ ) LEFT_PAREN precision=NUMBER? RIGHT_PAREN  # MethodDatetimePrecision
    ;

// <JSON path predicate> ::= <JSON boolean disjunction>
pathPredicate
    : booleanDisjunction
    ;

// <JSON boolean disjunction> ::= <JSON boolean conjunction>
//   | <JSON boolean disjunction> <double vertical bar> <JSON boolean conjunction>
booleanDisjunction
    : booleanConjunction                                              # DisjunctionBase
    | booleanDisjunction DOUBLE_VERTICAL_BAR booleanConjunction       # DisjunctionOr
    ;

// <JSON boolean conjunction> ::= <JSON boolean negation>
//   | <JSON boolean conjunction> <double ampersand> <JSON boolean negation>
booleanConjunction
    : booleanNegation                                                 # ConjunctionBase
    | booleanConjunction DOUBLE_AMPERSAND booleanNegation             # ConjunctionAnd
    ;

// <JSON boolean negation> ::= <JSON predicate primary> | <exclamation mark> <JSON delimited predicate>
booleanNegation
    : predicatePrimary                                                # NegationBase
    | EXCLAMATION_MARK delimitedPredicate                             # NegationNot
    ;

// <JSON predicate primary> ::= <JSON delimited predicate> | <JSON non-delimited predicate>
predicatePrimary
    : delimitedPredicate                                              # PredicateDelimited
    | nonDelimitedPredicate                                           # PredicateNonDelimited
    ;

// <JSON delimited predicate> ::= <JSON exists path predicate> | <left paren> <JSON path predicate> <right paren>
delimitedPredicate
    : EXISTS LEFT_PAREN pathWff RIGHT_PAREN                           # ExistsPredicate         // <JSON exists path predicate>
    | LEFT_PAREN pathPredicate RIGHT_PAREN                            # ParenthesizedPredicate
    ;

// <JSON non-delimited predicate> ::= <JSON comparison predicate> | <JSON like_regex predicate>
//   | <JSON starts with predicate> | <JSON unknown predicate>
nonDelimitedPredicate
    : left=pathWff compOp right=pathWff                                         # ComparisonPredicate  // comparison is not associative (NOTE 489)
    | pathWff LIKE_REGEX pattern=STRING ( FLAG flags=STRING )?                  # LikeRegexPredicate
    | pathWff STARTS WITH initial=( STRING | NAMED_VARIABLE )                   # StartsWithPredicate  // <JSON starts with initial>
    | LEFT_PAREN pathPredicate RIGHT_PAREN IS UNKNOWN                           # UnknownPredicate
    ;

// <JSON comp op> ::= <double equals> | <JSON path not equals operator> | <less than operator> | <greater than operator>
//   | <less than or equals operator> | <greater than or equals operator>
// <JSON path not equals operator> ::= <not equals operator> | <alternative not equals operator>
compOp
    : DOUBLE_EQUALS | NOT_EQUALS | ALTERNATIVE_NOT_EQUALS | LESS_THAN | GREATER_THAN | LESS_THAN_OR_EQUALS | GREATER_THAN_OR_EQUALS
    ;

// <JSON path key name>: an identifier that doesn't start with "$" (9.45 SR 4c). Key words aren't reserved (9.45 SR 2d).
keyName
    : IDENTIFIER
    | ABS | BIGINT | BOOLEAN | CEILING | DATE | DATETIME | DECIMAL | DOUBLE | EXISTS | FALSE | FLAG | FLOOR | INTEGER
    | IS | KEYVALUE | LAST | LAX | LIKE_REGEX | NULL | NUMBER_KW | SIZE | STARTS | STRICT | STRING_KW | TIME | TIME_TZ
    | TIMESTAMP | TIMESTAMP_TZ | TO | TRUE | TYPE | UNKNOWN | WITH
    ;

// ---------------------------------------------------------------------------------------------------------------------
// Lexer. 9.45 Format and Syntax Rule 2: ECMAScript 5.1 section 7 with no comments, no reserved words, no regular
// expression literals, no automatic semicolon insertion, and "@" as an extra punctuator.

// <SQL/JSON key word>, case sensitive. Keep every key word in this block, from ABS to WITH: JsonPathReader.endsOperand
// treats the token types from ABS to WITH as key words.
ABS: 'abs';
BIGINT: 'bigint';
BOOLEAN: 'boolean';
CEILING: 'ceiling';
DATE: 'date';
DATETIME: 'datetime';
DECIMAL: 'decimal';
DOUBLE: 'double';
EXISTS: 'exists';
FALSE: 'false';
FLAG: 'flag';
FLOOR: 'floor';
INTEGER: 'integer';
IS: 'is';
KEYVALUE: 'keyvalue';
LAST: 'last';
LAX: 'lax';
LIKE_REGEX: 'like_regex';
NULL: 'null';
NUMBER_KW: 'number';
SIZE: 'size';
STARTS: 'starts';
STRICT: 'strict';
STRING_KW: 'string';
TIME: 'time';
TIME_TZ: 'time_tz';
TIMESTAMP: 'timestamp';
TIMESTAMP_TZ: 'timestamp_tz';
TO: 'to';
TRUE: 'true';
TYPE: 'type';
UNKNOWN: 'unknown';
WITH: 'with';

// <SQL/JSON special symbol>
ALTERNATIVE_NOT_EQUALS: '!=';
NOT_EQUALS: '<>';
DOUBLE_EQUALS: '==';
DOUBLE_AMPERSAND: '&&';
DOUBLE_VERTICAL_BAR: '||';
LESS_THAN_OR_EQUALS: '<=';
GREATER_THAN_OR_EQUALS: '>=';
LESS_THAN: '<';
GREATER_THAN: '>';
EXCLAMATION_MARK: '!';
AT_SIGN: '@';
ASTERISK: '*';
COMMA: ',';
LEFT_BRACKET: '[';
RIGHT_BRACKET: ']';
LEFT_PAREN: '(';
RIGHT_PAREN: ')';
MINUS: '-';
PLUS: '+';
PERCENT: '%';
QUESTION_MARK: '?';
SOLIDUS: '/';

// The other ECMAScript 5.1 punctuators (7.7). None is an <SQL/JSON special symbol>, so the parser rejects each, but they
// are tokens so that longest match splits text as ECMAScript does: "1--1" is "1", "--", "1" (an error), not 1 - -1.
ECMASCRIPT_PUNCTUATOR
    : '{' | '}' | ';' | ':' | '~' | '=' | '&' | '|' | '^' | '===' | '!==' | '++' | '--' | '<<' | '>>' | '>>>'
    | '+=' | '-=' | '*=' | '%=' | '/=' | '<<=' | '>>=' | '>>>=' | '&=' | '|=' | '^='
    ;

// ECMAScript 5.1 7.8.3 NumericLiteral: DecimalLiteral and HexIntegerLiteral.
NUMBER
    : DECIMAL_INTEGER '.' DIGIT* EXPONENT?
    | '.' DIGIT+ EXPONENT?
    | DECIMAL_INTEGER EXPONENT?
    ;
HEX_NUMBER: '0' [xX] HEX_DIGIT+;

// ECMAScript 5.1 7.8.3: "The source character immediately following a NumericLiteral must not be an IdentifierStart
// or DecimalDigit." Longest match makes "01", "3to" and "0x1g" this token, which the parser rejects.
INVALID_NUMBER: ( NUMBER | HEX_NUMBER ) ( IDENTIFIER_PART | '\\' )+;

PERIOD: '.';

// ECMAScript 5.1 7.8.4 StringLiteral. Escapes are checked and decoded by the visitor. A raw U+2028 or U+2029 is
// allowed by edition 10 only (IA039), so the lexer takes it and the visitor reports it as not supported.
STRING
    : '"' ( ~["\\\n\r] | STRING_ESCAPE )* '"'
    | '\'' ( ~['\\\n\r] | STRING_ESCAPE )* '\''
    ;

// 9.45 SR 4: "$" is the context variable, and an identifier starting with "$" is a named variable.
// ECMAScript 5.1 7.6 lets "$" be written "\u0024" in an identifier, so both spell the dollar sign.
NAMED_VARIABLE: ( '$' | '\\u0024' ) ( IDENTIFIER_PART | UNICODE_ESCAPE )+;
DOLLAR: '$' | '\\u0024';

// ECMAScript 5.1 7.6 Identifier, other than one starting with "$".
IDENTIFIER: ( IDENTIFIER_START | UNICODE_ESCAPE ) ( IDENTIFIER_PART | UNICODE_ESCAPE )*;

// ECMAScript 5.1 7.2 WhiteSpace and 7.3 LineTerminator.
WHITESPACE: [\t\u000B\f\u0020\u00A0\uFEFF\p{Zs}\n\r\u2028\u2029]+ -> skip;

// Anything else is not a token. The parser reports it with its position.
UNRECOGNIZED: .;

fragment DIGIT: [0-9];
fragment HEX_DIGIT: [0-9a-fA-F];
fragment DECIMAL_INTEGER: '0' | [1-9] DIGIT*;
fragment EXPONENT: [eE] [+-]? DIGIT+;
fragment STRING_ESCAPE: '\\' ( '\r\n' | . );
fragment UNICODE_ESCAPE: '\\u' HEX_DIGIT HEX_DIGIT HEX_DIGIT HEX_DIGIT;
// UnicodeLetter: Lu, Ll, Lt, Lm, Lo, Nl. "$" starts a variable, so it is not an IDENTIFIER_START here.
fragment IDENTIFIER_START: [\p{Lu}\p{Ll}\p{Lt}\p{Lm}\p{Lo}\p{Nl}_];
// IdentifierPart: IdentifierStart, Mn, Mc, Nd, Pc, ZWNJ and ZWJ.
fragment IDENTIFIER_PART: [\p{Lu}\p{Ll}\p{Lt}\p{Lm}\p{Lo}\p{Nl}_$\p{Mn}\p{Mc}\p{Nd}\p{Pc}\u200C\u200D];
