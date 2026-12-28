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
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.RoutePasses.Turn;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/**
 * Finds, for a stop, the way(s) next to it that a vehicle stopping there runs on, and its stop_position.
 *
 * <ul>
 * <li>The stop_position is the one in the stop's stop_area, unless that is the one of another bay, else the nearest within
 * {@value #STOP_POSITION_RADIUS_METRES} m that suits the stop's mode.</li>
 * <li>Where the vehicle stops is the stop_position, else the node where the nearest suitable way (within
 * {@value #WAY_RADIUS_METRES} m) meets another, if the stop is within {@value #JOINT_METRES} m of it. Away from
 * such a node the nearest way is the only one.</li>
 * <li>Where ways meet there, the way the vehicle arrives on and the way it departs on are the ones the cached routes
 * serving the stop use; else the ones a vehicle keeping to the traffic side with the platform on that side would use,
 * respecting oneway streets, going as straight as possible. A stop on the other side of the street gets them the
 * other way round, or other ways where traffic is split. A route that passes the stop twice, on its way to a loop and
 * back, counts for the time it serves the stop ({@link RoutePasses}). For rail, without routes, the straightest pair is chosen
 * without saying which is which.</li>
 * <li>For both ways it is found whether they are driven in their own direction or against it.</li>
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

    /** The modes for which the side that a platform is on tells nothing about the direction. */
    private static final Set<String> RAIL = Set.of("tram", "train", "subway", "light_rail", "monorail");

    /**
     * What lies next to one stop.
     *
     * @param stop the stop
     * @param candidates the ways near it, the nearest one first
     * @param chosen the one or two that a vehicle stopping there uses
     * @param arrive the way it arrives on; null if not known
     * @param depart the way it departs on; null if not known
     * @param arriveForward whether it arrives in the direction of that way, not against it; null if not known
     * @param departForward whether it departs in the direction of that way; null if not known
     * @param bothDirections whether routes also use the stop in the other direction
     * @param waysFrom how the ways were found
     * @param stopPosition its stop_position, or null
     * @param stopPositionMetres how far that is from the stop
     * @param inStopArea whether they are in one stop_area
     */
    public record Result(OsmPrimitive stop, List<StopWayFinder.Candidate> candidates, List<Way> chosen,
        Way arrive, Way depart, Boolean arriveForward, Boolean departForward, boolean bothDirections, String waysFrom,
        Node stopPosition, double stopPositionMetres, boolean inStopArea) {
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

    /** Returns the results for every stop in {@code stops} that has a position; call under the read lock. */
    public static List<Result> of(Collection<? extends OsmPrimitive> stops) {
        List<Result> out = new ArrayList<>();
        RoutePasses passes = new RoutePasses();
        for (OsmPrimitive s : stops) {
            Result r = of(s, passes);
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    /** Returns what lies next to the stop, or null if it has no known position or is a relation. */
    public static Result of(OsmPrimitive stop) {
        return of(stop, new RoutePasses());
    }

    private static Result of(OsmPrimitive stop, RoutePasses passes) {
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
        Choice choice = choose(stop, points, mode, position, near, passes);
        for (Way w : choice.ways()) {
            near.putIfAbsent(w, distance(points, w));
        }
        List<StopWayFinder.Candidate> candidates = new ArrayList<>();
        near.forEach((w, d) -> candidates.add(new StopWayFinder.Candidate(w, d)));
        candidates.sort(Comparator.comparingDouble(StopWayFinder.Candidate::distanceMetres)
            .thenComparingLong(c -> c.way().getUniqueId()));
        return new Result(stop, candidates, choice.ways(), choice.arrive(), choice.depart(),
            choice.arriveForward(), choice.departForward(), choice.bothDirections(), choice.source(),
            position == stop ? null : position, positionMetres, inArea);
    }

    /** The way(s) chosen for a stop, the arrival and departure way when known, and how they were found. */
    private record Choice(List<Way> ways, Way arrive, Way depart, Boolean arriveForward, Boolean departForward,
        boolean bothDirections, String source) {
        static final Choice NONE = new Choice(List.of(), null, null, null, null, false, SOURCE_NONE);

        static Choice of(Turn turn, String source, boolean bothDirections) {
            Way arrive = turn.arrive();
            Way depart = turn.depart();
            return new Choice(arrive == depart ? List.of(arrive) : List.of(arrive, depart), arrive, depart,
                turn.arriveForward(), turn.departForward(), bothDirections, source);
        }
    }

    private static Choice choose(OsmPrimitive stop, List<LatLon> points, String mode, Node position,
        Map<Way, Double> near, RoutePasses passes) {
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
            return best == null ? Choice.NONE : single(best, stop, points, mode, position, passes);
        }
        Choice byRoutes = byRoutes(stop, points, mode, position, joint, null, passes);
        if (byRoutes != null) {
            return byRoutes;
        }
        Node at = joint;
        List<Way> through = at.getParentWays().stream()
            .filter(w -> usable(w) && StopWayFinder.isWaySuitableForMode(mode, w))
            .sorted(Comparator.comparingLong(Way::getUniqueId)).toList();
        if (through.isEmpty()) {
            return best == null ? Choice.NONE : single(best, stop, points, mode, position, passes);
        }
        if (through.size() == 1) {
            return single(through.get(0), stop, points, mode, position, passes);
        }
        return byDirection(points, mode, at, through);
    }

    /**
     * Returns the arrival and departure ways that the cached routes serving the stop use (the pair most of them use),
     * or null if no route serving it passes there.
     *
     * @param joint the node where the vehicle stops, or null for somewhere along {@code along}
     */
    private static Choice byRoutes(OsmPrimitive stop, List<LatLon> points, String mode, Node position, Node joint, Way along,
        RoutePasses passes) {
        Set<Relation> routes = new LinkedHashSet<>();
        for (OsmPrimitive p : position == null || position == stop ? List.of(stop) : List.of(stop, position)) {
            for (OsmPrimitive ref : p.getReferrers()) {
                if (ref instanceof Relation r && !r.isDeleted() && r.hasTag("type", "route")) {
                    routes.add(r);
                }
            }
        }
        Map<Turn, Integer> votes = new LinkedHashMap<>();
        Map<Turn, Integer> arrivals = new LinkedHashMap<>();
        Map<Turn, Integer> departures = new LinkedHashMap<>();
        for (Relation r : routes) {
            for (Turn t : passes.turns(r, stop, position, joint, along, t -> side(points, mode, joint, t))) {
                (t.arrive() == null ? departures : t.depart() == null ? arrivals : votes).merge(t, 1, Integer::sum);
            }
        }
        Turn turn = mostVoted(votes);
        if (turn != null) {
            return Choice.of(turn, SOURCE_ROUTES, votes.keySet().stream().anyMatch(turn::isReverseOf));
        }
        // routes that start or end here each tell one way: the arrival way is not the departure way of a route
        // that starts here, nor the other way round
        Turn arrive = mostVoted(arrivals);
        Turn depart = mostVoted(departures);
        return arrive == null || depart == null ? null : Choice.of(new Turn(arrive.arrive(), arrive.arriveForward(),
            depart.depart(), depart.departForward()), SOURCE_ROUTES, false);
    }

    private static Turn mostVoted(Map<Turn, Integer> votes) {
        return votes.entrySet().stream()
            .max(Map.Entry.<Turn, Integer>comparingByValue().thenComparing(e -> e.getKey().departForward() != null
                || e.getKey().arriveForward() != null).thenComparing(e -> -idOf(e.getKey().arrive()))
                .thenComparing(e -> -idOf(e.getKey().depart())))
            .map(Map.Entry::getKey).orElse(null);
    }

    private static long idOf(Way way) {
        return way == null ? 0 : way.getUniqueId();
    }

    /** Returns the choice of the only way there, with the direction that a vehicle stopping there drives in. */
    private static Choice single(Way way, OsmPrimitive stop, List<LatLon> points, String mode, Node position,
        RoutePasses passes) {
        Choice byRoutes = byRoutes(stop, points, mode, position, null, way, passes);
        if (byRoutes != null && byRoutes.arriveForward() != null) {
            return new Choice(byRoutes.ways(), way, way, byRoutes.arriveForward(), byRoutes.departForward(),
                byRoutes.bothDirections(), SOURCE_SINGLE);
        }
        Boolean forward = RoutePasses.onewayForward(way);
        if (forward == null) {
            int side = side(points, mode, null, new Turn(way, true, way, true));
            forward = side == 0 ? null : (Boolean) (side > 0);
        }
        return Choice.of(new Turn(way, forward, way, forward), SOURCE_SINGLE, false);
    }

    /**
     * Returns on which side of a vehicle that drives so the stop is: 1 for the side of the road it drives on, -1 for
     * the other side, 0 if that is not known or, as for rail, says nothing.
     */
    private static int side(List<LatLon> points, String mode, Node joint, Turn turn) {
        if (RAIL.contains(mode)) {
            return 0;
        }
        int arriving = turn.arrive() == null || turn.arriveForward() == null ? 0
            : side(points, joint, turn.arrive(), turn.arriveForward(), true);
        int departing = turn.depart() == null || turn.departForward() == null ? 0
            : side(points, joint, turn.depart(), turn.departForward(), false);
        return arriving < 0 || departing < 0 ? -1 : Math.max(arriving, departing);
    }

    private static int side(List<LatLon> points, Node joint, Way way, boolean forward, boolean arriving) {
        List<Node> nodes = way.getNodes();
        // the segment that is driven just before or after the node, else the one nearest to the stop
        int segment = -1;
        LatLon platform = points.get(0);
        if (joint != null) {
            segment = arriving == forward ? nodes.lastIndexOf(joint) - 1 : nodes.indexOf(joint);
            platform = nearest(points, joint.getCoor());
        } else {
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i + 1 < nodes.size(); i++) {
                if (nodes.get(i).isLatLonKnown() && nodes.get(i + 1).isLatLonKnown()) {
                    for (LatLon p : points) {
                        double d = GeometryUtils.segmentMetres(p, nodes.get(i).getCoor(), nodes.get(i + 1).getCoor());
                        if (d < best) {
                            best = d;
                            segment = i;
                            platform = p;
                        }
                    }
                }
            }
        }
        if (segment < 0 || segment + 1 >= nodes.size() || !nodes.get(segment).isLatLonKnown()
            || !nodes.get(segment + 1).isLatLonKnown()) {
            return 0;
        }
        LatLon a = nodes.get(segment).getCoor();
        LatLon b = nodes.get(segment + 1).getCoor();
        return TrafficSide.of(forward ? a : b, forward ? b : a, platform, TrafficSide.isRightHand(platform));
    }

    private static LatLon nearest(List<LatLon> points, LatLon to) {
        return points.stream().min(Comparator.comparingDouble(p -> p.greatCircleDistance(to))).orElseThrow();
    }

    /** One side of a way leaving the joint: toward its last node or toward its first. */
    private record Arm(Way way, boolean towardLast, LatLon neighbour) {
        /** Returns whether a vehicle may travel along the arm away from the joint (out) or toward it (in). */
        boolean allowed(boolean out) {
            int oneway = way.isOneway();
            return oneway == 0 || (oneway == 1) == (out == towardLast);
        }
    }

    /**
     * Returns the arrival and departure ways at a joint where several ways meet, judged by oneway streets and by
     * the side of the street the platform is on (vehicles keep to the traffic side, so the platform is on that side of
     * their direction of travel); when neither tells (rail, or a platform right on the line) the straightest pair,
     * without saying which is which.
     */
    private static Choice byDirection(List<LatLon> points, String mode, Node joint, List<Way> through) {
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
        LatLon platform = nearest(points, at);
        boolean road = !RAIL.contains(mode);
        boolean rightHand = TrafficSide.isRightHand(at);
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
                    if (useSide && !(road && TrafficSide.of(in.neighbour(), at, platform, rightHand) > 0
                        && TrafficSide.of(at, out.neighbour(), platform, rightHand) > 0)) {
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
                    return Choice.of(new Turn(pair[0].way(), !pair[0].towardLast(), pair[1].way(), pair[1].towardLast()),
                        SOURCE_DIRECTION, false);
                }
                Way a = pair[0].way();
                Way b = pair[1].way();
                return new Choice(a == b ? List.of(a) : List.of(a, b), null, null, null, null, false,
                    SOURCE_STRAIGHTEST);
            }
        }
        return Choice.NONE;
    }

    /** Returns an east/north vector in metres from {@code a} to {@code b}. */
    private static double[] vector(LatLon a, LatLon b) {
        return GeometryUtils.eastNorthMetres(a, b);
    }

    /** Returns the change of heading between two vectors, in degrees (0 = straight on), or +Infinity if either is zero-length. */
    static double turn(double[] a, double[] b) {
        double denom = Math.hypot(a[0], a[1]) * Math.hypot(b[0], b[1]);
        if (denom == 0.0) {
            return Double.POSITIVE_INFINITY;
        }
        double cos = (a[0] * b[0] + a[1] * b[1]) / denom;
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
    }

    /**
     * Returns the end node of {@code best} nearest to the stop, if the stop is within {@link #JOINT_METRES} of it
     * and another way meets it there; null otherwise.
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
                    && !m.getNode().isDeleted() && modeFits(m.getNode(), mode)
                    && !StopUtils.isOfAnotherPlatform(m.getNode(), stop, r)) {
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

    /** Returns the {@code route=*} mode a stop is for, judged by its tags; bus when nothing says otherwise. */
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

    /** Returns whether the stop_position can serve {@code mode}: it says so, or names no mode at all. */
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

    /**
     * Finds the stops for which the ways next to them may be others now.
     *
     * @param ds the data set
     * @param changed ways and stop positions that changed
     * @return the stops, as they are on the server, that are close enough to one of them
     */
    static Set<OsmPrimitive> stopsNear(DataSet ds, Collection<? extends OsmPrimitive> changed) {
        Set<OsmPrimitive> out = new LinkedHashSet<>();
        for (OsmPrimitive p : changed) {
            List<LatLon> of = points(p);
            if (of.isEmpty()) {
                continue;
            }
            BBox box = box(of, STOP_POSITION_RADIUS_METRES);
            List<OsmPrimitive> found = new ArrayList<>(ds.searchNodes(box));
            found.addAll(ds.searchWays(box));
            for (OsmPrimitive stop : found) {
                if (OsmCacheDb.isStop(stop) && OsmCacheDb.isServerState(stop) && (p instanceof Way w ? isNextTo(stop, w)
                    : !points(stop).isEmpty() && distance(points(stop), of.get(0)) <= STOP_POSITION_RADIUS_METRES)) {
                    out.add(stop);
                }
            }
        }
        return out;
    }

    /** Returns whether the way is close enough to the stop for a vehicle on it to stop there. */
    public static boolean isNextTo(OsmPrimitive stop, Way way) {
        List<LatLon> points = points(stop);
        return !points.isEmpty() && box(points, WAY_RADIUS_METRES).intersects(way.getBBox())
            && distance(points, way) <= WAY_RADIUS_METRES;
    }

    static boolean usable(Way w) {
        return !w.isDeleted() && !w.isIncomplete() && w.getNodesCount() >= 2;
    }

    /** Returns the points a distance is measured from: the node, or every node of a way. */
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
