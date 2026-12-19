// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.ArrayList;
import java.util.List;

/**
 * Level 3: the path of a trip between two consecutive stops, as spans of bundle segments. The way on which a stop
 * lies belongs to the legs on both sides of it when the stop is inside the way.
 *
 * @param fromWay index into {@link Trip#ways()} of the leg's first way (-1 if the leg has none)
 * @param toWay index of its last way
 * @param gap whether the ways of the leg are not all joined (a gap, or a way of unknown direction)
 */
public record Leg(Trip trip, StopVisit from, StopVisit to, int fromWay, int toWay, List<SegmentSpan> spans,
    boolean gap) {

    /** Returns the leg's ways in the order of travel. */
    public List<DirectedWay> ways() {
        List<DirectedWay> out = new ArrayList<>();
        for (SegmentSpan span : spans) {
            out.addAll(span.ways());
        }
        return out;
    }
}
