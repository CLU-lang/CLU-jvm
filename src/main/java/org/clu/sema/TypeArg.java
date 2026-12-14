package org.clu.sema;

/** An actual parameter of a parameterized module: a type or a constant. */
public sealed interface TypeArg permits Type, TypeArg.Const, TypeArg.ParamConst {

    /**
     * A constant actual parameter.
     *
     * @param value a {@link Long}, {@link Boolean}, {@link Character}, {@link String} or
     *              {@link Double}
     */
    record Const(Object value) implements TypeArg {

        @Override
        public String toString() {
            return value instanceof String s ? "\"" + s + "\""
                    : value instanceof Character c ? "'" + c + "'" : String.valueOf(value);
        }
    }

    /** A constant formal parameter used as an actual parameter inside its own module. */
    record ParamConst(Symbol.Param param) implements TypeArg {

        @Override
        public String toString() {
            return param.name();
        }
    }
}
