package org.clu.rt;

/**
 * How a program ends, the same for both back ends: normally, by {@code _stop}, or with an
 * exception that no handler catches, which is a failure.
 */
public final class Execution {

    /** The exit status of a program that ends with a failure, as with PCLU. */
    public static final int EXIT_FAILURE = 255;

    private Execution() {
    }

    /**
     * Runs the code of a program and flushes its output.
     *
     * @return the exit status: 0, the status of {@code _stop}, or {@link #EXIT_FAILURE} after
     *         an exception that no handler catches, whose text goes to the error output
     */
    public static int run(World world, Runnable code) {
        try {
            code.run();
            world.flush();
            return 0;
        } catch (ProgramExit e) {
            world.flush();
            return e.status;
        } catch (CluSignal s) {
            world.output.flush();
            world.error.puts("failure: " + s.failureText() + "\n");
            world.flush();
            return EXIT_FAILURE;
        }
    }
}
