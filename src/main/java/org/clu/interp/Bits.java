package org.clu.interp;

import org.clu.rt.CluSignal;

/**
 * The bit operations on integers ({@code i_and}, {@code i_shift}, ...) and the hash routines of
 * the library.
 *
 * <p>An {@code int} has W = 32 or 64 bits in two's complement; bits are numbered from 0 (least
 * significant) to W-1 (the sign bit). A bit field is given by its highest bit {@code start} and its
 * size {@code cnt}: it is bits {@code start-cnt+1 .. start}. Values of the language are Java
 * {@code long}s; with W = 32 they stay in the 32-bit range.
 *
 * <ul>
 *   <li>{@code i_shift(i, n)}: for n &ge; 0, i * 2^n, {@code overflow} if that is not an int; for
 *       n &lt; 0, i / 2^-n rounded toward negative infinity.
 *   <li>{@code i_rotate(i, n)}: the W bits of i rotated left by n mod W.
 *   <li>{@code i_get}, {@code i_set}: the field, shifted to bit 0 and padded with zeros, or
 *       replaced by the low {@code cnt} bits of a value; {@code illegal_size} if cnt &le; 0,
 *       {@code bounds} if start is not a bit number or cnt &gt; start + 1.
 *   <li>{@code i_get1}, {@code i_set1}: one bit; {@code bounds} if it is not a bit number.
 *   <li>{@code i_first1}, {@code i_last1}: the number of the highest (W-1 for a negative number)
 *       or lowest 1 bit; {@code none} for 0.
 *   <li>{@code hash(s, n)}: the characters as signed bytes added up in pairs in 32-bit arithmetic,
 *       the first of each pair shifted left by 16 bits; then |sum| mod |n|, 0 for n = 0.
 *   <li>{@code hash_int(i, n)}: i as an unsigned W-bit number mod |n|, 0 for n = 0.
 * </ul>
 */
final class Bits {

    /** The number of bits of an int. */
    private final int w;

    /** @param wide whether {@code int} has 64 bits */
    Bits(boolean wide) {
        this.w = wide ? 64 : 32;
    }

    private static CluSignal signal(String name) {
        return new CluSignal(name);
    }

    /** The value of the language whose W-bit pattern is the low W bits of {@code u}. */
    private long wrap(long u) {
        return w == 64 ? u : (int) u;
    }

    /** The low {@code n} bits set, 1 &le; n &le; 64. */
    private static long lowBits(long n) {
        return n >= 64 ? -1L : (1L << n) - 1;
    }

    long and(long i, long j) {
        return i & j;
    }

    long or(long i, long j) {
        return i | j;
    }

    long xor(long i, long j) {
        return i ^ j;
    }

    long not(long i) {
        return ~i;
    }

    long shift(long i, long n) {
        if (n >= 0) {
            if (i == 0) {
                return 0;
            }
            if (n >= w) {
                throw signal("overflow");
            }
            long r = i << n;
            // no bit, including the sign, may be lost
            if (r >> n != i || wrap(r) != r) {
                throw signal("overflow");
            }
            return r;
        }
        if (n <= -w) {
            return i < 0 ? -1 : 0;
        }
        return i >> -n;
    }

    long rotate(long i, long n) {
        int k = (int) Math.floorMod(n, (long) w);
        return w == 64 ? Long.rotateLeft(i, k) : Integer.rotateLeft((int) i, k);
    }

    private void checkField(long start, long cnt) {
        if (cnt <= 0) {
            throw signal("illegal_size");
        }
        if (start < 0 || start >= w || cnt > start + 1) {
            throw signal("bounds");
        }
    }

    long get(long i, long start, long cnt) {
        checkField(start, cnt);
        long low = start - cnt + 1;
        return wrap((i >>> low) & lowBits(cnt));
    }

    long set(long i, long start, long cnt, long val) {
        checkField(start, cnt);
        long low = start - cnt + 1;
        long mask = lowBits(cnt) << low;
        return wrap((i & ~mask) | ((val << low) & mask));
    }

    private void checkBit(long bit) {
        if (bit < 0 || bit >= w) {
            throw signal("bounds");
        }
    }

    boolean get1(long i, long bit) {
        checkBit(bit);
        return ((i >>> bit) & 1) != 0;
    }

    long set1(long i, long bit, boolean b) {
        checkBit(bit);
        return wrap(b ? i | (1L << bit) : i & ~(1L << bit));
    }

    long first1(long i) {
        if (i == 0) {
            throw signal("none");
        }
        return i < 0 ? w - 1 : 63 - Long.numberOfLeadingZeros(i);
    }

    long last1(long i) {
        if (i == 0) {
            throw signal("none");
        }
        return Long.numberOfTrailingZeros(i);
    }

    /** {@code |n|} as an unsigned number, also for the most negative {@code long}. */
    private static long unsignedAbs(long n) {
        return n < 0 ? -n : n;
    }

    long hash(String s, long size) {
        int sum = 0;
        for (int j = 0; j < s.length(); j += 2) {
            sum += (byte) s.charAt(j) << 16;
            if (j + 1 < s.length()) {
                sum += (byte) s.charAt(j + 1);
            }
        }
        if (size == 0) {
            return 0;
        }
        return Long.remainderUnsigned(Math.abs((long) sum), unsignedAbs(size));
    }

    long hashInt(long i, long size) {
        if (size == 0) {
            return 0;
        }
        long u = w == 64 ? i : i & 0xFFFF_FFFFL;
        return Long.remainderUnsigned(u, unsignedAbs(size));
    }
}
