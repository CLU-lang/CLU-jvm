package org.clu.rt;

/**
 * Large displays of constants, {@code sequence[t]$[...]} and {@code array[t]$[...]} with many
 * elements: the compiler puts the elements in string constants, and these methods decode them,
 * which takes far less code than one instruction sequence for each element.
 *
 * <p>Elements of a primitive kind are numbers in decimal, each followed by a comma; strings are
 * their length in decimal, a colon and their characters.
 */
public final class Displays {

    private Displays() {
    }

    /**
     * Decodes numbers into {@code store}, starting at index {@code offset}.
     *
     * @return the index after the last number
     */
    public static int longs(long[] store, int offset, String data) {
        int i = 0;
        while (i < data.length()) {
            int comma = data.indexOf(',', i);
            store[offset++] = Long.parseLong(data, i, comma, 10);
            i = comma + 1;
        }
        return offset;
    }

    /**
     * Decodes strings into {@code store}, starting at index {@code offset}.
     *
     * @return the index after the last string
     */
    public static int strings(Object[] store, int offset, String data) {
        int i = 0;
        while (i < data.length()) {
            int colon = data.indexOf(':', i);
            int length = Integer.parseInt(data, i, colon, 10);
            store[offset++] = data.substring(colon + 1, colon + 1 + length);
            i = colon + 1 + length;
        }
        return offset;
    }

    /** Appends the elements to an array, as {@code array$addh} does. */
    public static void addAll(CluArray a, long[] elements, boolean wide) {
        for (long e : elements) {
            ArrayOps.addhL(a, e, wide);
        }
    }

    /** Appends the elements to an array, as {@code array$addh} does. */
    public static void addAll(CluArray a, Object[] elements, boolean wide) {
        for (Object e : elements) {
            ArrayOps.addhO(a, e, wide);
        }
    }
}
