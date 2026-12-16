package org.clu.rt;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The routines of the library that work with the system: files and directories, the command
 * line, the environment, time, the garbage collector and {@code random}, for both back ends.
 * Routines that return a {@code date} return its fields: day, month, year, hour, minute and
 * second; the caller makes the date with {@code date$create}, which is written in CLU.
 */
public final class Sys {

    private Sys() {
    }

    private static CluSignal notPossible(String why) {
        return new CluSignal("not_possible", why);
    }

    /** The fields of a date. */
    static long[] fields(LocalDateTime d) {
        return new long[] { d.getDayOfMonth(), d.getMonthValue(), d.getYear(), d.getHour(), d.getMinute(),
                d.getSecond() };
    }

    private static long intMax(boolean wide) {
        return wide ? Long.MAX_VALUE : Integer.MAX_VALUE;
    }

    // ---------------------------------------------------------------- random

    public static void randomReset(World w) {
        w.randomHi = World.RANDOM_HI;
        w.randomLo = World.RANDOM_LO;
    }

    public static void randomSeed(World w, long x) {
        w.randomHi ^= (int) x;
    }

    /** The next number of the generator of the reference implementation, in 0 .. x - 1. */
    public static long randomNext(World w, long n) {
        int x = (int) n;
        int templo = w.randomLo;
        int temphi = w.randomHi;
        w.randomLo = temphi;
        int save = temphi;
        int flag = temphi & 1;
        templo = templo >> 1 & 0x7fffffff | flag << 31;
        save ^= templo;
        w.randomHi = save;
        save >>= 2;
        if (x == 0) {
            throw CluSignal.failure("random$next: division by zero");
        }
        return (save & 0x7fffffff) % x;
    }

    // ---------------------------------------------------------------- the command line and environment

    public static CluSeq getArgv(World w) {
        return new CluSeq(w.arguments.toArray());
    }

    public static void setArgv(World w, CluSeq ss) {
        List<String> args = new ArrayList<>();
        for (int i = 0; i < ss.size(); i++) {
            args.add((String) ss.at(i));
        }
        w.arguments = List.copyOf(args);
    }

    /** The command line the program was started with, each argument followed by a blank. */
    public static String getJcl(World w) {
        StringBuilder b = new StringBuilder();
        for (String arg : w.commandLine) {
            b.append(arg).append(' ');
        }
        return b.toString();
    }

    public static String environ(String name) {
        String v = System.getenv(name);
        if (v == null) {
            throw new CluSignal("not_found");
        }
        return v;
    }

    /** The entries of the environment as {@code name=value}, which {@code _environs} yields. */
    public static CluSeq environs() {
        List<String> list = new ArrayList<>();
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            list.add(e.getKey() + "=" + e.getValue());
        }
        return new CluSeq(list.toArray());
    }

    public static long getPid() {
        return ProcessHandle.current().pid();
    }

    public static String hostName() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "localhost";
        }
    }

    public static String userName() {
        String user = System.getenv("USER");
        if (user == null) {
            user = System.getenv("USERNAME");
        }
        return user == null ? "" : user;
    }

    public static String homeDir(String user) {
        String me = System.getProperty("user.name");
        if (user.isEmpty() || user.equals(me)) {
            return System.getProperty("user.home");
        }
        throw new CluSignal("not_found");
    }

    /** The two halves of the IPv4 address of a host, 16 bits each. */
    public static long[] hostAddress(String host) {
        java.net.InetAddress address;
        try {
            address = java.net.InetAddress.getByName(host);
        } catch (java.net.UnknownHostException e) {
            throw new CluSignal("not_found");
        }
        if (!(address instanceof java.net.Inet4Address)) {
            throw new CluSignal("bad_address");
        }
        byte[] b = address.getAddress();
        return new long[] { (b[0] & 0xff) << 8 | b[1] & 0xff, (b[2] & 0xff) << 8 | b[3] & 0xff };
    }

    public static long getVersion() {
        return 0;
    }

    // ---------------------------------------------------------------- time and the end of the program

    /** Milliseconds since an unknown event in the past, kept in the range of int. */
    public static long realTime(boolean wide) {
        return System.nanoTime() / 1_000_000 & intMax(wide);
    }

    /** The processor time of the program: seconds, milliseconds and microseconds. */
    public static long[] getRuntime() {
        long nanos = ManagementFactory.getThreadMXBean().isCurrentThreadCpuTimeSupported()
                ? ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime()
                : System.nanoTime();
        long micros = nanos / 1000;
        return new long[] { micros / 1_000_000, micros / 1000 % 1000, micros % 1000 };
    }

    public static long[] now() {
        return fields(LocalDateTime.now());
    }

    /** The time (l * 2^16 + r) seconds after 1 January 1970 00:00 UTC, as a local date. */
    public static long[] localTime(long l, long r) {
        return fields(LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond((l << 16) + r),
                ZoneId.systemDefault()));
    }

    private static void pause(long millis) {
        if (millis > 0) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Cancelled.check();
            }
        }
    }

    /** {@code _sleep}: milliseconds. */
    public static void sleepMillis(long millis) {
        pause(millis);
    }

    /** {@code sleep}: seconds. */
    public static void sleep(long seconds) {
        pause(seconds * 1000);
    }

    public static void exit(long status) {
        throw new ProgramExit((int) status);
    }

    public static void quit() {
        throw new ProgramExit(0);
    }

    // ---------------------------------------------------------------- the garbage collector

    /** {@code gc}: the number of words freed, which is not known. */
    public static long gc() {
        return 0;
    }

    public static long gcCount(boolean wide) {
        long n = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0, gc.getCollectionCount());
        }
        return Math.min(n, intMax(wide));
    }

    public static void collect() {
        System.gc();
    }

    public static void gcControl(long add, long mask) {
        if (add <= 0 || Long.compareUnsigned(mask, add) >= 0) {
            throw new CluSignal("illegal");
        }
    }

    /** The routines of the collector that do not apply to the JVM. */
    public static long notApplicable() {
        throw new CluSignal("not_applicable");
    }

    /** The routines of the collector that do not apply to the JVM and take an argument. */
    public static void notApplicable(long n) {
        throw new CluSignal("not_applicable");
    }

    /** The size of the allocated objects in words of 8 bytes. */
    public static long heapSize(boolean wide) {
        Runtime r = Runtime.getRuntime();
        return Math.min((r.totalMemory() - r.freeMemory()) / 8, intMax(wide));
    }

    // ---------------------------------------------------------------- files and directories

    public static String connectedDir(World w) {
        return w.connectedDir();
    }

    public static String workingDir(World w) {
        return w.workingDir;
    }

    public static void setWorkingDir(World w, String dir) {
        w.setWorkingDir(dir);
    }

    public static void setConnectedDir(World w, String dir) {
        w.setConnectedDir(dir);
    }

    public static boolean fileExists(World w, String fileName) {
        return Files.exists(w.resolve(fileName));
    }

    /** {@code _file_exists}: whether a file of a type exists (4 directory, 8 regular file, 2, 3, 6, 7 other). */
    public static boolean fileExistsOfType(World w, String fileName, long type) {
        Path p = w.resolve(fileName);
        return switch ((int) type) {
            case 4 -> Files.isDirectory(p);
            case 8 -> Files.isRegularFile(p);
            case 2, 3, 6, 7 -> Files.exists(p) && !Files.isDirectory(p) && !Files.isRegularFile(p)
                    && !Files.isSymbolicLink(p);
            default -> false;
        };
    }

    /** {@code _file_facts}: the number of links and the mode of a file. */
    public static long[] fileFacts(World w, String fileName) {
        Path p = w.resolve(fileName);
        try {
            BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
            try {
                Object links = Files.getAttribute(p, "unix:nlink");
                Object mode = Files.getAttribute(p, "unix:mode");
                return new long[] { ((Number) links).longValue(), ((Number) mode).longValue() };
            } catch (UnsupportedOperationException | IllegalArgumentException e) {
                // no unix attributes: one link, and the mode from the file type and access
                long mode = attrs.isDirectory() ? 0040000 : attrs.isRegularFile() ? 0100000 : 0;
                mode |= (Files.isReadable(p) ? 0444 : 0) | (Files.isWritable(p) ? 0200 : 0)
                        | (Files.isExecutable(p) ? 0111 : 0);
                return new long[] { 1, mode };
            }
        } catch (IOException e) {
            throw notPossible("No such file or directory");
        }
    }

    /** The date of the last access ({@code read}) or change of a file. */
    public static long[] fileDate(World w, String fileName, boolean read) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(w.resolve(fileName), BasicFileAttributes.class);
            java.nio.file.attribute.FileTime t = read ? attrs.lastAccessTime() : attrs.lastModifiedTime();
            return fields(LocalDateTime.ofInstant(t.toInstant(), ZoneId.systemDefault()));
        } catch (IOException e) {
            throw notPossible("No such file or directory");
        }
    }

    public static void deleteFile(World w, String fileName) {
        try {
            Files.delete(w.resolve(fileName));
        } catch (IOException e) {
            throw notPossible("No such file or directory");
        }
    }

    public static void renameFile(World w, String from, String to) {
        try {
            Files.move(w.resolve(from), w.resolve(to), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw notPossible("No such file or directory");
        }
    }

    /** {@code create_directory}; the mode is not used. */
    public static void createDirectory(World w, String fileName, long mode) {
        try {
            Files.createDirectory(w.resolve(fileName));
        } catch (IOException e) {
            throw notPossible(e instanceof java.nio.file.FileAlreadyExistsException ? "File exists"
                    : "No such file or directory");
        }
    }

    public static void deleteDirectory(World w, String fileName) {
        try {
            Files.delete(w.resolve(fileName));
        } catch (IOException e) {
            throw notPossible(e instanceof java.nio.file.DirectoryNotEmptyException ? "Directory not empty"
                    : "No such file or directory");
        }
    }

    public static void linkFile(World w, String from, String to) {
        try {
            Files.createLink(w.resolve(to), w.resolve(from));
        } catch (IOException | UnsupportedOperationException e) {
            throw notPossible(linkError(e));
        }
    }

    public static void symlinkFile(World w, String from, String to) {
        try {
            Files.createSymbolicLink(w.resolve(to), Path.of(from));
        } catch (IOException | UnsupportedOperationException e) {
            throw notPossible(linkError(e));
        }
    }

    private static String linkError(Exception e) {
        if (e instanceof java.nio.file.FileAlreadyExistsException) {
            return "File exists";
        }
        if (e instanceof java.nio.file.NoSuchFileException) {
            return "No such file or directory";
        }
        if (e instanceof UnsupportedOperationException || e instanceof java.nio.file.FileSystemException) {
            return "Operation not permitted";
        }
        return e.getMessage() == null ? "input/output error" : e.getMessage();
    }

    /**
     * Runs a command with the shell ({@code /bin/sh -c}, or {@code cmd /c} on Windows), in the
     * working directory of the program and with empty input; its output goes to the primary
     * output and error streams, after what they hold so far.
     */
    public static void unixCmd(World w, String command) {
        w.output.flush();
        w.error.flush();
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        ProcessBuilder pb = windows ? new ProcessBuilder("cmd", "/c", command)
                : new ProcessBuilder("/bin/sh", "-c", command);
        pb.directory(w.resolve(".").toFile());
        try {
            Process p = pb.start();
            p.getOutputStream().close();
            Thread err = Thread.ofVirtual().start(() -> copy(p.getErrorStream(), w.error));
            copy(p.getInputStream(), w.output);
            err.join();
            p.waitFor();
        } catch (IOException e) {
            // the command could not be run; like system(3), unix_cmd reports nothing
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Cancelled.check();
        }
        w.output.flush();
        w.error.flush();
    }

    private static void copy(java.io.InputStream from, CluStream to) {
        byte[] buf = new byte[8192];
        try (from) {
            int n;
            while ((n = from.read(buf)) > 0) {
                synchronized (to) {
                    to.puts(new String(buf, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1));
                }
            }
        } catch (IOException e) {
            // the output ends here
        }
    }
}
