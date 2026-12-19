// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Level 5: a line, i.e. a route_master, or routes with the same ref, operator and network if there is none. */
public final class Line {
    private final String key;
    private final LineInfo info;
    private final List<Trip> trips = new ArrayList<>();

    Line(String key, LineInfo info) {
        this.key = key;
        this.info = info;
    }

    /** Returns a key that identifies the line within one network. */
    public String key() {
        return key;
    }

    public LineInfo info() {
        return info;
    }

    /** Returns the route relations (trip variants) of the line. */
    public List<Trip> trips() {
        return Collections.unmodifiableList(trips);
    }

    void addTrip(Trip trip) {
        trips.add(trip);
    }

    @Override
    public String toString() {
        return "Line[" + info.ref() + "]";
    }
}
