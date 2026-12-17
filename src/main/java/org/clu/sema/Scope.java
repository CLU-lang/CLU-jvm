package org.clu.sema;

import java.util.HashMap;
import java.util.Map;

/** A mapping from names to symbols, nested in an enclosing scope. */
final class Scope {

    /** What a scope belongs to. */
    enum Level {
        LIBRARY, GLOBAL, CLUSTER, ROUTINE, BLOCK
    }

    final Scope parent;
    final Level level;
    private final Map<String, Symbol> symbols = new HashMap<>();

    Scope(Scope parent, Level level) {
        this.parent = parent;
        this.level = level;
    }

    /** The symbol declared in this scope itself, or {@code null}. */
    Symbol local(String name) {
        return symbols.get(name);
    }

    /** The innermost symbol with this name, or {@code null}. */
    Symbol lookup(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            Symbol symbol = s.symbols.get(name);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }

    /**
     * The symbol that a new declaration of {@code name} in this scope would conflict with: one
     * in this scope or in an enclosing scope of the same routine or cluster, or a top-level
     * equate. Top-level modules can be hidden.
     */
    Symbol conflict(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            Symbol symbol = s.symbols.get(name);
            if (symbol != null && (s == this || s.level == Level.BLOCK || s.level == Level.ROUTINE
                    || s.level == Level.CLUSTER || symbol instanceof Symbol.Constant && s.level == Level.GLOBAL)) {
                return symbol;
            }
        }
        return null;
    }

    void put(Symbol symbol) {
        symbols.put(symbol.name(), symbol);
    }

    /** Enters the symbols of {@code other} itself, without its enclosing scopes, that pass {@code filter}. */
    void putAll(Scope other, java.util.function.Predicate<Symbol> filter) {
        for (Symbol symbol : other.symbols.values()) {
            if (filter.test(symbol)) {
                put(symbol);
            }
        }
    }
}
