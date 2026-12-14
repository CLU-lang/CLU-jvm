package org.clu.rt;

/**
 * Operations of arrays, sequences, records and oneofs that both back ends use: the checks of
 * the bounds of arrays and of the tags of oneofs. The methods hold no state.
 *
 * <p>A parameter {@code wide} tells whether {@code int} has 64 bits; with 32 bits the bounds of
 * an array must lie in the 32-bit range (reference manual II.7).
 */
public final class ArrayOps {

    private ArrayOps() {
    }

    /**
     * Checks the low bound and size an array will have: its low and high bounds must be ints;
     * an attempt to create or modify an array otherwise is a failure.
     *
     * @return the low bound
     */
    public static long checkArray(long low, long size, boolean wide) {
        long high;
        try {
            high = Math.addExact(low, size - 1);
        } catch (ArithmeticException e) {
            throw CluSignal.failure("array bounds overflow");
        }
        if (!wide && (high > Integer.MAX_VALUE || high < Integer.MIN_VALUE)) {
            throw CluSignal.failure("array bounds overflow");
        }
        return low;
    }

    /**
     * The high bound. An empty array with the least int as its low bound has no high bound
     * that is an int; as in the reference implementation, leastint - 1 wraps around to maxint.
     */
    public static long high(CluArray a, boolean wide) {
        long h = a.high();
        if (!wide && h < Integer.MIN_VALUE) {
            return Integer.MAX_VALUE;
        }
        return h;
    }

    public static boolean isEmpty(CluArray a) {
        return a.size() == 0;
    }

    /** {@code array$addh} for an array that stores longs. */
    public static void addhL(CluArray a, long v, boolean wide) {
        checkArray(a.low(), a.size() + 1L, wide);
        a.addhL(v);
    }

    /** {@code array$addh} for an array that stores objects. */
    public static void addhO(CluArray a, Object v, boolean wide) {
        checkArray(a.low(), a.size() + 1L, wide);
        a.addhO(v);
    }

    /** {@code array$addl} for an array that stores longs. */
    public static void addlL(CluArray a, long v, boolean wide) {
        checkLow(a, wide);
        a.addlL(v);
    }

    /** {@code array$addl} for an array that stores objects. */
    public static void addlO(CluArray a, Object v, boolean wide) {
        checkLow(a, wide);
        a.addlO(v);
    }

    private static void checkLow(CluArray a, boolean wide) {
        if (a.low() == (wide ? Long.MIN_VALUE : Integer.MIN_VALUE)) {
            throw CluSignal.failure("array bounds overflow");
        }
    }

    /**
     * The element with the given index during {@code array$elements}, which fixed the bounds
     * when it started: if the body of the loop has shrunk the array, the program fails.
     */
    public static long elementL(CluArray a, long index) {
        if (index < a.low() || index > a.high()) {
            throw CluSignal.failure("array bounds exception");
        }
        return a.fetchL(index);
    }

    /** As {@link #elementL}, for an array that stores objects. */
    public static Object elementO(CluArray a, long index) {
        if (index < a.low() || index > a.high()) {
            throw CluSignal.failure("array bounds exception");
        }
        return a.fetchO(index);
    }

    /** {@code value_t} of a oneof or variant: its value if it has the tag, else {@code wrong_tag}. */
    public static Object value(CluOneof o, int tag) {
        if (o.tag != tag) {
            throw new CluSignal("wrong_tag");
        }
        return o.value;
    }

    /** {@code change_t} of a variant. */
    public static void change(CluOneof o, int tag, Object v) {
        o.tag = tag;
        o.value = v;
    }

    /** {@code is_t} of a oneof or variant. */
    public static boolean isTag(CluOneof o, int tag) {
        return o.tag == tag;
    }

    // ---------------------------------------------------------------- operations of the library

    /**
     * The number of elements of a new array or sequence.
     *
     * @throws CluSignal {@code negative_size} if it is negative, a failure if it is too large
     */
    public static int count(long n) {
        if (n < 0) {
            throw new CluSignal("negative_size");
        }
        if (n > Integer.MAX_VALUE - 16) {
            throw CluSignal.failure("huge allocation request");
        }
        return (int) n;
    }

    /** {@code array$create}: any low bound, as a constructor with a low bound is create and addh. */
    public static CluArray create(long low, boolean prim) {
        return new CluArray(prim, low, 0);
    }

    public static CluArray predict(long low, long size, boolean prim) {
        return new CluArray(prim, low, (int) Math.min(Math.abs(size), 1 << 20));
    }

    /** An array with the elements of a sequence. */
    public static CluArray fromSeq(boolean prim, long low, CluSeq s) {
        CluArray a = new CluArray(prim, low, s.size());
        for (int i = 0; i < s.size(); i++) {
            a.addh(s.at(i));
        }
        return a;
    }

    public static CluArray cons(CluSeq s, boolean prim) {
        return fromSeq(prim, 1, s);
    }

    public static CluArray cons2(long low, CluSeq s, boolean prim, boolean wide) {
        return fromSeq(prim, checkArray(low, s.size(), wide), s);
    }

    public static void setLow(CluArray a, long low, boolean wide) {
        a.setLow(checkArray(low, a.size(), wide));
    }

    public static void trim(CluArray a, long low, long size) {
        a.trim(low, size);
    }

    /** {@code array$fill}; the element is boxed the interpreter's way. */
    public static CluArray fill(long low, long size, Object element, boolean prim, boolean wide) {
        int n = count(size);
        long l = checkArray(low, n, wide);
        return prim ? CluArray.fillL(l, n, (Long) element) : CluArray.fillO(l, n, element);
    }

    public static CluArray copy1(CluArray a) {
        return a.copy1();
    }

    /** {@code equal} of arrays and of other mutable objects: the same object. */
    public static boolean same(Object a, Object b) {
        return a == b;
    }
}
