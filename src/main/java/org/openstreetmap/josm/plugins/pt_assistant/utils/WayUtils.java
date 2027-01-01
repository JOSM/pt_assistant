// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.INode;
import org.openstreetmap.josm.data.osm.IWay;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.NodePair;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

public final class WayUtils {
    private WayUtils() {
        // Private constructor to avoid instantiation
    }

    /**
     * Checks if the ways have start/end nodes in common
     *
     * @param w1 first way
     * @param w2 second way
     * @return {@code true} iff the ways have at least one of their {@link IWay#firstNode()}/{@link IWay#lastNode()} in common
     */
    public static boolean isTouchingOtherWay(IWay<Node> w1, IWay<Node> w2) {
        if (w1 == null || w2 == null) {
            return false;
        }
        return w1.isFirstLastNode(w2.firstNode()) || w1.isFirstLastNode(w2.lastNode());
    }

    /**
     * Checks if any way from the first collection touches any way from the
     * second collection
     *
     * @param ways1 first collection
     * @param ways2 second collection
     * @return {@code true} if at least one of the ways from {@code ways1} touch any one from {@code ways2}
     *         according to {@link #isTouchingOtherWay(IWay, IWay)}, false otherwise
     */
    public static boolean isAnyWayTouchingAnyOtherWay(Collection<? extends IWay<Node>> ways1, Collection<? extends IWay<Node>> ways2) {
        if (ways1 == null || ways2 == null) {
            return false;
        }
        return ways1.stream().anyMatch(way1 ->
            ways2.stream().anyMatch(way2 -> WayUtils.isTouchingOtherWay(way1, way2))
        );
    }

    /** Returns whether the ways have a node in common, anywhere along them (not only at their ends). */
    public static boolean shareNode(final Way w1, final Way w2) {
        return findFirstCommonNode(w1, w2).isPresent();
    }

    /**
     * Find first common node
     *
     * @param w1 a way
     * @param w2 another way
     * @return The first node of the ways {@code w1} and {@code w2} that is also part of the other
     *     of those ways. If the two ways do not have a {@link Node} in common, or if at least
     *     one of the given ways is {@code null}, the returned {@link Optional} is empty.
     */
    public static Optional<Node> findFirstCommonNode(final Way w1, final Way w2) {
        if (w1 == null || w2 == null) {
            return Optional.empty();
        }
        return w2.getNodes().stream().filter(w1::containsNode).findFirst();
    }

    public static Optional<Node> findCommonFirstLastNode(final Way w1, final Way w2) {
        return findCommonFirstLastNode(w1, w2, null);
    }

    public static Optional<Node> findCommonFirstLastNode(final Way w1, final Way w2, final Node notThisOne) {
        final NodePair nodes = findCommonFirstLastNodes(w1, w2);
        if (nodes.getA() != null && !nodes.getA().equals(notThisOne)) {
            return Optional.of(nodes.getA());
        }
        if (nodes.getB() != null && !nodes.getB().equals(notThisOne)) {
            return Optional.of(nodes.getB());
        }
        return Optional.empty();
    }

    public static NodePair findCommonFirstLastNodes(final Way w1, final Way w2) {
        if (w1 == null || w2 == null || w1.getNodesCount() == 0 || w2.getNodesCount() == 0) {
            return new NodePair(null, null);
        }
        final Node[] nodes = {
            /* [0] */ w1.firstNode(),
            /* [1] */ w1.lastNode(),
            /* [2] */ w2.firstNode(),
            /* [3] */ w2.lastNode()
        };
        return new NodePair(
            nodes[0].equals(nodes[2]) || nodes[0].equals(nodes[3]) ? nodes[0] : null,
            nodes[1].equals(nodes[2]) || nodes[1].equals(nodes[3]) ? nodes[1] : null
        );
    }

    /** Returns the nodes where a route can come onto a way or leave it: its ends, or any of them if it is a ring. */
    public static Set<Node> entrances(Way way) {
        return new LinkedHashSet<>(way.isClosed() ? way.getNodes() : List.of(way.firstNode(), way.lastNode()));
    }

    /** Returns the endpoint of {@code way} opposite {@code node}, or {@code null} if {@code way} is empty. */
    public static Node getOtherNode(final Way way, final Node node) {
        if (way == null || way.getNodesCount() == 0) {
            return null;
        }
        return way.firstNode().equals(node) ? way.lastNode() : way.firstNode();
    }

    public static List<Relation> findPTRouteParents(final Way w) {
        return w.getReferrers().stream()
            .filter(it -> it instanceof Relation r && RouteUtils.isPTRoute(r))
            .map(it -> (Relation) it)
            .collect(Collectors.toList());
    }

    public static int findNumberOfCommonFirstLastNodes(final Way w1, final Way w2) {
        final NodePair pair = findCommonFirstLastNodes(w1, w2);
        return (pair.getA() != null ? 1 : 0) + (pair.getB() != null ? 1 : 0);
    }

    public static boolean isOneWay(Way w) {
        return w.isOneway() != 0;
    }

    /**
     * Returns whether one of the tags says that these vehicles may use the way, be it in one direction only.
     *
     * @param way the way
     * @param vehicle the key of the vehicles
     * @return whether they may
     */
    private static boolean allows(Way way, String vehicle) {
        return Stream.of(vehicle, vehicle + ":forward", vehicle + ":backward").map(way::get)
            .anyMatch(value -> value != null && !value.isBlank() && !"no".equalsIgnoreCase(value.trim()));
    }

    /**
     * Returns what the tags for these vehicles say about the way; the first one that is there counts.
     *
     * @param way the way
     * @param vehicles the keys of the vehicles, the most specific first
     * @return whether they may use it, null if the tags do not say
     */
    private static Boolean access(Way way, List<String> vehicles) {
        for (String vehicle : vehicles) {
            if (allows(way, vehicle)) {
                return Boolean.TRUE;
            }
            if (way.hasTag(vehicle, "no")) {
                return Boolean.FALSE;
            }
        }
        return hasBuswayTrackOrLane(way) ? Boolean.TRUE : null;
    }

    /**
     * Returns whether a road or track is being built. A tag {@code construction=*} on an open road only tells of
     * works.
     *
     * @param way the way
     * @return whether it is being built
     */
    public static boolean isUnderConstruction(Way way) {
        return way.hasTag("highway", "construction") || way.hasTag("railway", "construction");
    }

    /** Returns whether the road has a bus lane or a bus track, on either side; a busway mapped as a way of its own does not count. */
    private static boolean hasBuswayTrackOrLane(Way way) {
        return way.hasKey("highway") && RouteUtils.BUSWAY_KEYS.stream()
            .anyMatch(key -> way.hasTag(key, "lane", "opposite_lane", "track", "opposite_track"));
    }

    private static boolean forbidsBusAndPsv(Way way) {
        return way.hasTag("bus", "no") || way.hasTag("psv", "no");
    }

    /**
     * Returns whether motor vehicles are explicitly allowed on the way and buses are not excluded from that. Some
     * roads are tagged {@code access=no} with {@code motor_vehicle=yes}: a bus is a motor vehicle, so it may pass.
     */
    public static boolean isOpenToBusesAsMotorVehicles(Way way) {
        return way.hasTag("motor_vehicle", "yes", "designated", "permissive") && !forbidsBusAndPsv(way);
    }

    /**
     * Returns whether a road suits these vehicles but for {@code access=no}, with nothing that says whether they may
     * pass. Such roads are often closed to general traffic without a thought for the bus. A {@code no} for the vehicles
     * themselves, such as {@code bus=no}, is meant.
     *
     * @param way the way
     * @param vehicles the keys of the vehicles, the most specific first, as {@link RouteUtils#vehicles} gives them
     * @return whether only {@code access=no} closes it
     */
    public static boolean isClosedByAccessOnly(Way way, List<String> vehicles) {
        if (way == null || !way.hasTag("access", "no") || vehicles.stream().anyMatch(v -> way.hasTag(v, "no"))
                || isSuitableFor(way, vehicles)) {
            return false;
        }
        Way open = new Way();
        open.setKeys(way.getKeys());
        open.remove("access");
        return isSuitableFor(open, vehicles);
    }

    public static boolean isSuitableForBuses(Way way) {
        return isSuitableFor(way, List.of("bus", "psv"));
    }

    /**
     * Returns whether vehicles of public transport can use a way as a road.
     *
     * @param way the way
     * @param vehicles the keys of the vehicles, the most specific first, as {@link RouteUtils#vehicles} gives them
     * @return whether they can
     */
    public static boolean isSuitableFor(Way way, List<String> vehicles) {
        if (way == null) {
            return false;
        }
        Boolean access = way.hasKey("highway") ? access(way, vehicles) : null;
        if (access != null) {
            return access;
        }
        if (way.hasTag("access", "no") && !isOpenToBusesAsMotorVehicles(way)) {
            return false;
        }
        return way.hasTag(
                "highway",
                "motorway", "trunk", "primary", "secondary", "tertiary",
                "unclassified", "road", "residential", "service", "motorway_link", "trunk_link", "primary_link",
                "secondary_link", "tertiary_link", "living_street", "busway", "bus_guideway"
            )
            || way.hasTag("cycleway", "share_busway");
    }

    public static boolean isSuitableForBicycle(Way way) {
        return
            way.hasTag(
                "highway",
                "trunk", "primary", "secondary", "tertiary", "track", "unclassified", "road",
                "residential", "service", "trunk_link", "primary_link", "secondary_link",
                "tertiary_link", "living_street", "bus_guideway", "road", "path", "footway"
            )
            || way.hasTag(
                "cycleway",
                "share_busway", "shared_lane"
            )
            ||
                way.hasTag("highway", "pedestrian")
            ||
              way.hasTag(
                  "cycleway"
              )
            ||
              way.hasTag("highway", "cycleway");
      }

    public static boolean isRoundabout(Way w) {
        return w.hasTag("junction", "roundabout");
    }

    public static boolean isNonSplitRoundAbout(final Way way) {
        return way != null && isRoundabout(way) && way.isClosed();
    }

    public static boolean isPartOfSplitRoundAbout(final Way way) {
        return way != null && isRoundabout(way) && way.getNodesCount() >= 2 && !way.isClosed();
    }

    /**
     * Collects from a {@link java.util.stream.Stream} of {@link Way}s the way that is nearest to the location
     * given as argument to this method.
     * @param point the location for which you want to find the way that is nearest
     * @return a collector that will find the way that is nearest to the given {@code point} from a stream
     */
    public static Collector<Way, ?, Optional<Way>> nearestToPointCollector(final ILatLon point) {
        return Collectors.minBy(
            Comparator.comparingDouble(way ->
                GeometryUtils.findNearestSegment(way.getNodePairs(false), point)
                    .map(GeometryUtils.NearestSegment::getDistance)
                    .orElse(Double.MAX_VALUE)
            )
        );
    }

    /**
     * Calculates the {@link LatLon#distanceSq(LatLon)} from {@code origin} to the {@link Way#firstNode()}  and the
     * {@link Way#lastNode()}. Whichever value is lower is returned.
     *
     * @param origin the point from which the distance is measured
     * @param way the way to whose first or last node the distance is measured
     * @return the lower of these two values: the squared distance from the origin to the first node of the way,
     *   or the squared distance from the origin to the last node of the way
     */
    public static double calcDistanceSqToFirstOrLastWayNode(final ILatLon origin, final IWay<? extends INode> way) {
        final LatLon o = new LatLon(origin);
        return Math.min(o.distanceSq(way.firstNode().getCoor()), o.distanceSq(way.lastNode().getCoor()));
    }
}
