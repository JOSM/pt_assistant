// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.sort.RelationSorter;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/**
 * Recognises a route that has the stops of both directions without roles that tell them apart, as was usual before
 * PTv2, and tells the directions apart: vehicles stop on the side of the road that they drive on.
 */
public final class BothDirections {

    /** A stop farther than this from the ways of the route, in metres, tells nothing. */
    private static final double FAR = 60;
    /** A stop_position belongs to a platform of the same stop that is not farther than this, in metres. */
    private static final double SAME_STOP = 50;
    /** At least this many stops have to be there twice, once for each direction. */
    private static final int PAIRS = 3;
    /** At least this part of the stops has to be for the direction with the fewest stops. */
    private static final double PART = 0.2;
    /** At least this part of the names of that direction has to be there for the other one too. */
    private static final double SAME_NAMES = 0.5;

    /** A stop with the name of an end is the end if it is at least this part of the length of the route from the other. */
    private static final double NEAR_END = 0.8;

    /** The place of a stop next to a segment of a way; that way can be missing in the route. */
    private record Place(Way way, Node a, Node b, double metres, double beside, boolean missing) {
    }

    private final Relation route;
    private final List<Way> ways;
    private final List<MissingRoads.Stretch> missing;
    private final FlowBetweenEnds flow;
    private final Map<OsmPrimitive, Place> places = new LinkedHashMap<>();
    /** 1 for the direction from the one end to the other, -1 for the way back, 0 for both or not known. */
    private final Map<OsmPrimitive, Integer> directions = new LinkedHashMap<>();
    private OsmPrimitive start;
    private OsmPrimitive end;

    private BothDirections(Relation route, List<Way> ways, List<MissingRoads.Stretch> missing) {
        // the route itself can be changed with what is found here
        this.route = new Relation(route);
        this.ways = ways;
        this.missing = missing;
        this.flow = new FlowBetweenEnds(ways, missing);
    }

    /**
     * Finds the directions of a route.
     *
     * @param route a route
     * @return the directions, or empty if the route does not have the stops of both, or if it has roles for them
     */
    public static Optional<BothDirections> of(Relation route) {
        if (route == null || !route.hasTag("route", "bus", "coach", "trolleybus", "minibus", "share_taxi")
                || !hasPairs(route.getMembers())) {
            return Optional.empty();
        }
        List<RelationMember> roads = route.getMembers().stream().filter(m -> m.isWay() && !PTStop.isPTStop(m)).toList();
        List<Way> ways = roads.stream().map(RelationMember::getWay).distinct().toList();
        if (ways.isEmpty() || ways.stream().anyMatch(w -> !w.isUsable() || w.hasIncompleteNodes() || w.getNodesCount() < 2)) {
            return Optional.empty();
        }
        if (roads.size() - ways.size() > gaps(roads)) {
            // it lists the roads that it goes over again: one trip, with a part there and back
            return Optional.empty();
        }
        BothDirections both = new BothDirections(route, ways, List.of());
        return both.findEnds() && both.tellApart() ? Optional.of(both) : Optional.empty();
    }

    /**
     * Finds the directions of the stops that no way of the route passes too. The roads there are missing in the route,
     * so the downloaded ones tell on which side these stops are. This takes longer.
     *
     * @return the directions with those stops, or these if there are none or their roads are not downloaded
     */
    public BothDirections withMissingRoads() {
        List<OsmPrimitive> passedByNone = route.getMembers().stream().filter(PTStop::isPTStop).map(RelationMember::getMember)
            .distinct().filter(p -> !places.containsKey(p)).toList();
        List<MissingRoads.Stretch> roads = MissingRoads.find(ways, passedByNone);
        if (roads.isEmpty()) {
            return this;
        }
        BothDirections more = new BothDirections(route, ways, roads);
        return more.findEnds() && more.tellApart() ? more : this;
    }

    private static long gaps(List<RelationMember> roads) {
        return new WayConnectionTypeCalculator().updateLinks(null, roads).stream().skip(1).filter(link -> !link.linkPrev).count();
    }

    /** Whether some stops are there twice, without roles that tell which one is for which direction. */
    private static boolean hasPairs(List<RelationMember> members) {
        Map<String, Set<OsmPrimitive>> byName = new HashMap<>();
        for (RelationMember m : members) {
            if (PtV2Conversion.isForOneDirection(m.getRole())) {
                return false;
            }
            if (PTStop.isPTPlatform(m) && m.getMember().hasKey("name")) {
                byName.computeIfAbsent(m.getMember().get("name"), n -> new HashSet<>()).add(m.getMember());
            }
        }
        return byName.values().stream().filter(stops -> stops.size() > 1).count() >= PAIRS;
    }

    private boolean findEnds() {
        String from = simple(route.get("from"));
        String to = simple(route.get("to"));
        if (!from.isEmpty() && from.equals(to)) {
            // there and back in one trip
            return false;
        }
        for (RelationMember m : route.getMembers()) {
            if (PTStop.isPTStop(m) && !places.containsKey(m.getMember())) {
                Place place = placeOf(m.getMember());
                if (place != null) {
                    places.put(m.getMember(), place);
                }
            }
        }
        if (places.size() < 2 * PAIRS) {
            return false;
        }
        OsmPrimitive one = farthest(places.keySet(), nodeOf(places.keySet().iterator().next()));
        OsmPrimitive other = farthest(places.keySet(), nodeOf(one));
        List<OsmPrimitive> starts = named(from);
        List<OsmPrimitive> ends = named(to);
        Map<Node, Double> fromOne = flow.distancesFrom(nodeOf(one));
        Map<Node, Double> fromOther = flow.distancesFrom(nodeOf(other));
        double turn = nearest(starts, fromOne) + nearest(ends, fromOther) - nearest(starts, fromOther) - nearest(ends, fromOne);
        if (starts.isEmpty() && ends.isEmpty()) {
            // the end that the first way is closest to is the start
            Node first = ways.get(0).firstNode();
            turn = fromOne.get(first) - fromOther.get(first);
        }
        start = turn > 0 ? other : one;
        end = turn > 0 ? one : other;
        start = namedEnd(starts, end, start);
        end = namedEnd(ends, start, end);
        return nodeOf(start) != nodeOf(end);
    }

    private double nearest(List<OsmPrimitive> stops, Map<Node, Double> metres) {
        return stops.stream().mapToDouble(p -> metres.get(nodeOf(p))).min().orElse(0);
    }

    /** Returns the stop with the name of the end, unless that is a place on the way. */
    private OsmPrimitive namedEnd(List<OsmPrimitive> named, OsmPrimitive opposite, OsmPrimitive farthest) {
        if (named.isEmpty()) {
            return farthest;
        }
        Map<Node, Double> metres = flow.distancesFrom(nodeOf(opposite));
        OsmPrimitive found = farthest(named, nodeOf(opposite));
        return metres.get(nodeOf(found)) >= NEAR_END * metres.get(nodeOf(farthest)) ? found : farthest;
    }

    private static String simple(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Returns the stops at the place in a from or to tag: the ones with that name, else those with a name that starts
     * with it, else those that have it in their name. In "Place (Stop)" the name of the stop comes first.
     */
    private List<OsmPrimitive> named(String tag) {
        List<String> names = Stream.of(tag.replaceFirst(".*\\((.*)\\).*", "$1"), tag, tag.replaceFirst("\\s*\\(.*", ""))
            .map(String::trim).filter(n -> !n.isEmpty()).distinct().toList();
        List<BiPredicate<String, String>> alike = List.of(String::equals, String::startsWith, String::contains);
        return names.stream().flatMap(name -> alike.stream().map(like ->
                places.keySet().stream().filter(p -> like.test(simple(p.get("name")), name)).toList()))
            .filter(found -> !found.isEmpty()).findFirst().orElse(List.of());
    }

    private OsmPrimitive farthest(Collection<OsmPrimitive> stops, Node from) {
        Map<Node, Double> metres = flow.distancesFrom(from);
        return Collections.max(stops, Comparator.comparingDouble(p -> metres.getOrDefault(nodeOf(p), 0.0)));
    }

    /** Returns the node of a way that is next to a stop. */
    private Node nodeOf(OsmPrimitive stop) {
        Place place = places.get(stop);
        LatLon at = GeometryUtils.primitiveCenter(stop);
        return place.a.greatCircleDistance(at) < place.b.greatCircleDistance(at) ? place.a : place.b;
    }

    private Place placeOf(OsmPrimitive stop) {
        LatLon at = stop.isUsable() ? GeometryUtils.primitiveCenter(stop) : null;
        if (at == null) {
            return null;
        }
        Place best = null;
        for (Way way : ways) {
            List<Node> nodes = way.getNodes();
            for (int i = 1; i < nodes.size(); i++) {
                best = better(best, at, way, nodes.get(i - 1), nodes.get(i), false);
            }
        }
        for (MissingRoads.Stretch road : missing) {
            best = better(best, at, road.way(), road.a(), road.b(), true);
        }
        return best;
    }

    /** Returns the place next to a segment if that is closer than the best one until now. */
    private static Place better(Place best, LatLon at, Way way, Node a, Node b, boolean missing) {
        double metres = GeometryUtils.segmentMetres(at, a.getCoor(), b.getCoor());
        if (metres > FAR || (best != null && metres > best.metres + 0.01)) {
            return best;
        }
        double[] h = GeometryUtils.eastNorthMetres(a, b);
        double[] p = GeometryUtils.eastNorthMetres(a, at);
        double length = Math.hypot(h[0], h[1]);
        double beside = length == 0 ? 0 : Math.abs(h[0] * p[1] - h[1] * p[0]) / length;
        // outside a bend, the segment that is seen from the side tells best on which side the stop is
        return best == null || metres < best.metres - 0.01 || beside > best.beside
            ? new Place(way, a, b, metres, beside, missing) : best;
    }

    private boolean tellApart() {
        flow.run(nodeOf(start), nodeOf(end));
        places.forEach((stop, place) -> directions.put(stop, flow.between(place.a, place.b) * driven(stop, place)));
        List<OsmPrimitive> onTheRoad = directions.keySet().stream()
            .filter(p -> directions.get(p) == 0 && isOnTheRoad(p)).toList();
        for (OsmPrimitive position : onTheRoad) {
            // one stop_position can be for both platforms
            if (onTheRoad.stream().anyMatch(p -> p != position && sameName(p, position))) {
                LatLon at = GeometryUtils.primitiveCenter(position);
                directions.keySet().stream()
                    .filter(p -> !isOnTheRoad(p) && sameName(p, position) && metres(p, at) <= SAME_STOP)
                    .min(Comparator.comparingDouble(p -> metres(p, at)))
                    .ifPresent(p -> directions.put(position, directions.get(p)));
            }
        }
        Set<String> there = names(1);
        Set<String> back = names(-1);
        long pairs = there.stream().filter(back::contains).count();
        long stopsThere = count(1);
        long stopsBack = count(-1);
        return pairs >= PAIRS && pairs >= SAME_NAMES * Math.min(there.size(), back.size())
            && Math.min(stopsThere, stopsBack) >= PART * (stopsThere + stopsBack);
    }

    private static double metres(OsmPrimitive p, LatLon at) {
        return at.greatCircleDistance(GeometryUtils.primitiveCenter(p));
    }

    private static boolean sameName(OsmPrimitive a, OsmPrimitive b) {
        return a.hasKey("name") && Objects.equals(a.get("name"), b.get("name"));
    }

    private boolean isOnTheRoad(OsmPrimitive stop) {
        return stop instanceof Node node && places.get(stop).way.containsNode(node);
    }

    private long count(int direction) {
        return directions.values().stream().filter(d -> d == direction).count();
    }

    private Set<String> names(int direction) {
        return directions.keySet().stream().filter(p -> directions.get(p) == direction && p.hasKey("name"))
            .map(p -> p.get("name")).collect(Collectors.toSet());
    }

    /** Returns how the vehicles that stop there pass the segment: 1 from a to b, -1 from b to a, 0 if that is not known. */
    private int driven(OsmPrimitive stop, Place place) {
        // of a road with two carriageways, only one is found if the road is missing
        int oneway = place.missing ? 0 : oneway(place.way);
        if (oneway != 0) {
            return oneway;
        }
        LatLon at = GeometryUtils.primitiveCenter(stop);
        return isOnTheRoad(stop) ? 0 : TrafficSide.of(place.a.getCoor(), place.b.getCoor(), at, TrafficSide.isRightHand(at));
    }

    /** Returns 1 if the route only goes along the way in its own direction, -1 if only the other way, else 0. */
    private int oneway(Way way) {
        Set<String> roles = route.getMembers().stream().filter(m -> m.refersTo(way)).map(RelationMember::getRole)
            .collect(Collectors.toSet());
        if (roles.equals(Set.of("forward"))) {
            return 1;
        }
        return roles.equals(Set.of("backward")) ? -1 : RouteUtils.isOnewayForPublicTransport(way, route);
    }

    /**
     * Returns where the route starts and ends.
     *
     * @return the stop at the start and the one at the end
     */
    public List<OsmPrimitive> ends() {
        return List.of(start, end);
    }

    /**
     * Returns the stops that stay in the routes of both directions.
     *
     * @return the stops of which the direction is not known, and those that serve both
     */
    public List<OsmPrimitive> inBoth() {
        Set<OsmPrimitive> back = stops(-1);
        return stops(1).stream().filter(back::contains).toList();
    }

    /**
     * Returns the stops of one direction.
     *
     * @param direction 1 from the start to the end, -1 for the way back
     */
    private Set<OsmPrimitive> stops(int direction) {
        Set<OsmPrimitive> found = new LinkedHashSet<>();
        for (RelationMember m : route.getMembers()) {
            if (PTStop.isPTStop(m) && directions.getOrDefault(m.getMember(), 0) != -direction) {
                found.add(m.getMember());
            }
        }
        // where the route ends, there can be one stop to get off and on
        for (OsmPrimitive last : List.of(start, end)) {
            if (found.stream().noneMatch(p -> p == last || sameName(p, last))) {
                found.add(last);
            }
        }
        return found;
    }

    /**
     * Returns the members for one direction: its stops, the ways except for those that only go the other way, and then
     * everything else. The stops and the ways are in the order in which the route passes them.
     *
     * @param direction 1 from the start to the end, -1 for the way back
     * @return the members
     */
    public List<RelationMember> members(int direction) {
        List<RelationMember> stops = new ArrayList<>();
        List<RelationMember> roads = new ArrayList<>();
        List<RelationMember> others = new ArrayList<>();
        Set<OsmPrimitive> own = stops(direction);
        Set<Way> leftOut = leftOut(direction, own);
        for (RelationMember m : PtV2Conversion.direction(route.getMembers(), "")) {
            if (PTStop.isPTStop(m)) {
                // each stop once, with the role of what it is: older routes often have the role stop for a platform
                if (own.remove(m.getMember())) {
                    PTStop stop = new PTStop(m);
                    stops.add(stop.getPlatformRM() != null ? stop.getPlatformRM() : stop.getStopPositionRM());
                }
            } else if (m.isWay()) {
                if (!leftOut.contains(m.getWay()) && roads.stream().noneMatch(r -> r.refersTo(m.getWay()))) {
                    roads.add(new RelationMember("", m.getWay()));
                }
            } else {
                others.add(m);
            }
        }
        if (direction < 0) {
            Collections.reverse(stops);
            Collections.reverse(roads);
        }
        stops.sort(Comparator.comparingDouble(m -> direction * progress(m.getMember())));
        roads.sort(Comparator.comparingDouble(m -> direction * progress(m.getWay())));
        List<RelationMember> all = new ArrayList<>(stops);
        all.addAll(connected(roads, direction));
        all.addAll(others);
        return all;
    }

    /** Returns the ways in the order of JOSM's own sorting, if that leaves fewer gaps, from the start of the direction on. */
    private List<RelationMember> connected(List<RelationMember> roads, int direction) {
        List<RelationMember> sorted = new ArrayList<>(new RelationSorter().sortMembers(roads));
        if (gaps(sorted) >= gaps(roads)) {
            return roads;
        }
        // most of the ways tell in which direction they are now
        int ahead = 0;
        for (int i = 1; i < sorted.size(); i++) {
            ahead += (int) Math.signum(progress(sorted.get(i).getWay()) - progress(sorted.get(i - 1).getWay()));
        }
        if (ahead * direction < 0) {
            Collections.reverse(sorted);
        }
        return sorted;
    }

    private double progress(OsmPrimitive stop) {
        Place place = places.get(stop);
        if (place == null) {
            return 1;
        }
        double[] h = GeometryUtils.eastNorthMetres(place.a, place.b);
        double[] p = GeometryUtils.eastNorthMetres(place.a, GeometryUtils.primitiveCenter(stop));
        double squared = h[0] * h[0] + h[1] * h[1];
        double part = squared == 0 ? 0 : Math.max(0, Math.min(1, (h[0] * p[0] + h[1] * p[1]) / squared));
        return flow.progress(place.a) * (1 - part) + flow.progress(place.b) * part;
    }

    private double progress(Way way) {
        return (flow.progress(way.firstNode()) + flow.progress(way.lastNode())) / 2;
    }

    /** Returns the ways that vehicles in one direction do not take. */
    private Set<Way> leftOut(int direction, Set<OsmPrimitive> stops) {
        Set<Way> out = new HashSet<>();
        for (Way way : ways) {
            int oneway = oneway(way);
            if (oneway != 0) {
                List<Node> nodes = way.getNodes();
                boolean against = false;
                boolean along = false;
                for (int i = 1; i < nodes.size(); i++) {
                    int with = flow.between(nodes.get(i - 1), nodes.get(i)) * oneway * direction;
                    against |= with < 0;
                    along |= with > 0;
                }
                if (against && !along) {
                    out.add(way);
                }
            }
        }
        // what was only there to get to those
        Set<Way> served = stops.stream().map(places::get).filter(Objects::nonNull).map(Place::way).collect(Collectors.toSet());
        Set<Way> loose = ways.stream().filter(w -> hasLooseEnd(w, Set.of())).collect(Collectors.toSet());
        boolean more = !out.isEmpty();
        while (more) {
            more = out.addAll(ways.stream().filter(w -> !out.contains(w) && !served.contains(w) && !loose.contains(w)
                && hasLooseEnd(w, out)).toList());
        }
        return out;
    }

    private boolean hasLooseEnd(Way way, Set<Way> without) {
        return !way.isClosed() && List.of(way.firstNode(), way.lastNode()).stream().anyMatch(end -> ways.stream()
            .noneMatch(w -> w != way && !without.contains(w) && w.containsNode(end)));
    }
}
