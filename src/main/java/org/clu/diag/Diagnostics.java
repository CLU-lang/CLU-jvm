package org.clu.diag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.clu.source.Span;

/** Collects diagnostics in the order they are reported. */
public final class Diagnostics {

    private final List<Diagnostic> list = new ArrayList<>();

    public void add(Diagnostic diagnostic) {
        list.add(diagnostic);
    }

    public void error(Span span, String message) {
        list.add(Diagnostic.error(span, message));
    }

    public void warning(Span span, String message) {
        list.add(Diagnostic.warning(span, message));
    }

    public boolean hasErrors() {
        for (Diagnostic d : list) {
            if (d.severity() == Severity.ERROR) {
                return true;
            }
        }
        return false;
    }

    public int size() {
        return list.size();
    }

    public List<Diagnostic> all() {
        return Collections.unmodifiableList(list);
    }
}
