// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedTags;

/** Level 4: a route relation, i.e. one variant of a line's trips, as stops and the legs between them. */
public final class Trip {
    private final Relation relation;
    private final Line line;
    private final List<TripWay> ways = new ArrayList<>();
    private final List<StopVisit> visits = new ArrayList<>();
    private final List<Leg> legs = new ArrayList<>();

    Trip(Relation relation, Line line) {
        this.relation = relation;
        this.line = line;
    }

    public Relation relation() {
        return relation;
    }

    public Line line() {
        return line;
    }

    /** Returns the trip's path, way by way. */
    public List<TripWay> ways() {
        return Collections.unmodifiableList(ways);
    }

    /** Returns the stops in member order; see {@link StopVisit#placed()}. */
    public List<StopVisit> visits() {
        return Collections.unmodifiableList(visits);
    }

    /** Returns the visits that could not be placed on the path. */
    public List<StopVisit> unplaced() {
        return visits.stream().filter(v -> !v.placed()).toList();
    }

    /** Returns the legs between consecutive placed stops. */
    public List<Leg> legs() {
        return Collections.unmodifiableList(legs);
    }

    /**
     * Returns the ways this trip travels between leaving {@code from} and reaching {@code to}, all joined in order,
     * or null if the trip does not go from one to the other without a gap. Empty if {@code to} directly follows.
     */
    public List<Way> waysBetween(Way from, Way to) {
        for (int i = 0; i < ways.size(); i++) {
            if (ways.get(i).way().way() != from) {
                continue;
            }
            List<Way> between = new ArrayList<>();
            for (int j = i + 1; j < ways.size() && ways.get(j).linkedToPrevious(); j++) {
                Way w = ways.get(j).way().way();
                if (w == to) {
                    return between;
                }
                if (w == from) {
                    break;
                }
                between.add(w);
            }
        }
        return null;
    }

    /** Returns {@code gtfs:shape_id} of the relation, or null. */
    public String gtfsShapeId() {
        return GtfsFeedTags.ofAnyFeed(relation, "gtfs:shape_id");
    }

    /** Returns {@code gtfs:route_id} of the relation, else of its line; or null. */
    public String gtfsRouteId() {
        String own = GtfsFeedTags.ofAnyFeed(relation, "gtfs:route_id");
        return own != null ? own : line.info().gtfsRouteId();
    }

    List<TripWay> mutableWays() {
        return ways;
    }

    List<StopVisit> mutableVisits() {
        return visits;
    }

    List<Leg> mutableLegs() {
        return legs;
    }

    @Override
    public String toString() {
        return "Trip[" + relation.getUniqueId() + " " + relation.get("name") + "]";
    }
}
