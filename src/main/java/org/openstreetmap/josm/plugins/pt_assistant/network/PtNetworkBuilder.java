// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.PathEntry;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.StopCall;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedTags;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/** Builds a {@link PtNetwork} on top of {@link ComposedBusRoutes} (directions of travel and stop placement). */
final class PtNetworkBuilder {

    /** A platform without a placed stop_position is put on the nearest node of the path within this distance. */
    static final double PLATFORM_SNAP_METRES = 30;
    /** A bit more than {@link #PLATFORM_SNAP_METRES} in degrees of latitude. */
    private static final double SNAP_DEGREES = PLATFORM_SNAP_METRES / 100_000;
    /** Leaving a stop out costs more than any place for it. */
    private static final double NOT_PLACED_COST = 1000;

    private static final Comparator<String> REF_ORDER = new PTAssistantPaintVisitor.RefTagComparator();

    private final Map<String, Line> lines = new LinkedHashMap<>();
    private final Map<OsmPrimitive, PtStop> stops = new LinkedHashMap<>();
    private final Map<List<DirectedWay>, BundleSegment> segments = new LinkedHashMap<>();

    private PtNetworkBuilder() {
    }

    static PtNetwork build(Collection<Relation> relations) {
        return new PtNetworkBuilder().run(relations);
    }

    private static final class Use {
        final Set<Relation> routes = new LinkedHashSet<>();
        final Map<DirectedWay, Integer> successors = new HashMap<>();
        final Map<DirectedWay, Integer> predecessors = new HashMap<>();
        int count;
    }

    private record Occ(WayOccurrence occurrence, DirectedWay way, boolean linked) {
    }

    private PtNetwork run(Collection<Relation> relations) {
        // a stable order, so that the same data always gives the same network
        List<Relation> sorted = new ArrayList<>(relations);
        sorted.sort(Comparator.comparingLong(Relation::getUniqueId));
        ComposedBusRoutes composed = ComposedBusRoutes.buildAllPtRoutes(sorted);

        // the path of every route, way by way, and who uses which directed way
        Map<ComposedBusRoutes.Route, List<Occ>> paths = new LinkedHashMap<>();
        Map<DirectedWay, Use> uses = new HashMap<>();
        for (ComposedBusRoutes.Route route : composed.routes()) {
            List<Occ> path = new ArrayList<>();
            WayOccurrence previous = null;
            for (PathEntry entry : route.path()) {
                for (WayOccurrence o : entry.ways()) {
                    boolean linked = previous != null && previous.connectsTo(o);
                    path.add(new Occ(o, new DirectedWay(o.way(), o.nodes()), linked));
                    previous = o;
                }
            }
            paths.put(route, path);
            for (int i = 0; i < path.size(); i++) {
                Occ cur = path.get(i);
                Use use = uses.computeIfAbsent(cur.way(), k -> new Use());
                use.routes.add(route.relation());
                use.count++;
                if (i > 0 && cur.linked() && path.get(i - 1).way().known() && cur.way().known()) {
                    DirectedWay prev = path.get(i - 1).way();
                    uses.get(prev).successors.merge(cur.way(), 1, Integer::sum);
                    use.predecessors.merge(prev, 1, Integer::sum);
                }
            }
        }

        List<Trip> trips = new ArrayList<>();
        Map<Relation, Trip> tripByRelation = new LinkedHashMap<>();
        Map<PtStop, List<Leg>> legsFrom = new LinkedHashMap<>();
        paths.forEach((route, path) -> {
            Relation relation = route.relation();
            Trip trip = new Trip(relation, lineOf(relation));
            trip.line().addTrip(trip);
            trips.add(trip);
            tripByRelation.put(relation, trip);
            addWays(trip, path, uses);
            addVisits(trip, route.stops());
            addLegs(trip);
            for (Leg leg : trip.legs()) {
                legsFrom.computeIfAbsent(leg.from().stop(), k -> new ArrayList<>()).add(leg);
            }
        });

        Map<Way, List<BundleSegment>> segmentsByWay = new LinkedHashMap<>();
        for (BundleSegment segment : segments.values()) {
            Set<Line> segmentLines = new LinkedHashSet<>();
            for (Relation r : segment.routes()) {
                Trip t = tripByRelation.get(r);
                if (t != null) {
                    segmentLines.add(t.line());
                }
            }
            segment.setLines(segmentLines.stream().map(Line::info)
                .sorted(Comparator.comparing(i -> i.ref() == null ? "" : i.ref(), REF_ORDER)).toList());
            for (DirectedWay w : segment.ways()) {
                List<BundleSegment> list = segmentsByWay.computeIfAbsent(w.way(), k -> new ArrayList<>());
                if (!list.contains(segment)) {
                    list.add(segment);
                }
            }
        }
        return new PtNetwork(new ArrayList<>(lines.values()), trips, new ArrayList<>(segments.values()),
            new ArrayList<>(new LinkedHashSet<>(stops.values())), tripByRelation, stops, segmentsByWay, legsFrom);
    }

    // ------------------------------------------------------------------ segments

    /** Joins A to B when both are used by the same routes and every A is followed by B, and every B preceded by A. */
    private static boolean joined(Occ prev, Occ cur, Map<DirectedWay, Use> uses) {
        if (!cur.linked() || !prev.way().known() || !cur.way().known()) {
            return false;
        }
        Use a = uses.get(prev.way());
        Use b = uses.get(cur.way());
        return a.routes.equals(b.routes)
            && a.successors.getOrDefault(cur.way(), 0) == a.count
            && b.predecessors.getOrDefault(prev.way(), 0) == b.count;
    }

    private void addWays(Trip trip, List<Occ> path, Map<DirectedWay, Use> uses) {
        for (int start = 0; start < path.size();) {
            int end = start + 1;
            while (end < path.size() && joined(path.get(end - 1), path.get(end), uses)) {
                end++;
            }
            List<DirectedWay> key = path.subList(start, end).stream().map(Occ::way).toList();
            BundleSegment segment = segments.computeIfAbsent(key,
                k -> new BundleSegment(segmentId(k), k, new ArrayList<>(uses.get(k.get(0)).routes)));
            for (int i = start; i < end; i++) {
                Occ o = path.get(i);
                trip.mutableWays().add(new TripWay(o.way(), o.occurrence().memberIndex(), o.linked(), segment,
                    i - start));
            }
            start = end;
        }
    }

    private static String segmentId(List<DirectedWay> ways) {
        long h = 1125899906842597L;
        for (DirectedWay w : ways) {
            h = 31 * h + w.way().getUniqueId();
            h = 31 * h + (w.known() ? w.entry().getUniqueId() : 0);
            h = 31 * h + (w.known() ? w.exit().getUniqueId() : 0);
        }
        return Long.toHexString(h);
    }

    // ------------------------------------------------------------------ lines

    private Line lineOf(Relation route) {
        Relation master = LineColors.routeMaster(route);
        String ref = first(master, route, "ref");
        String operator = first(master, route, "operator");
        String network = first(master, route, "network");
        String key = master != null ? "m" + master.getUniqueId() : "r:" + ref + "|" + operator + "|" + network;
        return lines.computeIfAbsent(key, k -> {
            String refKey = operatorRefKey(master);
            if (refKey == null) {
                refKey = operatorRefKey(route);
            }
            return new Line(k, new LineInfo(master, ref, first(master, route, "name"), operator, network,
                LineColors.explicitColor(route), LineColors.explicitTextColor(route),
                gtfsRouteId(master, route), refKey, refKey == null ? null : first(master, route, refKey)));
        });
    }

    private static String first(Relation master, Relation route, String key) {
        String v = master == null ? null : master.get(key);
        return v != null ? v : route.get(key);
    }

    private static String gtfsRouteId(Relation master, Relation route) {
        String ofMaster = master == null ? null : GtfsFeedTags.ofAnyFeed(master, "gtfs:route_id");
        return ofMaster != null ? ofMaster : GtfsFeedTags.ofAnyFeed(route, "gtfs:route_id");
    }

    private static String operatorRefKey(Relation r) {
        if (r == null) {
            return null;
        }
        return new TreeSet<>(r.keySet()).stream()
            .filter(k -> k.startsWith("ref:") && !"ref:IFOPT".equalsIgnoreCase(k)).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ stops

    private void addVisits(Trip trip, List<StopCall> calls) {
        List<TripWay> ways = trip.mutableWays();
        Map<Integer, Integer> wayIndexByMember = new HashMap<>();
        for (int i = 0; i < ways.size(); i++) {
            wayIndexByMember.putIfAbsent(ways.get(i).memberIndex(), i);
        }
        List<StopVisit> visits = trip.mutableVisits();
        for (int c = 0; c < calls.size(); c++) {
            StopCall call = calls.get(c);
            StopCall pair = c + 1 < calls.size() ? calls.get(c + 1) : null;
            StopCall position = StopRoles.kindOf(call.member()) == StopRoles.Kind.STOP_POSITION ? call : null;
            StopCall platform = StopRoles.kindOf(call.member()) == StopRoles.Kind.PLATFORM ? call : null;
            // a stop_position and its platform listed next to each other are one stop
            if (pair != null && samesStop(call, pair)) {
                if (position == null && StopRoles.kindOf(pair.member()) == StopRoles.Kind.STOP_POSITION) {
                    position = pair;
                } else if (platform == null && StopRoles.kindOf(pair.member()) == StopRoles.Kind.PLATFORM) {
                    platform = pair;
                }
                c++;
            }
            StopCall placedCall = position != null && position.node() != null ? position
                : platform != null && platform.node() != null ? platform : call;
            Node node = placedCall.node();
            Node positionNode = position != null ? position.member().getNode() : null;
            PtStop stop = stopFor(platform == null ? null : platform.member().getMember(), positionNode,
                call.member().getMember());
            int wayIndex = node == null ? -1 : wayIndexByMember.getOrDefault(placedCall.wayMemberIndex(), -1);
            visits.add(visit(stop, call.memberIndex(), ways, wayIndex, wayIndex < 0 ? -1 : placedCall.nodeIndex()));
        }
        snapUnplacedPlatforms(trip);
    }

    private static boolean samesStop(StopCall a, StopCall b) {
        if (a.node() != null && a.node() == b.node() && StopRoles.kindOf(a.member()) != StopRoles.kindOf(b.member())) {
            return true;
        }
        // a platform and a stop_position next to each other: in one stop_area, one name, close, or not downloaded
        return StopRoles.sameStop(a.member(), b.member());
    }

    private static Relation stopArea(OsmPrimitive p) {
        if (p == null) {
            return null;
        }
        for (OsmPrimitive referrer : p.getReferrers()) {
            if (referrer instanceof Relation r && StopUtils.isStopArea(r)) {
                return r;
            }
        }
        return null;
    }

    /** One {@link PtStop} per platform; a stop_position alone is linked to the only platform of its stop_area. */
    private PtStop stopFor(OsmPrimitive platform, Node position, OsmPrimitive member) {
        Relation area = stopArea(platform != null ? platform : position);
        if (platform == null && area != null) {
            List<OsmPrimitive> platforms = area.getMembers().stream().filter(PTStop::isPTPlatform)
                .map(RelationMember::getMember).toList();
            if (platforms.size() == 1) {
                platform = platforms.get(0);
            }
        }
        OsmPrimitive key = platform != null ? platform : position != null ? position : member;
        PtStop stop = stops.get(key);
        if (stop == null && platform != null && position != null) {
            // the stop_position was seen alone before: it is this platform's stop
            PtStop known = stops.get(position);
            if (known != null && known.platform() == null) {
                known.adoptPlatform(platform);
                stops.put(platform, known);
                stop = known;
            }
        }
        if (stop == null) {
            String name = key.getName();
            if (name == null && area != null) {
                name = area.getName();
            }
            stop = new PtStop(platform, position, area, name);
            stops.put(key, stop);
        }
        if (position != null) {
            stop.placeAt(position);
            stops.putIfAbsent(position, stop);
        }
        return stop;
    }

    /** Arrival and departure way of a stop at node {@code nodeIndex} of way {@code wayIndex} of the path. */
    private static StopVisit visit(PtStop stop, int memberIndex, List<TripWay> ways, int wayIndex, int nodeIndex) {
        if (wayIndex < 0 || nodeIndex < 0) {
            return new StopVisit(stop, memberIndex, -1, null, null, null);
        }
        TripWay tw = ways.get(wayIndex);
        List<Node> nodes = pathNodes(tw);
        Node node = nodes.isEmpty() ? null : nodes.get(Math.min(nodeIndex, nodes.size() - 1));
        Way arrival = tw.way().way();
        Way departure = arrival;
        if (!tw.way().known()) {
            // direction unknown: the stop is on this way, whichever way it is travelled
            nodes = List.of();
        }
        if (!nodes.isEmpty() && nodeIndex == nodes.size() - 1 && wayIndex + 1 < ways.size()
            && ways.get(wayIndex + 1).linkedToPrevious()) {
            departure = ways.get(wayIndex + 1).way().way();
        } else if (nodeIndex == 0 && wayIndex > 0 && tw.linkedToPrevious()) {
            arrival = ways.get(wayIndex - 1).way().way();
        }
        if (node != null) {
            stop.placeAt(node.hasTag("public_transport", "stop_position") ? node : null);
        }
        stop.addWay(arrival);
        stop.addWay(departure);
        return new StopVisit(stop, memberIndex, wayIndex, node, arrival, departure);
    }

    /** A place on a way of the path where a stop can be; the lower the cost, the better it fits. */
    private record Spot(int way, int node, double cost) {
    }

    /**
     * Places the stops that {@link ComposedBusRoutes} could not place (e.g. beyond a gap), keeping the order: a
     * stop_position on a node of the path, else a platform within {@link #PLATFORM_SNAP_METRES} of the path, at the
     * nearer node of the closest segment. The distance is to the segment, not to its nodes: on a long way a platform
     * next to the road can be far from every node. Where the path takes a road in both directions, as to a loop and
     * back, the time with the platform on the side that vehicles drive on is better. All stops in a row are placed
     * together, as the best place for one of them can leave none for the next.
     */
    private static void snapUnplacedPlatforms(Trip trip) {
        List<StopVisit> visits = trip.mutableVisits();
        List<TripWay> ways = trip.mutableWays();
        if (ways.isEmpty()) {
            return;
        }
        int lo = 0;
        for (int v = 0; v < visits.size(); v++) {
            if (visits.get(v).placed()) {
                lo = visits.get(v).wayIndex();
                continue;
            }
            int end = v;
            while (end < visits.size() && !visits.get(end).placed()) {
                end++;
            }
            int hi = end < visits.size() ? visits.get(end).wayIndex() : ways.size() - 1;
            List<Map<Integer, Spot>> spots = new ArrayList<>();
            for (int i = v; i < end; i++) {
                spots.add(spots(visits.get(i).stop(), trip, lo, hi));
            }
            Spot[] best = inOrder(spots, lo, hi);
            for (int i = v; i < end; i++) {
                Spot spot = best[i - v];
                if (spot != null) {
                    visits.set(i, visit(visits.get(i).stop(), visits.get(i).memberIndex(), ways, spot.way(), spot.node()));
                }
            }
            v = end - 1;
        }
    }

    /** Returns the best place of the stop on each of the ways from {@code lo} to {@code hi} that it is near to. */
    private static Map<Integer, Spot> spots(PtStop stop, Trip trip, int lo, int hi) {
        List<TripWay> ways = trip.mutableWays();
        Node position = stop.stopPosition();
        LatLon at = stop.platform() == null ? null : center(stop.platform());
        boolean road = !RouteUtils.isRailRoute(trip.relation());
        // looked up once for the stop, and only if a way is near: it takes longer than the rest
        Boolean rightHand = null;
        Map<Integer, Spot> found = new HashMap<>();
        for (int w = lo; w <= hi; w++) {
            TripWay tw = ways.get(w);
            BBox box = tw.way().way().getBBox();
            if (!isNear(at, box) && (position == null || !position.isLatLonKnown() || !box.bounds(position.getCoor()))) {
                continue;
            }
            List<Node> nodes = pathNodes(tw);
            Spot best = null;
            for (int i = 0; i < nodes.size(); i++) {
                Node n = nodes.get(i);
                Node m = i + 1 < nodes.size() ? nodes.get(i + 1) : null;
                if (!n.isLatLonKnown()) {
                    continue;
                }
                double metres = Double.POSITIVE_INFINITY;
                int node = i;
                if (n == position) {
                    metres = 0;
                } else if (at != null && m != null && m.isLatLonKnown()
                        && isNear(at, Math.min(n.lat(), m.lat()), Math.max(n.lat(), m.lat()),
                            Math.min(n.lon(), m.lon()), Math.max(n.lon(), m.lon()))) {
                    metres = GeometryUtils.segmentMetres(at, n.getCoor(), m.getCoor());
                    node = at.greatCircleDistance(n.getCoor()) <= at.greatCircleDistance(m.getCoor()) ? i : i + 1;
                }
                if (metres >= PLATFORM_SNAP_METRES) {
                    continue;
                }
                double cost = metres;
                int segment = m != null ? i : i - 1;
                if (road && at != null && segment >= 0 && nodes.get(segment).isLatLonKnown() && nodes.get(segment + 1).isLatLonKnown()) {
                    if (rightHand == null) {
                        rightHand = TrafficSide.isRightHand(at);
                    }
                    if (TrafficSide.of(nodes.get(segment).getCoor(), nodes.get(segment + 1).getCoor(), at, rightHand) < 0
                            && isDrivenBothWays(ways, tw, lo, hi)) {
                        cost += PLATFORM_SNAP_METRES;
                    }
                }
                // the place of a stop_position is known: a platform nearer to another node does not change that
                boolean known = n == position;
                if (best == null || (known && nodes.get(best.node()) != position)
                    || (cost < best.cost() && (known || nodes.get(best.node()) != position))) {
                    best = new Spot(w, node, cost);
                }
            }
            if (best != null) {
                found.put(w, best);
            }
        }
        if (position != null && found.values().stream().anyMatch(s -> pathNodes(ways.get(s.way())).get(s.node()) == position)) {
            found.values().removeIf(s -> pathNodes(ways.get(s.way())).get(s.node()) != position);
        }
        return found;
    }

    private static boolean isNear(LatLon at, BBox box) {
        return at != null && box.isValid() && isNear(at, box.getMinLat(), box.getMaxLat(), box.getMinLon(), box.getMaxLon());
    }

    /**
     * Tells quickly, without a distance on the globe, whether something in this box can be within
     * {@link #PLATFORM_SNAP_METRES}. Of the many ways of a route only a few are near to a stop.
     */
    private static boolean isNear(LatLon at, double minLat, double maxLat, double minLon, double maxLon) {
        double lonMargin = SNAP_DEGREES / Math.max(0.01, Math.cos(Math.toRadians(at.lat())));
        return at.lat() >= minLat - SNAP_DEGREES && at.lat() <= maxLat + SNAP_DEGREES
            && at.lon() >= minLon - lonMargin && at.lon() <= maxLon + lonMargin;
    }

    private static boolean isDrivenBothWays(List<TripWay> ways, TripWay tw, int lo, int hi) {
        if (!tw.way().known()) {
            return false;
        }
        for (int i = lo; i <= hi; i++) {
            DirectedWay other = ways.get(i).way();
            if (other.way() == tw.way().way() && other.known() && other.forward() != tw.way().forward()) {
                return true;
            }
        }
        return false;
    }

    /** Returns a place for each stop, none before that of the stop before it, so that together they cost least. */
    private static Spot[] inOrder(List<Map<Integer, Spot>> spots, int lo, int hi) {
        int n = spots.size();
        // cost[i][w]: of the stops from i on, if they are on the ways from lo + w on
        double[][] cost = new double[n + 1][hi - lo + 2];
        for (int i = n - 1; i >= 0; i--) {
            cost[i][hi - lo + 1] = NOT_PLACED_COST + cost[i + 1][hi - lo + 1];
            for (int w = hi - lo; w >= 0; w--) {
                Spot spot = spots.get(i).get(lo + w);
                double here = spot == null ? Double.POSITIVE_INFINITY : spot.cost() + cost[i + 1][w];
                cost[i][w] = Math.min(Math.min(here, NOT_PLACED_COST + cost[i + 1][w]), cost[i][w + 1]);
            }
        }
        Spot[] out = new Spot[n];
        int from = 0;
        for (int i = 0; i < n; i++) {
            for (int w = from; w <= hi - lo; w++) {
                Spot spot = spots.get(i).get(lo + w);
                if (spot != null && spot.cost() + cost[i + 1][w] <= cost[i][from] + 1e-6) {
                    out[i] = spot;
                    from = w;
                    break;
                }
            }
        }
        return out;
    }

    /** Returns the way's nodes in the direction of travel, or in its own order if that is unknown. */
    private static List<Node> pathNodes(TripWay tw) {
        return tw.way().known() ? tw.way().nodes() : tw.way().way().getNodes();
    }

    private static LatLon center(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.isLatLonKnown() ? n.getCoor() : null;
        }
        BBox box = p.getBBox();
        return box != null && box.isValid() ? box.getCenter() : null;
    }

    // ------------------------------------------------------------------ legs

    private static void addLegs(Trip trip) {
        List<TripWay> ways = trip.mutableWays();
        List<StopVisit> placed = trip.mutableVisits().stream().filter(StopVisit::placed).toList();
        for (int i = 0; i + 1 < placed.size(); i++) {
            StopVisit a = placed.get(i);
            StopVisit b = placed.get(i + 1);
            int start = departureIndex(a, ways);
            int end = arrivalIndex(b, ways);
            List<SegmentSpan> spans = new ArrayList<>();
            boolean gap = false;
            if (start <= end) {
                for (int w = start; w <= end; w++) {
                    TripWay tw = ways.get(w);
                    if (!tw.way().known() || (w > start && !tw.linkedToPrevious())) {
                        gap = true;
                    }
                    SegmentSpan last = spans.isEmpty() ? null : spans.get(spans.size() - 1);
                    if (last != null && last.segment() == tw.segment() && last.to() + 1 == tw.indexInSegment()) {
                        spans.set(spans.size() - 1, new SegmentSpan(last.segment(), last.from(), tw.indexInSegment()));
                    } else {
                        spans.add(new SegmentSpan(tw.segment(), tw.indexInSegment(), tw.indexInSegment()));
                    }
                }
            }
            trip.mutableLegs().add(new Leg(trip, a, b, start <= end ? start : -1, start <= end ? end : -1,
                List.copyOf(spans), gap));
        }
    }

    private static int departureIndex(StopVisit v, List<TripWay> ways) {
        return v.departureWay() != v.arrivalWay() ? v.wayIndex() + (isExit(v, ways) ? 1 : 0) : v.wayIndex();
    }

    private static int arrivalIndex(StopVisit v, List<TripWay> ways) {
        return v.departureWay() != v.arrivalWay() && !isExit(v, ways) ? v.wayIndex() - 1 : v.wayIndex();
    }

    /** Returns whether the visit's node is the exit of its way (rather than the entry of it). */
    private static boolean isExit(StopVisit v, List<TripWay> ways) {
        DirectedWay w = ways.get(v.wayIndex()).way();
        return w.known() && v.node() == w.exit();
    }
}
