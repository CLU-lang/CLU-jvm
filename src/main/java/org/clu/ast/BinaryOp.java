package org.clu.ast;

/** The infix operators, with the name of the operation they stand for and their precedence. */
public enum BinaryOp {
    POWER("**", "power", 6),
    MOD("//", "mod", 5),
    DIV("/", "div", 5),
    MUL("*", "mul", 5),
    CONCAT("||", "concat", 4),
    ADD("+", "add", 4),
    SUB("-", "sub", 4),
    LT("<", "lt", 3),
    LE("<=", "le", 3),
    GT(">", "gt", 3),
    GE(">=", "ge", 3),
    EQ("=", "equal", 3),
    AND("&", "and", 2),
    CAND("cand", "cand", 2),
    OR("|", "or", 1),
    COR("cor", "cor", 1);

    /** The highest precedence; operators of this precedence associate to the right. */
    public static final int MAX_PRECEDENCE = 6;

    private final String symbol;
    private final String operation;
    private final int precedence;

    BinaryOp(String symbol, String operation, int precedence) {
        this.symbol = symbol;
        this.operation = operation;
        this.precedence = precedence;
    }

    /** The operator as written, without negation. */
    public String symbol() {
        return symbol;
    }

    /** The operation name: {@code a + b} stands for {@code T$add(a, b)}. */
    public String operation() {
        return operation;
    }

    public int precedence() {
        return precedence;
    }

    /** Whether the operator may be written with a leading {@code ~}. */
    public boolean isComparison() {
        return precedence == 3;
    }

    /** {@code cand} and {@code cor} are control structures, not operation calls. */
    public boolean isConditional() {
        return this == CAND || this == COR;
    }
}
