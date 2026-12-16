package org.clu.rt;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/**
 * The type real as the reference implementation has it: IEEE single precision, converted to
 * text by the C library. Used by the interpreter and by the evaluation of constants.
 *
 * <p>A real travels through the interpreter as the bit pattern of the {@code double} that has
 * the same value as the single-precision number.
 */
public final class Reals {

    private Reals() {
    }

    public static float of(long bits) {
        return (float) Double.longBitsToDouble(bits);
    }

    public static long bits(float v) {
        return Double.doubleToRawLongBits(v);
    }

    // ---------------------------------------------------------------- C formatting

    /** A NaN as C prints it: {@code -nan} if its sign bit is set. */
    private static String nan(double v) {
        return Double.doubleToRawLongBits(v) < 0 ? "-nan" : "nan";
    }

    /** {@code printf("%.<precision>e", v)}: exact value, ties to even. */
    public static String formatE(double v, int precision) {
        if (Double.isNaN(v)) {
            return nan(v);
        }
        if (Double.isInfinite(v)) {
            return v < 0 ? "-inf" : "inf";
        }
        StringBuilder b = new StringBuilder();
        if (v < 0 || v == 0 && 1 / v < 0) {
            b.append('-');
            v = -v;
        }
        int exponent = 0;
        String digits;
        if (v == 0) {
            digits = "0".repeat(precision + 1);
        } else {
            BigDecimal d = new BigDecimal(v);
            BigDecimal rounded = d.round(new java.math.MathContext(precision + 1, RoundingMode.HALF_EVEN));
            digits = rounded.unscaledValue().toString();
            exponent = rounded.precision() - rounded.scale() - 1;
            if (digits.length() < precision + 1) {
                digits = digits + "0".repeat(precision + 1 - digits.length());
            }
        }
        b.append(digits.charAt(0));
        if (precision > 0) {
            b.append('.').append(digits, 1, precision + 1);
        }
        b.append('e').append(exponent < 0 ? '-' : '+');
        int e = Math.abs(exponent);
        if (e < 10) {
            b.append('0');
        }
        b.append(e);
        return b.toString();
    }

    /** {@code printf("%.<precision>f", v)}: exact value, ties to even. */
    public static String formatF(double v, int precision) {
        if (Double.isNaN(v)) {
            return nan(v);
        }
        if (Double.isInfinite(v)) {
            return v < 0 ? "-inf" : "inf";
        }
        boolean negative = v < 0 || v == 0 && 1 / v < 0;
        String s = new BigDecimal(Math.abs(v)).setScale(precision, RoundingMode.HALF_EVEN).toPlainString();
        return negative ? "-" + s : s;
    }

    // ---------------------------------------------------------------- operations

    /** {@code real$unparse}: {@code printf("%e")}. */
    public static String unparse(float v) {
        return formatE(v, 6);
    }

    private static final Pattern NUMBER = Pattern.compile(
            "[+-]?(?:[0-9]+\\.?[0-9]*|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");

    /**
     * {@code real$parse}: the whole string must be a real: an optional sign, digits with an
     * optional point and fraction or a point and digits, and an optional exponent; no blanks.
     * Anything else signals {@code bad_format}. A value too large for a real signals
     * {@code overflow}, a nonzero value too small for one {@code underflow}.
     */
    public static float parse(String s) {
        if (!NUMBER.matcher(s).matches()) {
            throw new CluSignal("bad_format");
        }
        float v = Float.parseFloat(s);
        if (Float.isInfinite(v)) {
            throw new CluSignal("overflow");
        }
        if (v == 0.0f && NONZERO_DIGIT.matcher(s).find()) {
            throw new CluSignal("underflow");
        }
        return v;
    }

    /** A nonzero digit before the exponent. */
    private static final Pattern NONZERO_DIGIT = Pattern.compile("^[^eE]*[1-9]");

    /**
     * The value a real constant has in a compiled program. The reference compiler writes
     * constants into the C code with {@code real$unparse}, that is with seven significant
     * digits, and the C compiler reads them back.
     */
    public static float constant(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return v;
        }
        return (float) Double.parseDouble(unparse(v));
    }

    /** The exponent e with r = m * 10**e and 1 &lt;= |m| &lt; 10; 0.0, infinities and NaN have none. */
    public static long exponent(float r) {
        if (r == 0.0f || !Float.isFinite(r)) {
            throw new CluSignal("undefined");
        }
        float mant = Math.abs(r);
        long exp = 0;
        while (mant >= 10.0) {
            mant = (float) (mant / 10.0);
            exp++;
        }
        while (mant < 1.0) {
            mant = (float) (mant * 10.0);
            exp--;
        }
        return exp;
    }

    /** The mantissa m of {@link #exponent}; that of 0.0, an infinity or NaN is the value itself. */
    public static float mantissa(float r) {
        if (r == 0.0f || !Float.isFinite(r)) {
            return r;
        }
        float mant = Math.abs(r);
        while (mant >= 10.0) {
            mant = (float) (mant / 10.0);
        }
        while (mant < 1.0) {
            mant = (float) (mant * 10.0);
        }
        return r < 0 ? -mant : mant;
    }

    /** {@code real$div}: signals {@code zero_divide} if the divisor is zero. */
    public static float div(float a, float b) {
        if (b == 0.0f) {
            throw new CluSignal("zero_divide");
        }
        return a / b;
    }

    /** {@code real$abs}: the value itself unless it is less than zero, so -0.0 stays -0.0. */
    public static float abs(float a) {
        return a >= 0 ? a : -a;
    }

    /** {@code real$min}: the first value unless the second is less. */
    public static float min(float a, float b) {
        return a <= b ? a : b;
    }

    /** {@code real$max}: the first value unless the second is greater. */
    public static float max(float a, float b) {
        return a >= b ? a : b;
    }

    /**
     * {@code real$power}: {@code complex_result} for a negative number to a power that is not
     * whole, {@code zero_divide} for zero to a negative power, and {@code overflow} if the result
     * is otherwise not a number.
     */
    public static float power(float a, float b) {
        if (a < 0 && b != Math.floor(b)) {
            throw new CluSignal("complex_result");
        }
        if (a == 0 && b < 0) {
            throw new CluSignal("zero_divide");
        }
        double result = Math.pow(a, b);
        if (Double.isNaN(result)) {
            throw new CluSignal("overflow");
        }
        return (float) result;
    }

    /** {@code real$r2i} with 32 bits. */
    public static int r2i32(float r) {
        return (int) toInt(r, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /** {@code real$r2i} with 64 bits. */
    public static long r2i64(float r) {
        return toInt(r, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /** {@code real$trunc}: the same as {@code r2i}, which truncates as well. */
    public static long trunc(float r, long intMin, long intMax) {
        return toInt(r, intMin, intMax);
    }

    /** {@code real$trunc} with 32 bits. */
    public static int trunc32(float r) {
        return (int) trunc(r, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /** {@code real$trunc} with 64 bits. */
    public static long trunc64(float r) {
        return trunc(r, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /**
     * {@code r} truncated toward zero; {@code overflow} if that is not an int (the reals from
     * {@code intMin} up to, but not including, {@code -intMin}), and for NaN.
     */
    public static long toInt(float r, long intMin, long intMax) {
        if (!(r >= (float) intMin && r < -(float) intMin)) {
            throw new CluSignal("overflow");
        }
        return (long) r;
    }

    // ---------------------------------------------------------------- e_form, f_form, g_form

    /** The digits and exponent of a real, as {@code _unparse_real} computes them. */
    private static final class Digits {
        boolean minus;
        /** Nine digits; the value is 0.d1d2...d9 * 10**exponent. */
        char[] digits;
        int exponent;

        Digits(float x) {
            if (x == 0.0f) {
                digits = new char[] { '0' };
                return;
            }
            minus = x < 0;
            float mant = Math.abs(x);
            while (mant >= 1.0) {
                mant = (float) (mant / 10.0);
                exponent++;
            }
            while (mant < 0.1) {
                mant = (float) (mant * 10.0);
                exponent--;
            }
            // "%11.9f": one digit, a period and nine digits; the first two characters are dropped
            digits = formatF(mant, 9).substring(2).toCharArray();
        }

        char at(int i) {
            return i < digits.length ? digits[i] : 0;
        }

        /**
         * {@code _round_real}: rounds to {@code count} digits in place.
         *
         * @return whether the rounding carried into a new leading digit
         */
        boolean round(int count) {
            int num = Math.max(1, Math.min(9, count));
            if (at(num) >= '5') {
                boolean done = false;
                for (int i = num - 1; i >= 0; i--) {
                    if (digits[i] == '9') {
                        digits[i] = '0';
                    } else {
                        digits[i]++;
                        done = true;
                        break;
                    }
                }
                if (!done) {
                    digits[0] = '1';
                    significant = 1;
                    return true;
                }
            }
            int nz = num;
            for (int i = num - 1; i >= 0; i--) {
                if (digits[i] != '0') {
                    break;
                }
                nz--;
            }
            significant = nz;
            return false;
        }

        /** The number of digits after rounding, without trailing zeros. */
        int significant;
    }

    private static void checkWidths(long i, long f) {
        if (i < 0 || f < 0 || i == 0 && f == 0) {
            throw new CluSignal("illegal_field_width");
        }
    }

    /** {@code f_form(x, i, f)}: at most {@code i} digits before the period, {@code f} after it. */
    public static String fForm(float x, long iArg, long fArg) {
        checkWidths(iArg, fArg);
        if (!Float.isFinite(x)) {
            return unparse(x); // an infinity or NaN has no digits
        }
        int i = (int) iArg;
        int f = (int) fArg;
        Digits d = new Digits(x);
        int expon = d.exponent;
        int ndigs = 0;
        if (x != 0.0f) {
            if (d.round(expon + f)) {
                expon++;
            }
            ndigs = d.significant;
            if (expon > i) {
                throw new CluSignal("insufficient_field_width");
            }
        }
        int n = f + 1;
        if (i > 0) {
            if (expon > 0) {
                n += expon;
                if (i > expon) {
                    i = expon;
                }
            } else {
                n++;
                if (i > 1) {
                    i = 1;
                }
            }
        }
        if (d.minus) {
            n++;
        }
        char[] res = new char[n];
        n = 0;
        if (d.minus) {
            res[n++] = '-';
        }
        int j = 0;
        while (true) {
            if (i == 0) {
                res[n++] = '.';
                if (f == 0) {
                    break;
                }
            }
            char c = '0';
            if (expon >= i && j < ndigs) {
                c = d.digits[j++];
            }
            res[n++] = c;
            i--;
            if (i >= 0) {
                continue;
            }
            f--;
            if (f <= 0) {
                break;
            }
        }
        return new String(res);
    }

    /** {@code e_form(x, i, f)}: {@code i} digits before the period, {@code f} after it, and an exponent. */
    public static String eForm(float x, long iArg, long fArg) {
        checkWidths(iArg, fArg);
        if (!Float.isFinite(x)) {
            return unparse(x); // an infinity or NaN has no digits
        }
        int i = (int) iArg;
        int f = (int) fArg;
        Digits d = new Digits(x);
        int expon = d.exponent;
        int ndigs = 0;
        if (x != 0.0f) {
            int carry = d.round(i + f) ? 1 : 0;
            ndigs = d.significant;
            expon = expon + carry - i;
        }
        int n = i + f + 5;
        if (d.minus) {
            n++;
        }
        if (f == 0) {
            n--;
        }
        char[] res = new char[n];
        n = 0;
        if (d.minus) {
            res[n++] = '-';
        }
        int j = 0;
        while (true) {
            if (i == 0) {
                if (f == 0) {
                    break;
                }
                res[n++] = '.';
                i = -1;
            }
            char c = '0';
            if (j < ndigs) {
                c = d.digits[j++];
            }
            res[n++] = c;
            if (i > 0) {
                i--;
                continue;
            }
            f--;
            if (f == 0) {
                break;
            }
        }
        res[n] = 'e';
        if (x == 0.0f) {
            expon = 0;
        }
        if (expon >= 0) {
            res[n + 1] = '+';
        } else {
            res[n + 1] = '-';
            expon = -expon;
        }
        res[n + 2] = (char) (expon / 10 + '0');
        res[n + 3] = (char) (expon % 10 + '0');
        return new String(res);
    }

    /** {@code g_form(x, i, f)}: like {@code f_form} if the number fits, else like {@code e_form}. */
    public static String gForm(float x, long i, long f) {
        checkWidths(i, f);
        if (!Float.isFinite(x)) {
            return unparse(x); // an infinity or NaN has no digits
        }
        long expon = 0;
        if (x != 0.0f) {
            expon = exponent(x);
        }
        if (x == 0.0f || expon >= -1 && expon < i) {
            try {
                return fForm(x, i, f);
            } catch (CluSignal s) {
                if (!s.name.equals("insufficient_field_width")) {
                    throw s;
                }
            }
        }
        long digits = i + f - 5;
        if (digits >= 0) {
            return eForm(x, 1, digits);
        }
        throw new CluSignal("insufficient_field_width");
    }

    // The reference implementation declares sqrt, exp and sin but does not implement them, and
    // its cos and tan call sin (see pclu-notes.md); these compute the single precision results.

    public static float sqrt(float x) {
        if (x < 0) {
            throw new CluSignal("complex_result");
        }
        return (float) Math.sqrt(x);
    }

    public static float exp(float x) {
        float v = (float) Math.exp(x);
        if (Float.isInfinite(v)) {
            throw new CluSignal("overflow");
        }
        if (v == 0 && !Float.isInfinite(x)) {
            throw new CluSignal("underflow");
        }
        return v;
    }

    public static float log(float x) {
        if (x <= 0) {
            throw new CluSignal("undefined");
        }
        return (float) Math.log(x);
    }

    public static float sin(float x) {
        return (float) Math.sin(x);
    }

    public static float cos(float x) {
        return (float) Math.cos(x);
    }

    public static float tan(float x) {
        float v = (float) Math.tan(x);
        if (Float.isInfinite(v)) {
            throw new CluSignal("overflow");
        }
        return v;
    }
}
