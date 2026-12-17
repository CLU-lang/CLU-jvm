package org.clu.dap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.clu.ast.TypeSpec;
import org.clu.interp.Activation;
import org.clu.lsp.Json;
import org.clu.rt.CluAny;
import org.clu.rt.CluArray;
import org.clu.rt.CluNull;
import org.clu.rt.CluOneof;
import org.clu.rt.CluRecord;
import org.clu.rt.CluRoutine;
import org.clu.rt.CluSeq;
import org.clu.rt.Forms;
import org.clu.rt.Reals;
import org.clu.sema.Symbol;
import org.clu.sema.Type;
import org.clu.sema.TypeArg;

/**
 * Values of a paused program as the variables of the debug adapter protocol: a short text in
 * the form of CLU, and children for arrays, sequences, records, oneofs and the objects of
 * clusters with a representation. Children are made only when the client asks for them, so
 * cyclic structures do no harm. The references are valid until the program goes on.
 */
final class Values {

    /** Something whose children the client can ask for. */
    interface Container {
        /**
         * @param start the first child, for an indexed container, or {@code null}
         * @param count the number of children wanted, or {@code null} for all
         */
        List<Map<String, Object>> children(Integer start, Integer count);

        /** The child that the client may change, or {@code null} if it may not. */
        default Slot slot(String name) {
            return null;
        }
    }

    /**
     * A place whose value the client may change.
     *
     * @param type  the type of the place, with actual parameters
     * @param store changes the value; it takes a value as the interpreter keeps it
     */
    record Slot(Type type, Consumer<Object> store) {
    }

    /** Roughly the longest short text; longer ones end with {@code ...}. */
    private static final int LIMIT = 120;
    /** How deep the short text shows nested objects. */
    private static final int DEPTH = 2;
    /** The text of a variable that has never been assigned. */
    static final String UNASSIGNED = "<unassigned>";

    private final List<Container> containers = new ArrayList<>();
    /** The activation whose variables the containers belong to, by reference. */
    private final List<Activation> owners = new ArrayList<>();
    /** The activation that new containers belong to. */
    private Activation owner;

    /** Forgets all references: the program goes on. */
    void clear() {
        containers.clear();
        owners.clear();
        owner = null;
    }

    /** Makes the containers made from now on belong to the variables of {@code a}. */
    void within(Activation a) {
        owner = a;
    }

    /** A new reference to {@code c}, always greater than 0. */
    int add(Container c) {
        containers.add(c);
        owners.add(owner);
        return containers.size();
    }

    /** The activation that the container of a reference belongs to, or {@code null}. */
    Activation owner(int reference) {
        return reference >= 1 && reference <= owners.size() ? owners.get(reference - 1) : null;
    }

    /** The container of a reference, or {@code null}. */
    Container get(int reference) {
        return reference >= 1 && reference <= containers.size() ? containers.get(reference - 1) : null;
    }

    /**
     * A variable of the protocol.
     *
     * @param type  the type of the value, without type parameters; {@code any} for a value of
     *              unknown type
     * @param value as the interpreter keeps it: a {@code Long} for int, bool, char and real
     */
    Map<String, Object> variable(String name, Type type, Object value) {
        String typeText = String.valueOf(type);
        if (type == Type.ANY && value instanceof CluAny a && a.type() instanceof Type t) {
            type = t;
            value = a.value();
            typeText = "any (" + t + ")";
        }
        Map<String, Object> v = Json.object("name", name, "value", summary(type, value), "type", typeText);
        int reference = 0;
        Integer indexed = null;
        if (value != null) {
            switch (kind(type, value)) {
                case ARRAY -> {
                    CluArray a = (CluArray) value;
                    Type element = argument(type);
                    if (a.size() > 0) {
                        reference = add(new Container() {
                            @Override
                            public List<Map<String, Object>> children(Integer start, Integer count) {
                                return elements(element, a.low(), a.size(), a::at, start, count);
                            }

                            @Override
                            public Slot slot(String name) {
                                long index;
                                try {
                                    index = Long.parseLong(name.substring(1, name.length() - 1));
                                } catch (RuntimeException e) {
                                    return null;
                                }
                                return new Slot(element, v -> a.store(index, v));
                            }
                        });
                        indexed = a.size();
                    }
                }
                case SEQUENCE -> {
                    CluSeq s = (CluSeq) value;
                    Type element = argument(type);
                    if (s.size() > 0) {
                        reference = add((start, count) -> elements(element, 1, s.size(), s::at, start, count));
                        indexed = s.size();
                    }
                }
                case RECORD -> {
                    Type.SelectorType st = (Type.SelectorType) type;
                    CluRecord r = (CluRecord) value;
                    reference = add(new Container() {
                        @Override
                        public List<Map<String, Object>> children(Integer start, Integer count) {
                            List<Map<String, Object>> list = new ArrayList<>();
                            for (int i = 0; i < st.fields().size() && i < r.fields.length; i++) {
                                Type.Field f = st.fields().get(i);
                                list.add(variable(f.name(), f.type(), r.fields[i]));
                            }
                            return list;
                        }

                        @Override
                        public Slot slot(String name) {
                            // the fields of a struct cannot change
                            if (st.kind() != TypeSpec.SelectorKind.RECORD) {
                                return null;
                            }
                            for (int i = 0; i < st.fields().size() && i < r.fields.length; i++) {
                                if (st.fields().get(i).name().equals(name)) {
                                    int field = i;
                                    return new Slot(st.fields().get(i).type(), v -> r.fields[field] = v);
                                }
                            }
                            return null;
                        }
                    });
                }
                case ONEOF -> {
                    Type.SelectorType st = (Type.SelectorType) type;
                    CluOneof o = (CluOneof) value;
                    if (o.tag >= 0 && o.tag < st.fields().size()) {
                        Type.Field f = st.fields().get(o.tag);
                        Object inner = o.value;
                        reference = add((start, count) -> List.of(variable(f.name(), f.type(), inner)));
                    }
                }
                case CLUSTER -> {
                    Type rep = rep((Type.ClusterType) type);
                    Object object = value;
                    reference = add((start, count) -> List.of(variable("rep", rep, object)));
                }
                default -> {
                }
            }
        }
        v.put("variablesReference", reference);
        if (indexed != null) {
            v.put("indexedVariables", indexed);
        }
        return v;
    }

    private interface At {
        Object at(int position);
    }

    private List<Map<String, Object>> elements(Type element, long low, int size, At at, Integer start,
            Integer count) {
        int from = start == null ? 0 : Math.max(0, start);
        int to = count == null || count <= 0 ? size : (int) Math.min(size, (long) from + count);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = from; i < to; i++) {
            list.add(variable("[" + (low + i) + "]", element, at.at(i)));
        }
        return list;
    }

    /** The short text of a value. */
    String summary(Type type, Object value) {
        StringBuilder b = new StringBuilder();
        summary(b, type, value, 0);
        if (b.length() > LIMIT) {
            b.setLength(LIMIT);
            b.append("...");
        }
        return b.toString();
    }

    private enum Kind {
        INT, BOOL, CHAR, REAL, STRING, NULL, ARRAY, SEQUENCE, RECORD, ONEOF, CLUSTER, ROUTINE, ANY, OTHER
    }

    private Kind kind(Type type, Object value) {
        switch (type) {
            case Type.ClusterType ct -> {
                Symbol.Cluster c = ct.cluster();
                if (c.isLibrary()) {
                    switch (c.name()) {
                        case "int_":
                            return Kind.INT;
                        case "bool_":
                            return Kind.BOOL;
                        case "char_":
                            return Kind.CHAR;
                        case "real_":
                            return Kind.REAL;
                        case "string_":
                            return value instanceof String ? Kind.STRING : Kind.OTHER;
                        case "null_":
                            return Kind.NULL;
                        case "array_":
                            return value instanceof CluArray ? Kind.ARRAY : Kind.OTHER;
                        case "sequence_":
                            return value instanceof CluSeq ? Kind.SEQUENCE : Kind.OTHER;
                        default:
                            break;
                    }
                }
                return rep(ct) != null ? Kind.CLUSTER : Kind.OTHER;
            }
            case Type.SelectorType st -> {
                if (st.isTagged()) {
                    return value instanceof CluOneof ? Kind.ONEOF : Kind.OTHER;
                }
                return value instanceof CluRecord ? Kind.RECORD : Kind.OTHER;
            }
            case Type.ApplyType at -> {
                return Kind.ROUTINE;
            }
            default -> {
                return type == Type.ANY ? Kind.ANY : Kind.OTHER;
            }
        }
    }

    private void summary(StringBuilder b, Type type, Object value, int depth) {
        if (b.length() > LIMIT) {
            return;
        }
        if (value == null) {
            b.append(UNASSIGNED);
            return;
        }
        switch (kind(type, value)) {
            case INT -> b.append(value instanceof Long l ? Long.toString(l) : String.valueOf(value));
            case BOOL -> b.append(value instanceof Long l ? Forms.boolForm(l != 0) : String.valueOf(value));
            case CHAR -> b.append(value instanceof Long l ? Forms.charForm((char) (l & 0xFF)) : String.valueOf(value));
            case REAL -> b.append(value instanceof Long l ? Forms.realForm(Reals.of(l)) : String.valueOf(value));
            case STRING -> b.append(Forms.stringForm((String) value, 12));
            case NULL -> b.append("nil");
            case ARRAY -> {
                CluArray a = (CluArray) value;
                if (a.low() != 1) {
                    b.append(a.low()).append(": ");
                }
                elements(b, argument(type), a.size(), a::at, depth);
            }
            case SEQUENCE -> {
                CluSeq s = (CluSeq) value;
                elements(b, argument(type), s.size(), s::at, depth);
            }
            case RECORD -> {
                Type.SelectorType st = (Type.SelectorType) type;
                CluRecord r = (CluRecord) value;
                if (depth >= DEPTH) {
                    b.append("{...}");
                    return;
                }
                b.append('{');
                for (int i = 0; i < st.fields().size() && i < r.fields.length; i++) {
                    if (i > 0) {
                        b.append(", ");
                    }
                    if (b.length() > LIMIT) {
                        return;
                    }
                    b.append(st.fields().get(i).name()).append(": ");
                    summary(b, st.fields().get(i).type(), r.fields[i], depth + 1);
                }
                b.append('}');
            }
            case ONEOF -> {
                Type.SelectorType st = (Type.SelectorType) type;
                CluOneof o = (CluOneof) value;
                if (o.tag < 0 || o.tag >= st.fields().size()) {
                    b.append('?');
                    return;
                }
                Type.Field f = st.fields().get(o.tag);
                b.append(f.name());
                if (!(o.value instanceof CluNull)) {
                    b.append(": ");
                    if (depth >= DEPTH) {
                        b.append("...");
                    } else {
                        summary(b, f.type(), o.value, depth + 1);
                    }
                }
            }
            case CLUSTER -> {
                Type.ClusterType ct = (Type.ClusterType) type;
                b.append(ct).append(' ');
                if (depth >= DEPTH) {
                    b.append("...");
                } else {
                    summary(b, rep(ct), value, depth + 1);
                }
            }
            case ROUTINE -> b.append(value instanceof CluRoutine r ? r.name() : String.valueOf(value));
            case ANY -> {
                if (value instanceof CluAny a && a.type() instanceof Type t) {
                    summary(b, t, a.value(), depth);
                } else {
                    b.append(untyped(value));
                }
            }
            case OTHER -> b.append('<').append(type).append('>');
        }
    }

    private void elements(StringBuilder b, Type element, int size, At at, int depth) {
        if (depth >= DEPTH && size > 0) {
            b.append("[...]");
            return;
        }
        b.append('[');
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                b.append(", ");
            }
            if (b.length() > LIMIT) {
                return;
            }
            summary(b, element, at.at(i), depth + 1);
        }
        b.append(']');
    }

    /** A value whose type is not known: what can be said from its Java class. */
    private static String untyped(Object value) {
        return switch (value) {
            case String s -> Forms.stringForm(s, 12);
            case CluNull n -> "nil";
            case Long l -> Long.toString(l);
            case CluRoutine r -> r.name();
            default -> "<object>";
        };
    }

    /** The type argument of {@code array[t]} or {@code sequence[t]}. */
    private static Type argument(Type type) {
        if (type instanceof Type.ClusterType ct && !ct.args().isEmpty() && ct.args().get(0) instanceof Type t) {
            return t;
        }
        return Type.ANY;
    }

    /** The representation of a cluster type written in CLU, or {@code null}. */
    static Type rep(Type.ClusterType ct) {
        Symbol.Cluster c = ct.cluster();
        if (c.isSpecification() || c.rep() == null) {
            return null;
        }
        List<Symbol.Param> params = c.params();
        Map<Symbol.Param, TypeArg> bindings = new HashMap<>();
        for (int i = 0; i < params.size() && i < ct.args().size(); i++) {
            bindings.put(params.get(i), ct.args().get(i));
        }
        return Type.substitute(c.rep(), bindings, null);
    }
}
