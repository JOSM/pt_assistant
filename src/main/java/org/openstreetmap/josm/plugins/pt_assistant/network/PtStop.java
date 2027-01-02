// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * Level 1: a stop. Its platform (node, way or relation), its stop_position on the carriageway if known, its stop_area,
 * and the ways at the stop_position that routes use: one way if the way is not split there, otherwise the way arriving
 * and the way departing (per direction of travel, see {@link StopVisit}).
 */
public final class PtStop {
    private OsmPrimitive platform;
    private Node stopPosition;
    private final Relation stopArea;
    private String name;
    private final Set<Way> ways = new LinkedHashSet<>();
    /** Worked out when it is first asked for: the stops are made anew when the data changes, not when the map moves. */
    private Corner labelCorner;

    /**
     * A corner of the sign of a stop on the map.
     *
     * @param right whether it is a corner on the right, in the east
     * @param top whether it is a corner at the top, in the north
     */
    public record Corner(boolean right, boolean top) {
        /** Where a label goes if it does not matter. */
        static final Corner USUAL = new Corner(true, true);
        /** A road that runs this straight to the north or the east has no nearer corner on that side. */
        private static final double STRAIGHT = 0.1;

        /** Returns the corner of a stop that is farthest from a place on the road. */
        static Corner awayFrom(LatLon road, LatLon stop) {
            double east = (stop.lon() - road.lon()) * Math.cos(Math.toRadians(stop.lat()));
            double north = stop.lat() - road.lat();
            double least = -STRAIGHT * Math.hypot(east, north);
            return new Corner(east >= least, north >= least);
        }
    }

    PtStop(OsmPrimitive platform, Node stopPosition, Relation stopArea, String name) {
        this.platform = platform;
        this.stopPosition = stopPosition;
        this.stopArea = stopArea;
        this.name = name;
    }

    /** Returns the platform, or null if the routes only list a stop_position. */
    public OsmPrimitive platform() {
        return platform;
    }

    /** Returns the stop_position node on the route's path, or null if none is known. */
    public Node stopPosition() {
        return stopPosition;
    }

    /** Returns the stop_area relation of the platform or stop_position, or null. */
    public Relation stopArea() {
        return stopArea;
    }

    /** Returns the name of the platform, stop_position or stop_area; may be empty. */
    public String name() {
        return name == null ? "" : name;
    }

    /** Returns the ways at this stop that routes use (usually one or two). */
    public Set<Way> ways() {
        return Collections.unmodifiableSet(ways);
    }

    /** Returns the primitive best representing the stop: the platform, else the stop_position. */
    public OsmPrimitive primitive() {
        return platform != null ? platform : stopPosition;
    }

    /** Returns the corner where a label is farthest from the road: top right for a stop that is on the road. */
    public Corner labelCorner() {
        if (labelCorner == null) {
            BBox box = primitive() == null ? null : primitive().getBBox();
            LatLon at = box == null || !box.isValid() ? null : box.getCenter();
            labelCorner = at == null ? Corner.USUAL : ways.stream().map(way -> StopWayFinder.nearestPoint(at, way))
                .filter(Objects::nonNull).min(Comparator.comparingDouble(at::greatCircleDistance))
                .map(road -> Corner.awayFrom(road, at)).orElse(Corner.USUAL);
        }
        return labelCorner;
    }

    void adoptPlatform(OsmPrimitive newPlatform) {
        if (platform == null) {
            platform = newPlatform;
            if (name == null || name.isEmpty()) {
                name = newPlatform.getName();
            }
        }
    }

    void placeAt(Node node) {
        if (stopPosition == null) {
            stopPosition = node;
        }
    }

    void addWay(Way way) {
        if (way != null) {
            ways.add(way);
        }
    }

    @Override
    public String toString() {
        return "PtStop[" + name() + "]";
    }
}
