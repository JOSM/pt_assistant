// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import java.util.List;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/** Where the platform of a stop that is mapped on the road goes, when the mapper did not point at a place. */
final class RoadsidePlace {

    /** How far from the line of the road the platform is put. */
    static final double METRES = 5;

    private RoadsidePlace() {
    }

    /**
     * Returns the place beside the road, on the side vehicles drive on. They are taken to drive in the direction of
     * the routes that serve the stop, else in the one of a oneway street, else in the direction of the way.
     *
     * @param stop a node that is part of a way
     * @return the place, or null if the node is not part of a way with a length
     */
    static LatLon of(Node stop) {
        if (!stop.isLatLonKnown()) {
            return null;
        }
        double[] heading = heading(stop);
        if (heading == null) {
            return null;
        }
        LatLon at = stop.getCoor();
        int side = TrafficSide.isRightHand(at) ? 1 : -1;
        return new LatLon(at.lat() - GeometryUtils.latDeltaDegrees(side * METRES * heading[0]),
            at.lon() + GeometryUtils.lonDeltaDegrees(side * METRES * heading[1], at.lat()));
    }

    /** Returns the direction in which vehicles pass the stop, as an east/north vector of length 1, or null. */
    private static double[] heading(Node stop) {
        StopAdjacency.Result next = StopAdjacency.of(stop);
        if (next != null) {
            double[] heading = sum(
                next.arrive() == null ? null : along(stop, next.arrive(), !Boolean.FALSE.equals(next.arriveForward()), true),
                next.depart() == null ? null : along(stop, next.depart(), !Boolean.FALSE.equals(next.departForward()), false));
            if (heading != null) {
                return heading;
            }
        }
        for (Way way : stop.getParentWays()) {
            double[] heading = sum(along(stop, way, true, true), along(stop, way, true, false));
            if (heading != null) {
                return heading;
            }
        }
        return null;
    }

    /**
     * Returns the direction of the segment of a way that is driven just before or after a node.
     *
     * @param forward whether the way is driven in its own direction
     * @param before whether to look at the segment before the node
     * @return an east/north vector of length 1, or null if the way has no such segment
     */
    private static double[] along(Node node, Way way, boolean forward, boolean before) {
        List<Node> nodes = way.getNodes();
        int segment = before == forward ? nodes.lastIndexOf(node) - 1 : nodes.indexOf(node);
        if (segment < 0 || !nodes.contains(node) || segment + 1 >= nodes.size()
            || !nodes.get(segment).isLatLonKnown() || !nodes.get(segment + 1).isLatLonKnown()) {
            return null;
        }
        LatLon a = nodes.get(segment).getCoor();
        LatLon b = nodes.get(segment + 1).getCoor();
        return unit(forward ? GeometryUtils.eastNorthMetres(a, b) : GeometryUtils.eastNorthMetres(b, a));
    }

    /** Returns the direction between two, or the first one where a vehicle turns back; either can be null. */
    private static double[] sum(double[] a, double[] b) {
        if (a == null || b == null) {
            return a == null ? b : a;
        }
        double[] both = unit(new double[] {a[0] + b[0], a[1] + b[1]});
        return both == null ? a : both;
    }

    private static double[] unit(double[] v) {
        double length = Math.hypot(v[0], v[1]);
        return length < 1e-6 ? null : new double[] {v[0] / length, v[1] / length};
    }
}
