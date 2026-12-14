package org.clu.rt;

import java.util.Arrays;

/**
 * A CLU sequence: immutable, indexed from 1. Like {@link CluArray} it stores its elements
 * either as {@code long} or as objects.
 */
public final class CluSeq {

    public static final CluSeq EMPTY_PRIM = new CluSeq(new long[0]);
    public static final CluSeq EMPTY_REF = new CluSeq(new Object[0]);

    private final long[] p;
    private final Object[] o;

    public CluSeq(long[] elements) {
        this.p = elements;
        this.o = null;
    }

    public CluSeq(Object[] elements) {
        this.p = null;
        this.o = elements;
    }

    public static CluSeq empty(boolean prim) {
        return prim ? EMPTY_PRIM : EMPTY_REF;
    }

    public boolean isPrim() {
        return p != null;
    }

    public int size() {
        return p != null ? p.length : o.length;
    }

    public long atL(int position) {
        return p[position];
    }

    public Object atO(int position) {
        return o[position];
    }

    public Object at(int position) {
        return p != null ? (Object) p[position] : o[position];
    }

    private int index(long i) {
        if (i < 1 || i > size()) {
            throw new CluSignal("bounds");
        }
        return (int) i - 1;
    }

    public long fetchL(long i) {
        return p[index(i)];
    }

    public Object fetchO(long i) {
        return o[index(i)];
    }

    public Object fetch(long i) {
        return at(index(i));
    }

    public CluSeq replace(long i, Object v) {
        int k = index(i);
        if (p != null) {
            long[] np = p.clone();
            np[k] = (Long) v;
            return new CluSeq(np);
        }
        Object[] no = o.clone();
        no[k] = v;
        return new CluSeq(no);
    }

    public CluSeq addh(Object v) {
        int n = size();
        if (p != null) {
            long[] np = Arrays.copyOf(p, n + 1);
            np[n] = (Long) v;
            return new CluSeq(np);
        }
        Object[] no = Arrays.copyOf(o, n + 1);
        no[n] = v;
        return new CluSeq(no);
    }

    public CluSeq addl(Object v) {
        int n = size();
        if (p != null) {
            long[] np = new long[n + 1];
            System.arraycopy(p, 0, np, 1, n);
            np[0] = (Long) v;
            return new CluSeq(np);
        }
        Object[] no = new Object[n + 1];
        System.arraycopy(o, 0, no, 1, n);
        no[0] = v;
        return new CluSeq(no);
    }

    /** The elements at zero-based positions {@code from} (inclusive) to {@code to} (exclusive). */
    public CluSeq slice(int from, int to) {
        return p != null ? new CluSeq(Arrays.copyOfRange(p, from, to)) : new CluSeq(Arrays.copyOfRange(o, from, to));
    }

    public CluSeq concat(CluSeq other) {
        int n = size();
        int m = other.size();
        if (p != null) {
            long[] np = Arrays.copyOf(p, n + m);
            System.arraycopy(other.p, 0, np, n, m);
            return new CluSeq(np);
        }
        Object[] no = Arrays.copyOf(o, n + m);
        System.arraycopy(other.o, 0, no, n, m);
        return new CluSeq(no);
    }
}
