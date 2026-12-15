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
        // one comparison checks both bounds, as in CluArray
        long k = index - a.low();
        if (Long.compareUnsigned(k, a.size()) >= 0) {
            throw CluSignal.failure("array bounds exception");
        }
        return a.atL((int) k);
    }

    /** {@link #elementL} for a program with 32-bit int. */
    public static long elementL32(CluArray a, int index) {
        int k = index - (int) a.low();
        if (Integer.compareUnsigned(k, a.size()) >= 0) {
            throw CluSignal.failure("array bounds exception");
        }
        return a.atL(k);
    }

    /** As {@link #elementL}, for an array that stores objects. */
    public static Object elementO(CluArray a, long index) {
        long k = index - a.low();
        if (Long.compareUnsigned(k, a.size()) >= 0) {
            throw CluSignal.failure("array bounds exception");
        }
        return a.atO((int) k);
    }

    /** {@link #elementO} for a program with 32-bit int. */
    public static Object elementO32(CluArray a, int index) {
        int k = index - (int) a.low();
        if (Integer.compareUnsigned(k, a.size()) >= 0) {
            throw CluSignal.failure("array bounds exception");
        }
        return a.atO(k);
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

    /**
     * The empty array that {@code array$fill_copy} fills: it checks the size and the bounds the
     * array will have.
     */
    public static CluArray forFill(long low, long size, boolean prim, boolean wide) {
        int n = count(size);
        return new CluArray(prim, checkArray(low, n, wide), n);
    }

    /** {@code copy1} of a record or struct, and {@code s2r} and {@code r2s}: a new record with the same fields. */
    public static CluRecord copyRecord(CluRecord r) {
        return new CluRecord(r.fields.clone());
    }

    /** {@code copy1} of a oneof or variant, and {@code o2v} and {@code v2o}. */
    public static CluOneof copyOneof(CluOneof o) {
        return new CluOneof(o.tag, o.value);
    }

    /** {@code r_gets_r} and {@code r_gets_s}: the fields of {@code from} into {@code to}. */
    public static void assignRecord(CluRecord to, CluRecord from) {
        System.arraycopy(from.fields, 0, to.fields, 0, to.fields.length);
    }

    /** {@code v_gets_v}: the tag and value of {@code from} into {@code to}. */
    public static void assignOneof(CluOneof to, CluOneof from) {
        to.tag = from.tag;
        to.value = from.value;
    }

    /** {@code replace_f} of a struct: a new struct with one field replaced; the value is boxed the interpreter's way. */
    public static CluRecord replaceField(CluRecord r, int field, Object value) {
        Object[] fields = r.fields.clone();
        fields[field] = value;
        return new CluRecord(fields);
    }

    /** {@code equal} and {@code similar} of {@code null}: there is one value of the type. */
    public static boolean nullEqual(Object a, Object b) {
        return true;
    }

    /** {@code equal} of arrays and of other mutable objects: the same object. */
    public static boolean same(Object a, Object b) {
        return a == b;
    }
}
