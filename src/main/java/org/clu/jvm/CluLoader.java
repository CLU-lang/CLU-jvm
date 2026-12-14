package org.clu.jvm;

/**
 * Defines the classes of one program. When the JVM resolves the name of a class of the program
 * that does not exist yet, the loader has the back end generate it, so routine instances are
 * translated when they are first invoked.
 *
 * <p>Every class outside the packages of generated classes comes from the parent loader: the
 * runtime is shared by all programs in the JVM. State that belongs to one program lives only in
 * generated classes and in objects that this loader hands out.
 */
public final class CluLoader extends ClassLoader {

    private final JvmProgram program;

    CluLoader(JvmProgram program, ClassLoader parent) {
        super("clu", parent);
        this.program = program;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (name.startsWith("clu.")) {
            byte[] bytes = program.generate(name);
            if (bytes != null) {
                return defineClass(name, bytes, 0, bytes.length);
            }
        }
        throw new ClassNotFoundException(name);
    }

    /**
     * A constant of the program that generated code refers to by number, such as an operation
     * implemented in Java. Generated classes fetch their constants once, when they are
     * initialized.
     */
    public Object constant(int index) {
        return program.constant(index);
    }
}
