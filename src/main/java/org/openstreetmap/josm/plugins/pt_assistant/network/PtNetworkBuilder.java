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
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/** Builds a {@link PtNetwork} on top of {@link ComposedBusRoutes} (directions of travel and stop placement). */
final class PtNetworkBuilder {

    /** A platform without a placed stop_position is put on the nearest node of the path within this distance. */
    static final double PLATFORM_SNAP_METRES = 30;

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
                first(master, route, "gtfs:route_id"), refKey, refKey == null ? null : first(master, route, refKey)));
        });
    }

    private static String first(Relation master, Relation route, String key) {
        String v = master == null ? null : master.get(key);
        return v != null ? v : route.get(key);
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
            StopCall position = PTStop.isPTStopPosition(call.member()) ? call : null;
            StopCall platform = PTStop.isPTPlatform(call.member()) ? call : null;
            // a stop_position and its platform listed next to each other are one stop
            if (pair != null && samesStop(call, pair)) {
                if (position == null && PTStop.isPTStopPosition(pair.member())) {
                    position = pair;
                } else if (platform == null && PTStop.isPTPlatform(pair.member())) {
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
        boolean pair = PTStop.isPTStopPosition(a.member()) && PTStop.isPTPlatform(b.member())
            || PTStop.isPTPlatform(a.member()) && PTStop.isPTStopPosition(b.member());
        if (!pair) {
            return false;
        }
        if (a.node() != null && a.node() == b.node()) {
            return true;
        }
        Relation areaA = stopArea(a.member().getMember());
        if (areaA != null && areaA == stopArea(b.member().getMember())) {
            return true;
        }
        String na = a.member().getMember().getName();
        return na != null && na.equalsIgnoreCase(b.member().getMember().getName());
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

    /**
     * Places the stops that {@link ComposedBusRoutes} could not place (e.g. beyond a gap), keeping the order: a
     * stop_position on a node of the path, else a platform within {@link #PLATFORM_SNAP_METRES} of the path, at the
     * nearer node of the closest segment. The distance is to the segment, not to its nodes: on a long way a platform
     * next to the road can be far from every node.
     */
    private static void snapUnplacedPlatforms(Trip trip) {
        List<StopVisit> visits = trip.mutableVisits();
        List<TripWay> ways = trip.mutableWays();
        for (int v = 0; v < visits.size(); v++) {
            StopVisit visit = visits.get(v);
            if (visit.placed() || ways.isEmpty()) {
                continue;
            }
            Node position = visit.stop().stopPosition();
            LatLon at = visit.stop().platform() == null ? null : center(visit.stop().platform());
            if (position == null && at == null) {
                continue;
            }
            int lo = 0;
            for (int p = v - 1; p >= 0; p--) {
                if (visits.get(p).placed()) {
                    lo = visits.get(p).wayIndex();
                    break;
                }
            }
            int hi = ways.size() - 1;
            for (int n = v + 1; n < visits.size(); n++) {
                if (visits.get(n).placed()) {
                    hi = visits.get(n).wayIndex();
                    break;
                }
            }
            double best = PLATFORM_SNAP_METRES;
            int bestWay = -1;
            int bestNode = -1;
            for (int w = lo; w <= hi; w++) {
                List<Node> nodes = pathNodes(ways.get(w));
                for (int i = 0; i < nodes.size(); i++) {
                    Node n = nodes.get(i);
                    if (n == position && best >= 0) {
                        best = -1;
                        bestWay = w;
                        bestNode = i;
                    } else if (at != null && best >= 0 && n.isLatLonKnown()) {
                        double d = at.greatCircleDistance(n.getCoor());
                        if (d < best) {
                            best = d;
                            bestWay = w;
                            bestNode = i;
                        }
                        Node m = i + 1 < nodes.size() ? nodes.get(i + 1) : null;
                        if (m != null && m.isLatLonKnown()) {
                            double ds = segmentMetres(at, n.getCoor(), m.getCoor());
                            if (ds < best) {
                                best = ds;
                                bestWay = w;
                                bestNode = at.greatCircleDistance(n.getCoor()) <= at.greatCircleDistance(m.getCoor())
                                    ? i : i + 1;
                            }
                        }
                    }
                }
            }
            if (bestWay >= 0) {
                visits.set(v, visit(visit.stop(), visit.memberIndex(), ways, bestWay, bestNode));
            }
        }
    }

    /** @return the distance in metres from {@code p} to the segment {@code a}-{@code b} */
    static double segmentMetres(LatLon p, LatLon a, LatLon b) {
        double scale = Math.cos(Math.toRadians(p.lat()));
        double dx = (b.lon() - a.lon()) * scale;
        double dy = b.lat() - a.lat();
        double lenSq = dx * dx + dy * dy;
        double t = lenSq == 0 ? 0
            : Math.max(0, Math.min(1, ((p.lon() - a.lon()) * scale * dx + (p.lat() - a.lat()) * dy) / lenSq));
        return p.greatCircleDistance(new LatLon(a.lat() + t * (b.lat() - a.lat()), a.lon() + t * (b.lon() - a.lon())));
    }

    /** @return the way's nodes in the direction of travel, or in its own order if that is unknown */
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
                    if (!tw.way().known() || w > start && !tw.linkedToPrevious()) {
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

    /** @return whether the visit's node is the exit of its way (rather than the entry of it) */
    private static boolean isExit(StopVisit v, List<TripWay> ways) {
        DirectedWay w = ways.get(v.wayIndex()).way();
        return w.known() && v.node() == w.exit();
    }
}
