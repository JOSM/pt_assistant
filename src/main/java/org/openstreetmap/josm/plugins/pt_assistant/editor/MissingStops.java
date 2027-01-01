// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.DoublePredicate;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.StopMembers;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * Finds the stops along the ways of a route that the route does not have yet, and puts them at their place among the
 * ones it has. A stop is its platform (a {@code highway=bus_stop} next to the road, or a
 * {@code public_transport=platform}), its stop_position, or the stop_position followed by the platform. The stops that
 * the route has get the member they lack.
 */
public final class MissingStops {

    /** How far a platform may be from the way, unless the user says otherwise, in metres. */
    public static final double DEFAULT_METRES = 35;
    /** Two objects with one name, or in one stop_area, are one stop if the route passes them this close together. */
    private static final double SAME_STOP_METRES = 100;
    /** Two platforms this close are one stop, whatever their names are. */
    private static final double SAME_PLACE_METRES = 15;
    /** A platform this much nearer to another way than to the one of the route belongs to that other way. */
    private static final double NEARER_METRES = 2;
    /** Places that differ less than this in distance are equally good, in metres. */
    private static final double SAME_DISTANCE_METRES = 3;
    /** A platform this close to the line of the way lies on neither side of it. */
    private static final double ON_THE_LINE_METRES = 2;
    private static final double METRES_PER_DEGREE = 111_000;

    private static final List<String> MODES = List.of("bus", "coach", "share_taxi", "minibus", "trolleybus", "tram",
        "light_rail", "subway", "monorail", "train", "ferry");
    private static final List<String> RAIL_MODES = List.of("tram", "light_rail", "subway", "monorail", "train");
    private static final List<String> BUS_MODES = List.of("bus", "coach", "share_taxi", "minibus");

    /**
     * What is to be added.
     *
     * @param members all members the route is to get
     * @param added the ones that are new, in the order of the route
     * @param unclear the number of stops that were left out, as the direction of travel past them is not known
     */
    public record Result(List<RelationMember> members, List<RelationMember> added, int unclear) {
    }

    /** A platform and the place where the route passes it. */
    private record Found(OsmPrimitive platform, StopOrder.Place place) {
    }

    /** A stop_position that can go with a platform. */
    private record Pair(OsmPrimitive platform, Node position, boolean inArea, double metres) {
    }

    private final Relation route;
    private final String mode;
    private final StopMembers style;
    private final boolean bothSides;
    private final double maxMetres;
    private final StopOrder order;
    private final Set<Way> routeWays = new LinkedHashSet<>();
    private final Set<OsmPrimitive> inRoute;
    private final Set<OsmPrimitive> nearby = new LinkedHashSet<>();
    private int unclear;

    private MissingStops(Relation route, StopMembers style, boolean bothSides, double maxMetres) {
        this.route = route;
        this.mode = route.get("route");
        this.style = style;
        this.bothSides = bothSides;
        this.maxMetres = maxMetres;
        this.order = StopOrder.of(route);
        this.inRoute = route.getMemberPrimitives();
        for (RelationMember m : route.getMembers()) {
            if (m.isWay() && StopRoles.kindOf(m) == null && m.getWay().isUsable()) {
                routeWays.add(m.getWay());
            }
        }
    }

    /**
     * Finds the stops that a route lacks, in the data that is loaded.
     *
     * @param route a route relation
     * @param style which members a stop gets
     * @param bothSides whether to add the platforms on the side of the road where one does not get on too
     * @param maxMetres how far a platform may be from the way
     * @return what is to be added
     */
    public static Result of(Relation route, StopMembers style, boolean bothSides, double maxMetres) {
        return new MissingStops(route, style, bothSides, maxMetres).find();
    }

    /**
     * Returns which members the stops of a route get, unless the user chooses something else. A route that lists
     * stop_positions for most of its stops and no platform with them stays that way: a few stray platforms do not
     * change it. So does one on rails that has no stops yet: there the stop_positions are usually all it lists. For
     * the others the GTFS profile decides.
     *
     * @param route a route relation
     * @param members its members, which can differ from the saved ones while it is open in an editor
     * @return the members a stop gets
     */
    public static StopMembers styleFor(Relation route, Collection<RelationMember> members) {
        List<StopRoles.Kind> kinds = members.stream().map(StopRoles::kindOf).filter(Objects::nonNull).toList();
        int platforms = Collections.frequency(kinds, StopRoles.Kind.PLATFORM);
        // a stop with both has one of each: with less than half as many platforms, most stops have none
        boolean positionsOnly = kinds.isEmpty() ? RAIL_MODES.contains(route.get("route"))
            : 2 * platforms < kinds.size() - platforms;
        return positionsOnly ? StopMembers.STOP_POSITIONS : GtfsOperatorProfile.stopMembersOf(route);
    }

    /** Whether the vehicles of a route have doors on one side only, so that the side of a platform tells something. */
    public static boolean isOneSided(Relation route) {
        return BUS_MODES.contains(route.get("route")) || route.hasTag("route", "trolleybus");
    }

    private Result find() {
        DataSet ds = route.getDataSet();
        if (ds == null || routeWays.isEmpty()) {
            return new Result(route.getMembers(), List.of(), 0);
        }
        collectNearby(ds);
        List<OsmPrimitive> platforms = nearby.stream().filter(this::isPlatform).toList();
        Map<OsmPrimitive, Node> positions = pairs(platforms);

        List<List<RelationMember>> groups = new ArrayList<>();
        List<Double> at = new ArrayList<>();
        Map<OsmPrimitive, RelationMember> before = new HashMap<>();
        Map<OsmPrimitive, RelationMember> after = new HashMap<>();
        completeStops(platforms, positions, before, after);

        List<Found> accepted = new ArrayList<>();
        for (Found f : candidates(platforms, positions)) {
            if (style == StopMembers.STOP_POSITIONS && !positions.containsKey(f.platform())) {
                continue;
            }
            if (after.values().stream().noneMatch(m -> m.getMember() == f.platform()) && !isKnownStop(f, accepted)) {
                accepted.add(f);
            }
        }
        Set<Node> taken = new HashSet<>();
        before.values().forEach(m -> taken.add(m.getNode()));
        for (Found f : accepted) {
            Node position = style == StopMembers.PLATFORMS ? null : positions.get(f.platform());
            if (style == StopMembers.STOP_POSITIONS && inRoute.contains(position)) {
                continue;
            }
            List<RelationMember> group = new ArrayList<>();
            if (position != null && !inRoute.contains(position) && taken.add(position)) {
                group.add(new RelationMember("stop", position));
            }
            if (style != StopMembers.STOP_POSITIONS) {
                group.add(new RelationMember("platform", f.platform()));
            } else if (group.isEmpty()) {
                continue;
            }
            groups.add(group);
            at.add(f.place().at());
        }
        if (style != StopMembers.PLATFORMS) {
            addLonePositions(positions, accepted, groups, at);
        }
        return result(groups, at, before, after);
    }

    private Result result(List<List<RelationMember>> groups, List<Double> at, Map<OsmPrimitive, RelationMember> before,
            Map<OsmPrimitive, RelationMember> after) {
        if (groups.isEmpty() && before.isEmpty() && after.isEmpty()) {
            return new Result(route.getMembers(), List.of(), unclear);
        }
        List<RelationMember> members = new ArrayList<>();
        for (RelationMember m : order.insert(groups, at)) {
            RelationMember first = before.remove(m.getMember());
            if (first != null) {
                members.add(first);
            }
            members.add(m);
            RelationMember second = after.remove(m.getMember());
            if (second != null) {
                members.add(second);
            }
        }
        List<RelationMember> added = members.stream().filter(m -> !inRoute.contains(m.getMember())).toList();
        return new Result(members, added, unclear);
    }

    // ------------------------------------------------------------------ what there is along the route

    private void collectNearby(DataSet ds) {
        for (Way way : routeWays) {
            BBox box = grown(way.getBBox(), Math.max(maxMetres, StopRoles.SAME_STOP_METRES));
            if (box != null) {
                nearby.addAll(ds.searchNodes(box));
                nearby.addAll(ds.searchWays(box));
                nearby.addAll(ds.searchRelations(box));
            }
        }
        nearby.removeIf(p -> !p.isUsable());
    }

    private static BBox grown(BBox box, double metres) {
        if (box == null || !box.isValid()) {
            return null;
        }
        double lat = metres / METRES_PER_DEGREE;
        double lon = lat / Math.max(0.01, Math.cos(Math.toRadians(box.getCenter().lat())));
        return new BBox(box.getTopLeftLon() - lon, box.getBottomRightLat() - lat,
            box.getBottomRightLon() + lon, box.getTopLeftLat() + lat);
    }

    private boolean isPlatform(OsmPrimitive p) {
        return (p.hasTag("highway", "bus_stop", "platform") || p.hasTag("public_transport", "platform")
                || p.hasTag("railway", "platform"))
            && StopRoles.kindOf(new RelationMember("", p)) == StopRoles.Kind.PLATFORM && fitsMode(p)
            && !(p instanceof Node n && n.getParentWays().stream().anyMatch(this::isForVehicles));
    }

    private boolean isForVehicles(Way way) {
        return routeWays.contains(way) || (StopWayFinder.isWaySuitableForMode(route, way)
            && !way.hasTag("highway", "platform") && !way.hasTag("public_transport", "platform"));
    }

    /** Whether the tags of a stop say that it is for the mode of the route, or do not say what it is for. */
    private boolean fitsMode(OsmPrimitive p) {
        String own = "rail".equals(mode) ? "train" : mode;
        if (p.hasTag(own, "no")) {
            return false;
        }
        boolean bus = BUS_MODES.contains(own);
        List<String> said = MODES.stream().filter(m -> p.hasTag(m, "yes", "designated")).toList();
        boolean busStop = p.hasTag("highway", "bus_stop");
        if (said.contains(own) || ((bus || "trolleybus".equals(own)) && (busStop || said.stream().anyMatch(BUS_MODES::contains)))) {
            return true;
        }
        if (!said.isEmpty() || busStop) {
            return false;
        }
        return p.hasKey("railway") != (bus || "trolleybus".equals(own));
    }

    // ------------------------------------------------------------------ which of them are stops of the route

    /** Returns the platforms that are not in the route, and lie where one gets on, the most certain ones first. */
    private List<Found> candidates(List<OsmPrimitive> platforms, Map<OsmPrimitive, Node> positions) {
        List<Found> found = new ArrayList<>();
        for (OsmPrimitive p : platforms) {
            if (inRoute.contains(p)) {
                continue;
            }
            List<StopOrder.Place> all = order.places(p);
            // near a corner, a stop across the road can be on the right side of the street around the corner
            double reach = Math.min(maxMetres, SAME_DISTANCE_METRES
                + all.stream().mapToDouble(StopOrder.Place::metres).min().orElse(0));
            List<StopOrder.Place> places = all.stream().filter(place -> place.metres() <= reach).toList();
            StopOrder.Place best = places.stream().filter(this::isWhereOneGetsOn)
                .min(Comparator.comparing((StopOrder.Place place) -> -place.side())
                    .thenComparingDouble(StopOrder.Place::at)).orElse(null);
            if (best == null) {
                if (places.stream().anyMatch(place -> place.side() == 0) && !isNearerToAnotherWay(p, places.get(0))) {
                    unclear++;
                }
            } else if (positions.containsKey(p) || !isNearerToAnotherWay(p, best) || isEndOfRoute(p, best)) {
                found.add(new Found(p, best));
            }
        }
        found.sort(Comparator.comparing((Found f) -> !positions.containsKey(f.platform()))
            .thenComparing(f -> !f.platform().hasTag("highway", "bus_stop"))
            .thenComparingDouble(f -> f.place().metres()));
        return found;
    }

    private boolean isWhereOneGetsOn(StopOrder.Place place) {
        return bothSides || place.side() > 0 || (place.side() == 0 && place.metres() < ON_THE_LINE_METRES);
    }

    private boolean isNearerToAnotherWay(OsmPrimitive platform, StopOrder.Place place) {
        LatLon at = StopOrder.center(platform);
        return nearby.stream().filter(Way.class::isInstance).map(Way.class::cast)
            .filter(w -> !routeWays.contains(w) && w != platform && w.getNodesCount() > 1 && isForVehicles(w))
            .anyMatch(w -> StopWayFinder.distanceMetres(at, w) + NEARER_METRES < place.metres());
    }

    /**
     * Whether a stop is the one that the route starts or ends at, by its tags: it has the name in the from or the to
     * tag, and the route has no stop before or after it. Such a stop can be around the corner, at a side road.
     */
    private boolean isEndOfRoute(OsmPrimitive platform, StopOrder.Place place) {
        String name = platform.getName();
        return name != null
            && ((name.equalsIgnoreCase(route.get("to")) && hasStopsOnlyOnOneSide(at -> at <= place.at()))
                || (name.equalsIgnoreCase(route.get("from")) && hasStopsOnlyOnOneSide(at -> at >= place.at())));
    }

    /** Whether the route passes each of its stops at least once where the condition holds. */
    private boolean hasStopsOnlyOnOneSide(DoublePredicate condition) {
        return order.stops().stream().map(stop -> order.places(stop.get(0).getMember()))
            .allMatch(places -> places.isEmpty() || places.stream().mapToDouble(StopOrder.Place::at).anyMatch(condition));
    }

    /** Whether the route has this stop already, maybe as another object: the bay next to it, or the outline of it. */
    private boolean isKnownStop(Found f, List<Found> accepted) {
        for (Found other : accepted) {
            if (isOneStop(f.platform(), f.place().at(), other.platform(), other.place().at())) {
                return true;
            }
        }
        return isInRoute(f.platform(), f.place().at());
    }

    private boolean isInRoute(OsmPrimitive p, double at) {
        for (List<RelationMember> stop : order.stops()) {
            for (RelationMember m : stop) {
                if (order.places(m.getMember()).stream().anyMatch(place -> isOneStop(p, at, m.getMember(), place.at()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isOneStop(OsmPrimitive a, double atA, OsmPrimitive b, double atB) {
        if (Math.abs(atA - atB) > SAME_STOP_METRES) {
            return false;
        }
        String name = a.getName();
        return (name != null && name.equalsIgnoreCase(b.getName())) || shareArea(a, b) || metres(a, b) <= SAME_PLACE_METRES;
    }

    // ------------------------------------------------------------------ stop_positions

    /**
     * Returns the stop_position of each platform, among the ones on the ways of the route. The platforms across the
     * road take part, so that theirs are not given to the ones on this side.
     */
    private Map<OsmPrimitive, Node> pairs(List<OsmPrimitive> platforms) {
        List<Pair> pairs = new ArrayList<>();
        for (Node position : positionsOnRoute()) {
            for (OsmPrimitive platform : platforms) {
                double metres = metres(position, platform);
                boolean inArea = shareArea(position, platform);
                boolean apart = !inArea && !areas(position).isEmpty() && !areas(platform).isEmpty();
                if ((inArea && metres <= SAME_STOP_METRES) || (!apart && metres <= StopRoles.SAME_STOP_METRES)) {
                    pairs.add(new Pair(platform, position, inArea, metres));
                }
            }
        }
        pairs.sort(Comparator.comparing((Pair p) -> !p.inArea()).thenComparingDouble(Pair::metres));
        Map<OsmPrimitive, Node> found = new LinkedHashMap<>();
        Set<Node> taken = new HashSet<>();
        // what the route says already comes first
        for (List<RelationMember> stop : order.stops()) {
            if (stop.size() == 2 && stop.get(0).isNode()) {
                found.put(stop.get(1).getMember(), stop.get(0).getNode());
                taken.add(stop.get(0).getNode());
            }
        }
        for (Pair p : pairs) {
            if (!found.containsKey(p.platform()) && taken.add(p.position())) {
                found.put(p.platform(), p.position());
            }
        }
        // one stop_position can be for the platforms on both sides of the road
        for (Pair p : pairs) {
            found.putIfAbsent(p.platform(), p.position());
        }
        return found;
    }

    private List<Node> positionsOnRoute() {
        Set<Node> found = new LinkedHashSet<>();
        for (Way way : routeWays) {
            way.getNodes().stream().filter(n -> StopUtils.isStopPosition(n) && n.isLatLonKnown() && fitsMode(n))
                .forEach(found::add);
        }
        return new ArrayList<>(found);
    }

    /** Gives the stops that the route has the member they lack: a stop_position before, or a platform after it. */
    private void completeStops(List<OsmPrimitive> platforms, Map<OsmPrimitive, Node> positions,
            Map<OsmPrimitive, RelationMember> before, Map<OsmPrimitive, RelationMember> after) {
        Set<OsmPrimitive> used = new HashSet<>(inRoute);
        for (List<RelationMember> stop : order.stops()) {
            OsmPrimitive p = stop.get(0).getMember();
            if (stop.size() > 1 || p.isIncomplete()) {
                continue;
            }
            if (StopRoles.kindOf(stop.get(0)) == StopRoles.Kind.PLATFORM) {
                Node position = positions.get(p);
                if (style == StopMembers.BOTH && position != null && used.add(position)) {
                    before.put(p, new RelationMember("stop" + suffix(stop.get(0)), position));
                }
            } else if (style != StopMembers.STOP_POSITIONS) {
                platforms.stream().filter(q -> positions.get(q) == p && !used.contains(q))
                    .filter(q -> order.places(q).stream()
                        .anyMatch(place -> place.metres() <= maxMetres && isWhereOneGetsOn(place)))
                    .min(Comparator.comparingDouble(q -> metres(q, p)))
                    .ifPresent(q -> {
                        used.add(q);
                        after.put(p, new RelationMember("platform" + suffix(stop.get(0)), q));
                    });
            }
        }
    }

    private static String suffix(RelationMember member) {
        String role = member.getRole();
        return role.endsWith("_entry_only") ? "_entry_only" : role.endsWith("_exit_only") ? "_exit_only" : "";
    }

    /** Adds the stop_positions that no platform goes with. */
    private void addLonePositions(Map<OsmPrimitive, Node> positions, List<Found> accepted,
            List<List<RelationMember>> groups, List<Double> at) {
        Collection<Node> paired = new HashSet<>(positions.values());
        List<Found> known = new ArrayList<>(accepted);
        for (Node position : positionsOnRoute()) {
            if (paired.contains(position) || inRoute.contains(position)) {
                continue;
            }
            StopOrder.Place place = order.places(position).stream()
                .min(Comparator.comparingDouble(StopOrder.Place::at)).orElse(null);
            if (place != null) {
                Found f = new Found(position, place);
                if (!isKnownStop(f, known)) {
                    known.add(f);
                    groups.add(List.of(new RelationMember("stop", position)));
                    at.add(place.at());
                }
            }
        }
    }

    // ------------------------------------------------------------------ geometry and stop_areas

    private static Set<Relation> areas(OsmPrimitive p) {
        Set<Relation> found = new HashSet<>();
        for (OsmPrimitive referrer : p.getReferrers()) {
            if (referrer instanceof Relation r && StopUtils.isStopArea(r)) {
                found.add(r);
            }
        }
        return found;
    }

    private static boolean shareArea(OsmPrimitive a, OsmPrimitive b) {
        Set<Relation> shared = areas(a);
        shared.retainAll(areas(b));
        return !shared.isEmpty();
    }

    private static double metres(OsmPrimitive a, OsmPrimitive b) {
        double best = Double.MAX_VALUE;
        for (LatLon p : points(a)) {
            for (LatLon q : points(b)) {
                best = Math.min(best, p.greatCircleDistance(q));
            }
        }
        return best;
    }

    private static List<LatLon> points(OsmPrimitive p) {
        if (p instanceof Way w) {
            return w.getNodes().stream().filter(Node::isLatLonKnown).map(Node::getCoor).toList();
        }
        LatLon center = StopOrder.center(p);
        return center == null ? List.of() : List.of(center);
    }
}
