package org.clu.rt;

import org.clu.LanguageOptions;

/**
 * The arithmetic of int for one width of int: exact results or the exceptions of the reference
 * manual ({@code overflow}, {@code zero_divide}, {@code negative_exponent}, {@code bad_format}).
 * Used by the interpreter and by the evaluation of constants.
 */
public final class Ints {

    private final long intMin;
    private final long intMax;
    private final boolean wide;

    public Ints(LanguageOptions options) {
        this.intMin = options.intMin();
        this.intMax = options.intMax();
        this.wide = options.intBits() == 64;
    }

    private static CluSignal signal(String name) {
        return new CluSignal(name);
    }

    /** The value if it is an int, else {@code overflow}. */
    public long range(long r) {
        if (r < intMin || r > intMax) {
            throw signal("overflow");
        }
        return r;
    }

    public long add(long a, long b) {
        long r = a + b;
        if (wide ? ((a ^ r) & (b ^ r)) < 0 : r != (int) r) {
            throw signal("overflow");
        }
        return r;
    }

    public long sub(long a, long b) {
        long r = a - b;
        if (wide ? ((a ^ b) & (a ^ r)) < 0 : r != (int) r) {
            throw signal("overflow");
        }
        return r;
    }

    public long mul(long a, long b) {
        if (wide) {
            try {
                return Math.multiplyExact(a, b);
            } catch (ArithmeticException e) {
                throw signal("overflow");
            }
        }
        long r = a * b;
        if (r != (int) r) {
            throw signal("overflow");
        }
        return r;
    }

    /** {@code -a}. */
    public long minus(long a) {
        return sub(0, a);
    }

    /** {@code |a|}. */
    public long abs(long a) {
        return a < 0 ? minus(a) : a;
    }

    /** The remainder r with 0 &lt;= r &lt; |b|. */
    public long mod(long a, long b) {
        if (b == 0) {
            throw signal("zero_divide");
        }
        if (b == Long.MIN_VALUE) {
            // |b| is not a long: r is a if a >= 0, else a - b
            return a >= 0 ? a : a - b;
        }
        return Math.floorMod(a, Math.abs(b));
    }

    /** The quotient q with a = q * b + r and 0 &lt;= r &lt; |b|. */
    public long div(long a, long b) {
        if (b == 0) {
            throw signal("zero_divide");
        }
        if (a == intMin && b == -1) {
            throw signal("overflow");
        }
        long q = a / b;
        if (a % b < 0) {
            q += b > 0 ? -1 : 1;
        }
        return q;
    }

    public long power(long base, long exponent) {
        if (exponent < 0) {
            throw signal("negative_exponent");
        }
        long result = 1;
        long b = base;
        long e = exponent;
        while (true) {
            if ((e & 1) != 0) {
                result = mul(result, b);
            }
            e >>= 1;
            if (e == 0) {
                return result;
            }
            b = mul(b, b);
        }
    }

    public long parse(String s) {
        int i = 0;
        boolean negative = false;
        if (!s.isEmpty() && (s.charAt(0) == '-' || s.charAt(0) == '+')) {
            negative = s.charAt(0) == '-';
            i = 1;
        }
        if (i == s.length()) {
            throw signal("bad_format");
        }
        for (int k = i; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c < '0' || c > '9') {
                throw signal("bad_format");
            }
        }
        // accumulate negatively: the range has one more negative number
        long value = 0;
        for (; i < s.length(); i++) {
            int digit = s.charAt(i) - '0';
            if (value < (intMin + digit) / 10) {
                throw signal("overflow");
            }
            value = value * 10 - digit;
        }
        if (!negative) {
            if (value == intMin) {
                throw signal("overflow");
            }
            value = -value;
        }
        return value;
    }
}
