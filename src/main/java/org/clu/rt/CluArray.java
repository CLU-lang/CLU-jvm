package org.clu.rt;

import java.util.Arrays;

/**
 * A CLU array: mutable, with a low bound, growing and shrinking at both ends.
 *
 * <p>The elements are stored either as {@code long} (types int, bool, char and real, the real
 * as its bit pattern) or as objects. Which one is fixed when the array is created and follows
 * from the element type. The generic accessors box primitive elements as {@link Long}.
 */
public final class CluArray {

    private static final int MIN_CAPACITY = 8;

    private final boolean prim;
    private long[] p;
    private Object[] o;
    /** Index in the backing array of the first element. */
    private int off;
    private int size;
    private long low;

    public CluArray(boolean prim, long low, int capacity) {
        this.prim = prim;
        this.low = low;
        int n = Math.max(capacity, MIN_CAPACITY);
        if (prim) {
            p = new long[n];
        } else {
            o = new Object[n];
        }
    }

    public CluArray(boolean prim) {
        this(prim, 1, 0);
    }

    public boolean isPrim() {
        return prim;
    }

    public long low() {
        return low;
    }

    public long high() {
        return low + size - 1;
    }

    public int size() {
        return size;
    }

    public void setLow(long low) {
        this.low = low;
    }

    private int capacity() {
        return prim ? p.length : o.length;
    }

    /*
     * The bounds of every array satisfy low + size - 1 <= Long.MAX_VALUE, and with 32-bit int
     * both bounds are ints (ArrayOps.checkArray for every operation that changes them). Then
     * i - low, computed modulo 2^64 (or modulo 2^32 for 32-bit int), is below size as an
     * unsigned number exactly when low <= i <= high: a wrapped difference that lands in
     * [0, size) would need low + size - 1 to pass the largest value. So one comparison checks
     * both bounds.
     */

    /*
     * index, index32 and the fetch and store methods on top of them are on the hot path of the
     * generated code. Each must stay within the JIT's size limit for inlining a method at any
     * call site (35 bytes of bytecode), so the throw lives in a method of its own
     * (InlineSizeTest).
     */

    private int index(long i) {
        long k = i - low;
        if (Long.compareUnsigned(k, size) >= 0) {
            throw bounds();
        }
        return off + (int) k;
    }

    /** {@link #index(long)} for an array of a program with 32-bit int. */
    private int index32(int i) {
        int k = i - (int) low;
        if (Integer.compareUnsigned(k, size) >= 0) {
            throw bounds();
        }
        return off + k;
    }

    private static CluSignal bounds() {
        return new CluSignal("bounds");
    }

    /** {@link #fetchL(long)} for a program with 32-bit int. */
    public long fetchL32(int i) {
        return p[index32(i)];
    }

    /** {@link #fetchO(long)} for a program with 32-bit int. */
    public Object fetchO32(int i) {
        return o[index32(i)];
    }

    /** {@link #storeL(long, long)} for a program with 32-bit int. */
    public void storeL32(int i, long v) {
        p[index32(i)] = v;
    }

    /** {@link #storeO(long, Object)} for a program with 32-bit int. */
    public void storeO32(int i, Object v) {
        o[index32(i)] = v;
    }

    public long fetchL(long i) {
        return p[index(i)];
    }

    public Object fetchO(long i) {
        return o[index(i)];
    }

    public Object fetch(long i) {
        int k = index(i);
        return prim ? (Object) p[k] : o[k];
    }

    public void storeL(long i, long v) {
        p[index(i)] = v;
    }

    public void storeO(long i, Object v) {
        o[index(i)] = v;
    }

    public void store(long i, Object v) {
        int k = index(i);
        if (prim) {
            p[k] = (Long) v;
        } else {
            o[k] = v;
        }
    }

    /** The element at a zero-based position; no bounds check beyond the backing array. */
    public long atL(int position) {
        return p[off + position];
    }

    public Object atO(int position) {
        return o[off + position];
    }

    public Object at(int position) {
        return prim ? (Object) p[off + position] : o[off + position];
    }

    /** Makes room for one more element at the high end (the reallocation is a slow path). */
    private void growHigh() {
        if (off + size == capacity()) {
            reallocateSlow(off, Math.max(MIN_CAPACITY, size));
        }
    }

    private void growLow() {
        if (off == 0) {
            reallocateSlow(Math.max(MIN_CAPACITY, size), capacity() - size);
        }
    }

    /** Moves the elements to a new backing array with the given free space on both sides. */
    private void reallocateSlow(int before, int after) {
        int n = before + size + after;
        if (prim) {
            long[] np = new long[n];
            System.arraycopy(p, off, np, before, size);
            p = np;
        } else {
            Object[] no = new Object[n];
            System.arraycopy(o, off, no, before, size);
            o = no;
        }
        off = before;
    }

    public void addhL(long v) {
        growHigh();
        p[off + size++] = v;
    }

    public void addhO(Object v) {
        growHigh();
        o[off + size++] = v;
    }

    public void addh(Object v) {
        if (prim) {
            addhL((Long) v);
        } else {
            addhO(v);
        }
    }

    public void addl(Object v) {
        growLow();
        off--;
        size++;
        low--;
        if (prim) {
            p[off] = (Long) v;
        } else {
            o[off] = v;
        }
    }

    public void addlL(long v) {
        growLow();
        off--;
        size++;
        low--;
        p[off] = v;
    }

    public void addlO(Object v) {
        growLow();
        off--;
        size++;
        low--;
        o[off] = v;
    }

    /** Removes the element at the high end of an array that stores longs and returns it. */
    public long remhL() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        size--;
        return p[off + size];
    }

    /** Removes the element at the low end of an array that stores longs and returns it. */
    public long remlL() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        long v = p[off];
        off++;
        size--;
        low++;
        return v;
    }

    public long bottomL() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        return p[off];
    }

    public long topL() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        return p[off + size - 1];
    }

    public Object remh() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        size--;
        if (prim) {
            return p[off + size];
        }
        Object v = o[off + size];
        o[off + size] = null;
        return v;
    }

    public Object reml() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        Object v;
        if (prim) {
            v = p[off];
        } else {
            v = o[off];
            o[off] = null;
        }
        off++;
        size--;
        low++;
        return v;
    }

    public Object bottom() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        return at(0);
    }

    public Object top() {
        if (size == 0) {
            throw new CluSignal("bounds");
        }
        return at(size - 1);
    }

    /**
     * Keeps the {@code count} elements starting at index {@code newLow}: the array gets the low
     * bound {@code newLow} and the size {@code min(count, high - newLow + 1)}.
     */
    public void trim(long newLow, long count) {
        // newLow - low is below 2^64 when newLow >= low, so an unsigned comparison is exact
        long k = newLow - low;
        if (newLow < low || Long.compareUnsigned(k, size) > 0) {
            throw new CluSignal("bounds");
        }
        if (count < 0) {
            throw new CluSignal("negative_size");
        }
        int keep = (int) Math.min(count, size - k);
        int newOff = off + (int) k;
        if (!prim) {
            Arrays.fill(o, off, newOff, null);
            Arrays.fill(o, newOff + keep, off + size, null);
        }
        off = newOff;
        size = keep;
        low = newLow;
    }

    /** A copy with the same bounds and the same elements. */
    public CluArray copy1() {
        CluArray a = new CluArray(prim, low, size);
        if (prim) {
            System.arraycopy(p, off, a.p, 0, size);
        } else {
            System.arraycopy(o, off, a.o, 0, size);
        }
        a.size = size;
        return a;
    }

    public static CluArray fillL(long low, int count, long v) {
        CluArray a = new CluArray(true, low, count);
        Arrays.fill(a.p, 0, count, v);
        a.size = count;
        return a;
    }

    public static CluArray fillO(long low, int count, Object v) {
        CluArray a = new CluArray(false, low, count);
        Arrays.fill(a.o, 0, count, v);
        a.size = count;
        return a;
    }
}
