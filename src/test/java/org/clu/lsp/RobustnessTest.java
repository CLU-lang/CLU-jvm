package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * The language server on broken text, as an editor has it most of the time: sources cut off at
 * many points, with lines deleted, and with characters deleted or inserted. Every analysis must
 * end without an exception, in reasonable time, with ranges inside the text.
 */
class RobustnessTest {

    /** Sources in the sample. */
    private static final int SOURCES = 40;
    /** Cuts per source. */
    private static final int CUTS = 12;
    /** Random edits per source. */
    private static final int EDITS = 12;
    private static final long MAX_MILLIS = 1000;
    private static final String NOISE = "end(\")'%:=;,[]$.if then do x 1\n";

    /** The variants of a source that the test analyzes. */
    static List<String> variants(String text, Random random) {
        List<String> variants = new ArrayList<>();
        for (int i = 1; i <= CUTS; i++) {
            variants.add(text.substring(0, (int) ((long) text.length() * i / (CUTS + 1))));
        }
        String[] lines = text.split("\n", -1);
        StringBuilder every10 = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i % 10 != 5) {
                every10.append(lines[i]).append('\n');
            }
        }
        variants.add(every10.toString());
        for (int i = 0; i < EDITS; i++) {
            StringBuilder b = new StringBuilder(text);
            int edits = 1 + random.nextInt(3);
            for (int k = 0; k < edits && !b.isEmpty(); k++) {
                int at = random.nextInt(b.length());
                if (random.nextBoolean()) {
                    b.deleteCharAt(at);
                } else {
                    b.insert(at, NOISE.charAt(random.nextInt(NOISE.length())));
                }
            }
            variants.add(b.toString());
        }
        return variants;
    }

    /** The sample: every n-th golden source. */
    static List<LspTesting.Source> sample() {
        List<LspTesting.Source> all = LspTesting.goldenSources();
        List<LspTesting.Source> sample = new ArrayList<>();
        int step = Math.max(1, all.size() / SOURCES);
        for (int i = 0; i < all.size() && sample.size() < SOURCES; i += step) {
            sample.add(all.get(i));
        }
        return sample;
    }

    @Test
    void brokenTextNeverBreaksTheServer() {
        Random random = new Random(20261215);
        List<LspTesting.Source> sample = sample();
        assertEquals(SOURCES, sample.size());
        long analyses = 0;
        long slowest = 0;
        String slowestName = "";
        long syntaxErrors = 0;
        long otherErrors = 0;
        long shownErrors = 0;
        long textsWithSyntaxErrors = 0;
        for (LspTesting.Source s : sample) {
            String original = LspTesting.read(s.file());
            for (String text : variants(original, random)) {
                Workspace w = LspTesting.open(s, text);
                String uri = Uris.uri(s.file());
                long start = System.nanoTime();
                Workspace.Result r = w.result(uri);
                Map<String, List<Map<String, Object>>> problems = Problems.of(w, r);
                long millis = (System.nanoTime() - start) / 1_000_000;
                analyses++;
                if (millis > slowest) {
                    slowest = millis;
                    slowestName = s.name();
                }
                assertTrue(millis < MAX_MILLIS, s.name() + " took " + millis + " ms");
                LineMap lines = w.documents().get(uri).lines();
                for (Map<String, Object> d : problems.get(uri)) {
                    checkRange(d, lines, s.name());
                }
                FeaturesProbe.probe(w, uri, text, s.name());
                int syntax = (int) r.main().parse().diagnostics().stream()
                        .filter(d -> d.severity() == org.clu.diag.Severity.ERROR).count();
                if (syntax > 0) {
                    textsWithSyntaxErrors++;
                    syntaxErrors += syntax;
                    otherErrors += r.main().diagnostics().stream()
                            .filter(d -> d.severity() == org.clu.diag.Severity.ERROR && d.source() == null).count();
                    shownErrors += problems.get(uri).stream().filter(d -> LspTesting.severity(d) == 1).count() - syntax;
                }
            }
        }
        System.out.printf("robustness: %d analyses, slowest %d ms (%s); %d texts with syntax errors: "
                + "%d syntax errors, %d other errors, %d of them shown%n", analyses, slowest, slowestName,
                textsWithSyntaxErrors, syntaxErrors, otherErrors, shownErrors);
    }

    @SuppressWarnings("unchecked")
    static void checkRange(Map<String, Object> d, LineMap lines, String name) {
        Map<String, Object> range = (Map<String, Object>) d.get("range");
        Map<String, Object> start = (Map<String, Object>) range.get("start");
        Map<String, Object> end = (Map<String, Object>) range.get("end");
        int s = lines.offset(start);
        int e = lines.offset(end);
        assertTrue(s <= e, name + ": " + d);
        assertTrue(((Number) start.get("line")).intValue() < lines.lineCount(), name + ": " + d);
        assertTrue(((Number) end.get("line")).intValue() < lines.lineCount(), name + ": " + d);
    }
}
