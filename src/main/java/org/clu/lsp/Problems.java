package org.clu.lsp;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.sema.Analysis;
import org.clu.source.SourceText;

/**
 * The diagnostics of an analysis as the protocol publishes them: per document, with ranges in
 * protocol positions.
 */
final class Problems {

    private static final int ERROR = 1;
    private static final int WARNING = 2;

    private Problems() {
    }

    /**
     * The diagnostics of the document of an analysis and of the files it includes, by URI. The
     * document is always among the keys, also when it has no diagnostics.
     */
    static Map<String, List<Map<String, Object>>> of(Workspace w, Workspace.Result r) {
        Map<String, List<Map<String, Object>>> byUri = new LinkedHashMap<>();
        byUri.put(r.uri(), new ArrayList<>());
        Analysis main = r.main();
        SourceText text = main.parse().source();
        LineMap lines = w.lines(r, text);
        for (String problem : r.problems()) {
            byUri.get(r.uri()).add(diagnostic(lines.range(0, 0), ERROR, problem));
        }
        // A semantic problem on a line with a syntax error is nearly always caused by the broken
        // text (the pieces of a broken keyword become undefined names), so it is left out.
        Set<Integer> brokenLines = new HashSet<>();
        for (Diagnostic d : main.parse().diagnostics()) {
            if (d.severity() == Severity.ERROR) {
                brokenLines.add(lines.line(d.span().start()));
            }
        }
        List<Diagnostic> all = new ArrayList<>(main.parse().diagnostics());
        for (Diagnostic d : main.diagnostics()) {
            if (d.source() != null || !brokenLines.contains(lines.line(d.span().start()))) {
                all.add(d);
            }
        }
        for (Diagnostic d : all) {
            SourceText source = d.source() != null ? d.source() : text;
            LineMap m = w.lines(r, source);
            byUri.computeIfAbsent(w.uriOf(r, source), u -> new ArrayList<>()).add(diagnostic(
                    m.range(d.span().start(), d.span().end()),
                    d.severity() == Severity.ERROR ? ERROR : WARNING, d.message()));
        }
        // A library unit with errors causes confusing errors in its clients: name it at the top.
        for (int i = 1; i < r.program().units().size(); i++) {
            Analysis unit = r.program().units().get(i);
            long errors = unit.parse().diagnostics().stream().filter(d -> d.severity() == Severity.ERROR).count()
                    + unit.diagnostics().stream().filter(d -> d.severity() == Severity.ERROR).count();
            if (errors > 0) {
                String name = fileName(unit.parse().source());
                byUri.get(r.uri()).add(diagnostic(lines.range(0, 0), ERROR,
                        "the library unit " + name + " has " + errors + (errors == 1 ? " error" : " errors")));
            }
        }
        return byUri;
    }

    private static String fileName(SourceText text) {
        try {
            Path p = Path.of(text.name()).getFileName();
            return p != null ? p.toString() : text.name();
        } catch (RuntimeException e) {
            return text.name();
        }
    }

    private static Map<String, Object> diagnostic(Map<String, Object> range, int severity, String message) {
        return Json.object("range", range, "severity", severity, "source", "clu", "message", message);
    }
}
