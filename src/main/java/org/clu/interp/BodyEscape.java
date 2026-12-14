package org.clu.interp;

import org.clu.rt.CluSignal;

/**
 * Carries an exception out of a loop body, through the iterator that is running the body, to
 * the for statement. The iterator must not see the exception: its handlers do not apply to the
 * loop body.
 */
final class BodyEscape extends RuntimeException {

    private static final long serialVersionUID = 1L;

    final transient Object loop;
    final CluSignal signal;

    BodyEscape(Object loop, CluSignal signal) {
        super(null, null, false, false);
        this.loop = loop;
        this.signal = signal;
    }
}
