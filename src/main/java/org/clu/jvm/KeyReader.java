package org.clu.jvm;

import java.util.ArrayList;
import java.util.List;
import org.clu.ast.TypeSpec;
import org.clu.ir.Ir;
import org.clu.ir.ProgramIndex;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * Reads the keys of {@link Names} back: from the key of a class it finds what the class is made
 * of, with the symbols of one analysis of the program. A class compiled ahead of time names the
 * classes it uses only by their keys, so a class it needs that was not compiled with it must be
 * made from its key.
 *
 * <p>Types are read in the canonical text of {@link org.clu.ir.TypeKeys}: a cluster of the
 * library by its type name, a module of the program with a {@code @} before its name.
 */
final class KeyReader {

    private final ProgramIndex index;
    private final String text;
    private int pos;

    private KeyReader(ProgramIndex index, String text, int pos) {
        this.index = index;
        this.text = text;
        this.pos = pos;
    }

    /**
     * What the class of a key is made from: a routine instance ({@code u.}, {@code l.}), a home
     * of own variables ({@code o.}), a generic operation ({@code g.}), a base class of bodies
     * ({@code y.}) or an interface of routine values ({@code p.}).
     */
    static Object spec(ProgramIndex index, String key) {
        if (key.startsWith("y.")) {
            return new JvmProgram.BaseSpec(kinds(key.substring(2)));
        }
        if (key.startsWith("p.p.") || key.startsWith("p.i.")) {
            String rest = key.substring(4);
            int dot = rest.indexOf('.');
            return new JvmProgram.Iface(key.startsWith("p.i."), kinds(rest.substring(0, dot)),
                    kinds(rest.substring(dot + 1)));
        }
        KeyReader r = new KeyReader(index, key, 0);
        Object spec;
        if (key.startsWith("o.")) {
            r.pos = 2;
            spec = switch (r.module()) {
                case Ir.Instance inst -> new Ir.Holder(null, List.of(), inst);
                case ClusterRef c -> new Ir.Holder(c.cluster(), c.args(), null);
                default -> throw r.error("a home of own variables");
            };
        } else if (key.startsWith("g.j.")) {
            r.pos = 4;
            Type owner = r.peek() == '-' ? r.skipChar() : r.type();
            r.expect('$');
            spec = new Ir.Generic(owner, r.name());
        } else if (key.startsWith("u.") || key.startsWith("l.")) {
            spec = r.module();
            if (!(spec instanceof Ir.Instance)) {
                throw r.error("a routine instance");
            }
        } else {
            throw r.error("a key");
        }
        r.end();
        return spec;
    }

    /** The routine instance of a key that starts with {@code u.} or {@code l.}. */
    static Ir.Instance instance(ProgramIndex index, String key) {
        KeyReader r = new KeyReader(index, key, 0);
        Ir.Instance inst = r.instancePrefix();
        r.end();
        return inst;
    }

    /**
     * The length of the key of a routine instance at the start of {@code text}, which may go on
     * with other text.
     */
    static int instanceLength(ProgramIndex index, String text) {
        KeyReader r = new KeyReader(index, text, 0);
        r.instancePrefix();
        return r.pos;
    }

    private Ir.Instance instancePrefix() {
        if (module() instanceof Ir.Instance inst) {
            return inst;
        }
        throw error("a routine instance");
    }

    /** A cluster with its actual parameters, the home of the cluster's own variables. */
    private record ClusterRef(Symbol.Cluster cluster, List<TypeArg> args) {
    }

    /** {@code u.} or {@code l.}, a module, its parameters and, for a cluster, perhaps an operation. */
    private Object module() {
        boolean library;
        if (text.startsWith("l.", pos)) {
            library = true;
        } else if (text.startsWith("u.", pos)) {
            library = false;
        } else {
            throw error("u. or l.");
        }
        pos += 2;
        String name = name();
        Symbol module = library ? libraryModule(name) : index.module(name);
        if (module == null) {
            throw error("a module named " + name);
        }
        List<TypeArg> args = peek() == '[' ? args() : List.of();
        if (module instanceof Symbol.Cluster c) {
            if (peek() != '$') {
                return new ClusterRef(c, args);
            }
            pos++;
            String op = name();
            Symbol.Routine r = c.routine(op);
            if (r == null) {
                throw error("an operation " + op + " of " + c.name());
            }
            List<TypeArg> own = peek() == '[' ? args() : List.of();
            return new Ir.Instance(r, args, own);
        }
        return new Ir.Instance((Symbol.Routine) module, List.of(), args);
    }

    private Symbol libraryModule(String name) {
        Symbol.Cluster c = org.clu.sema.Library.get().cluster(name);
        return c != null ? c : index.libraryRoutine(name);
    }

    // ---------------------------------------------------------------- types

    private List<TypeArg> args() {
        expect('[');
        List<TypeArg> args = new ArrayList<>();
        do {
            args.add(arg());
        } while (accept(','));
        expect(']');
        return args;
    }

    private TypeArg arg() {
        char c = peek();
        if (c == '"') {
            pos++;
            StringBuilder b = new StringBuilder();
            while (true) {
                if (pos >= text.length()) {
                    throw error("the end of a string");
                }
                char d = text.charAt(pos++);
                if (d == '"') {
                    break;
                }
                if (d == '\\') {
                    d = text.charAt(pos++);
                }
                b.append(d);
            }
            return new TypeArg.Const(b.toString());
        }
        if (c == '\'') {
            char value = text.charAt(pos + 1);
            pos += 2;
            expect('\'');
            return new TypeArg.Const(value);
        }
        if (c == '-' || c >= '0' && c <= '9') {
            return new TypeArg.Const(number());
        }
        int start = pos;
        if (Character.isLetter(c)) {
            String word = name();
            switch (word) {
                case "true" -> {
                    return new TypeArg.Const(Boolean.TRUE);
                }
                case "false" -> {
                    return new TypeArg.Const(Boolean.FALSE);
                }
                case "NaN" -> {
                    return new TypeArg.Const(Double.NaN);
                }
                case "Infinity" -> {
                    return new TypeArg.Const(Double.POSITIVE_INFINITY);
                }
                default -> pos = start;
            }
        }
        return type();
    }

    /** An integer ({@code Long}) or a real ({@code Double}) as {@code String.valueOf} writes it. */
    private Object number() {
        int start = pos;
        if (peek() == '-') {
            pos++;
            if (text.startsWith("Infinity", pos)) {
                pos += "Infinity".length();
                return Double.NEGATIVE_INFINITY;
            }
        }
        boolean real = false;
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c >= '0' && c <= '9') {
                pos++;
            } else if (c == '.' || c == 'E' || c == '-' && text.charAt(pos - 1) == 'E') {
                real = true;
                pos++;
            } else {
                break;
            }
        }
        String s = text.substring(start, pos);
        try {
            return real ? (Object) Double.valueOf(s) : (Object) Long.valueOf(s);
        } catch (NumberFormatException e) {
            throw error("a number");
        }
    }

    private Type type() {
        if (accept('@')) {
            String name = name();
            if (!(index.module(name) instanceof Symbol.Cluster c)) {
                throw error("a cluster named " + name);
            }
            return new Type.ClusterType(c, peek() == '[' ? args() : List.of());
        }
        if (text.startsWith("<error>", pos)) {
            pos += "<error>".length();
            return Type.ERROR;
        }
        String name = name();
        switch (name) {
            case "any" -> {
                return Type.ANY;
            }
            case "type" -> {
                return Type.TYPE;
            }
            case "cvt" -> {
                return Type.Special.CVT;
            }
            case "proctype", "itertype" -> {
                expect('(');
                List<Type> args = types(')');
                expect('(');
                List<Type> results = types(')');
                expect('(');
                List<Type.Signal> signals = new ArrayList<>();
                if (!accept(')')) {
                    do {
                        String signal = name();
                        expect('(');
                        signals.add(new Type.Signal(signal, types(')')));
                    } while (accept(','));
                    expect(')');
                }
                return new Type.ApplyType(name.equals("itertype"), args, results, signals);
            }
            default -> {
                for (TypeSpec.SelectorKind kind : TypeSpec.SelectorKind.values()) {
                    if (kind.spelling().equals(name) && peek() == '[') {
                        pos++;
                        List<Type.Field> fields = new ArrayList<>();
                        if (!accept(']')) {
                            do {
                                String field = name();
                                expect(':');
                                fields.add(new Type.Field(field, type()));
                            } while (accept(','));
                            expect(']');
                        }
                        return new Type.SelectorType(kind, fields);
                    }
                }
                Symbol.Cluster c = index.libraryCluster(name);
                if (c == null) {
                    throw error("a type of the library named " + name);
                }
                return new Type.ClusterType(c, peek() == '[' ? args() : List.of());
            }
        }
    }

    /** Types up to {@code close}, which is consumed. */
    private List<Type> types(char close) {
        List<Type> types = new ArrayList<>();
        if (accept(close)) {
            return types;
        }
        do {
            types.add(type());
        } while (accept(','));
        expect(close);
        return types;
    }

    /** Kinds written as letters by {@link Realm#letters}. */
    static List<Ir.Kind> kinds(String letters) {
        List<Ir.Kind> kinds = new ArrayList<>();
        for (int i = 0; i < letters.length(); i++) {
            kinds.add(switch (letters.charAt(i)) {
                case 'i' -> Ir.Kind.INT;
                case 'l' -> Ir.Kind.LONG;
                case 'b' -> Ir.Kind.BOOL;
                case 'c' -> Ir.Kind.CHAR;
                case 'r' -> {
                    if (i + 1 < letters.length() && letters.charAt(i + 1) == 'e') {
                        i++;
                        yield Ir.Kind.REAL;
                    }
                    yield Ir.Kind.REF;
                }
                default -> throw new IllegalArgumentException("not a kind: " + letters);
            });
        }
        return kinds;
    }

    // ---------------------------------------------------------------- characters

    private String name() {
        int start = pos;
        while (pos < text.length() && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) {
            pos++;
        }
        if (pos == start) {
            throw error("a name");
        }
        return text.substring(start, pos);
    }

    private char peek() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    private Type skipChar() {
        pos++;
        return null;
    }

    private boolean accept(char c) {
        if (peek() == c) {
            pos++;
            return true;
        }
        return false;
    }

    private void expect(char c) {
        if (!accept(c)) {
            throw error("'" + c + "'");
        }
    }

    private void end() {
        if (pos != text.length()) {
            throw error("the end of the key");
        }
    }

    private IllegalStateException error(String expected) {
        return new IllegalStateException("cannot read the key " + text + ": expected " + expected + " at " + pos);
    }
}
