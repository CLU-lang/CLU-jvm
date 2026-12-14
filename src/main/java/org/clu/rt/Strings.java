package org.clu.rt;

/**
 * The operations of {@code string} that can signal or need more than one bytecode instruction.
 * The interpreter and compiled programs share them. Indexes are counted from 1, as in CLU; the
 * methods with {@code long} indexes are those of a 64-bit {@code int}.
 */
public final class Strings {

    private Strings() {
    }

    private static CluSignal bounds() {
        return new CluSignal("bounds");
    }

    /** {@code string$fetch}. */
    public static char fetch(String s, int index) {
        if (index < 1 || index > s.length()) {
            throw bounds();
        }
        return s.charAt(index - 1);
    }

    /** {@code string$fetch} with a 64-bit index. */
    public static char fetch(String s, long index) {
        if (index < 1 || index > s.length()) {
            throw bounds();
        }
        return s.charAt((int) index - 1);
    }

    /** {@code string$substr}: at most {@code length} characters from {@code start} on. */
    public static String substr(String s, long start, long length) {
        if (start <= 0 || start > s.length() + 1) {
            throw bounds();
        }
        if (length < 0) {
            throw new CluSignal("negative_size");
        }
        int from = (int) start - 1;
        int count = (int) Math.min(length, s.length() - from);
        return s.substring(from, from + count);
    }

    /** {@code string$rest}: the characters from {@code start} on. */
    public static String rest(String s, long start) {
        if (start <= 0 || start > s.length() + 1) {
            throw bounds();
        }
        return s.substring((int) start - 1);
    }

    /** {@code string$indexs}: the index of the first occurrence of {@code part} in {@code s}, or 0. */
    public static int indexs(String part, String s) {
        return s.isEmpty() ? 0 : s.indexOf(part) + 1;
    }

    /** {@code string$indexc}: the index of the first occurrence of {@code c} in {@code s}, or 0. */
    public static int indexc(char c, String s) {
        return s.indexOf(c) + 1;
    }

    /** {@code string$append}. */
    public static String append(String s, char c) {
        return s + c;
    }

    /** {@code string$c2s}. */
    public static String c2s(char c) {
        return String.valueOf(c);
    }

    /** {@code char$i2c}: signals {@code illegal_char} unless the code is from 0 to 255. */
    public static char i2c(long code) {
        if (code < 0 || code > 255) {
            throw new CluSignal("illegal_char");
        }
        return (char) code;
    }

    public static CluArray s2ac(String s) {
        CluArray array = new CluArray(true, 1, s.length());
        for (int i = 0; i < s.length(); i++) {
            array.addhL(s.charAt(i));
        }
        return array;
    }

    public static String ac2s(CluArray array) {
        StringBuilder b = new StringBuilder(array.size());
        for (int i = 0; i < array.size(); i++) {
            b.append((char) array.atL(i));
        }
        return b.toString();
    }

    public static CluSeq s2sc(String s) {
        long[] chars = new long[s.length()];
        for (int i = 0; i < chars.length; i++) {
            chars[i] = s.charAt(i);
        }
        return new CluSeq(chars);
    }

    public static String sc2s(CluSeq seq) {
        StringBuilder b = new StringBuilder(seq.size());
        for (int i = 0; i < seq.size(); i++) {
            b.append((char) seq.atL(i));
        }
        return b.toString();
    }
}
