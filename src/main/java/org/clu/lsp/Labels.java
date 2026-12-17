package org.clu.lsp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.ast.Definition;
import org.clu.ast.Expr;
import org.clu.ast.Name;
import org.clu.ast.Node;
import org.clu.ast.Stmt;
import org.clu.ast.TypeSpec;
import org.clu.ast.Walker;
import org.clu.parse.ParseResult;
import org.clu.sema.Analysis;
import org.clu.sema.Den;
import org.clu.sema.OpRef;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * The names that have no declaration of their own: the fields of records and structs, the tags
 * of oneofs and variants, and the names of exceptions and exits. Find references and highlighting
 * use them.
 *
 * <p>Every occurrence carries a set of keys, and two occurrences belong together if their key
 * sets meet. A field or tag is keyed by its selector type and its name; selector types are equal
 * by structure, as in the language. An exception is keyed by the routine that signals it and its
 * name; a when arm carries the keys of every routine whose exception it catches, and a resignal
 * statement those of the routines whose exceptions it passes on together with that of its own
 * routine. An exit is keyed by the name of the when arm that catches it. Failure has no routine
 * key, because any invocation can signal it.
 */
final class Labels {

    private Labels() {
    }

    /** A field or tag of a selector type. */
    private record Field(Type.SelectorType type, String name) {
    }

    /** The key under which {@link #spelling} records where a selector type is written. */
    private record Spelling(Type.SelectorType type) {
    }

    /**
     * Exception {@code name} of a routine. The routine is named, not referenced: the interface
     * of a module and its implementation have different symbols. A top-level routine is
     * {@code [name]}, an operation {@code [owner, name]}; module names are unique in a program.
     */
    private record Raise(List<String> routine, String name) {
    }

    /** The name of a when arm, compared by identity: it catches exits and stands for itself. */
    private static final class Catch {
        private final Name name;

        Catch(Name name) {
            this.name = name;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Catch c && c.name == name;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(name);
        }
    }

    /**
     * An occurrence of a field, tag or exception name.
     *
     * @param write       whether it gives a value: a field in a constructor or assignment, a signal or exit
     * @param declaration whether it is a field name in a type or an exception in a heading
     */
    record Occurrence(SourceText text, Span span, Set<Object> keys, boolean write, boolean declaration) {
        boolean meets(Occurrence other) {
            for (Object k : other.keys) {
                if (keys.contains(k)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final String[] PREFIXES = { "get_", "set_", "replace_", "make_", "is_", "value_", "change_" };

    /** The occurrence at an offset of the unit's own text, or {@code null}. */
    static Occurrence at(Analysis a, int offset) {
        SourceText text = a.parse().source();
        Occurrence found = null;
        for (Occurrence o : occurrences(a)) {
            if (o.text() == text && o.span().start() <= offset && offset <= o.span().end()) {
                found = o;
                if (o.span().contains(offset)) {
                    return o;
                }
            }
        }
        return found;
    }

    /** The occurrences of an analysis that belong together with {@code target}. */
    static List<Occurrence> matching(Analysis a, Occurrence target) {
        List<Occurrence> result = new ArrayList<>();
        for (Occurrence o : occurrences(a)) {
            if (o.meets(target)) {
                result.add(o);
            }
        }
        return result;
    }

    /** The occurrence that starts at an offset of the text with the given name, or {@code null}. */
    static Occurrence atPlace(Analysis a, String textName, int offset) {
        for (Occurrence o : occurrences(a)) {
            if (o.text().name().equals(textName) && o.span().start() == offset) {
                return o;
            }
        }
        return null;
    }

    /** Whether the occurrence is a field or tag. */
    static boolean isField(Occurrence o) {
        return o.keys().stream().anyMatch(k -> k instanceof Field);
    }

    /** Whether the occurrence is keyed with an exception that a routine signals. */
    static boolean signaled(Occurrence o) {
        return o.keys().stream().anyMatch(k -> k instanceof Raise);
    }

    /**
     * The when arm name (or resignal name of failure) that an exit or arm occurrence is keyed
     * with, or {@code null}.
     */
    static Name catcher(Occurrence o) {
        for (Object k : o.keys()) {
            if (k instanceof Catch c) {
                return c.name;
            }
        }
        return null;
    }

    /**
     * What a field or tag occurrence denotes, by program: the field's name and its type, given
     * by the place of the type's first spelling among {@code spellings} or else by its text.
     */
    static Object fieldRef(Occurrence o, Map<Object, Object> spellings) {
        for (Object k : o.keys()) {
            if (k instanceof Field f) {
                return List.of(typeRef(f.type(), spellings), f.name());
            }
        }
        return null;
    }

    /** A type, given by the place of its first spelling among {@code spellings} or else by its text. */
    static Object typeRef(Type t, Map<Object, Object> spellings) {
        Object at = t instanceof Type.SelectorType st ? spellings.get(new Spelling(st)) : null;
        return at != null ? at : String.valueOf(t);
    }

    /**
     * Records the first spelling of the type of a field declaration under the type's key: the
     * place given by {@code place}, compared by {@code order}.
     */
    static <P> void spelling(Occurrence o, P place, Map<Object, Object> spellings, Comparator<P> order) {
        if (!o.declaration()) {
            return;
        }
        for (Object k : o.keys()) {
            if (k instanceof Field f) {
                @SuppressWarnings("unchecked")
                P old = (P) spellings.get(new Spelling(f.type()));
                if (old == null || order.compare(place, old) < 0) {
                    spellings.put(new Spelling(f.type()), place);
                }
            }
        }
    }

    /** The names of the modules whose exceptions the occurrence is keyed with. */
    static Set<String> modules(Occurrence o) {
        Set<String> result = new LinkedHashSet<>();
        for (Object k : o.keys()) {
            if (k instanceof Raise r) {
                result.add(r.routine().get(0));
            }
        }
        return result;
    }

    /** Every occurrence in the unit of an analysis and in its include files. */
    static List<Occurrence> occurrences(Analysis a) {
        List<Occurrence> result = new ArrayList<>();
        collect(a, a.parse(), result);
        for (ParseResult include : a.includes()) {
            collect(a, include, result);
        }
        return result;
    }

    private static void collect(Analysis a, ParseResult parse, List<Occurrence> out) {
        SourceText text = parse.source();
        Map<Stmt.Exit, Name> catchers = new IdentityHashMap<>();
        List<Stmt.Exit> exits = new ArrayList<>();
        Walker.walk(parse.unit(), n -> {
            switch (n) {
                case TypeSpec.Selector s -> fields(a, text, s, s.fields(), out);
                case TypeSpec.NamedSelector s -> fields(a, text, s, s.fields(), out);
                case Expr.Get g -> {
                    OpRef op = a.operation(g);
                    add(out, text, g.selector().span(), field(op == null ? null : op.owner(), g.selector().text()),
                            false, false);
                }
                case Stmt.SugarAssign sa when sa.target() instanceof Expr.Get g -> {
                    OpRef op = a.operation(sa);
                    add(out, text, g.selector().span(), field(op == null ? null : op.owner(), g.selector().text()),
                            true, false);
                }
                case Expr.RecordCons rc -> {
                    Type t = a.type(rc.type());
                    for (Expr.Field f : rc.fields()) {
                        for (Name name : f.names()) {
                            add(out, text, name.span(), field(t, name.text()), true, false);
                        }
                    }
                }
                case Expr.Op op -> operation(a, text, op, out);
                case Stmt.TagCase tc -> {
                    Type t = Features.valueType(a, tc.subject());
                    for (Stmt.TagArm arm : tc.arms()) {
                        for (Name name : arm.tags()) {
                            add(out, text, name.span(), field(t, name.text()), false, false);
                        }
                    }
                }
                case Stmt.Except x -> {
                    for (Stmt.Handler h : x.handlers()) {
                        for (Name name : h.names()) {
                            Set<Object> keys = new LinkedHashSet<>();
                            keys.add(new Catch(name));
                            for (Object source : a.exceptionSources(name)) {
                                if (source instanceof Stmt.Exit exit) {
                                    catchers.put(exit, name);
                                } else if (!name.text().equals("failure") && source instanceof OpRef op) {
                                    keys.add(raise(op, name.text()));
                                }
                            }
                            out.add(new Occurrence(text, name.span(), keys, false, false));
                        }
                    }
                }
                case Stmt.Exit x -> exits.add(x);
                default -> {
                }
            }
        });
        for (Stmt.Exit x : exits) {
            Name catcher = catchers.get(x);
            if (catcher != null) {
                out.add(new Occurrence(text, x.name().span(), Set.of(new Catch(catcher)), true, false));
            }
        }
        for (Definition d : parse.unit().definitions()) {
            switch (d) {
                case Definition.Routine r -> routine(a, text, r, out);
                case Definition.Cluster k -> k.routines().forEach(r -> routine(a, text, r, out));
                default -> {
                }
            }
        }
    }

    /** The exceptions of a routine's heading, and its signal and resignal statements. */
    private static void routine(Analysis a, SourceText text, Definition.Routine r, List<Occurrence> out) {
        if (!(a.symbol(r.name()) instanceof Symbol.Routine symbol)) {
            return;
        }
        List<String> routine = key(symbol);
        for (TypeSpec.ExceptionSpec s : r.signals()) {
            out.add(new Occurrence(text, s.name().span(), Set.of(new Raise(routine, s.name().text())), true, true));
        }
        Walker.walk(r, n -> {
            switch (n) {
                case Stmt.Signal g -> out.add(new Occurrence(text, g.name().span(),
                        Set.of(new Raise(routine, g.name().text())), true, false));
                case Stmt.Resignal rs -> {
                    for (Name name : rs.names()) {
                        Set<Object> keys = new LinkedHashSet<>();
                        if (name.text().equals("failure")) {
                            keys.add(new Catch(name));
                        } else {
                            keys.add(new Raise(routine, name.text()));
                            for (Object source : a.exceptionSources(name)) {
                                if (source instanceof OpRef op) {
                                    keys.add(raise(op, name.text()));
                                }
                            }
                        }
                        out.add(new Occurrence(text, name.span(), keys, false, false));
                    }
                }
                default -> {
                }
            }
        });
    }

    private static Raise raise(OpRef op, String name) {
        return new Raise(op.routine() != null ? key(op.routine()) : List.of(String.valueOf(op.owner()), op.name()), name);
    }

    private static List<String> key(Symbol.Routine r) {
        return r.owner() == null ? List.of(r.name()) : List.of(r.owner().name(), r.name());
    }

    private static void fields(Analysis a, SourceText text, TypeSpec spec, List<TypeSpec.FieldSpec> fields,
            List<Occurrence> out) {
        Type t = a.type(spec);
        for (TypeSpec.FieldSpec f : fields) {
            for (Name name : f.names()) {
                add(out, text, name.span(), field(t, name.text()), true, true);
            }
        }
    }

    /** {@code T$get_a} and the other operations of selector types that name a field or tag. */
    private static void operation(Analysis a, SourceText text, Expr.Op op, List<Occurrence> out) {
        Type owner = a.denotation(op) instanceof Den.Routine r ? r.ref().owner() : a.type(op.type());
        String name = op.name().text();
        for (String prefix : PREFIXES) {
            if (name.startsWith(prefix) && name.length() > prefix.length()) {
                Field f = field(owner, name.substring(prefix.length()));
                if (f != null) {
                    Span s = op.name().span();
                    boolean write = !prefix.equals("get_") && !prefix.equals("is_") && !prefix.equals("value_");
                    add(out, text, new Span(s.start() + prefix.length(), s.end()), f, write, false);
                    return;
                }
            }
        }
    }

    private static Field field(Type t, String name) {
        return t instanceof Type.SelectorType st && st.field(name) != null ? new Field(st, name) : null;
    }

    private static void add(List<Occurrence> out, SourceText text, Span span, Field key, boolean write,
            boolean declaration) {
        if (key != null && span.length() > 0) {
            out.add(new Occurrence(text, span, Set.of(key), write, declaration));
        }
    }
}
