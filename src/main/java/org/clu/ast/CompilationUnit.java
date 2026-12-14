package org.clu.ast;

import java.util.List;

import org.clu.source.Span;

/** The definitions of one source file, in source order. */
public record CompilationUnit(List<Definition> definitions, Span span) implements Node {
}
