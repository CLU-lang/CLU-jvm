package org.clu.rt;

/**
 * The operations of {@code sequence[t]} that both back ends use. Elements are passed boxed the
 * interpreter's way: int, bool, char and real as a {@link Long}. {@code prim} tells whether the
 * sequence stores its elements as {@code long}.
 */
public final class SeqOps {

    private SeqOps() {
    }

    private static CluSignal bounds() {
        return new CluSignal("bounds");
    }

    public static CluSeq create(boolean prim) {
        return CluSeq.empty(prim);
    }

    public static CluSeq e2s(Object element, boolean prim) {
        return CluSeq.empty(prim).addh(element);
    }

    public static CluSeq subseq(CluSeq s, long first, long length) {
        if (first < 1) {
            throw bounds();
        }
        if (first == 1 && length == s.size()) {
            return s;
        }
        if (first > s.size() + 1) {
            throw bounds();
        }
        if (length < 0) {
            throw new CluSignal("negative_size");
        }
        int from = (int) first - 1;
        int n = (int) Math.min(length, s.size() - from);
        return s.slice(from, from + n);
    }

    public static CluSeq fill(long length, Object element, boolean prim) {
        int n = ArrayOps.count(length);
        if (prim) {
            long[] p = new long[n];
            java.util.Arrays.fill(p, (Long) element);
            return new CluSeq(p);
        }
        Object[] o = new Object[n];
        java.util.Arrays.fill(o, element);
        return new CluSeq(o);
    }

    public static Object bottom(CluSeq s) {
        return s.fetch(1);
    }

    public static Object top(CluSeq s) {
        if (s.size() == 0) {
            throw bounds();
        }
        return s.at(s.size() - 1);
    }

    public static CluSeq replace(CluSeq s, long i, Object element) {
        return s.replace(i, element);
    }

    public static CluSeq addh(CluSeq s, Object element) {
        return s.addh(element);
    }

    public static CluSeq addl(CluSeq s, Object element) {
        return s.addl(element);
    }

    public static CluSeq remh(CluSeq s) {
        if (s.size() == 0) {
            throw bounds();
        }
        return s.slice(0, s.size() - 1);
    }

    public static CluSeq reml(CluSeq s) {
        if (s.size() == 0) {
            throw bounds();
        }
        return s.slice(1, s.size());
    }

    public static CluSeq concat(CluSeq a, CluSeq b) {
        return a.concat(b);
    }

    public static boolean empty(CluSeq s) {
        return s.size() == 0;
    }

    /** A sequence of elements boxed the interpreter's way. */
    public static CluSeq fromObjects(boolean prim, Object[] o) {
        if (!prim) {
            return new CluSeq(o);
        }
        long[] p = new long[o.length];
        for (int i = 0; i < p.length; i++) {
            p[i] = (Long) o[i];
        }
        return new CluSeq(p);
    }

    public static CluSeq a2s(CluArray a, boolean prim) {
        Object[] o = new Object[a.size()];
        for (int i = 0; i < o.length; i++) {
            o[i] = a.at(i);
        }
        return fromObjects(prim, o);
    }

    public static CluArray s2a(CluSeq s, boolean prim) {
        return ArrayOps.fromSeq(prim, 1, s);
    }
}
