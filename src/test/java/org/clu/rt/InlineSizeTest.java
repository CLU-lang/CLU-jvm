package org.clu.rt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The runtime methods on the hot path of the generated code stay small enough for the JIT to
 * inline them at any call site.
 *
 * <p>HotSpot inlines a method of at most {@code MaxInlineSize} (35) bytes of bytecode wherever it
 * is called; a larger one only at a call site the profile shows as hot. The profile of a call
 * inside a small runtime method is shared by all its callers and often thin, so a helper one
 * byte over the limit stays a real call even in a program's innermost loop (array access in
 * {@code Peaceful_chess_queen_armies} took twice as long that way). Each method named here, and
 * every runtime method it calls, must fit, except calls on a slow path: a call whose result is
 * thrown, or a method whose name ends in {@code Slow}.
 */
class InlineSizeTest {

    /** HotSpot's default {@code -XX:MaxInlineSize}. */
    private static final int MAX_INLINE_SIZE = 35;

    private static final String RT = "org/clu/rt/";

    /** Class, method name; all overloads of a name are checked. */
    private static final String[][] HOT = {
            {"CluArray", "low"}, {"CluArray", "size"}, {"CluArray", "atL"}, {"CluArray", "atO"},
            {"CluArray", "fetchL"}, {"CluArray", "fetchO"}, {"CluArray", "storeL"}, {"CluArray", "storeO"},
            {"CluArray", "fetchL32"}, {"CluArray", "fetchO32"}, {"CluArray", "storeL32"},
            {"CluArray", "storeO32"}, {"CluArray", "addhL"}, {"CluArray", "addhO"},
            {"ArrayOps", "elementL"}, {"ArrayOps", "elementO"}, {"ArrayOps", "elementL32"},
            {"ArrayOps", "elementO32"}, {"ArrayOps", "high"}, {"ArrayOps", "isEmpty"},
            {"CluSeq", "size"}, {"CluSeq", "atL"}, {"CluSeq", "atO"}, {"CluSeq", "fetchL"},
            {"CluSeq", "fetchO"},
            {"Strings", "fetch"},
            {"Ints", "div32"}, {"Ints", "mod32"}, {"Ints", "div64"}, {"Ints", "mod64"},
            {"Bits", "checkField"}, {"Bits", "checkBit"},
    };

    private final Map<String, ClassModel> classes = new HashMap<>();

    @Test
    void hotMethodsFitTheInliningLimit() {
        List<String> tooLarge = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        ArrayDeque<String[]> work = new ArrayDeque<>();
        for (String[] h : HOT) {
            List<MethodModel> found = methods(RT + h[0], h[1]);
            assertTrue(!found.isEmpty(), "no method " + h[0] + "." + h[1]);
            work.add(new String[] {RT + h[0], h[1], "listed"});
        }
        while (!work.isEmpty()) {
            String[] w = work.poll();
            for (MethodModel m : methods(w[0], w[1])) {
                String id = w[0] + "." + w[1] + m.methodType().stringValue();
                if (!seen.add(id)) {
                    continue;
                }
                CodeAttribute code = (CodeAttribute) m.code().orElseThrow();
                if (code.codeLength() > MAX_INLINE_SIZE) {
                    tooLarge.add(id + ": " + code.codeLength() + " bytes (" + w[2] + ")");
                }
                List<CodeElement> elements = code.elementList();
                for (int i = 0; i < elements.size(); i++) {
                    if (!(elements.get(i) instanceof InvokeInstruction call)) {
                        continue;
                    }
                    String owner = call.owner().asInternalName();
                    String name = call.name().stringValue();
                    if (!owner.startsWith(RT) || name.endsWith("Slow") || thrown(elements, i)) {
                        continue;
                    }
                    work.add(new String[] {owner, name, "called by " + w[1]});
                }
            }
        }
        assertTrue(tooLarge.isEmpty(), "over " + MAX_INLINE_SIZE + " bytes of bytecode:\n  "
                + String.join("\n  ", tooLarge));
    }

    /** Whether the result of the call at {@code i} is thrown right away. */
    private static boolean thrown(List<CodeElement> elements, int i) {
        for (int j = i + 1; j < elements.size(); j++) {
            if (elements.get(j) instanceof java.lang.classfile.Instruction ins) {
                return ins.opcode() == Opcode.ATHROW;
            }
        }
        return false;
    }

    private List<MethodModel> methods(String internalName, String name) {
        ClassModel cm = classes.computeIfAbsent(internalName, InlineSizeTest::load);
        return cm.methods().stream().filter(m -> m.methodName().equalsString(name)).toList();
    }

    private static ClassModel load(String internalName) {
        try (InputStream in = InlineSizeTest.class.getClassLoader()
                .getResourceAsStream(internalName + ".class")) {
            if (in == null) {
                throw new IllegalStateException("no class " + internalName);
            }
            return ClassFile.of().parse(in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
