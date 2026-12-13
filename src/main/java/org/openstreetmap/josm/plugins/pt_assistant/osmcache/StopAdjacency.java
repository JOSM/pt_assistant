// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * Finds, for a stop, the way(s) next to it that a vehicle stopping there runs on, and its stop_position.
 *
 * <ul>
 * <li>The stop_position is the one in the stop's stop_area, else the nearest within
 * {@value #STOP_POSITION_RADIUS_METRES} m that suits the stop's mode.</li>
 * <li>The ways are those through the stop_position (up to two: it can be where a road is split), else the
 * nearest suitable way within {@value #WAY_RADIUS_METRES} m, plus the way it continues into when the stop is
 * within {@value #JOINT_METRES} m of the node where they meet: a route may use either.</li>
 * </ul>
 * A platform can be a node or a way (its nodes count); a relation platform is skipped, as its outline is not
 * downloaded with it.
 */
public final class StopAdjacency {

    /** How far a way may be from the platform. */
    public static final double WAY_RADIUS_METRES = 20;
    /** How far a stop_position may be from the platform, if it is not in the platform's stop_area. */
    public static final double STOP_POSITION_RADIUS_METRES = 30;
    /** How close to where two ways meet a stop must be for both to count as next to it. */
    static final double JOINT_METRES = 10;

    /** What lies next to one stop. */
    public record Result(OsmPrimitive stop, List<StopWayFinder.Candidate> candidates, List<Way> chosen,
        Node stopPosition, double stopPositionMetres, boolean inStopArea) {
    }

    private StopAdjacency() {
    }

    /** @return the results for every stop in {@code stops} that has a position; call under the read lock */
    public static List<Result> of(Collection<? extends OsmPrimitive> stops) {
        List<Result> out = new ArrayList<>();
        for (OsmPrimitive s : stops) {
            Result r = of(s);
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    /** @return what lies next to the stop, or null if it has no known position or is a relation */
    public static Result of(OsmPrimitive stop) {
        DataSet ds = stop.getDataSet();
        List<LatLon> points = points(stop);
        if (ds == null || points.isEmpty()) {
            return null;
        }
        String mode = modeOf(stop);
        Node position = null;
        double positionMetres = Double.NaN;
        boolean inArea = false;
        if (isStopPosition(stop)) {
            position = (Node) stop;
        } else {
            position = stopPositionInArea(stop, mode, points);
            inArea = position != null;
            if (position == null) {
                position = nearestStopPosition(ds, mode, points);
            }
            if (position != null) {
                positionMetres = distance(points, position.getCoor());
            }
        }

        Map<Way, Double> near = new LinkedHashMap<>();
        for (Way w : ds.searchWays(box(points, WAY_RADIUS_METRES))) {
            if (usable(w) && StopWayFinder.isWaySuitableForMode(mode, w)) {
                double d = distance(points, w);
                if (d <= WAY_RADIUS_METRES) {
                    near.put(w, d);
                }
            }
        }
        List<Way> chosen = new ArrayList<>();
        if (position != null) {
            List<Way> through = position.getParentWays().stream()
                .filter(w -> usable(w) && StopWayFinder.isWaySuitableForMode(mode, w))
                .sorted(Comparator.comparingDouble((Way w) -> distance(points, w)).thenComparingLong(Way::getUniqueId))
                .limit(2).toList();
            for (Way w : through) {
                near.putIfAbsent(w, distance(points, w));
                chosen.add(w);
            }
        }
        if (chosen.isEmpty() && !near.isEmpty()) {
            Way best = near.entrySet().stream()
                .min(Map.Entry.<Way, Double>comparingByValue().thenComparing(e -> e.getKey().getUniqueId()))
                .orElseThrow().getKey();
            chosen.add(best);
            Way next = continuation(best, points, mode);
            if (next != null) {
                near.putIfAbsent(next, distance(points, next));
                chosen.add(next);
            }
        }
        List<StopWayFinder.Candidate> candidates = new ArrayList<>();
        near.forEach((w, d) -> candidates.add(new StopWayFinder.Candidate(w, d)));
        candidates.sort(Comparator.comparingDouble(StopWayFinder.Candidate::distanceMetres)
            .thenComparingLong(c -> c.way().getUniqueId()));
        return new Result(stop, candidates, chosen, position == stop ? null : position, positionMetres, inArea);
    }

    /**
     * @return the suitable way that {@code best} continues into at the end node nearest to the stop, if the stop is
     * within {@link #JOINT_METRES} of that node; null otherwise
     */
    static Way continuation(Way best, List<LatLon> points, String mode) {
        if (best.isClosed() || best.getNodesCount() < 2) {
            return null;
        }
        Node end = null;
        double endMetres = Double.POSITIVE_INFINITY;
        for (Node n : List.of(best.firstNode(), best.lastNode())) {
            if (n.isLatLonKnown()) {
                double d = distance(points, n.getCoor());
                if (d < endMetres) {
                    endMetres = d;
                    end = n;
                }
            }
        }
        // the stop must lie near the joint, not just near the way somewhere along it
        if (end == null || endMetres - distance(points, best) > JOINT_METRES) {
            return null;
        }
        Way next = null;
        double nextMetres = Double.POSITIVE_INFINITY;
        for (Way w : end.getParentWays()) {
            if (w == best || !usable(w) || !w.isFirstLastNode(end) || !StopWayFinder.isWaySuitableForMode(mode, w)) {
                continue;
            }
            double d = distance(points, w);
            if (d < nextMetres || (d == nextMetres && next != null && w.getUniqueId() < next.getUniqueId())) {
                nextMetres = d;
                next = w;
            }
        }
        return next;
    }

    private static Node stopPositionInArea(OsmPrimitive stop, String mode, List<LatLon> points) {
        Node best = null;
        double bestMetres = Double.POSITIVE_INFINITY;
        for (OsmPrimitive ref : stop.getReferrers()) {
            if (!(ref instanceof Relation r) || !r.hasTag("public_transport", "stop_area") || r.isDeleted()) {
                continue;
            }
            for (RelationMember m : r.getMembers()) {
                if (m.isNode() && isStopPosition(m.getNode()) && m.getNode().isLatLonKnown()
                    && !m.getNode().isDeleted() && modeFits(m.getNode(), mode)) {
                    double d = distance(points, m.getNode().getCoor());
                    if (d < bestMetres) {
                        bestMetres = d;
                        best = m.getNode();
                    }
                }
            }
        }
        return best;
    }

    private static Node nearestStopPosition(DataSet ds, String mode, List<LatLon> points) {
        Node best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (Node n : ds.searchNodes(box(points, STOP_POSITION_RADIUS_METRES))) {
            if (!isStopPosition(n) || n.isDeleted() || !n.isLatLonKnown() || !modeFits(n, mode)) {
                continue;
            }
            double d = distance(points, n.getCoor());
            if (d > STOP_POSITION_RADIUS_METRES) {
                continue;
            }
            // one on a way the mode can use wins over a nearer one that is not
            boolean onWay = n.getParentWays().stream().anyMatch(w -> StopWayFinder.isWaySuitableForMode(mode, w));
            double score = d + (onWay ? 0 : STOP_POSITION_RADIUS_METRES);
            if (score < bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    /** @return the {@code route=*} mode a stop is for, judged by its tags; bus when nothing says otherwise */
    static String modeOf(OsmPrimitive stop) {
        if (stop.hasTag("railway", "tram_stop") || stop.hasTag("tram", "yes")) {
            return "tram";
        }
        for (String mode : List.of("subway", "light_rail", "monorail", "trolleybus")) {
            if (stop.hasTag(mode, "yes")) {
                return mode;
            }
        }
        if (stop.hasTag("train", "yes") || stop.hasTag("railway", "halt", "station", "stop", "platform")) {
            return "train";
        }
        return "bus";
    }

    /** @return whether the stop_position can serve {@code mode}: it says so, or names no mode at all */
    private static boolean modeFits(Node position, String mode) {
        boolean anyMode = false;
        for (String m : List.of("bus", "tram", "train", "subway", "light_rail", "monorail", "trolleybus", "coach",
            "share_taxi")) {
            if (position.hasTag(m, "yes")) {
                anyMode = true;
                if (m.equals(mode) || ("bus".equals(mode) && ("coach".equals(m) || "share_taxi".equals(m)))) {
                    return true;
                }
            }
        }
        return !anyMode || modeOf(position).equals(mode);
    }

    static boolean isStopPosition(OsmPrimitive p) {
        return p instanceof Node && p.hasTag("public_transport", "stop_position");
    }

    private static boolean usable(Way w) {
        return !w.isDeleted() && !w.isIncomplete() && w.getNodesCount() >= 2;
    }

    /** @return the points a distance is measured from: the node, or every node of a way */
    private static List<LatLon> points(OsmPrimitive stop) {
        List<LatLon> out = new ArrayList<>();
        if (stop instanceof Node n) {
            if (n.isLatLonKnown()) {
                out.add(n.getCoor());
            }
        } else if (stop instanceof Way w && !w.isIncomplete()) {
            for (Node n : w.getNodes()) {
                if (n.isLatLonKnown()) {
                    out.add(n.getCoor());
                }
            }
        }
        return out;
    }

    private static double distance(List<LatLon> points, Way way) {
        double best = Double.POSITIVE_INFINITY;
        for (LatLon p : points) {
            best = Math.min(best, StopWayFinder.distanceMetres(p, way));
        }
        return best;
    }

    private static double distance(List<LatLon> points, LatLon target) {
        double best = Double.POSITIVE_INFINITY;
        for (LatLon p : points) {
            best = Math.min(best, p.greatCircleDistance(target));
        }
        return best;
    }

    private static BBox box(List<LatLon> points, double metres) {
        BBox box = new BBox(points.get(0).lon(), points.get(0).lat());
        for (LatLon p : points) {
            double latPad = metres / 111_320.0;
            double lonPad = latPad / Math.max(0.01, Math.cos(Math.toRadians(p.lat())));
            box.add(p.lon() - lonPad, p.lat() - latPad);
            box.add(p.lon() + lonPad, p.lat() + latPad);
        }
        return box;
    }
}
