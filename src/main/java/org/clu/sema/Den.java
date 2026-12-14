package org.clu.sema;

import java.util.List;

/** What an expression denotes. */
public sealed interface Den {

    /** A computed value of a type. */
    record Value(Type type) implements Den {
    }

    /** A variable. */
    record Var(Symbol.Variable variable) implements Den {
    }

    /** A constant parameter of the enclosing module. */
    record ParamValue(Symbol.Param param) implements Den {
    }

    /** A routine, with its parameters bound. */
    record Routine(OpRef ref) implements Den {
    }

    /** A type. */
    record TypeDen(Type type) implements Den {
    }

    /** A type set, the right side of an equate such as <code>s = {t | t has ...}</code>. */
    record TypeSetDen(Symbol.Constant equate) implements Den {
    }

    /** The results of an invocation that does not return exactly one value. */
    record Multi(List<Type> types) implements Den {

        public Multi {
            types = List.copyOf(types);
        }
    }

    /** Something that is in error. */
    record Error() implements Den {
    }

    Den ERROR = new Error();
}
