// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteMembers;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/**
 * A route that comes to its last stop with the platform on the wrong side of the vehicle, while there is a loop just
 * past it to turn around. The vehicle passes the stop, goes around the loop, and stops on its way back:
 *
 * <pre>
 *                      | platform
 *   route -- a -- (stop_position) -- b -- loop       a, b, loop, b
 * </pre>
 *
 * A route that ends on a, on b or in the loop has not got to the stop yet.
 *
 * @param platform the last stop
 * @param position its stop_position
 * @param missing the ways to add at the end of the route; empty if no way to turn is loaded
 */
public record LastStopTurn(OsmPrimitive platform, Node position, List<Way> missing) {

    /** The longest way around to turn, in metres: more is a detour that says nothing about the route. */
    public static final double MAX_METRES = 400;
    /** A stop_position farther than this from the last platform, in metres, is of another stop. */
    private static final double SAME_STOP_METRES = 30;
    private static final int SEARCH_LIMIT = 20_000;

    /** A way as the vehicle goes over it. */
    private record Pass(Way way, Node from, Node to) {
        /** Returns the point the vehicle comes from, just before the end. */
        LatLon before() {
            List<Node> nodes = nodes();
            return nodes.get(nodes.size() - 2).getCoor();
        }

        List<Node> nodes() {
            List<Node> nodes = new ArrayList<>(way.getNodes());
            if (!from.equals(way.firstNode())) {
                Collections.reverse(nodes);
            }
            return nodes;
        }

        double metres() {
            List<Node> nodes = nodes();
            double sum = 0;
            for (int i = 1; i < nodes.size(); i++) {
                sum += nodes.get(i - 1).greatCircleDistance(nodes.get(i));
            }
            return sum;
        }
    }

    /** A way to turn: over these ways, from the stop_position back to it. */
    private record Turn(List<Way> ways, double metres, boolean againstCustom) {
    }

    /**
     * Finds whether the route still has to turn around for its last stop.
     *
     * @param route the route
     * @return how, or empty if it does not have to, or that is not known
     */
    public static Optional<LastStopTurn> of(Relation route) {
        return of(route, route.getMembers(), route.getMembers().stream().filter(RouteMembers::isItineraryWay)
            .map(RelationMember::getWay).toList());
    }

    /**
     * Finds whether the route still has to turn around for its last stop.
     *
     * @param route the route
     * @param members its members, as they are being edited, for the stops
     * @param ways its ways up to where it ends
     * @return how, or empty if it does not have to, or that is not known
     */
    public static Optional<LastStopTurn> of(Relation route, Collection<RelationMember> members, List<Way> ways) {
        // trains and trams have doors on both sides, or turn elsewhere
        if (!route.hasTag("route", "bus", "coach", "trolleybus", "share_taxi") || ways.isEmpty()) {
            return Optional.empty();
        }
        List<OsmPrimitive> stops = members.stream().filter(RouteMembers::isStopOrPlatform).<OsmPrimitive>map(RelationMember::getMember)
            .toList();
        OsmPrimitive platform = null;
        Node position = null;
        // a stop can be two members, the stop_position and the platform
        for (int i = stops.size() - 1; i >= Math.max(0, stops.size() - 2); i--) {
            OsmPrimitive stop = stops.get(i);
            if (!stop.isUsable()) {
                break;
            }
            if (!StopUtils.isStopPosition(stop)) {
                platform = platform == null ? stop : platform;
            } else if (position == null) {
                position = (Node) stop;
            }
        }
        LatLon at = platform == null ? null : GeometryUtils.primitiveCenter(platform);
        if (at == null) {
            return Optional.empty();
        }
        if (position == null || !position.isLatLonKnown() || position.greatCircleDistance(at) > SAME_STOP_METRES) {
            if (stops.get(stops.size() - 1) != platform) {
                return Optional.empty(); // the last stop is a stop_position without a platform
            }
            StopAdjacency.Result beside = StopAdjacency.of(platform);
            position = beside == null ? null : beside.stopPosition();
        }
        return position == null ? Optional.empty() : of(route, ways, platform, at, position);
    }

    private static Optional<LastStopTurn> of(Relation route, List<Way> ways, OsmPrimitive platform, LatLon at, Node position) {
        List<Pass> passes = passes(ways, position);
        int arrival = passes.size() - 1;
        while (arrival >= 0 && (passes.get(arrival) == null || !passes.get(arrival).to().equals(position))) {
            arrival--;
        }
        boolean rightHand = TrafficSide.isRightHand(at);
        if (arrival < 0 || side(passes.get(arrival), at, rightHand) >= 0
                || RouteUtils.isOnewayForPublicTransport(passes.get(arrival).way(), route) != 0) {
            // on a oneway road the vehicle can only come from there
            return Optional.empty();
        }
        List<Way> after = ways.subList(arrival + 1, ways.size());
        List<Turn> turns = turns(route, ways.get(arrival), position, at, rightHand);
        if (turns.isEmpty()) {
            return Optional.of(new LastStopTurn(platform, position, List.of()));
        }
        // the ways that the route has already tell which way around it goes
        return turns.stream()
            .filter(t -> t.ways().size() > after.size() && t.ways().subList(0, after.size()).equals(after))
            .min(Comparator.<Turn>comparingLong(t -> Math.round(t.metres())).thenComparing(Turn::againstCustom))
            .map(t -> new LastStopTurn(platform, position, List.copyOf(t.ways().subList(after.size(), t.ways().size()))));
    }

    /** Returns 1 if the platform is where one gets off when the vehicle comes to the end of the way, -1 if not, else 0. */
    private static int side(Pass arrival, LatLon platform, boolean rightHand) {
        return TrafficSide.of(arrival.before(), arrival.to().getCoor(), platform, rightHand);
    }

    /** Returns how the route goes over each of its ways; null where that is not clear. */
    private static List<Pass> passes(List<Way> ways, Node lastStop) {
        List<Pass> out = new ArrayList<>();
        Node entry = null;
        for (int i = 0; i < ways.size(); i++) {
            Way way = ways.get(i);
            if (!isDrawn(way)) {
                out.add(null);
                entry = null;
                continue;
            }
            Node exit;
            if (way.isClosed()) {
                exit = entry != null && way.containsNode(entry) ? entry : null;
            } else if (entry != null && way.isFirstLastNode(entry)) {
                exit = other(way, entry);
            } else {
                exit = exit(way, i + 1 < ways.size() ? ways.get(i + 1) : null, lastStop);
            }
            out.add(exit == null || way.isClosed() ? null : new Pass(way, other(way, exit), exit));
            entry = exit;
        }
        return out;
    }

    /** Returns where the route leaves a way of which it is not known where it comes from. */
    private static Node exit(Way way, Way next, Node lastStop) {
        if (next == null) {
            return way.isFirstLastNode(lastStop) ? lastStop : null;
        }
        boolean first = !next.isIncomplete() && next.containsNode(way.firstNode());
        boolean last = !next.isIncomplete() && next.containsNode(way.lastNode());
        return first == last ? null : first ? way.firstNode() : way.lastNode();
    }

    private static Node other(Way way, Node end) {
        return way.firstNode().equals(end) ? way.lastNode() : way.firstNode();
    }

    private static boolean isDrawn(Way way) {
        return way.isUsable() && way.getNodesCount() > 1 && way.getNodes().stream().allMatch(Node::isLatLonKnown);
    }

    /** Finds the ways to go on from the stop_position and come back to it with the platform on the right side. */
    private static List<Turn> turns(Relation route, Way arrival, Node position, LatLon platform, boolean rightHand) {
        record Path(Node at, Way last, List<Pass> passes, double metres) {
        }

        List<Turn> found = new ArrayList<>();
        Deque<Path> open = new ArrayDeque<>(List.of(new Path(position, arrival, List.of(), 0)));
        for (int n = 0; n < SEARCH_LIMIT && !open.isEmpty(); n++) {
            Path path = open.poll();
            for (Way way : new HashSet<>(path.at().getParentWays())) {
                if (way.equals(path.last()) || !isDrawn(way) || !StopWayFinder.isWaySuitableForMode(route, way)
                        || way.hasTag("service", "driveway", "parking_aisle", "drive-through")
                        || (!way.isClosed() && !way.isFirstLastNode(path.at()))) {
                    continue;
                }
                // a ring is one way in the route, whichever way around: there is nothing to choose
                Pass pass = new Pass(way, path.at(), way.isClosed() ? path.at() : other(way, path.at()));
                int oneway = way.isClosed() ? 0 : RouteUtils.isOnewayForPublicTransport(way, route);
                double metres = path.metres() + pass.metres();
                if ((oneway != 0 && oneway > 0 != way.firstNode().equals(path.at())) || path.passes().contains(pass)
                        || metres + pass.to().greatCircleDistance(position) > MAX_METRES) {
                    continue;
                }
                List<Pass> passes = new ArrayList<>(path.passes());
                passes.add(pass);
                if (!pass.to().equals(position)) {
                    open.add(new Path(pass.to(), way, passes, metres));
                } else if (!way.isClosed() && side(pass, platform, rightHand) > 0) {
                    found.add(new Turn(passes.stream().map(Pass::way).toList(), metres, isCounterclockwise(passes) != rightHand));
                }
            }
        }
        return found;
    }

    /** Returns whether the ways go around counterclockwise, as on a roundabout where one drives on the right. */
    private static boolean isCounterclockwise(List<Pass> passes) {
        double area = 0;
        Node origin = passes.get(0).from();
        for (Pass pass : passes) {
            List<Node> nodes = pass.nodes();
            for (int i = 1; !pass.way().isClosed() && i < nodes.size(); i++) {
                double[] a = GeometryUtils.eastNorthMetres(origin, nodes.get(i - 1));
                double[] b = GeometryUtils.eastNorthMetres(origin, nodes.get(i));
                area += a[0] * b[1] - b[0] * a[1];
            }
        }
        return area > 0;
    }
}
