package org.clu.interp;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.clu.LanguageOptions;
import org.clu.ast.TypeSpec;
import org.clu.interp.Builtin.Fn;
import org.clu.rt.ArrayOps;
import org.clu.rt.Bits;
import org.clu.rt.CluArray;
import org.clu.rt.CluIstream;
import org.clu.rt.CluNull;
import org.clu.rt.CluOneof;
import org.clu.rt.CluRecord;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSeq;
import org.clu.rt.CluSignal;
import org.clu.rt.CluStream;
import org.clu.rt.Ints;
import org.clu.rt.Reals;
import org.clu.rt.SeqOps;
import org.clu.rt.Streams;
import org.clu.rt.Strings;
import org.clu.rt.Sys;
import org.clu.rt.World;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * The operations of the built-in types and the library routines that are implemented in Java.
 *
 * <p>Arguments and results are objects; values of the types int, bool, char and real are
 * {@link Long}s: a bool is 0 or 1, a char its code, a real the bit pattern of a double. The
 * operations that programs spend their time in also have nodes that work on unboxed values.
 */
final class Builtins {

    private static final Long TRUE = 1L;
    private static final Long FALSE = 0L;

    private final Interpreter in;
    private final World world;
    private final long intMin;
    private final long intMax;
    private final boolean wide;
    private final Ints ints;
    /** The operations that do not depend on type parameters, by {@code cluster$name} or {@code name}. */
    private final Map<String, Builtin> fixed = new HashMap<>();
    /** The operations made so far for types with parameters and for selector and routine types. */
    private final Map<String, Builtin> made = new HashMap<>();
    private final Printing printing;

    Builtins(Interpreter in, World world, LanguageOptions options) {
        this.in = in;
        this.world = world;
        this.intMin = options.intMin();
        this.intMax = options.intMax();
        this.wide = options.intBits() == 64;
        this.ints = new Ints(options);
        this.printing = new Printing(in);
        registerNull();
        registerBool();
        registerInt();
        registerReal();
        registerChar();
        registerString();
        registerStream();
        registerFileName();
        registerMisc();
        registerRandom();
        registerUseful();
        registerPrint();
        registerIstream();
        registerSystem();
    }

    // ---------------------------------------------------------------- system routines

    /** A date of the library, from its fields: day, month, year, hour, minute and second. */
    private Object date(long[] f) {
        return in.libraryOperation("date", "create").call(new Object[] { f[0], f[1], f[2], f[3], f[4], f[5] });
    }

    private static Object[] boxed(long[] values) {
        Object[] o = new Object[values.length];
        for (int i = 0; i < o.length; i++) {
            o[i] = values[i];
        }
        return o;
    }

    /** The system routines of useful.lib and lowlev.lib that make sense on the JVM. */
    private void registerSystem() {
        put("_environ", a -> Sys.environ(str(a[0])));
        fixed.put("_environs", Builtin.iter("_environs", (a, body) -> yieldAll(Sys.environs(), body)));
        put("_get_pid", a -> Sys.getPid());
        put("_host_name", a -> Sys.hostName());
        put("_real_time", a -> Sys.realTime(wide));
        put("_sleep", a -> {
            Sys.sleepMillis(l(a[0]));
            return null;
        });
        put("_exit", a -> {
            Sys.exit(l(a[0]));
            return null;
        });
        put("_home_dir", a -> Sys.homeDir(str(a[0])));
        put("_file_exists", a -> bool(Sys.fileExistsOfType(world, str(a[0]), l(a[1]))));
        put("_file_facts", a -> boxed(Sys.fileFacts(world, fileName(a[0]))));
        put("link_file", a -> {
            Sys.linkFile(world, fileName(a[0]), fileName(a[1]));
            return null;
        });
        put("symlink_file", a -> {
            Sys.symlinkFile(world, fileName(a[0]), fileName(a[1]));
            return null;
        });
        put("unix_cmd", a -> {
            Sys.unixCmd(world, str(a[0]));
            return null;
        });
        put("set_argv", a -> {
            Sys.setArgv(world, seq(a[0]));
            return null;
        });
        put("host_address", a -> boxed(Sys.hostAddress(str(a[0]))));
        put("_get_version", a -> Sys.getVersion());
        put("_local_time", a -> date(Sys.localTime(l(a[0]), l(a[1]))));

        // the garbage collector interface
        put("_gc$count", a -> Sys.gcCount(wide));
        put("_gc$gc", a -> {
            Sys.collect();
            return null;
        });
        put("_gc_control", a -> {
            Sys.gcControl(l(a[0]), l(a[1]));
            return null;
        });
        for (String name : List.of("_get_active_heap", "_get_max_heap", "_get_min_gc", "_cluref_size")) {
            put(name, a -> Sys.notApplicable());
        }
        for (String name : List.of("_set_max_heap", "_set_min_gc")) {
            put(name, a -> {
                Sys.notApplicable(l(a[0]));
                return null;
            });
        }
        put("_heap_size", a -> Sys.heapSize(wide));
    }

    // ---------------------------------------------------------------- istream, encode, decode

    private int intBits() {
        return wide ? 64 : 32;
    }

    private static CluIstream ist(Object o) {
        return (CluIstream) o;
    }

    private static CluSignal badFormat() {
        return new CluSignal("not_possible", "bad format");
    }

    /** istream and the encode and decode operations of the types without parameters. */
    private void registerIstream() {
        put("istream$open", a -> {
            String name = fileName(a[0]);
            return CluIstream.open(name, world.resolve(name), str(a[1]));
        });
        put("istream$can_read", a -> bool(ist(a[0]).canRead()));
        put("istream$can_write", a -> bool(ist(a[0]).canWrite()));
        put("istream$empty", a -> bool(ist(a[0]).empty()));
        put("istream$reset", a -> {
            ist(a[0]).reset();
            return null;
        });
        put("istream$flush", a -> {
            ist(a[0]).flush();
            return null;
        });
        put("istream$get_date", a -> {
            CluIstream x = ist(a[0]);
            if (x.isClosed()) {
                throw new CluSignal("not_possible", "cannot get date");
            }
            try {
                java.time.LocalDateTime d = java.time.LocalDateTime.ofInstant(
                        Files.getLastModifiedTime(x.path()).toInstant(), java.time.ZoneId.systemDefault());
                return in.libraryOperation("date", "create").call(new Object[] { (long) d.getDayOfMonth(),
                        (long) d.getMonthValue(), (long) d.getYear(), (long) d.getHour(), (long) d.getMinute(),
                        (long) d.getSecond() });
            } catch (IOException e) {
                throw new CluSignal("not_possible", "No such file or directory");
            }
        });
        put("istream$set_date", a -> {
            throw new CluSignal("not_possible", "cannot set date");
        });
        put("istream$get_name", a -> in.libraryOperation("file_name", "parse").call(new Object[] { ist(a[0]).name() }));
        put("istream$close", a -> {
            ist(a[0]).close();
            return null;
        });
        put("istream$abort", a -> {
            ist(a[0]).abort();
            return null;
        });
        put("istream$is_closed", a -> bool(ist(a[0]).isClosed()));
        put("istream$equal", a -> bool(a[0] == a[1]));
        put("istream$similar", a -> bool(a[0] == a[1]));
        put("istream$copy", a -> a[0]);

        put("null_$encode", a -> {
            ist(a[1]).puti(0);
            return null;
        });
        put("null_$decode", a -> {
            if (ist(a[0]).geti(intBits()) != 0) {
                throw badFormat();
            }
            return CluNull.NIL;
        });
        put("bool_$encode", a -> {
            ist(a[1]).puti(l(a[0]));
            return null;
        });
        put("bool_$decode", a -> {
            long v = ist(a[0]).geti(intBits());
            if (v != 0 && v != 1) {
                throw badFormat();
            }
            return bool(v != 0);
        });
        put("int_$encode", a -> {
            ist(a[1]).puti(l(a[0]));
            return null;
        });
        put("int_$decode", a -> ist(a[0]).geti(intBits()));
        put("char_$encode", a -> {
            ist(a[1]).puti(l(a[0]));
            return null;
        });
        put("char_$decode", a -> {
            long v = ist(a[0]).geti(intBits());
            if (v < 0 || v > 255) {
                throw badFormat();
            }
            return v;
        });
        // a real is the bit pattern of its single precision value, as a signed 32-bit int
        put("real_$encode", a -> {
            ist(a[1]).puti(Float.floatToRawIntBits(d(a[0])));
            return null;
        });
        put("real_$decode", a -> {
            long v = ist(a[0]).geti(intBits());
            if (v != (int) v) {
                throw badFormat();
            }
            return Reals.bits(Float.intBitsToFloat((int) v));
        });
        put("string_$encode", a -> {
            ist(a[1]).putbv(str(a[0]));
            return null;
        });
        put("string_$decode", a -> ist(a[0]).getbv(intBits()));
    }

    /** Reads the size of an array or sequence. */
    private int decodeSize(CluIstream x) {
        long size = x.geti(intBits());
        if (size < 0 || size > Integer.MAX_VALUE - 16) {
            throw badFormat();
        }
        return (int) size;
    }

    // ---------------------------------------------------------------- print

    /** The print operations of the types without parameters; see {@link Printing}. */
    private void registerPrint() {
        put("null_$print", a -> {
            printing.text(a[1], "nil");
            return null;
        });
        put("bool_$print", a -> {
            printing.text(a[1], l(a[0]) != 0 ? "true" : "false");
            return null;
        });
        put("int_$print", a -> {
            printing.text(a[1], Long.toString(l(a[0])));
            return null;
        });
        put("real_$print", a -> {
            printing.text(a[1], Reals.unparse(d(a[0])));
            return null;
        });
        put("char_$print", a -> {
            printing.printChar(l(a[0]), a[1]);
            return null;
        });
        put("string_$print", a -> {
            printing.printString(str(a[0]), a[1]);
            return null;
        });
        put("stream$print", a -> {
            CluStream x = stream(a[0]);
            Object ps = a[1];
            printing.text(ps, "stream[" + (x.canRead() ? "R" : "") + (x.canWrite() ? "W" : "")
                    + (x.isClosed() ? "C" : "") + " ");
            if (x.isStringInput() || x.isStringOutput()) {
                printing.text(ps, "(internal)");
            } else {
                Object name = in.libraryOperation("file_name", "parse").call(new Object[] { x.name() });
                in.libraryOperation("file_name", "print").call(new Object[] { name, ps });
            }
            printing.text(ps, "]");
            return null;
        });
    }

    // ---------------------------------------------------------------- lookup

    /**
     * The built-in routine {@code cluster[args]$name}, or the routine {@code name} if
     * {@code cluster} is {@code null}.
     */
    Builtin lookup(String cluster, String name, List<TypeArg> args) {
        String key = cluster == null ? name : cluster + "$" + name;
        Builtin b = fixed.get(key);
        if (b != null) {
            return b;
        }
        if (cluster != null && (cluster.equals("array_") || cluster.equals("sequence_"))) {
            Type element = (Type) args.get(0);
            String instance = cluster + "[" + element + "]$" + name;
            b = made.get(instance);
            if (b == null) {
                b = cluster.equals("array_") ? array(name, element) : sequence(name, element);
                if (b != null) {
                    made.put(instance, b);
                }
            }
            if (b != null) {
                return b;
            }
        }
        return missing(key);
    }

    private Builtin missing(String key) {
        String shown = key.replace("_$", "$");
        Builtin b = new Builtin(shown) {
            @Override
            public Object call(Object[] args) {
                throw CluSignal.failure(shown + " is not implemented");
            }

            @Override
            public void iterate(Object[] args, LoopBody body) {
                throw CluSignal.failure(shown + " is not implemented");
            }
        };
        fixed.put(key, b);
        return b;
    }

    private void put(String key, Fn fn) {
        fixed.put(key, Builtin.proc(key.replace("_$", "$"), fn));
    }

    private void put(String key, Fn fn, Builtin.NodeFn node) {
        fixed.put(key, Builtin.proc(key.replace("_$", "$"), fn, node));
    }

    private static long l(Object o) {
        return (Long) o;
    }

    private static Long bool(boolean b) {
        return b ? TRUE : FALSE;
    }

    private static CluSignal signal(String name) {
        return new CluSignal(name);
    }

    // ---------------------------------------------------------------- null and bool

    private void registerNull() {
        put("null_$equal", a -> TRUE);
        put("null_$similar", a -> TRUE);
        put("null_$copy", a -> CluNull.NIL);
    }

    private void registerBool() {
        put("bool_$and", a -> bool(l(a[0]) != 0 & l(a[1]) != 0), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) & n[1].execL(f);
            }
        });
        put("bool_$or", a -> bool(l(a[0]) != 0 | l(a[1]) != 0), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) | n[1].execL(f);
            }
        });
        put("bool_$not", a -> bool(l(a[0]) == 0), n -> new Nodes.NotL(n[0]));
        equality("bool_");
    }

    /** {@code equal}, {@code similar} and {@code copy} of a type whose values are longs. */
    private void equality(String cluster) {
        Builtin.NodeFn eq = n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) == n[1].execL(f) ? 1 : 0;
            }
        };
        put(cluster + "$equal", a -> bool(l(a[0]) == l(a[1])), eq);
        put(cluster + "$similar", a -> bool(l(a[0]) == l(a[1])), eq);
        put(cluster + "$copy", a -> a[0], n -> n[0]);
    }

    /** {@code lt}, {@code le}, {@code ge} and {@code gt} of a type that is ordered like its longs. */
    private void ordering(String cluster) {
        put(cluster + "$lt", a -> bool(l(a[0]) < l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) < n[1].execL(f) ? 1 : 0;
            }
        });
        put(cluster + "$le", a -> bool(l(a[0]) <= l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) <= n[1].execL(f) ? 1 : 0;
            }
        });
        put(cluster + "$ge", a -> bool(l(a[0]) >= l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) >= n[1].execL(f) ? 1 : 0;
            }
        });
        put(cluster + "$gt", a -> bool(l(a[0]) > l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return n[0].execL(f) > n[1].execL(f) ? 1 : 0;
            }
        });
    }

    // ---------------------------------------------------------------- int

    // The arithmetic is shared with the evaluation of constants.

    long add(long a, long b) {
        return ints.add(a, b);
    }

    long sub(long a, long b) {
        return ints.sub(a, b);
    }

    long mul(long a, long b) {
        return ints.mul(a, b);
    }

    /** The remainder r with 0 &lt;= r &lt; |b|. */
    long mod(long a, long b) {
        return ints.mod(a, b);
    }

    /** The quotient q with a = q * b + r and 0 &lt;= r &lt; |b|. */
    long div(long a, long b) {
        return ints.div(a, b);
    }

    long power(long base, long exponent) {
        return ints.power(base, exponent);
    }

    long parseInt(String s) {
        return ints.parse(s);
    }

    private void registerInt() {
        put("int_$add", a -> add(l(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return add(n[0].execL(f), n[1].execL(f));
            }
        });
        put("int_$sub", a -> sub(l(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return sub(n[0].execL(f), n[1].execL(f));
            }
        });
        put("int_$mul", a -> mul(l(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return mul(n[0].execL(f), n[1].execL(f));
            }
        });
        put("int_$div", a -> div(l(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return div(n[0].execL(f), n[1].execL(f));
            }
        });
        put("int_$mod", a -> mod(l(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return mod(n[0].execL(f), n[1].execL(f));
            }
        });
        put("int_$power", a -> power(l(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return power(n[0].execL(f), n[1].execL(f));
            }
        });
        put("int_$minus", a -> sub(0, l(a[0])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return sub(0, n[0].execL(f));
            }
        });
        put("int_$abs", a -> l(a[0]) < 0 ? sub(0, l(a[0])) : a[0]);
        put("int_$min", a -> Math.min(l(a[0]), l(a[1])));
        put("int_$max", a -> Math.max(l(a[0]), l(a[1])));
        put("int_$parse", a -> parseInt((String) a[0]));
        put("int_$unparse", a -> Long.toString(l(a[0])));
        ordering("int_");
        equality("int_");
        fixed.put("int_$from_to", Builtin.iter("int$from_to", (a, body) -> range(l(a[0]), l(a[1]), 1, body)));
        fixed.put("int_$from_to_by",
                Builtin.iter("int$from_to_by", (a, body) -> range(l(a[0]), l(a[1]), l(a[2]), body)));
    }

    private static void range(long from, long to, long by, CluRoutine.LoopBody body) {
        long i = from;
        while (by > 0 ? i <= to : by < 0 ? i >= to : true) {
            if (!body.yield(i)) {
                return;
            }
            long next = i + by;
            if (by > 0 ? next < i : by < 0 && next > i) {
                return;
            }
            i = next;
        }
    }

    // ---------------------------------------------------------------- real

    private static float d(Object o) {
        return Reals.of((Long) o);
    }

    private static Long r(float v) {
        return Reals.bits(v);
    }

    /**
     * The operations of real. As in the reference implementation, a real is an IEEE single
     * precision number, arithmetic does not signal overflow or underflow, and {@code r2i}
     * truncates.
     */
    private void registerReal() {
        put("real_$add", a -> r(d(a[0]) + d(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return Reals.bits(Reals.of(n[0].execL(f)) + Reals.of(n[1].execL(f)));
            }
        });
        put("real_$sub", a -> r(d(a[0]) - d(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return Reals.bits(Reals.of(n[0].execL(f)) - Reals.of(n[1].execL(f)));
            }
        });
        put("real_$mul", a -> r(d(a[0]) * d(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return Reals.bits(Reals.of(n[0].execL(f)) * Reals.of(n[1].execL(f)));
            }
        });
        put("real_$div", a -> r(Reals.div(d(a[0]), d(a[1]))));
        put("real_$minus", a -> r(-d(a[0])));
        put("real_$abs", a -> r(Reals.abs(d(a[0]))));
        put("real_$min", a -> r(Reals.min(d(a[0]), d(a[1]))));
        put("real_$max", a -> r(Reals.max(d(a[0]), d(a[1]))));
        put("real_$power", a -> r(Reals.power(d(a[0]), d(a[1]))));
        put("real_$i2r", a -> r((float) l(a[0])));
        put("real_$r2i", a -> Reals.toInt(d(a[0]), intMin, intMax));
        put("real_$trunc", a -> Reals.trunc(d(a[0]), intMin, intMax));
        put("real_$exponent", a -> Reals.exponent(d(a[0])));
        put("real_$mantissa", a -> r(Reals.mantissa(d(a[0]))));
        put("real_$parse", a -> r(Reals.parse((String) a[0])));
        put("real_$unparse", a -> Reals.unparse(d(a[0])));
        put("real_$lt", a -> bool(d(a[0]) < d(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return Reals.of(n[0].execL(f)) < Reals.of(n[1].execL(f)) ? 1 : 0;
            }
        });
        put("real_$le", a -> bool(d(a[0]) <= d(a[1])));
        put("real_$ge", a -> bool(d(a[0]) >= d(a[1])));
        put("real_$gt", a -> bool(d(a[0]) > d(a[1])));
        put("real_$equal", a -> bool(d(a[0]) == d(a[1])));
        put("real_$similar", a -> bool(d(a[0]) == d(a[1])));
        put("real_$copy", a -> a[0]);
        put("e_form", a -> Reals.eForm(d(a[0]), l(a[1]), l(a[2])));
        put("f_form", a -> Reals.fForm(d(a[0]), l(a[1]), l(a[2])));
        put("g_form", a -> Reals.gForm(d(a[0]), l(a[1]), l(a[2])));
        put("log", a -> r(Reals.log(d(a[0]))));
    }

    // ---------------------------------------------------------------- random

    private void registerRandom() {
        put("random$reset", a -> {
            Sys.randomReset(world);
            return null;
        });
        put("random$seed", a -> {
            Sys.randomSeed(world, l(a[0]));
            return null;
        });
        put("random$next", a -> Sys.randomNext(world, l(a[0])));
    }

    // ---------------------------------------------------------------- char

    private void registerChar() {
        put("char_$i2c", a -> (long) Strings.i2c(l(a[0])));
        put("char_$c2i", a -> a[0], n -> n[0]);
        ordering("char_");
        equality("char_");
    }

    // ---------------------------------------------------------------- string

    private static String str(Object o) {
        return (String) o;
    }

    private void registerString() {
        put("string_$size", a -> (long) str(a[0]).length(), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return ((String) n[0].exec(f)).length();
            }
        });
        put("string_$indexs", a -> (long) Strings.indexs(str(a[0]), str(a[1])));
        put("string_$indexc", a -> (long) Strings.indexc((char) l(a[0]), str(a[1])));
        put("string_$c2s", a -> Strings.c2s((char) l(a[0])));
        put("string_$concat", a -> str(a[0]).concat(str(a[1])));
        put("string_$append", a -> Strings.append(str(a[0]), (char) l(a[1])));
        put("string_$fetch", a -> (long) Strings.fetch(str(a[0]), l(a[1])), n -> new E.Prim() {
            @Override
            long execL(Frame f) {
                return Strings.fetch((String) n[0].exec(f), n[1].execL(f));
            }
        });
        put("string_$empty", a -> bool(str(a[0]).isEmpty()));
        put("string_$substr", a -> Strings.substr(str(a[0]), l(a[1]), l(a[2])));
        put("string_$rest", a -> Strings.rest(str(a[0]), l(a[1])));
        put("string_$s2ac", a -> Strings.s2ac(str(a[0])));
        put("string_$ac2s", a -> Strings.ac2s((CluArray) a[0]));
        put("string_$s2sc", a -> Strings.s2sc(str(a[0])));
        put("string_$sc2s", a -> Strings.sc2s((CluSeq) a[0]));
        fixed.put("string_$chars", Builtin.iter("string$chars", (a, body) -> {
            String s = str(a[0]);
            for (int i = 0; i < s.length(); i++) {
                if (!body.yield((long) s.charAt(i))) {
                    return;
                }
            }
        }));
        put("string_$lt", a -> bool(str(a[0]).compareTo(str(a[1])) < 0));
        put("string_$le", a -> bool(str(a[0]).compareTo(str(a[1])) <= 0));
        put("string_$ge", a -> bool(str(a[0]).compareTo(str(a[1])) >= 0));
        put("string_$gt", a -> bool(str(a[0]).compareTo(str(a[1])) > 0));
        put("string_$equal", a -> bool(str(a[0]).equals(str(a[1]))));
        put("string_$similar", a -> bool(str(a[0]).equals(str(a[1]))));
        put("string_$copy", a -> a[0]);
    }

    // ---------------------------------------------------------------- array

    private static CluArray arr(Object o) {
        return (CluArray) o;
    }

    /** An array index: any int of the language. */
    private static long index(long i) {
        return i;
    }

    /**
     * The low bound and size an array will have: Low, High and Size must be ints (reference
     * manual II.7); an attempt to create or modify an array otherwise is a failure.
     */
    long checkArray(long low, long size) {
        return ArrayOps.checkArray(low, size, wide);
    }

    private static int count(long n) {
        return ArrayOps.count(n);
    }

    private Builtin array(String name, Type element) {
        boolean prim = in.isPrim(element);
        String shown = "array[" + element + "]$" + name;
        return switch (name) {
            // any low bound: a constructor with a low bound is create(low) and addh, as in PCLU
            case "create" -> Builtin.proc(shown, a -> ArrayOps.create(index(l(a[0])), prim));
            case "new" -> Builtin.proc(shown, a -> new CluArray(prim));
            case "predict" -> Builtin.proc(shown, a -> ArrayOps.predict(index(l(a[0])), l(a[1]), prim));
            case "cons" -> Builtin.proc(shown, a -> ArrayOps.cons((CluSeq) a[0], prim));
            case "cons2" -> Builtin.proc(shown, a -> ArrayOps.cons2(l(a[0]), (CluSeq) a[1], prim, wide));
            case "empty" -> Builtin.proc(shown, a -> bool(arr(a[0]).size() == 0));
            case "low" -> Builtin.proc(shown, a -> (long) arr(a[0]).low(), n -> new E.Prim() {
                @Override
                long execL(Frame f) {
                    return ((CluArray) n[0].exec(f)).low();
                }
            });
            case "high" -> Builtin.proc(shown, a -> high(arr(a[0])), n -> new E.Prim() {
                @Override
                long execL(Frame f) {
                    return high((CluArray) n[0].exec(f));
                }
            });
            case "size" -> Builtin.proc(shown, a -> (long) arr(a[0]).size(), n -> new E.Prim() {
                @Override
                long execL(Frame f) {
                    return ((CluArray) n[0].exec(f)).size();
                }
            });
            case "set_low" -> Builtin.proc(shown, a -> {
                ArrayOps.setLow(arr(a[0]), l(a[1]), wide);
                return null;
            });
            case "trim" -> Builtin.proc(shown, a -> {
                ArrayOps.trim(arr(a[0]), l(a[1]), l(a[2]));
                return null;
            });
            case "fill" -> Builtin.proc(shown, a -> ArrayOps.fill(l(a[0]), l(a[1]), a[2], prim, wide));
            case "fill_copy" -> {
                Lazy copy = new Lazy(element, "copy");
                yield Builtin.proc(shown, a -> {
                    int n = count(l(a[1]));
                    CluArray result = new CluArray(prim, checkArray(l(a[0]), n), n);
                    for (int i = 0; i < n; i++) {
                        result.addh(copy.call(a[2]));
                    }
                    return result;
                });
            }
            case "fetch" -> prim ? Builtin.proc(shown, a -> arr(a[0]).fetch(l(a[1])), n -> new E.Prim() {
                @Override
                long execL(Frame f) {
                    return ((CluArray) n[0].exec(f)).fetchL(n[1].execL(f));
                }
            }) : Builtin.proc(shown, a -> arr(a[0]).fetch(l(a[1])), n -> new E.Ref() {
                @Override
                Object exec(Frame f) {
                    return ((CluArray) n[0].exec(f)).fetchO(n[1].execL(f));
                }
            });
            case "store" -> prim ? Builtin.proc(shown, a -> {
                arr(a[0]).store(l(a[1]), a[2]);
                return null;
            }, n -> new E.Ref() {
                @Override
                Object exec(Frame f) {
                    CluArray array = (CluArray) n[0].exec(f);
                    long i = n[1].execL(f);
                    array.storeL(i, n[2].execL(f));
                    return null;
                }
            }) : Builtin.proc(shown, a -> {
                arr(a[0]).store(l(a[1]), a[2]);
                return null;
            }, n -> new E.Ref() {
                @Override
                Object exec(Frame f) {
                    CluArray array = (CluArray) n[0].exec(f);
                    long i = n[1].execL(f);
                    array.storeO(i, n[2].exec(f));
                    return null;
                }
            });
            case "bottom" -> Builtin.proc(shown, a -> arr(a[0]).bottom());
            case "top" -> Builtin.proc(shown, a -> arr(a[0]).top());
            case "addh" -> prim ? Builtin.proc(shown, a -> {
                growHigh(arr(a[0])).addh(a[1]);
                return null;
            }, n -> new E.Ref() {
                @Override
                Object exec(Frame f) {
                    CluArray array = growHigh((CluArray) n[0].exec(f));
                    array.addhL(n[1].execL(f));
                    return null;
                }
            }) : Builtin.proc(shown, a -> {
                growHigh(arr(a[0])).addh(a[1]);
                return null;
            });
            case "addl" -> Builtin.proc(shown, a -> {
                CluArray array = arr(a[0]);
                if (prim) {
                    ArrayOps.addlL(array, (Long) a[1], wide);
                } else {
                    ArrayOps.addlO(array, a[1], wide);
                }
                return null;
            });
            case "remh" -> Builtin.proc(shown, a -> arr(a[0]).remh());
            case "reml" -> Builtin.proc(shown, a -> arr(a[0]).reml());
            case "elements" -> Builtin.iter(shown, (a, body) -> {
                CluArray array = arr(a[0]);
                long low = array.low();
                int size = array.size();
                for (int k = 0; k < size; k++) {
                    long i = low + k;
                    if (i < array.low() || i > array.high()) {
                        throw CluSignal.failure("array bounds exception");
                    }
                    if (!body.yield(array.fetch(i))) {
                        return;
                    }
                }
            });
            case "indexes" -> Builtin.iter(shown, (a, body) -> {
                CluArray array = arr(a[0]);
                long low = array.low();
                int size = array.size();
                for (int k = 0; k < size; k++) {
                    if (!body.yield(low + k)) {
                        return;
                    }
                }
            });
            case "equal" -> Builtin.proc(shown, a -> bool(ArrayOps.same(a[0], a[1])));
            case "similar", "similar1" -> {
                Lazy same = new Lazy(element, name.equals("similar") ? "similar" : "equal");
                yield Builtin.proc(shown, a -> {
                    CluArray x = arr(a[0]);
                    CluArray y = arr(a[1]);
                    if (x.low() != y.low() || x.size() != y.size()) {
                        return FALSE;
                    }
                    for (int i = 0; i < x.size(); i++) {
                        if (l(same.call(x.at(i), y.at(i))) == 0) {
                            return FALSE;
                        }
                    }
                    return TRUE;
                });
            }
            case "copy" -> {
                Lazy copy = new Lazy(element, "copy");
                yield Builtin.proc(shown, a -> {
                    CluArray x = arr(a[0]);
                    CluArray result = new CluArray(prim, x.low(), x.size());
                    for (int i = 0; i < x.size(); i++) {
                        result.addh(copy.call(x.at(i)));
                    }
                    return result;
                });
            }
            case "copy1" -> Builtin.proc(shown, a -> ArrayOps.copy1(arr(a[0])));
            case "print" -> {
                Lazy print = new Lazy(element, "print");
                yield Builtin.proc(shown, a -> {
                    printing.printArray(arr(a[0]), a[1], x -> print.call(x, a[1]));
                    return null;
                });
            }
            case "encode" -> {
                Lazy encode = new Lazy(element, "encode");
                yield Builtin.proc(shown, a -> {
                    CluArray x = arr(a[0]);
                    CluIstream out = ist(a[1]);
                    out.puti(x.low());
                    out.puti(x.size());
                    for (int i = 0; i < x.size(); i++) {
                        encode.call(x.at(i), out);
                    }
                    return null;
                });
            }
            case "decode" -> {
                Lazy decode = new Lazy(element, "decode");
                yield Builtin.proc(shown, a -> {
                    CluIstream from = ist(a[0]);
                    long low = from.geti(intBits());
                    int size = decodeSize(from);
                    if (low > intMax - size) {
                        throw badFormat();
                    }
                    CluArray x = new CluArray(prim, low, Math.min(size, 1 << 12));
                    for (int i = 0; i < size; i++) {
                        x.addh(decode.call(from));
                    }
                    return x;
                });
            }
            default -> null;
        };
    }

    /** The array, if addh can make its high bound one larger (see {@link #checkArray}). */
    private CluArray growHigh(CluArray array) {
        checkArray(array.low(), array.size() + 1L);
        return array;
    }

    /**
     * The high bound. An empty array with the least int as its low bound has no high bound
     * that is an int; as in PCLU, leastint - 1 wraps around to maxint.
     */
    private long high(CluArray array) {
        return ArrayOps.high(array, wide);
    }


    /** An operation of a type that is looked up when it is first needed. */
    private final class Lazy {
        private final Type type;
        private final String name;
        private CluRoutine routine;

        Lazy(Type type, String name) {
            this.type = type;
            this.name = name;
        }

        Object call(Object... args) {
            if (routine == null) {
                routine = in.operation(type, name);
            }
            return routine.call(args);
        }
    }

    // ---------------------------------------------------------------- sequence

    private static CluSeq seq(Object o) {
        return (CluSeq) o;
    }

    private Builtin sequence(String name, Type element) {
        boolean prim = in.isPrim(element);
        String shown = "sequence[" + element + "]$" + name;
        return switch (name) {
            case "new" -> Builtin.proc(shown, a -> SeqOps.create(prim));
            case "cons" -> Builtin.proc(shown, a -> a[0]);
            case "e2s" -> Builtin.proc(shown, a -> SeqOps.e2s(a[0], prim));
            case "size" -> Builtin.proc(shown, a -> (long) seq(a[0]).size(), n -> new E.Prim() {
                @Override
                long execL(Frame f) {
                    return ((CluSeq) n[0].exec(f)).size();
                }
            });
            case "subseq" -> Builtin.proc(shown, a -> SeqOps.subseq(seq(a[0]), l(a[1]), l(a[2])));
            case "fill" -> Builtin.proc(shown, a -> SeqOps.fill(l(a[0]), a[1], prim));
            case "fill_copy" -> {
                Lazy copy = new Lazy(element, "copy");
                yield Builtin.proc(shown, a -> {
                    int n = count(l(a[0]));
                    CluSeq s = CluSeq.empty(prim);
                    Object[] o = new Object[n];
                    for (int i = 0; i < n; i++) {
                        o[i] = copy.call(a[1]);
                    }
                    return fromObjects(prim, o);
                });
            }
            case "fetch" -> prim ? Builtin.proc(shown, a -> seq(a[0]).fetch(l(a[1])), n -> new E.Prim() {
                @Override
                long execL(Frame f) {
                    return ((CluSeq) n[0].exec(f)).fetchL(n[1].execL(f));
                }
            }) : Builtin.proc(shown, a -> seq(a[0]).fetch(l(a[1])), n -> new E.Ref() {
                @Override
                Object exec(Frame f) {
                    return ((CluSeq) n[0].exec(f)).fetchO(n[1].execL(f));
                }
            });
            case "bottom" -> Builtin.proc(shown, a -> SeqOps.bottom(seq(a[0])));
            case "top" -> Builtin.proc(shown, a -> SeqOps.top(seq(a[0])));
            case "replace" -> Builtin.proc(shown, a -> SeqOps.replace(seq(a[0]), l(a[1]), a[2]));
            case "addh" -> Builtin.proc(shown, a -> SeqOps.addh(seq(a[0]), a[1]));
            case "addl" -> Builtin.proc(shown, a -> SeqOps.addl(seq(a[0]), a[1]));
            case "remh" -> Builtin.proc(shown, a -> SeqOps.remh(seq(a[0])));
            case "reml" -> Builtin.proc(shown, a -> SeqOps.reml(seq(a[0])));
            case "concat" -> Builtin.proc(shown, a -> SeqOps.concat(seq(a[0]), seq(a[1])));
            case "a2s" -> Builtin.proc(shown, a -> SeqOps.a2s(arr(a[0]), prim));
            case "s2a" -> Builtin.proc(shown, a -> SeqOps.s2a(seq(a[0]), prim));
            case "empty" -> Builtin.proc(shown, a -> bool(SeqOps.empty(seq(a[0]))));
            case "elements" -> Builtin.iter(shown, (a, body) -> {
                CluSeq s = seq(a[0]);
                for (int i = 0; i < s.size(); i++) {
                    if (!body.yield(s.at(i))) {
                        return;
                    }
                }
            });
            case "indexes" -> Builtin.iter(shown, (a, body) -> {
                int n = seq(a[0]).size();
                for (long i = 1; i <= n; i++) {
                    if (!body.yield(i)) {
                        return;
                    }
                }
            });
            case "equal", "similar" -> {
                Lazy same = new Lazy(element, name);
                yield Builtin.proc(shown, a -> {
                    CluSeq x = seq(a[0]);
                    CluSeq y = seq(a[1]);
                    if (x.size() != y.size()) {
                        return FALSE;
                    }
                    for (int i = 0; i < x.size(); i++) {
                        if (l(same.call(x.at(i), y.at(i))) == 0) {
                            return FALSE;
                        }
                    }
                    return TRUE;
                });
            }
            case "print" -> {
                Lazy print = new Lazy(element, "print");
                yield Builtin.proc(shown, a -> {
                    printing.printSequence(seq(a[0]), a[1], x -> print.call(x, a[1]));
                    return null;
                });
            }
            case "encode" -> {
                Lazy encode = new Lazy(element, "encode");
                yield Builtin.proc(shown, a -> {
                    CluSeq x = seq(a[0]);
                    CluIstream out = ist(a[1]);
                    out.puti(x.size());
                    for (int i = 0; i < x.size(); i++) {
                        encode.call(x.at(i), out);
                    }
                    return null;
                });
            }
            case "decode" -> {
                Lazy decode = new Lazy(element, "decode");
                yield Builtin.proc(shown, a -> {
                    CluIstream from = ist(a[0]);
                    int size = decodeSize(from);
                    java.util.ArrayList<Object> o = new java.util.ArrayList<>(Math.min(size, 1 << 12));
                    for (int i = 0; i < size; i++) {
                        o.add(decode.call(from));
                    }
                    return fromObjects(prim, o.toArray());
                });
            }
            case "copy" -> {
                Lazy copy = new Lazy(element, "copy");
                yield Builtin.proc(shown, a -> {
                    CluSeq x = seq(a[0]);
                    Object[] o = new Object[x.size()];
                    for (int i = 0; i < o.length; i++) {
                        o[i] = copy.call(x.at(i));
                    }
                    return fromObjects(prim, o);
                });
            }
            default -> null;
        };
    }

    private static CluSeq fromObjects(boolean prim, Object[] o) {
        return SeqOps.fromObjects(prim, o);
    }

    // ---------------------------------------------------------------- selector types

    /** The operation {@code name} of a record, struct, oneof or variant type. */
    Builtin selector(Type.SelectorType t, String name) {
        String key = t + "$" + name;
        Builtin b = made.get(key);
        if (b == null) {
            b = makeSelector(t, name, key);
            made.put(key, b);
        }
        return b;
    }

    private static int fieldIndex(Type.SelectorType t, String operation, String prefix) {
        if (!operation.startsWith(prefix)) {
            return -1;
        }
        String field = operation.substring(prefix.length());
        for (int i = 0; i < t.fields().size(); i++) {
            if (t.fields().get(i).name().equals(field)) {
                return i;
            }
        }
        return -1;
    }

    private Builtin makeSelector(Type.SelectorType t, String name, String shown) {
        int n = t.fields().size();
        boolean tagged = t.isTagged();
        if (!tagged) {
            int get = fieldIndex(t, name, "get_");
            if (get >= 0) {
                return Builtin.proc(shown, a -> ((CluRecord) a[0]).fields[get], x -> new Nodes.GetField(x[0], get));
            }
            int set = fieldIndex(t, name, "set_");
            if (set >= 0) {
                return Builtin.proc(shown, a -> {
                    ((CluRecord) a[0]).fields[set] = a[1];
                    return null;
                });
            }
            int replace = fieldIndex(t, name, "replace_");
            if (replace >= 0) {
                return Builtin.proc(shown, a -> {
                    Object[] fields = ((CluRecord) a[0]).fields.clone();
                    fields[replace] = a[1];
                    return new CluRecord(fields);
                });
            }
        } else {
            int make = fieldIndex(t, name, "make_");
            if (make >= 0) {
                return Builtin.proc(shown, a -> new CluOneof(make, a[0]));
            }
            int is = fieldIndex(t, name, "is_");
            if (is >= 0) {
                return Builtin.proc(shown, a -> bool(((CluOneof) a[0]).tag == is));
            }
            int value = fieldIndex(t, name, "value_");
            if (value >= 0) {
                return Builtin.proc(shown, a -> ArrayOps.value((CluOneof) a[0], value));
            }
            int change = fieldIndex(t, name, "change_");
            if (change >= 0) {
                return Builtin.proc(shown, a -> {
                    CluOneof o = (CluOneof) a[0];
                    o.tag = change;
                    o.value = a[1];
                    return null;
                });
            }
        }
        boolean identity = t.isMutable();
        switch (name) {
            case "equal":
                if (identity) {
                    return Builtin.proc(shown, a -> bool(a[0] == a[1]));
                }
                return fieldwise(t, "equal", shown);
            case "similar":
                return fieldwise(t, "similar", shown);
            case "similar1":
                return fieldwise(t, "equal", shown);
            case "copy": {
                Lazy[] copy = new Lazy[n];
                for (int i = 0; i < n; i++) {
                    copy[i] = new Lazy(t.fields().get(i).type(), "copy");
                }
                if (tagged) {
                    return Builtin.proc(shown, a -> {
                        CluOneof o = (CluOneof) a[0];
                        return new CluOneof(o.tag, copy[o.tag].call(o.value));
                    });
                }
                return Builtin.proc(shown, a -> {
                    Object[] fields = ((CluRecord) a[0]).fields;
                    Object[] result = new Object[n];
                    for (int i = 0; i < n; i++) {
                        result[i] = copy[i].call(fields[i]);
                    }
                    return new CluRecord(result);
                });
            }
            case "copy1", "s2r", "r2s", "o2v", "v2o":
                if (tagged) {
                    return Builtin.proc(shown, a -> new CluOneof(((CluOneof) a[0]).tag, ((CluOneof) a[0]).value));
                }
                return Builtin.proc(shown, a -> new CluRecord(((CluRecord) a[0]).fields.clone()));
            case "r_gets_r", "r_gets_s":
                return Builtin.proc(shown, a -> {
                    System.arraycopy(((CluRecord) a[1]).fields, 0, ((CluRecord) a[0]).fields, 0, n);
                    return null;
                });
            case "print": {
                List<String> names = new java.util.ArrayList<>();
                Lazy[] print = new Lazy[n];
                for (int i = 0; i < n; i++) {
                    names.add(t.fields().get(i).name());
                    print[i] = new Lazy(t.fields().get(i).type(), "print");
                }
                if (tagged) {
                    return Builtin.proc(shown, a -> {
                        CluOneof o = (CluOneof) a[0];
                        printing.printTagged(names.get(o.tag), o.value, a[1], x -> print[o.tag].call(x, a[1]));
                        return null;
                    });
                }
                return Builtin.proc(shown, a -> {
                    List<java.util.function.Consumer<Object>> bound = new java.util.ArrayList<>();
                    for (Lazy p : print) {
                        bound.add(x -> p.call(x, a[1]));
                    }
                    printing.printFields(names, ((CluRecord) a[0]).fields, a[1], bound);
                    return null;
                });
            }
            case "encode": {
                Lazy[] encode = new Lazy[n];
                for (int i = 0; i < n; i++) {
                    encode[i] = new Lazy(t.fields().get(i).type(), "encode");
                }
                if (tagged) {
                    return Builtin.proc(shown, a -> {
                        CluOneof o = (CluOneof) a[0];
                        ist(a[1]).puti(o.tag + 1);
                        encode[o.tag].call(o.value, a[1]);
                        return null;
                    });
                }
                return Builtin.proc(shown, a -> {
                    Object[] fields = ((CluRecord) a[0]).fields;
                    ist(a[1]).puti(n);
                    for (int i = 0; i < n; i++) {
                        encode[i].call(fields[i], a[1]);
                    }
                    return null;
                });
            }
            case "decode": {
                Lazy[] decode = new Lazy[n];
                for (int i = 0; i < n; i++) {
                    decode[i] = new Lazy(t.fields().get(i).type(), "decode");
                }
                if (tagged) {
                    return Builtin.proc(shown, a -> {
                        long tag = ist(a[0]).geti(intBits());
                        if (tag < 1 || tag > n) {
                            throw badFormat();
                        }
                        int k = (int) tag - 1;
                        return new CluOneof(k, decode[k].call(a[0]));
                    });
                }
                return Builtin.proc(shown, a -> {
                    if (ist(a[0]).geti(intBits()) != n) {
                        throw badFormat();
                    }
                    Object[] fields = new Object[n];
                    for (int i = 0; i < n; i++) {
                        fields[i] = decode[i].call(a[0]);
                    }
                    return new CluRecord(fields);
                });
            }
            case "v_gets_v":
                return Builtin.proc(shown, a -> {
                    ((CluOneof) a[0]).tag = ((CluOneof) a[1]).tag;
                    ((CluOneof) a[0]).value = ((CluOneof) a[1]).value;
                    return null;
                });
            default:
                return missing(shown);
        }
    }

    /** {@code equal} or {@code similar} of a selector type in terms of that operation of its fields. */
    private Builtin fieldwise(Type.SelectorType t, String operation, String shown) {
        int n = t.fields().size();
        Lazy[] same = new Lazy[n];
        for (int i = 0; i < n; i++) {
            same[i] = new Lazy(t.fields().get(i).type(), operation);
        }
        if (t.isTagged()) {
            return Builtin.proc(shown, a -> {
                CluOneof x = (CluOneof) a[0];
                CluOneof y = (CluOneof) a[1];
                return bool(x.tag == y.tag && l(same[x.tag].call(x.value, y.value)) != 0);
            });
        }
        return Builtin.proc(shown, a -> {
            Object[] x = ((CluRecord) a[0]).fields;
            Object[] y = ((CluRecord) a[1]).fields;
            for (int i = 0; i < n; i++) {
                if (l(same[i].call(x[i], y[i])) == 0) {
                    return FALSE;
                }
            }
            return TRUE;
        });
    }

    /** The operation {@code name} of a proctype or itertype. */
    Builtin apply(Type.ApplyType t, String name) {
        return switch (name) {
            case "equal", "similar" -> Builtin.proc(t + "$" + name, a -> bool(a[0] == a[1]));
            case "copy" -> Builtin.proc(t + "$copy", a -> a[0]);
            default -> missing(t + "$" + name);
        };
    }

    /** {@code force[t]} as a procedure object. */
    Builtin force(Type t) {
        return Builtin.proc("force[" + t + "]", a -> Nodes.force(a[0], t));
    }

    static boolean isRecordLike(Type.SelectorType t) {
        return t.kind() == TypeSpec.SelectorKind.RECORD || t.kind() == TypeSpec.SelectorKind.STRUCT;
    }

    // ---------------------------------------------------------------- stream and files

    private static CluStream stream(Object o) {
        return (CluStream) o;
    }

    private void registerStream() {
        put("stream$primary_output", a -> Streams.primaryOutput(world));
        put("stream$primary_input", a -> Streams.primaryInput(world));
        put("stream$error_output", a -> Streams.errorOutput(world));
        put("stream$open", a -> Streams.open(world, fileName(a[0]), (String) a[1]));
        put("stream$reset", a -> {
            Streams.reset(stream(a[0]));
            return null;
        });
        put("stream$get_name", a -> in.libraryOperation("file_name", "parse")
                .call(new Object[] { Streams.name(stream(a[0])) }));
        put("stream$can_read", a -> bool(Streams.canRead(stream(a[0]))));
        put("stream$can_write", a -> bool(Streams.canWrite(stream(a[0]))));
        put("stream$getc", a -> (long) Streams.getc(stream(a[0])));
        put("stream$peekc", a -> (long) Streams.peekc(stream(a[0])));
        put("stream$empty", a -> bool(Streams.empty(stream(a[0]))));
        put("stream$putc", a -> {
            Streams.putc(stream(a[0]), (char) l(a[1]));
            return null;
        });
        put("stream$getl", a -> Streams.getl(world, stream(a[0])));
        put("stream$gets", a -> Streams.gets(world, stream(a[0]), (String) a[1]));
        put("stream$putl", a -> {
            Streams.putl(stream(a[0]), (String) a[1]);
            return null;
        });
        put("stream$puts", a -> {
            Streams.puts(stream(a[0]), (String) a[1]);
            return null;
        });
        put("stream$putzero", a -> {
            Streams.putzero(stream(a[0]), (String) a[1], l(a[2]));
            return null;
        });
        put("stream$putleft", a -> {
            Streams.putleft(stream(a[0]), (String) a[1], l(a[2]));
            return null;
        });
        put("stream$putright", a -> {
            Streams.putright(stream(a[0]), (String) a[1], l(a[2]));
            return null;
        });
        put("stream$putspace", a -> {
            Streams.putspace(stream(a[0]), l(a[1]));
            return null;
        });
        put("stream$flush", a -> {
            Streams.flush(stream(a[0]));
            return null;
        });
        put("stream$close", a -> {
            Streams.close(world, stream(a[0]));
            return null;
        });
        put("stream$is_closed", a -> bool(Streams.isClosed(stream(a[0]))));
        put("stream$get_lineno", a -> Streams.lineNumber(stream(a[0])));
        put("stream$create_input", a -> Streams.createInput((String) a[0]));
        put("stream$create_output", a -> Streams.createOutput());
        put("stream$get_contents", a -> Streams.contents(stream(a[0])));
        put("stream$equal", a -> bool(Streams.same(stream(a[0]), stream(a[1]))));
        put("stream$similar", a -> bool(Streams.same(stream(a[0]), stream(a[1]))));
        put("stream$copy", a -> a[0]);
        registerStreamExtras();
    }

    /** The text of a file_name object; the type is defined by a library cluster written in CLU. */
    private String fileName(Object name) {
        return (String) in.libraryOperation("file_name", "unparse").call(new Object[] { name });
    }

    private void registerFileName() {
        put("file_exists", a -> bool(Sys.fileExists(world, fileName(a[0]))));
        put("delete_file", a -> {
            Sys.deleteFile(world, fileName(a[0]));
            return null;
        });
        put("now", a -> date(Sys.now()));
    }

    private void registerUseful() {
        put("i_and", a -> Bits.and(l(a[0]), l(a[1])));
        put("i_or", a -> Bits.or(l(a[0]), l(a[1])));
        put("i_xor", a -> Bits.xor(l(a[0]), l(a[1])));
        put("i_not", a -> Bits.not(l(a[0])));
        put("i_shift", a -> Bits.shift(l(a[0]), l(a[1]), wide));
        put("i_rotate", a -> Bits.rotate(l(a[0]), l(a[1]), wide));
        put("i_get", a -> Bits.get(l(a[0]), l(a[1]), l(a[2]), wide));
        put("i_set", a -> Bits.set(l(a[0]), l(a[1]), l(a[2]), l(a[3]), wide));
        put("i_get1", a -> bool(Bits.get1(l(a[0]), l(a[1]), wide)));
        put("i_set1", a -> Bits.set1(l(a[0]), l(a[1]), l(a[2]) != 0, wide));
        put("i_first1", a -> Bits.first1(l(a[0]), wide));
        put("i_last1", a -> Bits.last1(l(a[0])));
        put("hash", a -> Bits.hash(str(a[0]), l(a[1])));
        put("hash_int", a -> Bits.hashInt(l(a[0]), l(a[1]), wide));

        put("sqrt", a -> r(Reals.sqrt(d(a[0]))));
        put("exp", a -> r(Reals.exp(d(a[0]))));
        put("sin", a -> r(Reals.sin(d(a[0]))));
        put("cos", a -> r(Reals.cos(d(a[0]))));
        put("tan", a -> r(Reals.tan(d(a[0]))));

        put("_get_runtime", a -> boxed(Sys.getRuntime()));
        put("gc", a -> Sys.gc());
        put("sleep", a -> {
            Sys.sleep(l(a[0]));
            return null;
        });
        put("quit_", a -> {
            Sys.quit();
            return null;
        });
        put("user_name", a -> Sys.userName());
        put("get_jcl", a -> Sys.getJcl(world));
        put("connected_dir", a -> Sys.connectedDir(world));
        put("working_dir", a -> Sys.workingDir(world));
        put("set_working_dir", a -> {
            Sys.setWorkingDir(world, str(a[0]));
            return null;
        });
        put("set_connected_dir", a -> {
            Sys.setWorkingDir(world, str(a[0]));
            return null;
        });
        put("rename_file", a -> {
            Sys.renameFile(world, fileName(a[0]), fileName(a[1]));
            return null;
        });
        put("create_directory", a -> {
            Sys.createDirectory(world, fileName(a[0]), l(a[1]));
            return null;
        });
        put("delete_directory", a -> {
            Sys.deleteDirectory(world, fileName(a[0]));
            return null;
        });
        put("file_date", a -> date(Sys.fileDate(world, fileName(a[0]), l(a[1]) != 0)));
    }

    /**
     * The operations of stream beyond plain text input and output. No stream is a terminal: the
     * terminal operations behave as the reference implementation does for files.
     */
    private void registerStreamExtras() {
        put("stream$add_script", a -> {
            Streams.addScript(stream(a[0]), stream(a[1]));
            return null;
        });
        put("stream$rem_script", a -> {
            Streams.removeScript(stream(a[0]), stream(a[1]));
            return null;
        });
        put("stream$unscript", a -> {
            Streams.unscript(stream(a[0]));
            return null;
        });
        fixed.put("stream$scripts", Builtin.iter("stream$scripts", (a, body) -> yieldAll(Streams.scripts(stream(a[0])),
                body)));
        put("stream$pending", a -> bool(Streams.pending(stream(a[0]))));
        put("stream$putc_image", a -> {
            Streams.putc(stream(a[0]), (char) l(a[1]));
            return null;
        });
        put("stream$puts_image", a -> {
            Streams.puts(stream(a[0]), str(a[1]));
            return null;
        });
        put("stream$getc_image", a -> (long) Streams.getc(stream(a[0])));
        put("stream$gets_image", a -> Streams.getsImage(stream(a[0]), str(a[1])));
        put("stream$getbuf", a -> Streams.getsImage(stream(a[0]), str(a[1])));
        put("stream$set_lineno", a -> {
            Streams.setLineNumber(stream(a[0]), l(a[1]));
            return null;
        });
        put("stream$get_line_length", a -> Streams.noLimit(stream(a[0])));
        put("stream$get_page_length", a -> Streams.noLimit(stream(a[0])));
        put("stream$get_date", a -> date(Streams.date(world, stream(a[0]))));
        put("stream$set_date", a -> {
            Streams.setDate(stream(a[0]), a[1]);
            return null;
        });
        put("stream$abort", a -> {
            Streams.abort(world, stream(a[0]));
            return null;
        });
        put("stream$is_terminal", a -> bool(Streams.isTerminal(stream(a[0]))));
        put("stream$display", a -> bool(Streams.display(stream(a[0]), str(a[1]))));
        put("stream$modify_display", a -> {
            Streams.modifyDisplay(stream(a[0]), str(a[1]));
            return null;
        });
        put("stream$get_prompt", a -> Streams.getPrompt(stream(a[0])));
        put("stream$set_prompt", a -> {
            Streams.setPrompt(stream(a[0]), str(a[1]));
            return null;
        });
        put("stream$get_rescan", a -> Streams.getRescan(stream(a[0])));
        put("stream$set_rescan", a -> {
            Streams.setRescan(stream(a[0]), str(a[1]));
            return null;
        });
        put("stream$get_input_buffered", a -> bool(Streams.getInputBuffered(stream(a[0]))));
        put("stream$set_input_buffered", a -> {
            Streams.setInputBuffered(stream(a[0]), l(a[1]) != 0);
            return null;
        });
        put("stream$get_output_buffered", a -> bool(Streams.getOutputBuffered(stream(a[0]))));
        put("stream$set_output_buffered", a -> {
            Streams.setOutputBuffered(stream(a[0]), l(a[1]) != 0);
            return null;
        });
        put("stream$get_eof_flag", a -> bool(Streams.getEofFlag(stream(a[0]))));
        put("stream$set_eof_flag", a -> {
            Streams.setEofFlag(stream(a[0]), l(a[1]) != 0);
            return null;
        });
        put("stream$_reset", a -> {
            Streams.resetAll();
            return null;
        });
        put("stream$_close_all", a -> {
            Streams.closeAll(world);
            return null;
        });
        fixed.put("stream$_open_streams", Builtin.iter("stream$_open_streams",
                (a, body) -> yieldAll(Streams.openStreams(world), body)));
    }

    /** Yields the elements of a sequence of objects in order. */
    private static void yieldAll(CluSeq s, CluRoutine.LoopBody body) {
        for (int i = 0; i < s.size(); i++) {
            if (!body.yield(s.atO(i))) {
                return;
            }
        }
    }

    private void registerMisc() {
        put("get_argv", a -> Sys.getArgv(world));
    }
}
