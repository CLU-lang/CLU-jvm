package org.clu.lex;

import java.util.HashMap;
import java.util.Map;

/** The kinds of tokens. Reserved words carry their spelling. */
public enum TokenKind {
    // literals and names
    IDENT, INT_LIT, REAL_LIT, CHAR_LIT, STRING_LIT,

    // reserved words
    ANY("any"), ARRAY("array"), BEGIN("begin"), BOOL("bool"), BREAK("break"), CAND("cand"), CHAR("char"),
    CLUSTER("cluster"), CONTINUE("continue"), COR("cor"), CVT("cvt"), DO("do"), DOWN("down"), ELSE("else"),
    ELSEIF("elseif"), END("end"), EXCEPT("except"), EXIT("exit"), FALSE("false"), FOR("for"), FORCE("force"),
    HAS("has"), IF("if"), IN("in"), INT("int"), IS("is"), ITER("iter"), ITERTYPE("itertype"), NIL("nil"),
    NULL("null"), ONEOF("oneof"), OTHERS("others"), OWN("own"), PROC("proc"), PROCTYPE("proctype"),
    REAL("real"), RECORD("record"), REP("rep"), RESIGNAL("resignal"), RETURN("return"), RETURNS("returns"),
    SEQUENCE("sequence"), SIGNAL("signal"), SIGNALS("signals"), STRING("string"), STRUCT("struct"),
    TAG("tag"), TAGCASE("tagcase"), THEN("then"), TRUE("true"), TYPE("type"), UP("up"), VARIANT("variant"),
    WHEN("when"), WHERE("where"), WHILE("while"), YIELD("yield"), YIELDS("yields"),

    // punctuation
    LPAREN("("), RPAREN(")"), LBRACKET("["), RBRACKET("]"), LBRACE("{"), RBRACE("}"),
    COMMA(","), SEMICOLON(";"), COLON(":"), ASSIGN(":="), DOLLAR("$"), PERIOD("."), SHARP("#"),

    // operators
    POWER("**"), MOD("//"), DIV("/"), MUL("*"), CONCAT("||"), ADD("+"), SUB("-"),
    LT("<"), LE("<="), GT(">"), GE(">="), EQ("="),
    NOT_LT("~<"), NOT_LE("~<="), NOT_GT("~>"), NOT_GE("~>="), NOT_EQ("~="),
    AND("&"), OR("|"), NOT("~"),

    // everything else
    COMMENT, ERROR, EOF;

    private static final Map<String, TokenKind> RESERVED = new HashMap<>();

    static {
        for (TokenKind k : values()) {
            if (k.compareTo(ANY) >= 0 && k.compareTo(YIELDS) <= 0) {
                RESERVED.put(k.spelling, k);
            }
        }
    }

    private final String spelling;

    TokenKind() {
        this(null);
    }

    TokenKind(String spelling) {
        this.spelling = spelling;
    }

    /** The fixed spelling of a reserved word, operator or punctuation mark, else {@code null}. */
    public String spelling() {
        return spelling;
    }

    public boolean isReservedWord() {
        return compareTo(ANY) >= 0 && compareTo(YIELDS) <= 0;
    }

    /** The reserved word with this lower-case spelling, or {@code null}. */
    public static TokenKind reserved(String lowerCaseName) {
        return RESERVED.get(lowerCaseName);
    }

    /** How the token reads in a message. */
    public String describe() {
        return switch (this) {
            case IDENT -> "identifier";
            case INT_LIT -> "integer literal";
            case REAL_LIT -> "real literal";
            case CHAR_LIT -> "character literal";
            case STRING_LIT -> "string literal";
            case COMMENT -> "comment";
            case ERROR -> "illegal character";
            case EOF -> "end of file";
            default -> "'" + spelling + "'";
        };
    }
}
