package org.clu.ast;

import org.clu.source.Span;

/** A node of the syntax tree. Every node knows the range of source text it was parsed from. */
public interface Node {

    Span span();
}
