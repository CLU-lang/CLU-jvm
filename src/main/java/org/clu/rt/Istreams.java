package org.clu.rt;

/**
 * The operations of {@code istream}, the binary streams of {@code encode} and {@code decode},
 * that both back ends share. {@code get_date} returns a {@code date}, a cluster written in CLU,
 * and {@code get_name} a {@code file_name}; the back ends make those values from the results of
 * {@link #fileDate} and {@link #name}. The methods hold no state.
 */
public final class Istreams {

    private Istreams() {
    }

    /** {@code istream$open}; the name is the text of the {@code file_name}. */
    public static CluIstream open(World world, String name, String access) {
        return CluIstream.open(name, world.resolve(name), access);
    }

    public static boolean canRead(CluIstream ist) {
        return ist.canRead();
    }

    public static boolean canWrite(CluIstream ist) {
        return ist.canWrite();
    }

    public static boolean empty(CluIstream ist) {
        return ist.empty();
    }

    public static void reset(CluIstream ist) {
        ist.reset();
    }

    public static void flush(CluIstream ist) {
        ist.flush();
    }

    public static void close(CluIstream ist) {
        ist.close();
    }

    public static void abort(CluIstream ist) {
        ist.abort();
    }

    public static boolean isClosed(CluIstream ist) {
        return ist.isClosed();
    }

    /** The name of the file, as the program gave it. */
    public static String name(CluIstream ist) {
        return ist.name();
    }

    /**
     * The time the file was last changed, as the fields of a {@code date}: day, month, year,
     * hour, minute and second.
     */
    public static long[] fileDate(CluIstream ist) {
        if (ist.isClosed()) {
            throw new CluSignal("not_possible", "cannot get date");
        }
        try {
            java.time.LocalDateTime d = java.time.LocalDateTime.ofInstant(
                    java.nio.file.Files.getLastModifiedTime(ist.path()).toInstant(),
                    java.time.ZoneId.systemDefault());
            return Sys.fields(d);
        } catch (java.io.IOException e) {
            throw new CluSignal("not_possible", "No such file or directory");
        }
    }

    /** {@code istream$set_date}: the date of a binary stream cannot be set. */
    public static void setDate(CluIstream ist) {
        throw new CluSignal("not_possible", "cannot set date");
    }
}
