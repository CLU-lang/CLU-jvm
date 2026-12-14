package org.clu.rt;

/**
 * The parts of {@code encode} and {@code decode} that both back ends share: the operations of
 * the types without parameters and the headers of arrays, sequences, records and oneofs. The
 * format of the file is that of {@link CluIstream}. The methods hold no state.
 *
 * <p>A parameter {@code wide} tells whether {@code int} has 64 bits; an integer read from the
 * file must fit into an {@code int} of that width.
 */
public final class Codec {

    private Codec() {
    }

    private static int bits(boolean wide) {
        return wide ? 64 : 32;
    }

    /** The exception for data that is not the encoding of a value of the expected type. */
    public static CluSignal badFormat() {
        return new CluSignal("not_possible", "bad format");
    }

    // ---------------------------------------------------------------- integers and headers

    public static void putInt(CluIstream ist, long v) {
        ist.puti(v);
    }

    public static long getInt(CluIstream ist, boolean wide) {
        return ist.geti(bits(wide));
    }

    /** The number of elements of an array or sequence. */
    public static long size(CluIstream ist, boolean wide) {
        long size = ist.geti(bits(wide));
        if (size < 0 || size > Integer.MAX_VALUE - 16) {
            throw badFormat();
        }
        return size;
    }

    /**
     * The low bound and the number of elements of an array: both are ints, and so is the high
     * bound they give.
     */
    public static long[] arrayHeader(CluIstream ist, boolean wide) {
        long low = ist.geti(bits(wide));
        long size = size(ist, wide);
        long max = wide ? Long.MAX_VALUE : Integer.MAX_VALUE;
        if (low > max - size) {
            throw badFormat();
        }
        return new long[] { low, size };
    }

    /** Reads the number of fields of a record or struct, which must be {@code n}. */
    public static void fields(CluIstream ist, long n, boolean wide) {
        if (ist.geti(bits(wide)) != n) {
            throw badFormat();
        }
    }

    /** Reads the tag of a oneof or variant with {@code n} tags, as its position counted from 0. */
    public static long tag(CluIstream ist, long n, boolean wide) {
        long tag = ist.geti(bits(wide));
        if (tag < 1 || tag > n) {
            throw badFormat();
        }
        return tag - 1;
    }

    // ---------------------------------------------------------------- types without parameters

    public static void encodeNull(Object n, CluIstream ist) {
        ist.puti(0);
    }

    public static Object decodeNull(CluIstream ist, boolean wide) {
        if (ist.geti(bits(wide)) != 0) {
            throw badFormat();
        }
        return CluNull.NIL;
    }

    public static void encodeBool(boolean b, CluIstream ist) {
        ist.puti(b ? 1 : 0);
    }

    public static boolean decodeBool(CluIstream ist, boolean wide) {
        long v = ist.geti(bits(wide));
        if (v != 0 && v != 1) {
            throw badFormat();
        }
        return v != 0;
    }

    public static void encodeInt(long i, CluIstream ist) {
        ist.puti(i);
    }

    public static long decodeInt(CluIstream ist, boolean wide) {
        return ist.geti(bits(wide));
    }

    public static void encodeChar(char c, CluIstream ist) {
        ist.puti(c);
    }

    public static char decodeChar(CluIstream ist, boolean wide) {
        long v = ist.geti(bits(wide));
        if (v < 0 || v > 255) {
            throw badFormat();
        }
        return (char) v;
    }

    /** A real is the bit pattern of its single precision value, as a signed 32-bit int. */
    public static void encodeReal(float r, CluIstream ist) {
        ist.puti(Float.floatToRawIntBits(r));
    }

    public static float decodeReal(CluIstream ist, boolean wide) {
        long v = ist.geti(bits(wide));
        if (v != (int) v) {
            throw badFormat();
        }
        return Float.intBitsToFloat((int) v);
    }

    public static void encodeString(String s, CluIstream ist) {
        ist.putbv(s);
    }

    public static String decodeString(CluIstream ist, boolean wide) {
        return ist.getbv(bits(wide));
    }
}
