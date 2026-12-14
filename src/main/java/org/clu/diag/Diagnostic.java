package org.clu.diag;

import org.clu.source.SourceText;
import org.clu.source.Span;

/**
 * A message about a range of a source text.
 *
 * @param severity how serious the problem is
 * @param span     the range the message is about
 * @param message  the message, without position
 * @param source   the text the range belongs to, or {@code null} for the text that was
 *                 analyzed; it is set for problems in a file brought in by {@code # include}
 */
public record Diagnostic(Severity severity, Span span, String message, SourceText source) {

    public Diagnostic(Severity severity, Span span, String message) {
        this(severity, span, message, null);
    }

    public static Diagnostic error(Span span, String message) {
        return new Diagnostic(Severity.ERROR, span, message);
    }

    public static Diagnostic warning(Span span, String message) {
        return new Diagnostic(Severity.WARNING, span, message);
    }

    /** The same diagnostic, about a range of {@code text}. */
    public Diagnostic in(SourceText text) {
        return new Diagnostic(severity, span, message, text);
    }

    /**
     * The message with file name and position, as {@code name:line:column: error: message}.
     *
     * @param analyzed the text that was analyzed; used unless the diagnostic has its own source
     */
    public String format(SourceText analyzed) {
        SourceText text = source != null ? source : analyzed;
        return text.name() + ":" + text.position(span.start()) + ": "
                + (severity == Severity.ERROR ? "error" : "warning") + ": " + message;
    }
}
