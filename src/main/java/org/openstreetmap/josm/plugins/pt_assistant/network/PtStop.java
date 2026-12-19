// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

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
