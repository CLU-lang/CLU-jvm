package org.clu.rt;

/**
 * The text that the {@code print} operations of the library hand to a {@code pstream}, as in
 * the reference implementation. Both back ends use these methods; the operations of
 * {@code pstream} itself are written in CLU. The methods hold no state.
 */
public final class Forms {

    private Forms() {
    }

    public static String boolForm(boolean b) {
        return b ? "true" : "false";
    }

    public static String intForm(long i) {
        return Long.toString(i);
    }

    public static String realForm(float r) {
        return Reals.unparse(r);
    }

    /**
     * Appends the printed form of a character: printable ASCII stands for itself, except the
     * quote and the backslash; control characters are written as {@code \n}, {@code \t},
     * {@code \p}, {@code \b}, {@code \r}, {@code \v} or {@code \^X}, delete as {@code \^?}; a
     * character with the eighth bit set gets the prefix {@code \&} if its lower seven bits are
     * printable and is written as {@code \!X} otherwise.
     */
    private static void escape(StringBuilder b, int c, char quote) {
        boolean meta = (c & 0x80) != 0;
        int low = c & 0x7f;
        if (low == 0x7f) {
            b.append(meta ? "\\!" : "\\^").append('?');
        } else if (low == quote || low == '\\') {
            b.append(meta ? "\\&" : "\\").append((char) low);
        } else if (low >= ' ') {
            b.append(meta ? "\\&" : "").append((char) low);
        } else if (meta) {
            b.append("\\!").append((char) (low + 0x40));
        } else {
            switch (low) {
                case '\n' -> b.append("\\n");
                case '\t' -> b.append("\\t");
                case '\f' -> b.append("\\p");
                case '\b' -> b.append("\\b");
                case '\r' -> b.append("\\r");
                case 0x0B -> b.append("\\v");
                default -> b.append("\\^").append((char) (low + 0x40));
            }
        }
    }

    public static String charForm(char c) {
        StringBuilder b = new StringBuilder("'");
        escape(b, c, '\'');
        return b.append('\'').toString();
    }

    /** A string; only the first {@code 16 * maxWidth + 4} characters, then {@code ...}. */
    public static String stringForm(String s, long maxWidth) {
        long limit = maxWidth * 16 + 4;
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            if (i >= limit) {
                b.append("...");
                break;
            }
            escape(b, s.charAt(i), '"');
        }
        return b.append('"').toString();
    }

    /** The start of a printed array: {@code [low}, or {@code [low..high} if it is cut off. */
    public static String arrayHead(CluArray a, long maxWidth) {
        String head = "[" + a.low();
        if (a.size() >= maxWidth) {
            head += ".." + a.high();
        }
        return head;
    }

    /** The start of a printed stream: {@code stream[}, its modes and a space. */
    public static String streamHead(CluStream s) {
        return "stream[" + (s.canRead() ? "R" : "") + (s.canWrite() ? "W" : "") + (s.isClosed() ? "C" : "") + " ";
    }

    /** Whether a stream reads or writes a string, so that its name is not printed. */
    public static boolean isInternal(CluStream s) {
        return s.isStringInput() || s.isStringOutput();
    }
}
