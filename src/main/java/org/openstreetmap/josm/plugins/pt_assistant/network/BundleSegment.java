// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;

/**
 * Level 2: a maximal sequence of ways travelled in the same direction by exactly the same set of route relations.
 * A new segment starts wherever a route joins or leaves. Each way occurrence of each route belongs to one segment.
 */
public final class BundleSegment {
    private final String id;
    private final List<DirectedWay> ways;
    private final List<Relation> routes;
    private final List<LineInfo> lines = new ArrayList<>();
    private final List<LatLon> shape;
    private final double lengthMetres;

    BundleSegment(String id, List<DirectedWay> ways, List<Relation> routes) {
        this.id = id;
        this.ways = List.copyOf(ways);
        this.routes = List.copyOf(routes);
        List<LatLon> points = new ArrayList<>();
        for (DirectedWay w : ways) {
            List<Node> nodes = w.known() ? w.nodes() : w.way().getNodes();
            for (Node n : nodes) {
                if (n.isLatLonKnown() && (points.isEmpty() || !points.get(points.size() - 1).equals(n.getCoor()))) {
                    points.add(n.getCoor());
                }
            }
        }
        this.shape = Collections.unmodifiableList(points);
        double length = 0;
        for (int i = 1; i < points.size(); i++) {
            length += points.get(i - 1).greatCircleDistance(points.get(i));
        }
        this.lengthMetres = length;
    }

    /** @return an id that stays the same as long as the segment's ways and directions do */
    public String id() {
        return id;
    }

    public List<DirectedWay> ways() {
        return ways;
    }

    /** @return the route relations travelling the whole segment */
    public List<Relation> routes() {
        return routes;
    }

    /** @return the distinct lines of those routes, ordered by public number */
    public List<LineInfo> lines() {
        return Collections.unmodifiableList(lines);
    }

    /** @return the segment's line in the direction of travel */
    public List<LatLon> shape() {
        return shape;
    }

    public double lengthMetres() {
        return lengthMetres;
    }

    /** @return the first node of the segment in the direction of travel, or null if unknown */
    public Node entry() {
        return ways.get(0).entry();
    }

    /** @return the last node, or null if unknown */
    public Node exit() {
        return ways.get(ways.size() - 1).exit();
    }

    void setLines(List<LineInfo> lineInfos) {
        lines.clear();
        lines.addAll(lineInfos);
    }

    @Override
    public String toString() {
        return "BundleSegment[" + id + ", " + ways.size() + " ways, " + routes.size() + " routes]";
    }
}
