package org.clu.sema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

import org.clu.ast.TypeSpec;

/**
 * A type. Types are compared with {@code equals}: two cluster types are equal if they name the
 * same cluster with equal parameters; selector types are equal if they have the same selectors
 * with equal types, in any order; routine types are equal if arguments, results and exceptions
 * agree, the exceptions in any order.
 */
public sealed interface Type extends TypeArg {

    /** The type of every object; any value can be assigned to a variable of this type. */
    Type ANY = Special.ANY;
    /** The "type" of a type parameter, as in {@code [t: type]}. */
    Type TYPE = Special.TYPE;
    /** {@code cvt} in the heading of a cluster operation. */
    Type CVT = Special.CVT;
    /** The type of something that is in error; it is compatible with everything. */
    Type ERROR = Special.ERROR;

    enum Special implements Type {
        ANY, TYPE, CVT, ERROR;

        @Override
        public String toString() {
            return this == ERROR ? "<error>" : name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** A type defined by a cluster, built in or not: {@code int}, {@code array[int]}, {@code stack[t]}. */
    record ClusterType(Symbol.Cluster cluster, List<TypeArg> args) implements Type {

        public ClusterType {
            args = List.copyOf(args);
        }

        @Override
        public String toString() {
            if (args.isEmpty()) {
                return cluster.typeName();
            }
            StringJoiner j = new StringJoiner(", ", cluster.typeName() + "[", "]");
            args.forEach(a -> j.add(a.toString()));
            return j.toString();
        }
    }

    /** A record, struct, oneof or variant type. The fields are sorted by name. */
    record SelectorType(TypeSpec.SelectorKind kind, List<Field> fields) implements Type {

        public SelectorType {
            List<Field> sorted = new ArrayList<>(fields);
            sorted.sort(Comparator.comparing(Field::name));
            fields = List.copyOf(sorted);
        }

        /** The type of a field, or {@code null}. */
        public Type field(String name) {
            for (Field f : fields) {
                if (f.name().equals(name)) {
                    return f.type();
                }
            }
            return null;
        }

        public boolean isMutable() {
            return kind == TypeSpec.SelectorKind.RECORD || kind == TypeSpec.SelectorKind.VARIANT;
        }

        public boolean isTagged() {
            return kind == TypeSpec.SelectorKind.ONEOF || kind == TypeSpec.SelectorKind.VARIANT;
        }

        @Override
        public String toString() {
            StringJoiner j = new StringJoiner(", ", kind.spelling() + "[", "]");
            fields.forEach(f -> j.add(f.name() + ": " + f.type()));
            return j.toString();
        }
    }

    record Field(String name, Type type) {
    }

    /** The type of a procedure or iterator. The exceptions are sorted by name. */
    record ApplyType(boolean isIter, List<Type> args, List<Type> results, List<Signal> signals)
            implements Type {

        public ApplyType {
            args = List.copyOf(args);
            results = List.copyOf(results);
            List<Signal> sorted = new ArrayList<>(signals);
            sorted.sort(Comparator.comparing(Signal::name));
            signals = List.copyOf(sorted);
        }

        /** The exception with this name, or {@code null}. */
        public Signal signal(String name) {
            for (Signal s : signals) {
                if (s.name().equals(name)) {
                    return s;
                }
            }
            return null;
        }

        @Override
        public String toString() {
            StringBuilder b = new StringBuilder(isIter ? "itertype (" : "proctype (");
            b.append(join(args)).append(')');
            if (!results.isEmpty()) {
                b.append(isIter ? " yields (" : " returns (").append(join(results)).append(')');
            }
            if (!signals.isEmpty()) {
                StringJoiner j = new StringJoiner(", ", " signals (", ")");
                signals.forEach(s -> j.add(s.types().isEmpty() ? s.name() : s.name() + "(" + join(s.types()) + ")"));
                b.append(j);
            }
            return b.toString();
        }
    }

    record Signal(String name, List<Type> types) {

        public Signal {
            types = List.copyOf(types);
        }
    }

    /** A type parameter of the module being analyzed. */
    record ParamType(Symbol.Param param) implements Type {

        @Override
        public String toString() {
            return param.name();
        }
    }

    static String join(List<? extends TypeArg> types) {
        StringJoiner j = new StringJoiner(", ");
        types.forEach(t -> j.add(t.toString()));
        return j.toString();
    }

    /** Replaces parameters by actual parameters and {@code cvt} by {@code cvt}. */
    static Type substitute(Type type, Map<Symbol.Param, TypeArg> actuals, Type cvt) {
        return switch (type) {
            case Special s -> s == CVT && cvt != null ? cvt : s;
            case ParamType p -> actuals.get(p.param()) instanceof Type t ? t : p;
            case ClusterType c -> {
                if (c.args().isEmpty()) {
                    yield c;
                }
                List<TypeArg> args = new ArrayList<>();
                for (TypeArg a : c.args()) {
                    args.add(substituteArg(a, actuals, cvt));
                }
                yield new ClusterType(c.cluster(), args);
            }
            case SelectorType s -> {
                List<Field> fields = new ArrayList<>();
                for (Field f : s.fields()) {
                    fields.add(new Field(f.name(), substitute(f.type(), actuals, cvt)));
                }
                yield new SelectorType(s.kind(), fields);
            }
            case ApplyType a -> {
                List<Signal> signals = new ArrayList<>();
                for (Signal s : a.signals()) {
                    signals.add(new Signal(s.name(), substitute(s.types(), actuals, cvt)));
                }
                yield new ApplyType(a.isIter(), substitute(a.args(), actuals, cvt),
                        substitute(a.results(), actuals, cvt), signals);
            }
        };
    }

    static List<Type> substitute(List<Type> types, Map<Symbol.Param, TypeArg> actuals, Type cvt) {
        List<Type> result = new ArrayList<>();
        for (Type t : types) {
            result.add(substitute(t, actuals, cvt));
        }
        return result;
    }

    static TypeArg substituteArg(TypeArg arg, Map<Symbol.Param, TypeArg> actuals, Type cvt) {
        return switch (arg) {
            case Type t -> substitute(t, actuals, cvt);
            case TypeArg.ParamConst p -> actuals.getOrDefault(p.param(), p);
            case TypeArg.Const c -> c;
        };
    }
}
