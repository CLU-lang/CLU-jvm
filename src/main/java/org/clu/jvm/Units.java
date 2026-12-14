package org.clu.jvm;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.clu.LanguageOptions;
import org.clu.ast.Definition;
import org.clu.diag.Diagnostic;
import org.clu.ir.Ir;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.sema.Analysis;
import org.clu.sema.InterfaceWriter;
import org.clu.sema.Library;
import org.clu.sema.Program;
import org.clu.sema.Sema;
import org.clu.sema.Symbol;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;

/**
 * Separate compilation: writes units as compiled units ({@link #compile}) and assembles a program
 * from units given as source and compiled units ({@link #link}).
 *
 * <p>A program is checked against the interfaces of its compiled units only. The sources of the
 * compiled units are analyzed only if a class must be generated from them: a class the compiled
 * set does not have, such as an instance of a parameterized module for the types of another unit.
 *
 * <p>Linking checks that the units fit together: the same width of {@code int}, the same
 * conventions of the generated code and the same library ({@link #abi()}), and for each compiled
 * unit, the same interfaces of the other units it was compiled with.
 */
public final class Units {

    /**
     * The version of the conventions of the generated code: how routines are invoked, how
     * exceptions and own variables are passed and so on. It changes whenever generated classes
     * of an older version would no longer work with the generator or the runtime.
     */
    static final String CODE_VERSION = "1";

    private static String abi;

    private Units() {
    }

    /**
     * The conventions of the generated code and the library: the version of the generated code
     * and a hash of the text of the library. Compiled units work together only if their
     * conventions are the same.
     */
    public static synchronized String abi() {
        if (abi == null) {
            abi = "code" + CODE_VERSION + "-lib" + Library.sourceHash();
        }
        return abi;
    }

    /** The name of a unit: the name of its source file without the suffix. */
    public static String unitName(SourceText source) {
        String file = fileName(source);
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }

    /** The name of the file of a source text, without its directory. */
    private static String fileName(SourceText source) {
        String name = source.name();
        return name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
    }

    /** Whether a parsed unit defines a procedure {@code start_up}. */
    public static boolean definesStartUp(ParseResult parse) {
        for (Definition d : parse.unit().definitions()) {
            if (d instanceof Definition.Routine r && r.name().text().equals("start_up")) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- linking

    /**
     * A program assembled from units.
     *
     * @param front     the units given as source and the interfaces of the compiled units,
     *                  analyzed together
     * @param full      the analysis of the sources of all units, made when first invoked
     * @param classPath the compiled units
     * @param problems  why the units do not fit together; empty if they do
     * @param missing   the modules that have an interface but neither an implementation nor a
     *                  compiled unit, in alphabetical order
     * @param compiled  the compiled units, whose interfaces follow the units given as source
     *                  in {@code front}
     */
    public record Linked(Program front, Supplier<Program> full, ClassPath classPath, List<String> problems,
            List<String> missing, List<CompiledUnit> compiled) {
    }

    /**
     * Assembles a program from units given as source and compiled units.
     *
     * @param sources  the units given as source, with their roles; the program is among them
     *                 unless it is compiled
     * @param sets     the sets of compiled units
     * @param resolver how the units given as source find their include files
     */
    public static Linked link(List<Sema.Unit> sources, List<CompiledSet> sets, LanguageOptions options,
            SourceResolver resolver) {
        return link(sources, sets, options, resolver, Library.get());
    }

    /**
     * Assembles a program from units given as source and compiled units, like
     * {@link #link(List, List, LanguageOptions, SourceResolver)}, with the front analyzed with a
     * given form of the library. With the front of the library ({@link Library#front()}), the
     * library modules written in CLU are interfaces, as the compiled units are; their classes are
     * those the build compiled ({@link BundledLibrary}).
     */
    public static Linked link(List<Sema.Unit> sources, List<CompiledSet> sets, LanguageOptions options,
            SourceResolver resolver, Library library) {
        List<String> problems = new ArrayList<>();
        List<CompiledUnit> compiled = compiledUnits(sources, sets, options, problems);
        List<Sema.Unit> units = new ArrayList<>(sources);
        for (CompiledUnit cu : compiled) {
            units.add(new Sema.Unit(Parser.parse(cu.interfaceText(), options), Sema.Role.INTERFACE));
        }
        Program front = Sema.analyze(units, options, resolver, library);
        if (problems.isEmpty() && !front.hasErrors()) {
            checkDepends(front, sources, compiled, problems);
        }
        Set<String> provided = new HashSet<>();
        for (Analysis a : front.units().subList(sources.size(), units.size())) {
            a.routines().stream().filter(r -> r.owner() == null).forEach(r -> provided.add(r.name()));
            a.clusters().forEach(c -> provided.add(c.name()));
        }
        List<String> missing = front.missingImplementations().stream().filter(m -> !provided.contains(m)).toList();
        Supplier<Program> full = compiled.isEmpty() && library.hasBodies() ? () -> front
                : () -> fullProgram(sources, compiled, options, resolver);
        return new Linked(front, full, new ClassPath(sets), problems, missing, compiled);
    }

    /** The compiled units of the sets, checked against each other and against the units given as source. */
    private static List<CompiledUnit> compiledUnits(List<Sema.Unit> sources, List<CompiledSet> sets,
            LanguageOptions options, List<String> problems) {
        Map<String, String> where = new LinkedHashMap<>();
        boolean program = false;
        for (Sema.Unit u : sources) {
            where.put(unitName(u.parse().source()), u.parse().source().name());
            program |= u.role() == Sema.Role.PROGRAM;
        }
        List<CompiledUnit> list = new ArrayList<>();
        for (CompiledSet set : sets) {
            for (CompiledUnit cu : set.units()) {
                String other = where.putIfAbsent(cu.name(), set.location().toString());
                if (other != null) {
                    problems.add("two units named " + cu.name() + ": in " + set.location() + " and in " + other);
                    continue;
                }
                if (!cu.format().equals(CompiledUnit.FORMAT) || !cu.abi().equals(abi())) {
                    problems.add("the unit " + cu.name() + " in " + set.location()
                            + " was compiled by another version of this implementation; compile it again");
                    continue;
                }
                if (cu.intBits() != options.intBits()) {
                    problems.add("the unit " + cu.name() + " in " + set.location() + " was compiled for a "
                            + cu.intBits() + "-bit int, but the program uses a " + options.intBits() + "-bit int");
                    continue;
                }
                if (cu.isProgram()) {
                    if (program) {
                        problems.add("more than one program: the unit " + cu.name() + " in " + set.location()
                                + " defines start_up too");
                        continue;
                    }
                    program = true;
                }
                list.add(cu);
            }
        }
        return list;
    }

    /** Checks that each compiled unit sees the interfaces of the other units it was compiled with. */
    private static void checkDepends(Program front, List<Sema.Unit> sources, List<CompiledUnit> compiled,
            List<String> problems) {
        Map<String, String> hashes = new TreeMap<>();
        Map<String, String> where = new TreeMap<>();
        for (int i = 0; i < sources.size(); i++) {
            Analysis a = front.units().get(i);
            String name = unitName(a.parse().source());
            if (sources.get(i).role() != Sema.Role.INTERFACE) {
                hashes.put(name, InterfaceWriter.hash(a, true));
            }
            where.put(name, a.parse().source().name());
        }
        for (CompiledUnit cu : compiled) {
            hashes.put(cu.name(), cu.interfaceHash());
            where.put(cu.name(), cu.set().location().toString());
        }
        for (CompiledUnit cu : compiled) {
            for (Map.Entry<String, String> dep : cu.depends().entrySet()) {
                String actual = hashes.get(dep.getKey());
                if (actual == null) {
                    problems.add("the unit " + cu.name() + " in " + cu.set().location() + " was compiled with the unit "
                            + dep.getKey() + ", which the program does not have");
                } else if (!actual.equals(dep.getValue())) {
                    problems.add("the unit " + cu.name() + " in " + cu.set().location()
                            + " was compiled with another interface of the unit " + dep.getKey() + " ("
                            + where.get(dep.getKey()) + "); compile " + cu.name() + " again");
                }
            }
        }
    }

    /** The analysis of the sources of all units. */
    private static Program fullProgram(List<Sema.Unit> sources, List<CompiledUnit> compiled, LanguageOptions options,
            SourceResolver resolver) {
        Map<SourceText, CompiledUnit> stored = new IdentityHashMap<>();
        List<Sema.Unit> units = new ArrayList<>(sources);
        for (CompiledUnit cu : compiled) {
            SourceText text = cu.source();
            stored.put(text, cu);
            units.add(new Sema.Unit(Parser.parse(text, options), cu.isProgram() ? Sema.Role.PROGRAM : Sema.Role.LIBRARY));
        }
        SourceResolver both = (from, name) -> {
            CompiledUnit cu = stored.get(from);
            if (cu == null) {
                return resolver.resolve(from, name);
            }
            SourceText t = cu.include(name);
            if (t == null) {
                throw new NoSuchFileException(name);
            }
            return t;
        };
        Program program = Sema.analyze(units, options, both);
        if (program.hasErrors()) {
            StringBuilder b = new StringBuilder("the sources of the compiled units have errors:");
            for (Analysis a : program.units()) {
                for (Diagnostic d : a.parse().diagnostics()) {
                    b.append('\n').append(d.format(a.parse().source()));
                }
                for (Diagnostic d : a.diagnostics()) {
                    b.append('\n').append(d.format(a.parse().source()));
                }
            }
            throw new IllegalStateException(b.toString());
        }
        return program;
    }

    // ---------------------------------------------------------------- compiling

    /**
     * The result of compiling units.
     *
     * @param program  the analysis of the units, whose diagnostics the caller reports
     * @param problems other reasons why the units were not compiled; empty if they were
     */
    public record Compiled(Program program, List<String> problems) {
    }

    /**
     * Compiles units and writes them as a set of compiled units.
     *
     * @param sources   the units to compile; one of them may be the program
     * @param libraries further units given as source that the units use, which are not written
     * @param sets      sets of compiled units that the units use
     * @param out       a directory or a {@code .jar} file to write
     */
    public static Compiled compile(List<ParseResult> sources, List<Sema.Unit> libraries, List<CompiledSet> sets,
            LanguageOptions options, SourceResolver resolver, Path out) {
        List<Sema.Unit> units = new ArrayList<>();
        for (ParseResult p : sources) {
            units.add(new Sema.Unit(p, definesStartUp(p) ? Sema.Role.PROGRAM : Sema.Role.LIBRARY));
        }
        units.addAll(libraries);
        List<String> problems = new ArrayList<>();
        if (units.stream().filter(u -> u.role() == Sema.Role.PROGRAM).count() > 1) {
            problems.add("more than one unit defines start_up");
            return new Compiled(null, problems);
        }
        Set<String> names = new HashSet<>();
        for (ParseResult p : sources) {
            if (!names.add(unitName(p.source()))) {
                problems.add("two units named " + unitName(p.source()));
            }
        }
        // Remember the include files of the units, by the names of their directives.
        Map<SourceText, Map<String, SourceText>> included = new IdentityHashMap<>();
        SourceResolver recording = (from, name) -> {
            SourceText t = resolver.resolve(from, name);
            included.computeIfAbsent(from, k -> new LinkedHashMap<>()).put(name, t);
            return t;
        };
        Linked linked = link(units, sets, options, recording);
        Program program = linked.front();
        problems.addAll(linked.problems());
        if (!problems.isEmpty() || program.hasErrors()) {
            return new Compiled(program, problems);
        }
        List<Analysis> compiled = program.units().subList(0, sources.size());
        Set<SourceText> compiledTexts = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        compiled.forEach(a -> compiledTexts.add(a.parse().source()));

        JvmProgram jvm = new JvmProgram(program, null, linked.classPath(), null,
                JvmProgram.Options.of(options).withVerify(true).withDecode(false));
        Realm front = jvm.front();
        // Iterators have no class of their own: each loop over one has a copy of it.
        for (Analysis a : compiled) {
            for (Symbol.Routine r : a.routines()) {
                if (!r.isIter() && r.params().isEmpty() && (r.owner() == null || r.owner().params().isEmpty())) {
                    front.classFor(new Ir.Instance(r, List.of(), List.of()));
                }
            }
        }
        // Generate every class the compiled units need whose code is theirs or the library's,
        // unless the library compiled by the build or another set of compiled units has it.
        Map<String, byte[]> classes = closure(jvm, spec -> isOwn(spec, front, compiledTexts));
        try {
            write(out, program, compiled, units, linked, included, jvm.keys(), classes, options);
        } catch (IOException e) {
            problems.add("cannot write " + out + ": " + e.getMessage());
        }
        return new Compiled(program, problems);
    }

    /**
     * Generates the classes that the classes registered so far need, and those that they need in
     * turn, as far as {@code own} accepts what they are made from; a class that the class path
     * has is not generated again. Classes whose keys are too long for a name, such as the
     * instances that polymorphic recursion makes without end, are left to the program when it
     * runs.
     */
    static Map<String, byte[]> closure(JvmProgram jvm, Predicate<Object> own) {
        Map<String, byte[]> classes = new TreeMap<>();
        Set<String> done = new HashSet<>();
        while (true) {
            List<String> todo = new ArrayList<>();
            for (String name : jvm.keys().keySet()) {
                if (done.add(name)) {
                    todo.add(name);
                }
            }
            if (todo.isEmpty()) {
                break;
            }
            for (String name : todo) {
                if (Names.isHashed(name) || jvm.classPath().find(name) != null) {
                    continue;
                }
                Object spec = jvm.entry(name)[1];
                if (own.test(spec)) {
                    classes.put(name, jvm.translate(name));
                }
            }
        }
        return classes;
    }

    /**
     * Whether a class belongs in the set of the compiled units: its code is theirs or the
     * library's, or it is made only of the types and kinds it names. The classes of routines of
     * other units are left to those units, so that their code is compiled with them only.
     */
    private static boolean isOwn(Object spec, Realm front, Set<SourceText> compiled) {
        return switch (spec) {
            case Ir.Instance inst -> isOwn(inst, front, compiled);
            case JvmProgram.BodySpec body -> body.owner().instance() == null
                    || isOwn(body.owner().instance(), front, compiled);
            case JvmProgram.CloneSpec clone -> isOwn(clone.iterator(), front, compiled);
            case Ir.Holder h -> h.routine() != null ? isOwn(h.routine(), front, compiled)
                    : h.cluster().isLibrary() || compiled.contains(h.cluster().unit());
            default -> true;
        };
    }

    private static boolean isOwn(Ir.Instance inst, Realm front, Set<SourceText> compiled) {
        Symbol.Routine r = inst.routine();
        if (r.owner() != null) {
            return r.owner().isLibrary() || compiled.contains(r.owner().unit());
        }
        return front.index().isLibrary(r) || compiled.contains(r.unit());
    }

    private static void write(Path out, Program program, List<Analysis> compiled, List<Sema.Unit> units,
            Linked linked, Map<SourceText, Map<String, SourceText>> included, Map<String, String> keys,
            Map<String, byte[]> classes, LanguageOptions options) throws IOException {
        // The name and the hash of the interface of each unit the compiled units were checked with.
        Map<SourceText, String[]> hashes = new IdentityHashMap<>();
        for (int i = 0; i < units.size(); i++) {
            if (units.get(i).role() != Sema.Role.INTERFACE) {
                Analysis a = program.units().get(i);
                hashes.put(a.parse().source(),
                        new String[] { unitName(a.parse().source()), InterfaceWriter.hash(a, true) });
            }
        }
        for (int j = 0; j < linked.compiled().size(); j++) {
            CompiledUnit cu = linked.compiled().get(j);
            hashes.put(program.units().get(units.size() + j).parse().source(),
                    new String[] { cu.name(), cu.interfaceHash() });
        }
        boolean jar = out.getFileName() != null && out.getFileName().toString().endsWith(".jar");
        prepare(out, jar);
        FileSystem zip = null;
        Path root = out;
        if (jar) {
            zip = FileSystems.newFileSystem(out, Map.of("create", "true"));
            root = zip.getPath("/");
        }
        try {
            StringBuilder list = new StringBuilder();
            for (Analysis a : compiled) {
                String name = unitName(a.parse().source());
                list.append(name).append('\n');
                String dir = CompiledSet.META + name + "/";
                Properties p = new Properties();
                p.setProperty("format", CompiledUnit.FORMAT);
                p.setProperty("abi", abi());
                p.setProperty("int-bits", String.valueOf(options.intBits()));
                p.setProperty("interface-hash", InterfaceWriter.hash(a, true));
                p.setProperty("program", String.valueOf(a == program.main()));
                String file = fileName(a.parse().source());
                p.setProperty("source", file);
                Map<String, SourceText> inc = included.getOrDefault(a.parse().source(), Map.of());
                p.setProperty("include.count", String.valueOf(inc.size()));
                int i = 0;
                for (Map.Entry<String, SourceText> e : inc.entrySet()) {
                    i++;
                    p.setProperty("include." + i, e.getKey());
                    put(root, dir + "include/" + i, e.getValue().text());
                }
                for (SourceText used : a.referencedUnits()) {
                    String[] dep = hashes.get(used);
                    if (dep != null) {
                        p.setProperty("depends." + dep[0], dep[1]);
                    }
                }
                StringBuilder props = new StringBuilder();
                for (String k : new java.util.TreeSet<>(p.stringPropertyNames())) {
                    props.append(k).append('=').append(escape(p.getProperty(k))).append('\n');
                }
                put(root, dir + "unit.properties", props.toString());
                put(root, dir + "interface.spc", InterfaceWriter.write(a, options, true));
                put(root, dir + "source/" + file, a.parse().source().text());
            }
            put(root, CompiledSet.UNITS, list.toString());
            StringBuilder hashed = new StringBuilder();
            for (Map.Entry<String, String> k : new TreeMap<>(keys).entrySet()) {
                if (Names.isHashed(k.getKey())) {
                    hashed.append(k.getKey()).append(' ').append(k.getValue()).append('\n');
                }
            }
            put(root, CompiledSet.HASHED, hashed.toString());
            for (Map.Entry<String, byte[]> c : classes.entrySet()) {
                Path file = root.resolve(c.getKey().replace('.', '/') + ".class");
                Files.createDirectories(file.getParent());
                Files.write(file, c.getValue());
            }
        } finally {
            if (zip != null) {
                zip.close();
            }
        }
    }

    /** Makes room for a set of compiled units: removes an old set, but nothing else. */
    private static void prepare(Path out, boolean jar) throws IOException {
        if (jar) {
            Files.deleteIfExists(out);
            if (out.toAbsolutePath().getParent() != null) {
                Files.createDirectories(out.toAbsolutePath().getParent());
            }
            return;
        }
        if (Files.exists(out)) {
            if (!Files.isDirectory(out)) {
                throw new IOException("not a directory");
            }
            boolean empty;
            try (Stream<Path> s = Files.list(out)) {
                empty = s.findAny().isEmpty();
            }
            if (!empty && !CompiledSet.isCompiledSet(out)) {
                throw new IOException("the directory is not empty and holds no compiled units");
            }
            for (String dir : List.of("META-INF/clu", "clu")) {
                Path p = out.resolve(dir);
                if (Files.exists(p)) {
                    try (Stream<Path> s = Files.walk(p)) {
                        for (Path f : s.sorted(Comparator.reverseOrder()).toList()) {
                            Files.delete(f);
                        }
                    }
                }
            }
        }
        Files.createDirectories(out);
    }

    private static void put(Path root, String path, String text) throws IOException {
        Path file = root.resolve(path);
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        try (OutputStream o = Files.newOutputStream(file)) {
            o.write(text.getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    /** A value of a properties file, with the characters that the format treats specially escaped. */
    private static String escape(String value) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\', '=', ':', '#', '!' -> b.append('\\').append(c);
                default -> {
                    if (c < 0x20 || c > 0x7e) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.toString();
    }
}
