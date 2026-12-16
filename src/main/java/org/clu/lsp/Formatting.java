package org.clu.lsp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.clu.format.Formatter;

/**
 * Formatting of a whole document or of a range of lines, in the project layout. The text is
 * always formatted as a whole, so that the indent of a line in the range follows from the lines
 * before it; only the edits that start in the range are answered.
 */
final class Formatting {

    private Formatting() {
    }

    /**
     * Answers {@code textDocument/formatting} or, with {@code range}, {@code rangeFormatting}.
     * A text with syntax errors is left alone, and {@code warn} gets the reason.
     */
    static List<Map<String, Object>> edits(Documents.Document d, Map<?, ?> params, boolean range,
            Consumer<String> warn) {
        Formatter.Result r = Formatter.format(d.text(), indentWidth(params.get("options")));
        if (r.refused()) {
            warn.accept("CLU: " + r.refusal());
            return List.of();
        }
        LineMap lines = d.lines();
        int first = 0;
        int last = Integer.MAX_VALUE;
        if (range) {
            Map<?, ?> rg = Server.map(params.get("range"));
            Map<?, ?> start = Server.map(rg.get("start"));
            Map<?, ?> end = Server.map(rg.get("end"));
            first = lines.line(lines.offset(start));
            last = lines.line(lines.offset(end));
            // A selection that ends at the start of a line does not include that line.
            if (last > first && Server.integer(end.get("character")) == 0) {
                last--;
            }
        }
        List<Map<String, Object>> edits = new ArrayList<>();
        for (Formatter.Edit e : r.edits()) {
            int line = lines.line(e.start());
            if (line >= first && line <= last) {
                edits.add(Json.object("range", lines.range(e.start(), e.end()), "newText", e.text()));
            }
        }
        return edits;
    }

    /** The indent width from the formatting options: {@code tabSize}, else 4. */
    static int indentWidth(Object options) {
        if (options instanceof Map<?, ?> m && m.get("tabSize") instanceof Number n && n.intValue() >= 1
                && n.intValue() <= 16) {
            return n.intValue();
        }
        return 4;
    }
}
