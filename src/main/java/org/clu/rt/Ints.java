package org.clu.rt;

import org.clu.LanguageOptions;

/**
 * The arithmetic of int for one width of int: exact results or the exceptions of the reference
 * manual ({@code overflow}, {@code zero_divide}, {@code negative_exponent}, {@code bad_format}).
 * Used by the interpreter and by the evaluation of constants.
 *
 * <p>The static methods are the operations on the representation of each width, a Java
 * {@code int} for 32 bits and a {@code long} for 64 bits; compiled programs invoke them, and the
 * instance methods delegate to them.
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
        return wide ? mod64(a, b) : mod32((int) a, (int) b);
    }

    /** The quotient q with a = q * b + r and 0 &lt;= r &lt; |b|. */
    public long div(long a, long b) {
        return wide ? div64(a, b) : div32((int) a, (int) b);
    }

    public long power(long base, long exponent) {
        return wide ? power64(base, exponent) : power32((int) base, (int) exponent);
    }

    /** {@link #mod} with 32 bits. */
    public static int mod32(int a, int b) {
        // the common case first, small enough for the JIT to inline anywhere (InlineSizeTest)
        return b > 0 ? Math.floorMod(a, b) : mod32Slow(a, b);
    }

    private static int mod32Slow(int a, int b) {
        if (b == 0) {
            throw signal("zero_divide");
        }
        if (b == Integer.MIN_VALUE) {
            // |b| is not an int: r is a if a >= 0, else a - b
            return a >= 0 ? a : a - b;
        }
        return Math.floorMod(a, Math.abs(b));
    }

    /** {@link #mod} with 64 bits. */
    public static long mod64(long a, long b) {
        return b > 0 ? Math.floorMod(a, b) : mod64Slow(a, b);
    }

    private static long mod64Slow(long a, long b) {
        if (b == 0) {
            throw signal("zero_divide");
        }
        if (b == Long.MIN_VALUE) {
            return a >= 0 ? a : a - b;
        }
        return Math.floorMod(a, Math.abs(b));
    }

    /** {@link #div} with 32 bits. */
    public static int div32(int a, int b) {
        // with b > 0 the quotient is the floor of a / b
        return b > 0 ? Math.floorDiv(a, b) : div32Slow(a, b);
    }

    private static int div32Slow(int a, int b) {
        if (b == 0) {
            throw signal("zero_divide");
        }
        if (a == Integer.MIN_VALUE && b == -1) {
            throw signal("overflow");
        }
        int q = a / b;
        if (a % b < 0) {
            q += b > 0 ? -1 : 1;
        }
        return q;
    }

    /** {@link #div} with 64 bits. */
    public static long div64(long a, long b) {
        return b > 0 ? Math.floorDiv(a, b) : div64Slow(a, b);
    }

    private static long div64Slow(long a, long b) {
        if (b == 0) {
            throw signal("zero_divide");
        }
        if (a == Long.MIN_VALUE && b == -1) {
            throw signal("overflow");
        }
        long q = a / b;
        if (a % b < 0) {
            q += b > 0 ? -1 : 1;
        }
        return q;
    }

    /** {@link #power} with 32 bits. */
    public static int power32(int base, int exponent) {
        if (exponent < 0) {
            throw signal("negative_exponent");
        }
        try {
            int result = 1;
            int b = base;
            int e = exponent;
            while (true) {
                if ((e & 1) != 0) {
                    result = Math.multiplyExact(result, b);
                }
                e >>= 1;
                if (e == 0) {
                    return result;
                }
                b = Math.multiplyExact(b, b);
            }
        } catch (ArithmeticException x) {
            throw signal("overflow");
        }
    }

    /** {@link #power} with 64 bits. */
    public static long power64(long base, long exponent) {
        if (exponent < 0) {
            throw signal("negative_exponent");
        }
        try {
            long result = 1;
            long b = base;
            long e = exponent;
            while (true) {
                if ((e & 1) != 0) {
                    result = Math.multiplyExact(result, b);
                }
                e >>= 1;
                if (e == 0) {
                    return result;
                }
                b = Math.multiplyExact(b, b);
            }
        } catch (ArithmeticException x) {
            throw signal("overflow");
        }
    }

    /** {@link #parse} with 32 bits. */
    public static int parse32(String s) {
        return (int) parse(s, Integer.MIN_VALUE);
    }

    /** {@link #parse} with 64 bits. */
    public static long parse64(String s) {
        return parse(s, Long.MIN_VALUE);
    }

    public long parse(String s) {
        return parse(s, intMin);
    }

    private static long parse(String s, long intMin) {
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
