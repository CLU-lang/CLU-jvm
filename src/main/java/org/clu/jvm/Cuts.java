package org.clu.jvm;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.LocalVariable;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;

import org.clu.ir.Ir;
import org.clu.ir.Unsupported;

/**
 * Which runs of statements of a class go into methods of their own, so that no method has more
 * than {@link #LIMIT} bytes of code, and the measurements that decide it.
 *
 * <p>The generator measures; it does not estimate. A class is generated as it is first; if a
 * method is too large, the class is generated again with a mark around every statement, a
 * local-variable entry whose range is the code of the statement. The plan then picks runs of
 * statements whose code moves to methods of their own, preferring code outside loops and the
 * smallest run that suffices, and the class is generated again, for at most {@link #ROUNDS}
 * rounds.
 */
final class Cuts {

    /** The most bytes of code a method may have. */
    static final int LIMIT = JvmProgram.HUGE_METHOD_LIMIT;
    /** The size the plan aims at for a method that is too large. */
    static final int BUDGET = 7000;
    /** The most rounds of planning for a class. */
    static final int ROUNDS = 12;
    /** A guess at the code a cut adds: the holders, the invocation and the status. */
    static final int OVERHEAD = 100;
    /** The prefix of the names of the local-variable entries that mark statements. */
    static final String MARK = "$cut";

    /**
     * A statement as the generator marked it.
     *
     * @param parent the block it is in, or the statement itself if it is not in a block
     * @param index  its index in the block
     * @param depth  the number of loops around it
     * @param root   if it is one of the statements of the run of a method of its own, the number
     *               of statements of that run; else 0
     * @param count  the number of statements: 1, or more for the invocation of a run that went to
     *               a method of its own
     */
    record Mark(Ir.Stmt stmt, Object parent, int index, int depth, int root, int count) {
    }

    /** The runs to cut: the first statement and the numbers of statements of the runs it starts. */
    private final Map<Ir.Stmt, TreeSet<Integer>> runs = new IdentityHashMap<>();
    private boolean measuring;
    private boolean precut;
    /** The guessed bytes of code of an IR node. */
    static final int BYTES_PER_NODE = 4;
    /** A block whose statements seem to have more code than this is cut when measuring is impossible. */
    static final int PRECUT_BLOCK = 16000;
    /** The runs such a block is cut into seem to have at most this much code. */
    static final int PRECUT_RUN = 6000;
    private final List<Mark> marks = new ArrayList<>();

    /**
     * Generates a class whose methods all fit.
     *
     * @param generate generates the class with the given cuts
     * @param every    whether to move every statement to a method of its own, to test cutting
     */
    static byte[] fit(ClassFile classFile, String className, Function<Cuts, byte[]> generate, boolean every) {
        Cuts cuts = new Cuts();
        if (every) {
            for (Measured m : cuts.measure(classFile, generate)) {
                for (Measured.At at : m.marks()) {
                    cuts.add(at.mark().stmt(), at.mark().count());
                }
            }
        }
        for (int round = 0;; round++) {
            byte[] bytes = cuts.build(className, generate);
            String large = tooLarge(classFile, bytes);
            if (large == null) {
                return bytes;
            }
            if (round == ROUNDS) {
                throw new Unsupported("method " + className + "." + large + " is still too large after " + ROUNDS
                        + " rounds of cutting");
            }
            String stuck = cuts.plan(cuts.measure(classFile, generate));
            if (stuck != null) {
                throw new Unsupported("method " + className + "." + stuck + " has more than " + LIMIT
                        + " bytes of code, and none of its statements can go to a method of its own");
            }
        }
    }

    /**
     * Generates the class. A method with more than 64 KiB of code cannot even be built; then the
     * class is generated again with large blocks cut by a guess at the size of their statements,
     * which the later rounds correct by measuring.
     */
    private byte[] build(String className, Function<Cuts, byte[]> generate) {
        try {
            return generate.apply(this);
        } catch (IllegalArgumentException e) {
            if (!String.valueOf(e.getMessage()).startsWith("Code length")) {
                throw e;
            }
        }
        precut = true;
        try {
            return generate.apply(this);
        } catch (IllegalArgumentException e) {
            if (!String.valueOf(e.getMessage()).startsWith("Code length")) {
                throw e;
            }
            throw new Unsupported("a method of " + className + " has more than 64 KiB of code even after cutting: "
                    + e.getMessage());
        } finally {
            precut = false;
        }
    }

    /** Whether to cut large blocks by a guess at the size of their statements. */
    boolean precut() {
        return precut;
    }

    /**
     * A guess at the number of bytes of code of an IR node and the nodes in it, from the number
     * of nodes: generous, so that what it cuts surely fits.
     */
    static int estimate(Object node) {
        if (node instanceof List<?> list) {
            int n = 0;
            for (Object o : list) {
                n += estimate(o);
            }
            return n;
        }
        if (!(node instanceof Record r) || r.getClass().getEnclosingClass() != Ir.class) {
            return 0;
        }
        int n = BYTES_PER_NODE;
        for (RecordComponent c : r.getClass().getRecordComponents()) {
            try {
                Object v = c.getAccessor().invoke(r);
                if (v instanceof Record || v instanceof List<?>) {
                    n += estimate(v);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return n;
    }

    /**
     * Cuts a block whose statements together seem too large into runs that seem to fit, when
     * measuring is impossible; a statement that seems too large alone stays, and the blocks in it
     * are cut when they are generated.
     *
     * @param root whether the block is the run of the part being generated
     */
    void precut(List<Ir.Stmt> list, boolean root) {
        int[] sizes = new int[list.size()];
        long total = 0;
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = estimate(list.get(i));
            total += sizes[i];
        }
        if (total <= PRECUT_BLOCK) {
            return;
        }
        for (int i = 0; i < sizes.length;) {
            int j = i;
            int sum = 0;
            while (j < sizes.length && sum + sizes[j] <= PRECUT_RUN) {
                sum += sizes[j++];
            }
            if (j == i) {
                i++;
                continue;
            }
            if (!(root && i == 0 && j == sizes.length)) {
                add(list.get(i), j - i);
            }
            i = j;
        }
    }

    /** The name and size of the first method with too much code, or {@code null}. */
    private static String tooLarge(ClassFile classFile, byte[] bytes) {
        for (MethodModel m : classFile.parse(bytes).methods()) {
            if (m.code().orElse(null) instanceof CodeAttribute code && code.codeLength() > LIMIT) {
                return m.methodName().stringValue() + " (" + code.codeLength() + " bytes)";
            }
        }
        return null;
    }

    /** The first statement of a run and the number of statements in it. */
    void add(Ir.Stmt first, int length) {
        runs.computeIfAbsent(first, k -> new TreeSet<>()).add(length);
    }

    /**
     * The number of statements of the longest run to cut that starts with {@code first}, has at
     * most {@code remaining} statements and does not have {@code excluded} statements; 0 if there
     * is none.
     */
    int length(Ir.Stmt first, int remaining, int excluded) {
        TreeSet<Integer> lengths = runs.get(first);
        if (lengths == null) {
            return 0;
        }
        for (Integer n : lengths.headSet(remaining, true).descendingSet()) {
            if (n != excluded) {
                return n;
            }
        }
        return 0;
    }

    /** Whether the generator marks the statements. */
    boolean measuring() {
        return measuring;
    }

    /** Records a mark and returns the name of its local-variable entry. */
    String mark(Ir.Stmt stmt, Object parent, int index, int depth, int root, int count) {
        marks.add(new Mark(stmt, parent, index, depth, root, count));
        return MARK + (marks.size() - 1);
    }

    /** A method of a class generated with marks: its size and its marked statements. */
    record Measured(String method, int size, List<At> marks) {

        /** A marked statement and the code it has: from {@code start} up to {@code end}. */
        record At(Mark mark, int start, int end) {
        }
    }

    /** Generates the class with marks and reads the sizes of its methods and statements. */
    private List<Measured> measure(ClassFile classFile, Function<Cuts, byte[]> generate) {
        marks.clear();
        measuring = true;
        byte[] bytes;
        try {
            bytes = generate.apply(this);
        } finally {
            measuring = false;
        }
        ClassModel model = classFile.parse(bytes);
        List<Measured> list = new ArrayList<>();
        for (MethodModel m : model.methods()) {
            if (!(m.code().orElse(null) instanceof CodeAttribute code)) {
                continue;
            }
            List<Measured.At> at = new ArrayList<>();
            for (CodeElement e : code) {
                if (e instanceof LocalVariable v && v.name().stringValue().startsWith(MARK)) {
                    Mark mark = marks.get(Integer.parseInt(v.name().stringValue().substring(MARK.length())));
                    at.add(new Measured.At(mark, code.labelToBci(v.startScope()), code.labelToBci(v.endScope())));
                }
            }
            list.add(new Measured(m.methodName().stringValue(), code.codeLength(), at));
        }
        marks.clear();
        return list;
    }

    /** A run of statements that could go to a method of its own. */
    private record Candidate(List<Measured.At> run, int depth, int start, int end, int statements) {

        int size() {
            return end - start;
        }

        int gain() {
            return size() - OVERHEAD;
        }
    }

    /**
     * Adds the cuts that bring every method down to the budget.
     *
     * @return the name of a method that is too large and has nothing to cut, or {@code null}
     */
    private String plan(List<Measured> methods) {
        for (Measured m : methods) {
            if (m.size() <= LIMIT) {
                continue;
            }
            List<List<Measured.At>> segments = segments(m.marks());
            List<int[]> taken = new ArrayList<>();
            int excess = m.size() - BUDGET;
            boolean any = false;
            while (excess > 0) {
                Candidate best = null;
                for (List<Measured.At> segment : segments) {
                    for (int i = 0; i < segment.size(); i++) {
                        int statements = 0;
                        for (int j = i; j < segment.size(); j++) {
                            Measured.At first = segment.get(i);
                            Measured.At last = segment.get(j);
                            statements += last.mark().count();
                            Candidate c = new Candidate(segment.subList(i, j + 1), first.mark().depth(), first.start(),
                                    last.end(), statements);
                            if (c.size() > BUDGET) {
                                break;
                            }
                            // the whole run of a method of its own cannot go to another one
                            boolean whole = first.mark().root() == statements;
                            if (whole || c.gain() <= 0 || overlaps(taken, c)) {
                                continue;
                            }
                            if (best == null || better(c, best, excess)) {
                                best = c;
                            }
                        }
                    }
                }
                if (best == null) {
                    break;
                }
                add(best.run().get(0).mark().stmt(), best.statements());
                taken.add(new int[] { best.start(), best.end() });
                excess -= best.gain();
                any = true;
            }
            if (!any) {
                return m.method() + " (" + m.size() + " bytes)";
            }
        }
        return null;
    }

    /**
     * Whether {@code a} is a better cut than {@code b}: code in fewer loops first, then the
     * smallest that removes the excess, else the one that removes the most.
     */
    private static boolean better(Candidate a, Candidate b, int excess) {
        if (a.depth() != b.depth()) {
            return a.depth() < b.depth();
        }
        boolean aSuffices = a.gain() >= excess;
        boolean bSuffices = b.gain() >= excess;
        if (aSuffices != bSuffices) {
            return aSuffices;
        }
        return aSuffices ? a.size() < b.size() : a.gain() > b.gain();
    }

    private static boolean overlaps(List<int[]> taken, Candidate c) {
        for (int[] t : taken) {
            if (c.start() < t[1] && t[0] < c.end()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The marked statements of a method in runs of neighbours: statements of the same block with
     * consecutive indexes, in order.
     */
    private static List<List<Measured.At>> segments(List<Measured.At> marks) {
        Map<Object, List<Measured.At>> byParent = new IdentityHashMap<>();
        for (Measured.At at : marks) {
            byParent.computeIfAbsent(at.mark().parent(), k -> new ArrayList<>()).add(at);
        }
        List<List<Measured.At>> segments = new ArrayList<>();
        for (List<Measured.At> group : byParent.values()) {
            group.sort(Comparator.comparingInt((Measured.At a) -> a.mark().index()).thenComparingInt(Measured.At::start));
            List<Measured.At> segment = new ArrayList<>();
            for (Measured.At at : group) {
                if (!segment.isEmpty()) {
                    Measured.At prev = segment.get(segment.size() - 1);
                    if (at.mark().index() != prev.mark().index() + prev.mark().count() || at.start() != prev.end()) {
                        segments.add(segment);
                        segment = new ArrayList<>();
                    }
                }
                segment.add(at);
            }
            if (!segment.isEmpty()) {
                segments.add(segment);
            }
        }
        return segments;
    }
}
