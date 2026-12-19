// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.tools.RightAndLefthandTraffic;

/**
 * Finds, for a stop, the way(s) next to it that a vehicle stopping there runs on, and its stop_position.
 *
 * <ul>
 * <li>The stop_position is the one in the stop's stop_area, else the nearest within
 * {@value #STOP_POSITION_RADIUS_METRES} m that suits the stop's mode.</li>
 * <li>Where the vehicle stops is the stop_position, else the node where the nearest suitable way (within
 * {@value #WAY_RADIUS_METRES} m) meets another, if the stop is within {@value #JOINT_METRES} m of it. Away from
 * such a node the nearest way is the only one.</li>
 * <li>Where ways meet there, the way the vehicle arrives on and the way it departs on are the ones the cached routes
 * serving the stop use; else the ones a vehicle keeping to the traffic side with the platform on that side would use,
 * respecting oneway streets, going as straight as possible. A stop on the other side of the street gets them the
 * other way round, or other ways where traffic is split. For rail, without routes, the straightest pair is chosen
 * without saying which is which.</li>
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
        Way arrive, Way depart, String waysFrom, Node stopPosition, double stopPositionMetres, boolean inStopArea) {
    }

    /** How the ways were found: from the routes serving the stop. */
    public static final String SOURCE_ROUTES = "routes";
    /** ... from oneway streets and the side of the street the platform is on. */
    public static final String SOURCE_DIRECTION = "direction of travel";
    /** ... the straightest pair; which one is arrival is unknown. */
    public static final String SOURCE_STRAIGHTEST = "straightest";
    /** ... the only way there. */
    public static final String SOURCE_SINGLE = "single way";
    /** ... none found. */
    public static final String SOURCE_NONE = "none";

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
        Choice choice = choose(stop, points, mode, position, near);
        for (Way w : choice.ways()) {
            near.putIfAbsent(w, distance(points, w));
        }
        List<StopWayFinder.Candidate> candidates = new ArrayList<>();
        near.forEach((w, d) -> candidates.add(new StopWayFinder.Candidate(w, d)));
        candidates.sort(Comparator.comparingDouble(StopWayFinder.Candidate::distanceMetres)
            .thenComparingLong(c -> c.way().getUniqueId()));
        return new Result(stop, candidates, choice.ways(), choice.arrive(), choice.depart(), choice.source(),
            position == stop ? null : position, positionMetres, inArea);
    }

    /** The way(s) chosen for a stop, the arrival and departure way when known, and how they were found. */
    record Choice(List<Way> ways, Way arrive, Way depart, String source) {
        static final Choice NONE = new Choice(List.of(), null, null, SOURCE_NONE);

        static Choice of(Way arrive, Way depart, String source) {
            return new Choice(arrive == depart ? List.of(arrive) : List.of(arrive, depart), arrive, depart, source);
        }
    }

    private static Choice choose(OsmPrimitive stop, List<LatLon> points, String mode, Node position,
        Map<Way, Double> near) {
        Way best = near.entrySet().stream()
            .min(Map.Entry.<Way, Double>comparingByValue().thenComparing(e -> e.getKey().getUniqueId()))
            .map(Map.Entry::getKey).orElse(null);
        // where the vehicle stops: the stop_position on a way it can use, else the joint next to the nearest way
        Node joint = null;
        if (position != null && position.getParentWays().stream()
            .anyMatch(w -> usable(w) && StopWayFinder.isWaySuitableForMode(mode, w))) {
            joint = position;
        } else if (best != null) {
            joint = nearJoint(best, points);
        }
        if (joint == null) {
            return best == null ? Choice.NONE : Choice.of(best, best, SOURCE_SINGLE);
        }
        Choice byRoutes = byRoutes(stop, position, joint);
        if (byRoutes != null) {
            return byRoutes;
        }
        Node at = joint;
        List<Way> through = at.getParentWays().stream()
            .filter(w -> usable(w) && StopWayFinder.isWaySuitableForMode(mode, w))
            .sorted(Comparator.comparingLong(Way::getUniqueId)).toList();
        if (through.isEmpty()) {
            return best == null ? Choice.NONE : Choice.of(best, best, SOURCE_SINGLE);
        }
        if (through.size() == 1) {
            return Choice.of(through.get(0), through.get(0), SOURCE_SINGLE);
        }
        return byDirection(points, mode, at, through);
    }

    /**
     * @return the arrival and departure ways at {@code joint} that the cached routes serving the stop use (the pair
     * most of them use), or null if no route serving it passes the joint
     */
    static Choice byRoutes(OsmPrimitive stop, Node position, Node joint) {
        Map<List<Way>, Integer> votes = new LinkedHashMap<>();
        Set<Relation> routes = new LinkedHashSet<>();
        for (OsmPrimitive p : position == null || position == stop ? List.of(stop) : List.of(stop, position)) {
            for (OsmPrimitive ref : p.getReferrers()) {
                if (ref instanceof Relation r && !r.isDeleted() && r.hasTag("type", "route")) {
                    routes.add(r);
                }
            }
        }
        Map<Way, Integer> arrivals = new LinkedHashMap<>();
        Map<Way, Integer> departures = new LinkedHashMap<>();
        for (Relation r : routes) {
            List<Way> ways = r.getMembers().stream()
                .filter(m -> m.isWay() && usable(m.getWay())).map(RelationMember::getWay).toList();
            for (int i = 0; i < ways.size(); i++) {
                Way w = ways.get(i);
                if (!w.containsNode(joint)) {
                    continue;
                }
                boolean end = w.isFirstLastNode(joint);
                if (end && i + 1 < ways.size() && ways.get(i + 1).containsNode(joint) && ways.get(i + 1) != w) {
                    votes.merge(List.of(w, ways.get(i + 1)), 1, Integer::sum); // turns onto the next way here
                } else if (!end) {
                    votes.merge(List.of(w, w), 1, Integer::sum); // drives through on one way
                } else if (i == 0 && ways.size() > 1) {
                    departures.merge(w, 1, Integer::sum); // the route starts here: it only departs on w
                } else if (i == ways.size() - 1 && ways.size() > 1) {
                    arrivals.merge(w, 1, Integer::sum); // the route ends here: it only arrives on w
                }
                break;
            }
        }
        Choice full = votes.entrySet().stream()
            .max(Map.Entry.<List<Way>, Integer>comparingByValue()
                .thenComparing(e -> -e.getKey().get(0).getUniqueId())
                .thenComparing(e -> -e.getKey().get(1).getUniqueId()))
            .map(e -> Choice.of(e.getKey().get(0), e.getKey().get(1), SOURCE_ROUTES)).orElse(null);
        if (full != null) {
            return full;
        }
        // routes that start or end here each tell one way: the arrival way is not the departure way of a route
        // that starts here, nor the other way round
        Way arrive = mostVoted(arrivals);
        Way depart = mostVoted(departures);
        return arrive != null && depart != null ? Choice.of(arrive, depart, SOURCE_ROUTES) : null;
    }

    private static Way mostVoted(Map<Way, Integer> votes) {
        return votes.entrySet().stream()
            .max(Map.Entry.<Way, Integer>comparingByValue().thenComparing(e -> -e.getKey().getUniqueId()))
            .map(Map.Entry::getKey).orElse(null);
    }

    /** One side of a way leaving the joint: toward its last node or toward its first. */
    private record Arm(Way way, boolean towardLast, LatLon neighbour) {
        /** @return whether a vehicle may travel along the arm away from the joint (out) or toward it (in) */
        boolean allowed(boolean out) {
            int oneway = way.isOneway();
            return oneway == 0 || (oneway == 1) == (out == towardLast);
        }
    }

    /**
     * @return the arrival and departure ways at a joint where several ways meet, judged by oneway streets and by
     * the side of the street the platform is on (vehicles keep to the traffic side, so the platform is on that side of
     * their direction of travel); when neither tells (rail, or a platform right on the line) the straightest pair,
     * without saying which is which
     */
    static Choice byDirection(List<LatLon> points, String mode, Node joint, List<Way> through) {
        List<Arm> arms = new ArrayList<>();
        for (Way w : through) {
            List<Node> nodes = w.getNodes();
            for (int i = 0; i < nodes.size(); i++) {
                if (nodes.get(i) != joint) {
                    continue;
                }
                if (i + 1 < nodes.size() && nodes.get(i + 1).isLatLonKnown()) {
                    arms.add(new Arm(w, true, nodes.get(i + 1).getCoor()));
                }
                if (i > 0 && nodes.get(i - 1).isLatLonKnown()) {
                    arms.add(new Arm(w, false, nodes.get(i - 1).getCoor()));
                }
            }
        }
        LatLon at = joint.getCoor();
        LatLon platform = points.stream().min(Comparator.comparingDouble(p -> p.greatCircleDistance(at))).orElseThrow();
        boolean road = !List.of("tram", "train", "subway", "light_rail", "monorail").contains(mode);
        boolean rightHand = rightHandTraffic(at);
        double best = Double.POSITIVE_INFINITY;
        Arm[] pair = new Arm[2];
        for (boolean useSide : List.of(true, false)) {
            for (Arm in : arms) {
                for (Arm out : arms) {
                    if (in == out || !in.allowed(false) || !out.allowed(true)) {
                        continue;
                    }
                    // heading arriving along "in" (toward the joint) and leaving along "out"
                    double[] hIn = vector(in.neighbour(), at);
                    double[] hOut = vector(at, out.neighbour());
                    if (useSide && !(road && onTrafficSide(hIn, at, platform, rightHand)
                        && onTrafficSide(hOut, at, platform, rightHand))) {
                        continue;
                    }
                    double score = turn(hIn, hOut);
                    if (score < best) {
                        best = score;
                        pair[0] = in;
                        pair[1] = out;
                    }
                }
            }
            if (pair[0] != null) {
                boolean directed = useSide || through.stream().anyMatch(w -> w.isOneway() != 0);
                if (directed) {
                    return Choice.of(pair[0].way(), pair[1].way(), SOURCE_DIRECTION);
                }
                Way a = pair[0].way();
                Way b = pair[1].way();
                return new Choice(a == b ? List.of(a) : List.of(a, b), null, null, SOURCE_STRAIGHTEST);
            }
        }
        return Choice.NONE;
    }

    private static boolean rightHandTraffic(LatLon at) {
        try {
            return RightAndLefthandTraffic.isRightHandTraffic(at);
        } catch (RuntimeException e) {
            // the territories are not loaded (tests): most of the world drives on the right
            return true;
        }
    }

    /** @return an east/north vector in metres from {@code a} to {@code b} */
    private static double[] vector(LatLon a, LatLon b) {
        double y = (b.lat() - a.lat()) * 111_320.0;
        double x = (b.lon() - a.lon()) * 111_320.0 * Math.cos(Math.toRadians((a.lat() + b.lat()) / 2));
        return new double[] {x, y};
    }

    /** @return whether the platform is on the traffic side (right or left) of a vehicle heading {@code h} at the joint */
    private static boolean onTrafficSide(double[] h, LatLon at, LatLon platform, boolean rightHand) {
        double[] p = vector(at, platform);
        double cross = h[0] * p[1] - h[1] * p[0];
        // a platform right on the line tells nothing
        double len = Math.hypot(h[0], h[1]);
        if (len == 0 || Math.abs(cross) / len < 0.5) {
            return false;
        }
        return rightHand ? cross < 0 : cross > 0;
    }

    /** @return the change of heading between two vectors, in degrees (0 = straight on), or +Infinity if either is zero-length */
    static double turn(double[] a, double[] b) {
        double denom = Math.hypot(a[0], a[1]) * Math.hypot(b[0], b[1]);
        if (denom == 0.0) {
            return Double.POSITIVE_INFINITY;
        }
        double cos = (a[0] * b[0] + a[1] * b[1]) / denom;
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
    }

    /**
     * @return the end node of {@code best} nearest to the stop, if the stop is within {@link #JOINT_METRES} of it
     * and another way meets it there; null otherwise
     */
    static Node nearJoint(Way best, List<LatLon> points) {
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
        Node e = end;
        return e.getParentWays().stream().anyMatch(w -> w != best && usable(w)) ? e : null;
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
