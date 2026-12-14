package org.clu.ir;

import java.util.ArrayList;
import java.util.List;

import org.clu.sema.Library;
import org.clu.sema.Symbol;
import org.clu.sema.Type;

/**
 * The operations of the library that the generated code invokes as static methods of the
 * runtime ({@link Ir.CallStatic}), with the methods that implement them. The interpreter calls
 * the same methods, so each operation has one implementation.
 */
final class RuntimeCalls {

    private final ProgramIndex index;
    private final boolean wide;

    RuntimeCalls(ProgramIndex index) {
        this.index = index;
        this.wide = index.options().intBits() == 64;
    }

    /** An argument passed boxed the interpreter's way. */
    private record Boxed(Ir.Expr value) {
    }

    private static Boxed boxed(Ir.Expr e) {
        return new Boxed(e);
    }

    /**
     * An invocation of {@code org.clu.rt.owner.method}. Each argument is an {@link Ir.Expr}
     * (passed as its value), a {@link Boxed} expression, or a {@code Boolean} (a constant).
     */
    private static Ir.CallStatic call(String owner, String method, List<Ir.Kind> results, Ir.Pass result,
            Object... arguments) {
        List<Ir.Expr> args = new ArrayList<>();
        List<Ir.Pass> passes = new ArrayList<>();
        for (Object a : arguments) {
            switch (a) {
                case Ir.Expr e -> {
                    args.add(e);
                    passes.add(Ir.Pass.VALUE);
                }
                case Boxed b -> {
                    args.add(b.value());
                    passes.add(Ir.Pass.BOXED);
                }
                case Boolean b -> {
                    args.add(new Ir.Const(b, Ir.Kind.BOOL));
                    passes.add(Ir.Pass.VALUE);
                }
                default -> throw new IllegalArgumentException("argument " + a);
            }
        }
        return new Ir.CallStatic(owner, method, args, passes, results, result);
    }

    static Ir.CallStatic call(String owner, String method, List<Ir.Kind> results, Object... arguments) {
        return call(owner, method, results, Ir.Pass.VALUE, arguments);
    }

    /** An invocation of an operation of a library cluster written in CLU, such as {@code file_name$unparse}. */
    private static Ir.CallUser library(String cluster, String name, List<Ir.Expr> args, Ir.Kind result) {
        Symbol.Cluster c = Library.get().cluster(cluster);
        Symbol.Routine r = c == null ? null : c.routine(name);
        if (r == null) {
            throw new IllegalStateException("the library has no operation " + cluster + "$" + name);
        }
        return new Ir.CallUser(new Ir.Instance(r, List.of(), List.of()), args, List.of(result));
    }

    /** The text of a {@code file_name}. */
    private static Ir.Expr text(Ir.Expr fileName) {
        return library("file_name", "unparse", List.of(fileName), Ir.Kind.REF);
    }

    /**
     * The operation {@code cluster$name}, or the routine {@code name} of no cluster if
     * {@code ct} is {@code null}, as an invocation of the runtime, or {@code null} if it has no
     * such form.
     */
    Ir.Expr lower(Type.ClusterType ct, String name, List<Ir.Expr> a, List<Ir.Kind> results) {
        String cluster = ct == null ? null : ct.cluster().name();
        if (cluster != null && (cluster.equals("array_") || cluster.equals("sequence_"))) {
            boolean prim = ProgramIndex.primStorage((Type) ct.args().get(0));
            return cluster.equals("array_") ? array(name, a, results, prim) : sequence(name, a, results, prim);
        }
        String key = cluster == null ? name : cluster + "$" + name;
        return switch (key) {
            case "string_$s2ac" -> call("Strings", "s2ac", results, a.get(0));
            case "string_$ac2s" -> call("Strings", "ac2s", results, a.get(0));
            case "string_$s2sc" -> call("Strings", "s2sc", results, a.get(0));
            case "string_$sc2s" -> call("Strings", "sc2s", results, a.get(0));

            case "random$reset" -> call("Sys", "randomReset", results);
            case "random$seed" -> call("Sys", "randomSeed", results, a.get(0));
            case "random$next" -> call("Sys", "randomNext", results, a.get(0));

            case "_gc$count" -> call("Sys", "gcCount", results, wide);
            case "_gc$gc" -> call("Sys", "collect", results);

            case "i_and" -> call("Bits", "and", results, a.get(0), a.get(1));
            case "i_or" -> call("Bits", "or", results, a.get(0), a.get(1));
            case "i_xor" -> call("Bits", "xor", results, a.get(0), a.get(1));
            case "i_not" -> call("Bits", "not", results, a.get(0));
            case "i_shift" -> call("Bits", "shift", results, a.get(0), a.get(1), wide);
            case "i_rotate" -> call("Bits", "rotate", results, a.get(0), a.get(1), wide);
            case "i_get" -> call("Bits", "get", results, a.get(0), a.get(1), a.get(2), wide);
            case "i_set" -> call("Bits", "set", results, a.get(0), a.get(1), a.get(2), a.get(3), wide);
            case "i_get1" -> call("Bits", "get1", results, a.get(0), a.get(1), wide);
            case "i_set1" -> call("Bits", "set1", results, a.get(0), a.get(1), a.get(2), wide);
            case "i_first1" -> call("Bits", "first1", results, a.get(0), wide);
            case "i_last1" -> call("Bits", "last1", results, a.get(0));
            case "hash" -> call("Bits", "hash", results, a.get(0), a.get(1));
            case "hash_int" -> call("Bits", "hashInt", results, a.get(0), a.get(1), wide);

            case "sqrt", "exp", "log", "sin", "cos", "tan" -> call("Reals", name, results, a.get(0));

            case "_get_runtime" -> call("Sys", "getRuntime", results);
            case "gc" -> call("Sys", "gc", results);
            case "sleep" -> call("Sys", "sleep", results, a.get(0));
            case "_sleep" -> call("Sys", "sleepMillis", results, a.get(0));
            case "quit_" -> call("Sys", "quit", results);
            case "_exit" -> call("Sys", "exit", results, a.get(0));
            case "user_name" -> call("Sys", "userName", results);
            case "get_jcl" -> call("Sys", "getJcl", results);
            case "get_argv" -> call("Sys", "getArgv", results);
            case "set_argv" -> call("Sys", "setArgv", results, a.get(0));
            case "connected_dir" -> call("Sys", "connectedDir", results);
            case "working_dir" -> call("Sys", "workingDir", results);
            case "set_working_dir", "set_connected_dir" -> call("Sys", "setWorkingDir", results, a.get(0));
            case "file_exists" -> call("Sys", "fileExists", results, text(a.get(0)));
            case "delete_file" -> call("Sys", "deleteFile", results, text(a.get(0)));
            case "rename_file" -> call("Sys", "renameFile", results, text(a.get(0)), text(a.get(1)));
            case "create_directory" -> call("Sys", "createDirectory", results, text(a.get(0)), a.get(1));
            case "delete_directory" -> call("Sys", "deleteDirectory", results, text(a.get(0)));
            case "link_file" -> call("Sys", "linkFile", results, text(a.get(0)), text(a.get(1)));
            case "symlink_file" -> call("Sys", "symlinkFile", results, text(a.get(0)), text(a.get(1)));
            case "_file_facts" -> call("Sys", "fileFacts", results, text(a.get(0)));
            case "_file_exists" -> call("Sys", "fileExistsOfType", results, a.get(0), a.get(1));
            case "unix_cmd" -> call("Sys", "unixCmd", results, a.get(0));
            case "_environ" -> call("Sys", "environ", results, a.get(0));
            case "_get_pid" -> call("Sys", "getPid", results);
            case "_host_name" -> call("Sys", "hostName", results);
            case "_home_dir" -> call("Sys", "homeDir", results, a.get(0));
            case "_real_time" -> call("Sys", "realTime", results, wide);
            case "host_address" -> call("Sys", "hostAddress", results, a.get(0));
            case "_get_version" -> call("Sys", "getVersion", results);
            case "_gc_control" -> call("Sys", "gcControl", results, a.get(0), a.get(1));
            case "_get_active_heap", "_get_max_heap", "_get_min_gc", "_cluref_size" ->
                    call("Sys", "notApplicable", results);
            case "_set_max_heap", "_set_min_gc" -> call("Sys", "notApplicable", results, a.get(0));
            case "_heap_size" -> call("Sys", "heapSize", results, wide);

            case "null_$equal", "null_$similar" -> call("ArrayOps", "nullEqual", results, a.get(0), a.get(1));
            case "null_$copy" -> a.get(0);
            case "null_$encode" -> call("Codec", "encodeNull", results, a.get(0), a.get(1));
            case "null_$decode" -> call("Codec", "decodeNull", results, a.get(0), wide);
            case "bool_$encode" -> call("Codec", "encodeBool", results, a.get(0), a.get(1));
            case "bool_$decode" -> call("Codec", "decodeBool", results, a.get(0), wide);
            case "int_$encode" -> call("Codec", "encodeInt", results, a.get(0), a.get(1));
            case "int_$decode" -> call("Codec", "decodeInt", results, a.get(0), wide);
            case "char_$encode" -> call("Codec", "encodeChar", results, a.get(0), a.get(1));
            case "char_$decode" -> call("Codec", "decodeChar", results, a.get(0), wide);
            case "real_$encode" -> call("Codec", "encodeReal", results, a.get(0), a.get(1));
            case "real_$decode" -> call("Codec", "decodeReal", results, a.get(0), wide);
            case "string_$encode" -> call("Codec", "encodeString", results, a.get(0), a.get(1));
            case "string_$decode" -> call("Codec", "decodeString", results, a.get(0), wide);

            default -> key.startsWith("istream$") ? istream(name, a, results) : stream(key, a, results);
        };
    }

    private Ir.Expr istream(String name, List<Ir.Expr> a, List<Ir.Kind> results) {
        return switch (name) {
            case "open" -> call("Istreams", "open", results, text(a.get(0)), a.get(1));
            case "can_read", "can_write", "empty", "reset", "flush", "close", "abort", "is_closed" ->
                    call("Istreams", camel(name), results, a.get(0));
            case "get_name" -> library("file_name", "parse", List.of(call("Istreams", "name", List.of(Ir.Kind.REF),
                    a.get(0))), Ir.Kind.REF);
            case "set_date" -> call("Istreams", "setDate", results, a.get(0));
            case "equal", "similar" -> call("ArrayOps", "same", results, a.get(0), a.get(1));
            case "copy" -> a.get(0);
            default -> null;
        };
    }

    /**
     * An operation of a record, struct, oneof or variant type that needs no operation of the
     * types of its fields, as an invocation of the runtime, or {@code null}.
     */
    Ir.Expr selector(Type.SelectorType st, String name, List<Ir.Expr> a, List<Ir.Kind> results) {
        if (name.startsWith("replace_") && !st.isTagged()) {
            String field = name.substring("replace_".length());
            for (int i = 0; i < st.fields().size(); i++) {
                if (st.fields().get(i).name().equals(field)) {
                    return call("ArrayOps", "replaceField", results, a.get(0), new Ir.Const(i, Ir.Kind.INT),
                            boxed(a.get(1)));
                }
            }
            return null;
        }
        return switch (name) {
            case "equal" -> st.isMutable() ? call("ArrayOps", "same", results, a.get(0), a.get(1)) : null;
            case "copy1", "s2r", "r2s", "o2v", "v2o" ->
                    call("ArrayOps", st.isTagged() ? "copyOneof" : "copyRecord", results, a.get(0));
            case "r_gets_r", "r_gets_s" -> call("ArrayOps", "assignRecord", results, a.get(0), a.get(1));
            case "v_gets_v" -> call("ArrayOps", "assignOneof", results, a.get(0), a.get(1));
            default -> null;
        };
    }

    /** {@code equal}, {@code similar} and {@code copy} of a procedure or iterator type. */
    Ir.Expr apply(String name, List<Ir.Expr> a, List<Ir.Kind> results) {
        return switch (name) {
            case "equal", "similar" -> call("ArrayOps", "same", results, a.get(0), a.get(1));
            case "copy" -> a.get(0);
            default -> null;
        };
    }

    /**
     * The sequence whose elements a built-in iterator of the library yields, other than the
     * iterators of int, string, array and sequence, or {@code null}.
     */
    Ir.Expr iteration(Type.ClusterType ct, org.clu.sema.OpRef ref, List<Ir.Expr> a) {
        List<Ir.Kind> seq = List.of(Ir.Kind.REF);
        if (ct == null) {
            boolean library = ref.routine() != null && ref.routine().isSpecification() && index.isLibrary(ref.routine());
            return library && ref.name().equals("_environs") ? call("Sys", "environs", seq) : null;
        }
        if (!ct.cluster().isLibrary() || !ct.cluster().name().equals("stream")) {
            return null;
        }
        return switch (ref.name()) {
            case "scripts" -> call("Streams", "scripts", seq, a.get(0));
            case "_open_streams" -> call("Streams", "openStreams", seq);
            default -> null;
        };
    }

    private Ir.Expr stream(String key, List<Ir.Expr> a, List<Ir.Kind> results) {
        if (!key.startsWith("stream$")) {
            return null;
        }
        String name = key.substring("stream$".length());
        return switch (name) {
            case "primary_output" -> call("Streams", "primaryOutput", results);
            case "primary_input" -> call("Streams", "primaryInput", results);
            case "error_output" -> call("Streams", "errorOutput", results);
            case "open" -> call("Streams", "open", results, text(a.get(0)), a.get(1));
            case "get_name" -> library("file_name", "parse", List.of(call("Streams", "name", results, a.get(0))),
                    Ir.Kind.REF);
            case "reset", "can_read", "can_write", "getc", "peekc", "empty", "pending", "putc", "putl", "puts",
                    "putzero", "putleft", "putright", "putspace", "flush", "unscript" ->
                    call("Streams", camel(name), results, a.toArray());
            case "is_closed" -> call("Streams", "isClosed", results, a.get(0));
            case "get_lineno" -> call("Streams", "lineNumber", results, a.get(0));
            case "set_lineno" -> call("Streams", "setLineNumber", results, a.get(0), a.get(1));
            case "getl" -> call("Streams", "getl", results, a.get(0));
            case "gets" -> call("Streams", "gets", results, a.get(0), a.get(1));
            case "gets_image", "getbuf" -> call("Streams", "getsImage", results, a.get(0), a.get(1));
            case "putc_image" -> call("Streams", "putc", results, a.get(0), a.get(1));
            case "puts_image" -> call("Streams", "puts", results, a.get(0), a.get(1));
            case "getc_image" -> call("Streams", "getc", results, a.get(0));
            case "close" -> call("Streams", "close", results, a.get(0));
            case "abort" -> call("Streams", "abort", results, a.get(0));
            case "create_input" -> call("Streams", "createInput", results, a.get(0));
            case "create_output" -> call("Streams", "createOutput", results);
            case "get_contents" -> call("Streams", "contents", results, a.get(0));
            case "equal", "similar" -> call("Streams", "same", results, a.get(0), a.get(1));
            case "copy" -> a.get(0);
            case "add_script" -> call("Streams", "addScript", results, a.get(0), a.get(1));
            case "rem_script" -> call("Streams", "removeScript", results, a.get(0), a.get(1));
            case "get_line_length", "get_page_length" -> call("Streams", "noLimit", results, a.get(0));
            case "set_date" -> call("Streams", "setDate", results, a.get(0), a.get(1));
            case "is_terminal" -> call("Streams", "isTerminal", results, a.get(0));
            case "display" -> call("Streams", "display", results, a.get(0), a.get(1));
            case "modify_display" -> call("Streams", "modifyDisplay", results, a.get(0), a.get(1));
            case "get_prompt" -> call("Streams", "getPrompt", results, a.get(0));
            case "set_prompt" -> call("Streams", "setPrompt", results, a.get(0), a.get(1));
            case "get_rescan" -> call("Streams", "getRescan", results, a.get(0));
            case "set_rescan" -> call("Streams", "setRescan", results, a.get(0), a.get(1));
            case "get_input_buffered" -> call("Streams", "getInputBuffered", results, a.get(0));
            case "set_input_buffered" -> call("Streams", "setInputBuffered", results, a.get(0), a.get(1));
            case "get_output_buffered" -> call("Streams", "getOutputBuffered", results, a.get(0));
            case "set_output_buffered" -> call("Streams", "setOutputBuffered", results, a.get(0), a.get(1));
            case "get_eof_flag" -> call("Streams", "getEofFlag", results, a.get(0));
            case "set_eof_flag" -> call("Streams", "setEofFlag", results, a.get(0), a.get(1));
            case "_reset" -> call("Streams", "resetAll", results);
            case "_close_all" -> call("Streams", "closeAll", results);
            default -> null;
        };
    }

    /** {@code can_read} as {@code canRead}. */
    private static String camel(String name) {
        StringBuilder b = new StringBuilder();
        boolean up = false;
        for (char c : name.toCharArray()) {
            if (c == '_') {
                up = true;
            } else {
                b.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return b.toString();
    }

    private Ir.Expr array(String name, List<Ir.Expr> a, List<Ir.Kind> results, boolean prim) {
        return switch (name) {
            case "create" -> call("ArrayOps", "create", results, a.get(0), prim);
            case "predict" -> call("ArrayOps", "predict", results, a.get(0), a.get(1), prim);
            case "cons" -> call("ArrayOps", "cons", results, a.get(0), prim);
            case "cons2" -> call("ArrayOps", "cons2", results, a.get(0), a.get(1), prim, wide);
            case "set_low" -> call("ArrayOps", "setLow", results, a.get(0), a.get(1), wide);
            case "trim" -> call("ArrayOps", "trim", results, a.get(0), a.get(1), a.get(2));
            case "fill" -> call("ArrayOps", "fill", results, a.get(0), a.get(1), boxed(a.get(2)), prim, wide);
            case "copy1" -> call("ArrayOps", "copy1", results, a.get(0));
            case "equal" -> call("ArrayOps", "same", results, a.get(0), a.get(1));
            default -> null;
        };
    }

    private Ir.Expr sequence(String name, List<Ir.Expr> a, List<Ir.Kind> results, boolean prim) {
        return switch (name) {
            case "cons" -> a.get(0);
            case "e2s" -> call("SeqOps", "e2s", results, boxed(a.get(0)), prim);
            case "subseq" -> call("SeqOps", "subseq", results, a.get(0), a.get(1), a.get(2));
            case "fill" -> call("SeqOps", "fill", results, a.get(0), boxed(a.get(1)), prim);
            case "bottom" -> call("SeqOps", "bottom", results, Ir.Pass.BOXED, a.get(0));
            case "top" -> call("SeqOps", "top", results, Ir.Pass.BOXED, a.get(0));
            case "replace" -> call("SeqOps", "replace", results, a.get(0), a.get(1), boxed(a.get(2)));
            case "addh" -> call("SeqOps", "addh", results, a.get(0), boxed(a.get(1)));
            case "addl" -> call("SeqOps", "addl", results, a.get(0), boxed(a.get(1)));
            case "remh" -> call("SeqOps", "remh", results, a.get(0));
            case "reml" -> call("SeqOps", "reml", results, a.get(0));
            case "concat" -> call("SeqOps", "concat", results, a.get(0), a.get(1));
            case "a2s" -> call("SeqOps", "a2s", results, a.get(0), prim);
            case "s2a" -> call("SeqOps", "s2a", results, a.get(0), prim);
            case "empty" -> call("SeqOps", "empty", results, a.get(0));
            default -> null;
        };
    }
}
