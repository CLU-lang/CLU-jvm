package org.clu.dap;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A verified breakpoint on a line of the program: where it stops, and its condition, hit
 * condition and log message, already checked in the scope of the first statement on the line.
 */
final class Breakpoint {

    /** The condition, an expression of type bool, or {@code null}. */
    final Expression condition;
    /** The hit condition, or {@code null}. */
    final Hits hits;
    /**
     * The parts of the log message, strings and expressions ({@link Expression}), or
     * {@code null} for a breakpoint that stops.
     */
    final List<Object> message;
    /** How often the program came here with the condition true; changed by the program thread only. */
    long count;

    Breakpoint(Expression condition, Hits hits, List<Object> message) {
        this.condition = condition;
        this.hits = hits;
        this.message = message;
    }

    /**
     * A hit condition: the breakpoint stops when the number of hits compares with
     * {@code count} as {@code op} says. A bare number means {@code >=}: stop at that hit and at
     * every later one.
     */
    record Hits(String op, long count) {

        private static final Pattern FORM = Pattern.compile("\\s*(==|=|>=|>|<=|<|%)?\\s*(\\d{1,18})\\s*");

        /** The hit condition written as {@code text}, or {@code null} if it is malformed. */
        static Hits parse(String text) {
            Matcher m = FORM.matcher(text);
            if (!m.matches()) {
                return null;
            }
            String op = m.group(1) == null ? ">=" : m.group(1).equals("=") ? "==" : m.group(1);
            long count = Long.parseLong(m.group(2));
            return op.equals("%") && count == 0 ? null : new Hits(op, count);
        }

        boolean test(long hits) {
            return switch (op) {
                case "==" -> hits == count;
                case ">" -> hits > count;
                case "<=" -> hits <= count;
                case "<" -> hits < count;
                case "%" -> hits % count == 0;
                default -> hits >= count;
            };
        }
    }

    /**
     * Splits a log message into text and the expressions in braces. Two braces in a row in the
     * text stand for one brace; braces inside an expression nest.
     *
     * @param check checks the text of an expression
     * @throws IllegalArgumentException with a message for the user if the message is malformed
     *                                  or an expression has an error in every instance
     */
    static List<Object> message(String text, Function<String, Expression> check) {
        List<Object> parts = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '}') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '}') {
                    plain.append('}');
                    i += 2;
                    continue;
                }
                throw new IllegalArgumentException("a } without { in the log message; write }} for a brace");
            }
            if (c != '{') {
                plain.append(c);
                i++;
                continue;
            }
            if (i + 1 < text.length() && text.charAt(i + 1) == '{') {
                plain.append('{');
                i += 2;
                continue;
            }
            int depth = 1;
            int end = i + 1;
            while (end < text.length() && depth > 0) {
                char d = text.charAt(end);
                if (d == '{') {
                    depth++;
                } else if (d == '}') {
                    depth--;
                }
                end++;
            }
            if (depth > 0) {
                throw new IllegalArgumentException("a { without } in the log message; write {{ for a brace");
            }
            String expression = text.substring(i + 1, end - 1);
            Expression e = check.apply(expression);
            if (!e.perInstance() && e.generic().error() != null) {
                throw new IllegalArgumentException("{" + expression.strip() + "}: " + e.generic().error());
            }
            if (!plain.isEmpty()) {
                parts.add(plain.toString());
                plain.setLength(0);
            }
            parts.add(e);
            i = end;
        }
        if (!plain.isEmpty()) {
            parts.add(plain.toString());
        }
        return parts;
    }
}
