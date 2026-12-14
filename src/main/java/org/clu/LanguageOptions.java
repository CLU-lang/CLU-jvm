package org.clu;

/**
 * Options that change the language accepted or its meaning.
 *
 * @param intBits the width of {@code int} in bits: 32, as in the reference implementation, or 64
 */
public record LanguageOptions(int intBits) {

    /** The reference language: a 32-bit {@code int}. */
    public static final LanguageOptions DEFAULT = new LanguageOptions(32);

    public LanguageOptions {
        if (intBits != 32 && intBits != 64) {
            throw new IllegalArgumentException("int must be 32 or 64 bits wide: " + intBits);
        }
    }

    /** The largest {@code int}. */
    public long intMax() {
        return intBits == 32 ? Integer.MAX_VALUE : Long.MAX_VALUE;
    }

    /** The smallest {@code int}. */
    public long intMin() {
        return intBits == 32 ? Integer.MIN_VALUE : Long.MIN_VALUE;
    }
}
