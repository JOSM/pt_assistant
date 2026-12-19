// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.List;

/**
 * The part of a bundle segment that a leg uses: ways {@code from} to {@code to} (inclusive) of the segment. Stops may
 * lie inside a segment, so a leg can start or end part-way along one.
 */
public record SegmentSpan(BundleSegment segment, int from, int to) {

    /** Returns the ways of the span. */
    public List<DirectedWay> ways() {
        return segment.ways().subList(from, to + 1);
    }

    /** Returns whether the span covers the whole segment. */
    public boolean whole() {
        return from == 0 && to == segment.ways().size() - 1;
    }
}
