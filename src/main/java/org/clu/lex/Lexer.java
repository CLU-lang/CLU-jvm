package org.clu.lex;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostics;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * Splits a CLU source text into tokens.
 *
 * <p>The lexer never fails: a problem is reported as a diagnostic and scanning goes on. The token
 * list contains {@link TokenKind#COMMENT} and {@link TokenKind#ERROR} tokens in source order and
 * always ends with one {@link TokenKind#EOF} token. White space is not represented; it is the gap
 * between two tokens.
 *
 * <p>The lexical rules are those of the PCLU compiler. Notable points:
 * <ul>
 * <li>Letters in names and reserved words are case-insensitive; names are folded to lower
 * case.</li>
 * <li>The characters allowed are horizontal tab, line feed, vertical tab, form feed, carriage
 * return and the printing ASCII characters. In a string or character literal the only white space
 * allowed is the space; in a comment, the space and the tab. Characters above 126 are illegal
 * everywhere.</li>
 * <li>A number followed by {@code .} or {@code e} is a real literal; so is a {@code .} followed by
 * a digit.</li>
 * <li>Escapes: {@code \' \" \\ \n \t \p \b \r \v} and {@code \ooo} with exactly three octal
 * digits.</li>
 * </ul>
 * After a {@code # extend} directive, and until a {@code # normal} directive, an integer literal
 * with a leading zero is octal and the escapes {@code \^A} ... for control characters are
 * allowed.
 *
 * <p>A carriage return directly before a line feed ends a comment, as a form feed there does, so
 * that files with CRLF line ends can be edited. Unpatched PCLU reports the carriage return as an
 * illegal character in the comment.
 */
public final class Lexer {

    private final String text;
    private final LanguageOptions options;
    private final Diagnostics diagnostics;
    private final List<Token> tokens = new ArrayList<>();
    private int pos;
    /** Whether a {@code # extend} directive is in effect. */
    private boolean extended;

    private Lexer(SourceText source, LanguageOptions options, Diagnostics diagnostics) {
        this.options = options;
        this.text = source.text();
        this.diagnostics = diagnostics;
    }

    /** Scans a whole source text in the reference language. Problems are added to {@code diagnostics}. */
    public static List<Token> lex(SourceText source, Diagnostics diagnostics) {
        return lex(source, LanguageOptions.DEFAULT, diagnostics);
    }

    /** Scans a whole source text. Problems are added to {@code diagnostics}. */
    public static List<Token> lex(SourceText source, LanguageOptions options, Diagnostics diagnostics) {
        Lexer lexer = new Lexer(source, options, diagnostics);
        lexer.run();
        return List.copyOf(lexer.tokens);
    }

    // ---------------------------------------------------------------- character classes

    private static boolean isLetter(int c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_';
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    /** White space between tokens: HT, VT, FF, CR and space. */
    private static boolean isBlank(int c) {
        return c == '\t' || c == 0x0B || c == '\f' || c == '\r' || c == ' ';
    }

    /** Characters that may not appear anywhere, not even in a comment or literal. */
    private static boolean isIllegal(int c) {
        return c < 9 || c > 13 && c < 32 || c > 126;
    }

    /** The way PCLU prints a character in a message. */
    static String printForm(int c) {
        if (c < 32) {
            return "^" + (char) (c + 64);
        } else if (c < 127) {
            return String.valueOf((char) c);
        } else if (c == 127) {
            return "^?";
        } else if (c < 160 || c == 255) {
            return "!" + (char) Math.floorMod(c - 64, 128);
        } else {
            return "&" + (char) (c - 128);
        }
    }

    // ---------------------------------------------------------------- driver

    private int peek() {
        return pos < text.length() ? text.charAt(pos) : -1;
    }

    private int peek(int ahead) {
        return pos + ahead < text.length() ? text.charAt(pos + ahead) : -1;
    }

    private void add(TokenKind kind, int start) {
        tokens.add(new Token(kind, new Span(start, pos), null));
    }

    private void add(TokenKind kind, int start, Object value) {
        tokens.add(new Token(kind, new Span(start, pos), value));
    }

    private void error(int start, int end, String message) {
        diagnostics.error(new Span(start, end), message);
    }

    private void run() {
        while (pos < text.length()) {
            int start = pos;
            int c = text.charAt(pos++);
            if (c == '\n' || isBlank(c)) {
                continue;
            }
            if (isLetter(c)) {
                name(start);
            } else if (isDigit(c)) {
                number(start);
            } else {
                switch (c) {
                    case '%' -> comment(start);
                    case '"' -> stringLiteral(start);
                    case '\'' -> charLiteral(start);
                    case '.' -> {
                        if (isDigit(peek())) {
                            realLiteral(start);
                        } else {
                            add(TokenKind.PERIOD, start);
                        }
                    }
                    case '(' -> add(TokenKind.LPAREN, start);
                    case ')' -> add(TokenKind.RPAREN, start);
                    case '[' -> add(TokenKind.LBRACKET, start);
                    case ']' -> add(TokenKind.RBRACKET, start);
                    case '{' -> add(TokenKind.LBRACE, start);
                    case '}' -> add(TokenKind.RBRACE, start);
                    case ',' -> add(TokenKind.COMMA, start);
                    case ';' -> add(TokenKind.SEMICOLON, start);
                    case '$' -> add(TokenKind.DOLLAR, start);
                    case '#' -> {
                        add(TokenKind.SHARP, start);
                        directive();
                    }
                    case '&' -> add(TokenKind.AND, start);
                    case '+' -> add(TokenKind.ADD, start);
                    case '-' -> add(TokenKind.SUB, start);
                    case '=' -> add(TokenKind.EQ, start);
                    case ':' -> add(follows('=') ? TokenKind.ASSIGN : TokenKind.COLON, start);
                    case '|' -> add(follows('|') ? TokenKind.CONCAT : TokenKind.OR, start);
                    case '*' -> add(follows('*') ? TokenKind.POWER : TokenKind.MUL, start);
                    case '/' -> add(follows('/') ? TokenKind.MOD : TokenKind.DIV, start);
                    case '<' -> add(follows('=') ? TokenKind.LE : TokenKind.LT, start);
                    case '>' -> add(follows('=') ? TokenKind.GE : TokenKind.GT, start);
                    case '~' -> {
                        if (follows('<')) {
                            add(follows('=') ? TokenKind.NOT_LE : TokenKind.NOT_LT, start);
                        } else if (follows('>')) {
                            add(follows('=') ? TokenKind.NOT_GE : TokenKind.NOT_GT, start);
                        } else if (follows('=')) {
                            add(TokenKind.NOT_EQ, start);
                        } else {
                            add(TokenKind.NOT, start);
                        }
                    }
                    default -> {
                        error(start, pos, "Illegal character in text: " + printForm(c));
                        add(TokenKind.ERROR, start);
                    }
                }
            }
        }
        add(TokenKind.EOF, pos);
    }

    /** Looks at the word after a {@code #}: {@code extend} and {@code normal} switch the mode. */
    private void directive() {
        int p = pos;
        while (p < text.length() && isBlank(text.charAt(p))) {
            p++;
        }
        int wordStart = p;
        while (p < text.length() && isLetter(text.charAt(p))) {
            p++;
        }
        String word = text.substring(wordStart, p).toLowerCase(Locale.ROOT);
        if (word.equals("extend")) {
            extended = true;
        } else if (word.equals("normal")) {
            extended = false;
        }
    }

    private boolean follows(char c) {
        if (peek() == c) {
            pos++;
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- names and numbers

    private void name(int start) {
        while (isLetter(peek()) || isDigit(peek())) {
            pos++;
        }
        String name = text.substring(start, pos).toLowerCase(Locale.ROOT);
        TokenKind reserved = TokenKind.reserved(name);
        if (reserved != null) {
            add(reserved, start);
        } else {
            add(TokenKind.IDENT, start, name);
        }
    }

    private void number(int start) {
        while (isDigit(peek())) {
            pos++;
        }
        int c = peek();
        if (c == 'e' || c == 'E') {
            realLiteral(start);
            return;
        }
        if (c == '.') {
            pos++;
            realLiteral(start);
            return;
        }
        String digits = text.substring(start, pos);
        Long value = null;
        if (extended && digits.charAt(0) == '0') {
            if (digits.matches("[0-7]+")) {
                try {
                    long v = Long.parseLong(digits, 8);
                    if (v <= options.intMax()) {
                        value = v;
                    }
                } catch (NumberFormatException e) {
                    // more than 64 bits
                }
                if (value == null) {
                    error(start, pos, "Integer value overflowed: " + digits);
                }
            } else {
                error(start, pos, "Illegal octal literal: " + digits);
            }
            add(TokenKind.INT_LIT, start, value);
            return;
        }
        try {
            long v = Long.parseLong(digits);
            if (v <= options.intMax()) {
                value = v;
            }
        } catch (NumberFormatException e) {
            // more than 64 bits
        }
        if (value == null) {
            error(start, pos, "Integer value overflowed: " + digits);
        }
        add(TokenKind.INT_LIT, start, value);
    }

    /** Scans the rest of a real literal; the text from {@code start} to here belongs to it. */
    private void realLiteral(int start) {
        boolean noExponent = true;
        while (true) {
            int c = peek();
            if (isDigit(c)) {
                pos++;
            } else if ((c == 'e' || c == 'E') && noExponent) {
                noExponent = false;
                pos++;
                if (peek() == '-' || peek() == '+') {
                    pos++;
                }
            } else {
                break;
            }
        }
        String literal = text.substring(start, pos);
        Double value = null;
        try {
            double d = Double.parseDouble(literal);
            if (Double.isInfinite(d)) {
                error(start, pos, "Real value overflowed: " + literal);
            } else {
                value = d;
            }
        } catch (NumberFormatException e) {
            error(start, pos, "Bad format for real literal: " + literal);
        }
        add(TokenKind.REAL_LIT, start, value);
    }

    // ---------------------------------------------------------------- comments and literals

    private void comment(int start) {
        while (true) {
            int c = peek();
            if (c < 0 || c == '\n') {
                break;
            }
            if (c == '\r' && peek(1) == '\n' || c == '\f' && peek(1) == '\n') {
                break;
            }
            if (isIllegal(c) || isBlank(c) && c != ' ' && c != '\t') {
                error(pos, pos + 1, "Illegal character in comment: " + printForm(c));
            }
            pos++;
        }
        add(TokenKind.COMMENT, start);
    }

    private void stringLiteral(int start) {
        StringBuilder value = new StringBuilder();
        while (true) {
            int c = peek();
            if (c < 0 || c == '\n') {
                error(start, pos, "Unterminated string literal");
                break;
            }
            pos++;
            if (c == '"') {
                break;
            } else if (c == '\\') {
                value.append(escape(pos - 1));
            } else {
                if (isIllegal(c) || isBlank(c) && c != ' ') {
                    error(pos - 1, pos, "Illegal character in string literal: " + printForm(c));
                }
                value.append((char) c);
            }
        }
        add(TokenKind.STRING_LIT, start, value.toString());
    }

    private void charLiteral(int start) {
        int c = peek();
        char value;
        if (c < 0 || c == '\n') {
            error(start, pos, "Stray ' at end of line");
            add(TokenKind.ERROR, start);
            return;
        } else if (c == '\\') {
            pos++;
            value = escape(pos - 1);
        } else if (c == '\'') {
            error(start, pos + 1, "Empty character literal");
            value = '?';
        } else {
            pos++;
            if (isIllegal(c) || isBlank(c) && c != ' ') {
                error(pos - 1, pos, "Illegal character literal: " + printForm(c));
            }
            value = (char) c;
        }
        if (peek() == '\'') {
            pos++;
        } else {
            error(start, pos, "Unterminated character literal");
        }
        add(TokenKind.CHAR_LIT, start, value);
    }

    /**
     * Scans an escape sequence; the backslash at {@code start} has been consumed.
     *
     * @return the character, or {@code '?'} if the sequence is illegal
     */
    private char escape(int start) {
        int c = peek();
        if (c < 0 || c == '\n') {
            error(start, pos, "Stray \\ at end of line");
            return '?';
        }
        pos++;
        switch (c) {
            case '\\':
                return '\\';
            case '\'':
                return '\'';
            case '"':
                return '"';
            case 'n', 'N':
                return '\n';
            case 't', 'T':
                return '\t';
            case 'b', 'B':
                return '\b';
            case 'p', 'P':
                return '\f';
            case 'r', 'R':
                return '\r';
            case 'v', 'V':
                return 0x0B;
            default:
                break;
        }
        if (isDigit(c)) {
            int value = c - '0';
            boolean ok = c <= '7';
            int digits = 1;
            while (digits < 3 && isDigit(peek())) {
                int d = text.charAt(pos++);
                ok &= d <= '7';
                value = value * 8 + (d - '0');
                digits++;
            }
            if (ok && digits == 3 && value <= 255) {
                return (char) value;
            }
        } else if (c == '^') {
            if (!extended) {
                error(start, pos, "\\^* escape sequences illegal");
            }
            int d = peek();
            if (d >= 0 && d != '\n') {
                pos++;
                if (isLetter(d)) {
                    int lower = d == '_' ? 127 : Character.toLowerCase(d);
                    return (char) (lower - 96);
                } else if (d == '?') {
                    return 127;
                } else if ("@[\\]^".indexOf(d) >= 0) {
                    return (char) (d - 64);
                }
            }
        }
        error(start, pos, "Illegal escape sequence: " + text.substring(start, pos));
        return '?';
    }
}
