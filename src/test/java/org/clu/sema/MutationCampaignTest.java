package org.clu.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.clu.LanguageOptions;
import org.clu.diag.Diagnostic;
import org.clu.diag.Severity;
import org.clu.parse.ParseResult;
import org.clu.parse.Parser;
import org.clu.source.SourceResolver;
import org.clu.source.SourceText;
import org.junit.jupiter.api.Test;

/**
 * Compares the verdicts of the static analysis with those of a PCLU oracle on the mutants
 * of the corpus programs ({@code scripts/make_mutants.py} and {@code scripts/run_verdicts.py}
 * in the oracle harness).
 *
 * <p>Runs only if the system property {@code clu.mutants} names the directory of the mutants.
 * Optional properties: {@code clu.mutants.oracle} (default {@code oracle32}) and
 * {@code clu.mutants.intBits} (default 32). Writes {@code target/mutants-report.tsv} and fails
 * if a program that the oracle rejects passes the analysis, or if the analysis crashes.
 */
class MutationCampaignTest {

    /** A verdict; {@code lines} are the lines of all errors (for the oracle only the first). */
    private record Verdict(boolean accepted, String line, String message, Set<String> lines) {

        Verdict(boolean accepted, String line, String message) {
            this(accepted, line, message, Set.of(line));
        }
    }

    @Test
    void verdictsAgreeWithTheOracle() throws IOException {
        String dirName = System.getProperty("clu.mutants", "");
        assumeTrue(!dirName.isBlank(), "clu.mutants is not set");
        Path dir = Path.of(dirName);
        String oracle = System.getProperty("clu.mutants.oracle", "oracle32");
        int intBits = Integer.parseInt(System.getProperty("clu.mutants.intBits", "32"));
        LanguageOptions options = new LanguageOptions(intBits);

        Map<String, String[]> manifest = new TreeMap<>();
        for (String line : tail(dir.resolve("manifest.tsv"))) {
            String[] f = line.split("\t", -1);
            manifest.put(f[0], f);
        }
        Map<String, Verdict> oracleVerdicts = new HashMap<>();
        for (String line : tail(dir.resolve("verdicts-" + oracle + ".tsv"))) {
            String[] f = line.split("\t", -1);
            oracleVerdicts.put(f[0], new Verdict(f[1].equals("accept"), f[3], f[4]));
        }

        Map<String, Integer> counts = new TreeMap<>();
        List<String> report = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        report.add("class\tid\toperator\tchanged line\tchange\toracle line\toracle message\tjava line\tjava message");
        for (Map.Entry<String, String[]> e : manifest.entrySet()) {
            String id = e.getKey();
            String[] m = e.getValue();
            Verdict pclu = oracleVerdicts.get(id);
            if (pclu == null) {
                counts.merge("no oracle verdict", 1, Integer::sum);
                continue;
            }
            String kind;
            Verdict java;
            try {
                java = analyze(dir.resolve(id + ".clu"), options);
                kind = pclu.accepted()
                        ? (java.accepted() ? "both accept" : "only java rejects")
                        : (java.accepted() ? "only oracle rejects"
                                : (java.lines().contains(pclu.line()) ? "both reject" : "both reject, other line"));
            } catch (RuntimeException | StackOverflowError ex) {
                java = new Verdict(false, "-", "crash: " + ex);
                kind = "java crashes";
            }
            counts.merge(kind, 1, Integer::sum);
            if (!kind.equals("both accept") && !kind.equals("both reject")) {
                report.add(String.join("\t", kind, id, m[3], m[4], m[5], pclu.line(), pclu.message(),
                        java.line(), java.message()));
            }
            if (kind.equals("only oracle rejects") || kind.equals("java crashes")) {
                failures.add(id);
            }
        }
        Path out = Path.of("target", "mutants-report.tsv");
        Files.createDirectories(out.getParent());
        Files.write(out, report, StandardCharsets.UTF_8);
        System.out.println("mutation campaign against " + oracle + ": " + counts + ", report in " + out);
        assertEquals(List.of(), failures, "accepted by the analysis but rejected by " + oracle + ", or crashed: "
                + counts);
    }

    private static Verdict analyze(Path file, LanguageOptions options) throws IOException {
        SourceText source = SourceText.read(file);
        ParseResult parse = Parser.parse(source, options);
        List<Diagnostic> diagnostics = parse.diagnostics();
        if (!parse.hasErrors()) {
            diagnostics = Sema.analyze(parse, options, SourceResolver.FILES).diagnostics();
        }
        TreeMap<Integer, String> errors = new TreeMap<>();
        for (Diagnostic d : diagnostics) {
            if (d.severity() == Severity.ERROR) {
                SourceText in = d.source() != null ? d.source() : source;
                errors.putIfAbsent(in.position(d.span().start()).line(), d.message());
            }
        }
        if (errors.isEmpty()) {
            return new Verdict(true, "-", "-");
        }
        Set<String> lines = new HashSet<>();
        errors.keySet().forEach(l -> lines.add(Integer.toString(l)));
        return new Verdict(false, errors.firstKey().toString(), errors.firstEntry().getValue(), lines);
    }

    /** The lines of a TSV file after its header. */
    private static List<String> tail(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        return lines.subList(1, lines.size()).stream().filter(l -> !l.isEmpty()).toList();
    }
}
