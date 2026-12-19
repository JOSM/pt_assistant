// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.DirectedWay;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * An immutable copy of what the network model knows about one route relation on its own: its path, where its stops
 * lie on it, its legs and the geometry of its ways. Taken under the data set's read lock, stored from a background
 * thread. Everything that depends on several routes (bundle segments) is derived from these rows in SQL.
 *
 * @param ways the trip's path in order of travel
 * @param stops the stops in member order
 * @param legs the paths between consecutive placed stops
 * @param pathWays the geometry of the distinct ways of the path
 */
public record TripSnap(List<WayRow> ways, List<StopRow> stops, List<LegRow> legs, List<PathWay> pathWays) {

    /**
     * Holds a way of the trip, with how the trip enters and leaves it.
     *
     * @param entryNode where the trip enters the way, or null if the direction is unknown
     * @param linked whether the way joins the previous one
     * @param againstOneway whether the trip runs against the way's oneway direction
     */
    public record WayRow(int seq, long wayId, boolean forward, Long entryNode, Long exitNode, boolean linked,
        boolean againstOneway) {
    }

    /**
     * Holds a stop of the trip, with the platform and stop_position it uses.
     *
     * @param platformType 'n', 'w' or 'r', or null without a platform
     * @param waySeq the {@link WayRow#seq()} of the way it lies on, or -1 if it could not be placed
     */
    public record StopRow(int pos, String platformType, Long platformId, Long stopPositionId, String name,
        int waySeq, Long nodeId) {

        public boolean placed() {
            return waySeq >= 0;
        }
    }

    /**
     * Holds a leg of the trip, from one stop to the next.
     *
     * @param fromPos the {@link StopRow#pos()} of the stop the leg starts at
     */
    public record LegRow(int fromPos, int toPos, int wayFrom, int wayTo, double lengthMetres, boolean gap) {
    }

    /** A way's simplified geometry, encoded with {@link ShapeCodec}. */
    public record PathWay(long wayId, int version, String shape, double lengthMetres, double minLat, double minLon,
        double maxLat, double maxLon) {
    }

    /**
     * Returns the trip of a route relation, or null if it is not a PT route or not all of its ways (also in
     * sub-relations) are loaded.
     */
    public static TripSnap of(Relation route) {
        if (route == null || !RouteUtils.isPTRoute(route) || !complete(route, 0)) {
            return null;
        }
        Trip trip = PtNetwork.build(List.of(route)).trip(route);
        if (trip == null || trip.ways().isEmpty()) {
            return null;
        }

        List<WayRow> ways = new ArrayList<>(trip.ways().size());
        Map<Way, PathWay> pathWays = new LinkedHashMap<>();
        for (int i = 0; i < trip.ways().size(); i++) {
            TripWay tw = trip.ways().get(i);
            DirectedWay dw = tw.way();
            Way w = dw.way();
            ways.add(new WayRow(i, w.getUniqueId(), dw.forward(), id(dw.entry()), id(dw.exit()),
                i == 0 || tw.linkedToPrevious(), againstOneway(dw)));
            pathWays.computeIfAbsent(w, TripSnap::pathWay);
        }

        List<StopVisit> visits = trip.visits();
        List<StopRow> stops = new ArrayList<>(visits.size());
        for (int i = 0; i < visits.size(); i++) {
            StopVisit v = visits.get(i);
            PtStop s = v.stop();
            OsmPrimitive platform = s.platform();
            stops.add(new StopRow(i, platform == null ? null : OsmCacheDb.typeCode(platform),
                platform == null ? null : platform.getUniqueId(), id(s.stopPosition()), s.name(), v.wayIndex(),
                id(v.node())));
        }

        List<LegRow> legs = new ArrayList<>(trip.legs().size());
        for (Leg leg : trip.legs()) {
            legs.add(new LegRow(visits.indexOf(leg.from()), visits.indexOf(leg.to()), leg.fromWay(), leg.toWay(),
                legLength(trip, leg), leg.gap()));
        }
        return new TripSnap(List.copyOf(ways), List.copyOf(stops), List.copyOf(legs),
            List.copyOf(pathWays.values()));
    }

    private static boolean complete(Relation r, int depth) {
        if (r.isIncomplete() || depth > 5) {
            return false;
        }
        for (RelationMember m : r.getMembers()) {
            if ((m.isWay() && (m.getWay().isIncomplete() || m.getWay().getNodesCount() < 2))
                || (m.isRelation() && RouteUtils.isPTWay(m) && !complete(m.getRelation(), depth + 1))) {
                return false;
            }
        }
        return true;
    }

    private static Long id(OsmPrimitive p) {
        return p == null ? null : p.getUniqueId();
    }

    private static boolean againstOneway(DirectedWay way) {
        if (!way.known()) {
            return false;
        }
        int oneway = RouteUtils.isOnewayForPublicTransport(way.way());
        return (oneway == 1 && !way.forward()) || (oneway == -1 && way.forward());
    }

    private static PathWay pathWay(Way w) {
        List<LatLon> points = new ArrayList<>(w.getNodesCount());
        double minLat = Double.POSITIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY;
        double maxLat = Double.NEGATIVE_INFINITY;
        double maxLon = Double.NEGATIVE_INFINITY;
        for (Node n : w.getNodes()) {
            if (n.isLatLonKnown()) {
                points.add(n.getCoor());
                minLat = Math.min(minLat, n.lat());
                minLon = Math.min(minLon, n.lon());
                maxLat = Math.max(maxLat, n.lat());
                maxLon = Math.max(maxLon, n.lon());
            }
        }
        return new PathWay(w.getUniqueId(), w.getVersion(),
            ShapeCodec.encode(ShapeCodec.simplify(points, ShapeCodec.TOLERANCE_M)), ShapeCodec.lengthMetres(points),
            minLat, minLon, maxLat, maxLon);
    }

    /** Returns the length along the path from the leg's first stop to the next one, cut at the stop nodes. */
    static double legLength(Trip trip, Leg leg) {
        if (leg.fromWay() < 0 || leg.toWay() < leg.fromWay()) {
            return 0;
        }
        double length = 0;
        LatLon previous = null;
        for (int w = leg.fromWay(); w <= leg.toWay(); w++) {
            DirectedWay dw = trip.ways().get(w).way();
            List<Node> nodes = dw.known() ? dw.nodes() : dw.way().getNodes();
            int from = 0;
            int to = nodes.size() - 1;
            if (w == leg.fromWay() && leg.from().node() != null) {
                from = Math.max(0, nodes.indexOf(leg.from().node()));
            }
            if (w == leg.toWay() && leg.to().node() != null) {
                int at = nodes.indexOf(leg.to().node());
                to = at >= from ? at : to;
            }
            for (int i = from; i <= to; i++) {
                Node n = nodes.get(i);
                if (!n.isLatLonKnown()) {
                    continue;
                }
                LatLon here = n.getCoor();
                if (previous != null && i > from) {
                    length += previous.greatCircleDistance(here);
                }
                previous = here;
            }
        }
        return length;
    }
}
