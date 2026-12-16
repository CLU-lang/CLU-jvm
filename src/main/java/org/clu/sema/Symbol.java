package org.clu.sema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.clu.ast.Definition;
import org.clu.ast.Equate;
import org.clu.ast.Name;
import org.clu.source.SourceText;

/**
 * Something a name can denote. Symbols are compared by identity.
 */
public abstract sealed class Symbol {

    private final String name;
    private final Name declaration;
    /** The text of the unit that defines a top-level routine or cluster; {@code null} otherwise. */
    SourceText unit;

    private Symbol(String name, Name declaration) {
        this.name = name;
        this.declaration = declaration;
    }

    public String name() {
        return name;
    }

    /** The declaring occurrence of the name. */
    public Name declaration() {
        return declaration;
    }

    /**
     * The source text of the compilation unit that defines this top-level routine or cluster;
     * {@code null} for every other symbol.
     */
    public SourceText unit() {
        return unit;
    }

    /** A short description for messages, such as "variable" or "cluster". */
    public abstract String kind();

    @Override
    public String toString() {
        return kind() + " " + name;
    }

    /** A cluster, or the specification of a built-in type. */
    public static final class Cluster extends Symbol {

        private final Definition.Cluster node;
        private final boolean library;
        final List<Param> params = new ArrayList<>();
        final Map<String, Routine> routines = new LinkedHashMap<>();
        List<Checker.Requirement> requirements;
        boolean resolvingRep;
        boolean extended;
        boolean spec;
        Type rep = Type.ERROR;
        Scope scope;

        Cluster(Definition.Cluster node, boolean library) {
            super(node.name().text(), node.name());
            this.node = node;
            this.library = library;
        }

        public Definition.Cluster node() {
            return node;
        }

        /** Whether the cluster comes from the library specifications. */
        public boolean isLibrary() {
            return library;
        }

        /** Whether this is only the interface of a cluster: headings without bodies. */
        public boolean isSpecification() {
            return spec;
        }

        public List<Param> params() {
            return List.copyOf(params);
        }

        /** The routine with this name, exported or not; {@code null} if there is none. */
        public Routine routine(String name) {
            return routines.get(name);
        }

        public Map<String, Routine> routines() {
            return java.util.Collections.unmodifiableMap(routines);
        }

        public boolean exports(String operation) {
            for (Name n : node.operations()) {
                if (n.text().equals(operation)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * The representation type, in terms of the cluster's parameters; {@link Type#ERROR} if
         * the cluster has none.
         */
        public Type rep() {
            return rep;
        }

        /** The name of the type: {@code int} for the specification cluster {@code int_}. */
        public String typeName() {
            return library && name().endsWith("_") ? name().substring(0, name().length() - 1) : name();
        }

        @Override
        public String kind() {
            return "cluster";
        }
    }

    /** A procedure or iterator. */
    public static final class Routine extends Symbol {

        private final Definition.Routine node;
        private final Cluster owner;
        final List<Param> params = new ArrayList<>();
        Scope scope;
        Type.ApplyType signature;
        List<Checker.Requirement> requirements;
        boolean extended;
        boolean spec;
        boolean resolving;

        Routine(Definition.Routine node, Cluster owner) {
            super(node.name().text(), node.name());
            this.node = node;
            this.owner = owner;
        }

        public Definition.Routine node() {
            return node;
        }

        /** The cluster this routine belongs to, or {@code null}. */
        public Cluster owner() {
            return owner;
        }

        public List<Param> params() {
            return List.copyOf(params);
        }

        public boolean isIter() {
            return node.isIter();
        }

        /**
         * Whether this is only the interface specification of a routine: one of the library that
         * is implemented outside of CLU, or one of an interface unit.
         */
        public boolean isSpecification() {
            return spec;
        }

        /** The type of the routine as written in its heading; {@code cvt} is kept. */
        public Type.ApplyType signature() {
            return signature;
        }

        @Override
        public String kind() {
            return node.isIter() ? "iterator" : "procedure";
        }
    }

    /** A formal parameter of a cluster or routine: {@code t: type} or a constant such as {@code n: int}. */
    public static final class Param extends Symbol {

        private final Type type;
        private final Symbol owner;

        Param(Name declaration, Type type, Symbol owner) {
            super(declaration.text(), declaration);
            this.type = type;
            this.owner = owner;
        }

        /** {@link Type#TYPE} for a type parameter, otherwise the type of the constant. */
        public Type type() {
            return type;
        }

        public boolean isType() {
            return type == Type.TYPE;
        }

        /** The cluster or routine the parameter belongs to; {@code null} inside a type set. */
        public Symbol owner() {
            return owner;
        }

        @Override
        public String kind() {
            return "parameter";
        }
    }

    /** A name defined by an equate. */
    public static final class Constant extends Symbol {

        private final Equate node;
        final Scope scope;
        Den denotation;
        Param typeSetParam;
        List<Checker.Requirement> typeSetRequirements;
        boolean resolving;
        /** The include file the equate is in, {@code null} if it is in the analyzed text. */
        SourceText source;

        Constant(Equate node, Scope scope) {
            super(node.name().text(), node.name());
            this.node = node;
            this.scope = scope;
        }

        public Equate node() {
            return node;
        }

        /** The include file the equate is in, or {@code null} if it is in the analyzed text. */
        public SourceText source() {
            return source;
        }

        @Override
        public String kind() {
            return "equate";
        }
    }

    /** A variable: a formal argument, a local variable or an own variable. */
    public static final class Variable extends Symbol {

        /** Where a variable lives. */
        public enum Storage {
            ARGUMENT, LOCAL, OWN
        }

        private final Type type;
        private final Storage storage;
        /** Whether the variable is declared without a value, see {@link #declaredWithoutValue()}. */
        boolean withoutValue;

        Variable(Name declaration, Type type, Storage storage) {
            super(declaration.text(), declaration);
            this.type = type;
            this.storage = storage;
        }

        public Type type() {
            return type;
        }

        public Storage storage() {
            return storage;
        }

        /**
         * Whether the variable is declared without a value ({@code x: T}, or an own variable
         * without {@code :=}), so that it may be read before it is assigned. Arguments, variables
         * declared with a value and the variables of {@code for} statements, handlers and
         * {@code tagcase} arms always have a value.
         */
        public boolean declaredWithoutValue() {
            return withoutValue;
        }

        @Override
        public String kind() {
            return storage == Storage.ARGUMENT ? "argument" : storage == Storage.OWN ? "own variable" : "variable";
        }
    }
}
