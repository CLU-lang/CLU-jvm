package org.clu.lex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostics;
import org.clu.source.SourceText;
import org.clu.source.Span;
import org.junit.jupiter.api.Test;

class LexerTest {

    private Diagnostics diagnostics;

    private List<Token> lex(String text) {
        diagnostics = new Diagnostics();
        return Lexer.lex(new SourceText("test", text), diagnostics);
    }

    private List<TokenKind> kinds(String text) {
        return lex(text).stream().map(Token::kind).toList();
    }

    private Token single(String text) {
        List<Token> tokens = lex(text);
        assertEquals(2, tokens.size(), tokens.toString());
        return tokens.get(0);
    }

    @Test
    void emptyTextHasOnlyEof() {
        List<Token> tokens = lex("");
        assertEquals(List.of(new Token(TokenKind.EOF, Span.at(0), null)), tokens);
    }

    @Test
    void namesAreFoldedToLowerCase() {
        Token t = single("Start_Up9");
        assertEquals(TokenKind.IDENT, t.kind());
        assertEquals("start_up9", t.name());
        assertEquals(new Span(0, 9), t.span());
    }

    @Test
    void reservedWordsIgnoreCase() {
        assertEquals(List.of(TokenKind.PROC, TokenKind.END, TokenKind.NIL, TokenKind.NULL, TokenKind.EOF),
                kinds("PROC End nil null"));
    }

    @Test
    void operators() {
        assertEquals(List.of(TokenKind.POWER, TokenKind.MUL, TokenKind.MOD, TokenKind.DIV, TokenKind.CONCAT,
                TokenKind.OR, TokenKind.LE, TokenKind.LT, TokenKind.GE, TokenKind.GT, TokenKind.EQ,
                TokenKind.NOT_LE, TokenKind.NOT_LT, TokenKind.NOT_GE, TokenKind.NOT_GT, TokenKind.NOT_EQ,
                TokenKind.NOT, TokenKind.ASSIGN, TokenKind.COLON, TokenKind.AND, TokenKind.EOF),
                kinds("** * // / || | <= < >= > = ~<= ~< ~>= ~> ~= ~ := : &"));
        assertEquals(0, diagnostics.size());
    }

    @Test
    void integerLiterals() {
        assertEquals(2147483647L, single("2147483647").value());
        assertEquals(7L, single("007").value());
        assertEquals(0, diagnostics.size());
        assertNull(single("2147483648").value());
        assertEquals("Integer value overflowed: 2147483648", diagnostics.all().get(0).message());
    }

    @Test
    void integerLiteralsWith64Bits() {
        LanguageOptions wide = new LanguageOptions(64);
        diagnostics = new Diagnostics();
        List<Token> tokens = Lexer.lex(new SourceText("test", "2147483648 9223372036854775807"), wide, diagnostics);
        assertEquals(2147483648L, tokens.get(0).value());
        assertEquals(Long.MAX_VALUE, tokens.get(1).value());
        assertEquals(0, diagnostics.size());
        tokens = Lexer.lex(new SourceText("test", "9223372036854775808"), wide, diagnostics);
        assertNull(tokens.get(0).value());
        assertEquals("Integer value overflowed: 9223372036854775808", diagnostics.all().get(0).message());
    }

    @Test
    void realLiterals() {
        assertEquals(1.0, single("1.").value());
        assertEquals(5.0, single(".5e1").value());
        assertEquals(100.0, single("1E2").value());
        assertEquals(0.015, single("1.5e-2").value());
        assertEquals(0, diagnostics.size());
        assertEquals(TokenKind.REAL_LIT, single("1e").kind());
        assertEquals("Bad format for real literal: 1e", diagnostics.all().get(0).message());
    }

    @Test
    void numberDirectlyFollowedByName() {
        assertEquals(List.of(TokenKind.INT_LIT, TokenKind.IDENT, TokenKind.EOF), kinds("12abc"));
    }

    @Test
    void selectorAfterNameIsNotAReal() {
        assertEquals(List.of(TokenKind.IDENT, TokenKind.PERIOD, TokenKind.IDENT, TokenKind.EOF), kinds("r.x"));
    }

    @Test
    void stringEscapes() {
        assertEquals("x\nAy\\\"'\t\f\b\r\u000B", single("\"x\\N\\101y\\\\\\\"\\'\\t\\p\\b\\r\\v\"").value());
        assertEquals(0, diagnostics.size());
        assertEquals("\u00FF", single("\"\\377\"").value());
    }

    @Test
    void illegalEscapes() {
        assertEquals("a?b", single("\"a\\8b\"").value());
        assertEquals("Illegal escape sequence: \\8", diagnostics.all().get(0).message());
        assertEquals("?", single("\"\\12\"").value());
        assertEquals("?", single("\"\\400\"").value());
        assertEquals("?", single("\"\\q\"").value());
    }

    @Test
    void tabInStringIsIllegal() {
        assertEquals("a\tb", single("\"a\tb\"").value());
        assertEquals("Illegal character in string literal: ^I", diagnostics.all().get(0).message());
    }

    @Test
    void unterminatedStringStopsAtEndOfLine() {
        List<Token> tokens = lex("\"abc\nx");
        assertEquals(List.of(TokenKind.STRING_LIT, TokenKind.IDENT, TokenKind.EOF),
                tokens.stream().map(Token::kind).toList());
        assertEquals("abc", tokens.get(0).value());
        assertEquals("Unterminated string literal", diagnostics.all().get(0).message());
    }

    @Test
    void characterLiterals() {
        assertEquals('a', single("'a'").value());
        assertEquals('\'', single("'\\''").value());
        assertEquals('"', single("'\"'").value());
        assertEquals(' ', single("' '").value());
        assertEquals('\u0001', single("'\\001'").value());
        assertEquals(0, diagnostics.size());
        assertEquals('?', single("''").value());
        assertEquals("Empty character literal", diagnostics.all().get(0).message());
        assertEquals(List.of(TokenKind.CHAR_LIT, TokenKind.IDENT, TokenKind.EOF), kinds("'ab"));
        assertEquals("Unterminated character literal", diagnostics.all().get(0).message());
    }

    @Test
    void commentsAreTokens() {
        List<Token> tokens = lex("a % one\n% two\r\nb");
        assertEquals(List.of(TokenKind.IDENT, TokenKind.COMMENT, TokenKind.COMMENT, TokenKind.IDENT, TokenKind.EOF),
                tokens.stream().map(Token::kind).toList());
        assertEquals(new Span(2, 7), tokens.get(1).span());
        assertEquals(new Span(8, 13), tokens.get(2).span());
        assertEquals(0, diagnostics.size());
    }

    @Test
    void illegalCharacters() {
        assertEquals(List.of(TokenKind.IDENT, TokenKind.ERROR, TokenKind.IDENT, TokenKind.EOF), kinds("a ? b"));
        assertEquals("Illegal character in text: ?", diagnostics.all().get(0).message());
        lex("% caf\u00C3\u00A9");
        assertEquals("Illegal character in comment: &C", diagnostics.all().get(0).message());
        assertEquals("Illegal character in comment: &)", diagnostics.all().get(1).message());
    }

    @Test
    void tokensCoverTheTextInOrder() {
        String text = "p = proc (a: int) returns (int)\n  return(a ** 2) % square\n  end p\n";
        List<Token> tokens = lex(text);
        int last = 0;
        for (Token t : tokens) {
            assertTrue(t.start() >= last, t.toString());
            for (int i = last; i < t.start(); i++) {
                assertTrue(Character.isWhitespace(text.charAt(i)), "gap is white space");
            }
            last = t.end();
        }
        assertEquals(text.length(), last);
    }
}
