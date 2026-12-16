package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.clu.LanguageOptions;
import org.junit.jupiter.api.Test;

/**
 * The library is checked once, with a 32-bit {@code int}, also for programs with a 64-bit
 * {@code int} (see {@link Library#checkedWith}). This holds only while the library means the same
 * at both widths: it must check without problems at 64 bits, and every equate must denote the same.
 */
class LibraryWidthTest {

    @Test
    void theLibraryMeansTheSameAtBothWidths() {
        // the constructor throws if the library has problems at this width
        Library wide = Library.checkedWith(new LanguageOptions(64));
        Map<String, String> narrow = equates(Library.get());
        assertFalse(narrow.isEmpty());
        assertEquals(narrow, equates(wide));
    }

    /** The denotation of every equate of the library, by unit, line and name. */
    private static Map<String, String> equates(Library library) {
        List<Analysis> all = new ArrayList<>(library.specifications());
        all.addAll(library.sources());
        Map<String, String> out = new TreeMap<>();
        for (Analysis a : all) {
            for (Symbol s : a.names().values()) {
                if (s instanceof Symbol.Constant k && k.declaration() != null) {
                    String where = a.parse().source().name() + ":" + k.declaration().span() + ":" + k.name();
                    out.put(where, String.valueOf(k.denotation));
                }
            }
        }
        return out;
    }
}
