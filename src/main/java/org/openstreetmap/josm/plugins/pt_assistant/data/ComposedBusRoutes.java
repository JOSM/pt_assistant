// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType.Direction;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/**
 * A snapshot of directional bus routes composed from shared paths and individual ways.
 * The source relation members are retained for lossless expansion.
 */
public final class ComposedBusRoutes {
    private static final ComposedBusRoutes EMPTY = new ComposedBusRoutes(Collections.emptyList(), Collections.emptyList());
    private static final Map<DataSet, DatasetSnapshot> DATASET_CACHE = new WeakHashMap<>();

    private final List<Route> routes;
    private final List<Subroute> subroutes;

    private ComposedBusRoutes(List<Route> routes, Collection<Subroute> subroutes) {
        this.routes = List.copyOf(routes);
        this.subroutes = List.copyOf(subroutes);
    }

    /** Return a cached snapshot for {@code data}, rebuilding only when the dataset has changed. */
    public static ComposedBusRoutes forDataSet(DataSet data) {
        if (data == null) {
            return EMPTY;
        }
        DatasetSnapshot snapshot;
        synchronized (DATASET_CACHE) {
            snapshot = DATASET_CACHE.computeIfAbsent(data, DatasetSnapshot::new);
        }
        return snapshot.get(data);
    }

    public List<Route> routes() {
        return routes;
    }

    public List<Subroute> subroutes() {
        return subroutes;
    }

    private static final class DatasetSnapshot {
        private final AtomicLong version = new AtomicLong();
        private long builtVersion = -1;
        /** Soft, not weak: each garbage collection would have it built again. */
        private SoftReference<ComposedBusRoutes> cached = new SoftReference<>(null);

        private DatasetSnapshot(DataSet data) {
            data.addDataSetListener(new DataSetListenerAdapter(event -> version.incrementAndGet()));
        }

        private synchronized ComposedBusRoutes get(DataSet data) {
            long current = version.get();
            ComposedBusRoutes model = cached.get();
            if (model == null || current != builtVersion) {
                model = build(data.getRelations());
                cached = new SoftReference<>(model);
                builtVersion = current;
            }
            return model;
        }
    }

    /** Build from the loaded bus route relations of one dataset. */
    public static ComposedBusRoutes build(Collection<Relation> relations) {
        return build(relations, false, false);
    }

    /** Build from all public-transport route relations (bus, tram, subway, train, etc.). */
    public static ComposedBusRoutes buildAllPtRoutes(Collection<Relation> relations) {
        return build(relations, false, true);
    }

    /**
     * Build from loaded route relations, optionally including non-PT modes
     * ({@code bicycle}, {@code foot}, {@code horse}) for geographic rendering.
     */
    public static ComposedBusRoutes buildForPainting(Collection<Relation> relations, boolean includeNonPtRoutes) {
        return build(relations, includeNonPtRoutes, false);
    }

    private static ComposedBusRoutes build(Collection<Relation> relations, boolean includeNonPtRoutes, boolean allPtModes) {
        Map<Relation, List<RelationMember>> membersByRoute = new LinkedHashMap<>();
        Map<Relation, List<WayOccurrence>> waysByRoute = new LinkedHashMap<>();
        Map<DirectedWay, Uses> uses = new HashMap<>();
        WayConnectionTypeCalculator calculator = new WayConnectionTypeCalculator();
        for (Relation relation : relations) {
            boolean isBus = RouteUtils.isBusRoute(relation);
            // the modes that have always been composed: ferry and railway too, which RouteUtils.isPTRoute leaves out
            boolean isOtherPt = allPtModes && (RouteUtils.isPTRoute(relation) || relation.hasTag("route", "ferry", "railway"));
            boolean isNonPt = includeNonPtRoutes && relation.hasTag("route", "bicycle", "foot", "horse");
            if (relation.isIncomplete() || !relation.hasTag("type", "route") || (!isBus && !isOtherPt && !isNonPt)
                    || membersByRoute.containsKey(relation)) {
                continue;
            }
            List<RelationMember> members = List.copyOf(relation.getMembers());
            membersByRoute.put(relation, members);
            List<WayOccurrence> ways = readWays(members, calculator);
            waysByRoute.put(relation, ways);
            for (int i = 0; i < ways.size(); i++) {
                WayOccurrence current = ways.get(i);
                if (current.key == null) {
                    continue;
                }
                Uses use = uses.computeIfAbsent(current.key, key -> new Uses());
                use.routes.add(relation);
                use.count++;
                if (i + 1 < ways.size() && current.connectsTo(ways.get(i + 1))) {
                    use.successors.merge(ways.get(i + 1).key, 1, Integer::sum);
                }
            }
        }

        // Join two ways only when every occurrence of either way participates in that join.
        Map<DirectedWay, DirectedWay> sharedJoins = new HashMap<>();
        uses.forEach((way, use) -> {
            if (use.routes.size() < 2) {
                return;
            }
            use.successors.forEach((next, count) -> {
                if (count == use.count && count == uses.get(next).count) {
                    sharedJoins.put(way, next);
                }
            });
        });

        Map<List<DirectedWay>, Subroute> subroutes = new LinkedHashMap<>();
        List<Route> routes = new ArrayList<>();
        waysByRoute.forEach((relation, ways) -> {
            List<RelationMember> members = membersByRoute.get(relation);
            List<PathEntry> path = composePath(ways, sharedJoins, subroutes);
            Set<Integer> sharedMembers = new LinkedHashSet<>();
            for (PathEntry entry : path) {
                if (entry.subroute != null) {
                    entry.ways.forEach(way -> sharedMembers.add(way.memberIndex));
                }
            }
            List<StopCall> calls = readStops(members, ways, sharedMembers);
            Route route = new Route(relation, members, path, calls);
            routes.add(route);
            Map<Integer, List<StopCall>> callsByWay = new HashMap<>();
            for (StopCall call : calls) {
                if (call.node() != null) {
                    callsByWay.computeIfAbsent(call.wayMemberIndex(), index -> new ArrayList<>()).add(call);
                }
            }
            for (PathEntry entry : path) {
                if (entry.subroute != null) {
                    entry.subroute.addUse(route, entry, callsByWay);
                }
            }
        });
        subroutes.values().forEach(Subroute::orderStops);
        return new ComposedBusRoutes(routes, subroutes.values());
    }

    private static List<WayOccurrence> readWays(List<RelationMember> members,
            WayConnectionTypeCalculator calculator) {
        List<WayOccurrence> ways = new ArrayList<>();
        List<RelationMember> run = new ArrayList<>();
        int firstIndex = 0;
        for (int index = 0; index < members.size(); index++) {
            RelationMember member = members.get(index);
            if (member.isWay() && !PTStop.isPTStop(member)) {
                if (run.isEmpty()) {
                    firstIndex = index;
                }
                run.add(member);
            } else {
                appendRun(ways, run, firstIndex, calculator);
                run.clear();
            }
        }
        appendRun(ways, run, firstIndex, calculator);
        return ways;
    }

    private static void appendRun(List<WayOccurrence> ways, List<RelationMember> run, int firstIndex,
            WayConnectionTypeCalculator calculator) {
        if (run.isEmpty()) {
            return;
        }
        List<WayConnectionType> links = calculator.updateLinks(run);
        for (int i = 0; i < run.size(); i++) {
            Way way = run.get(i).getWay();
            WayConnectionType link = links.get(i);
            List<Node> nodes = new ArrayList<>();
            if (!way.isIncomplete() && (link.direction == Direction.FORWARD || link.direction == Direction.BACKWARD)
                    && (link.linkPrev || link.linkNext || way.isOneway() != 0)) {
                nodes.addAll(way.getNodes());
                if (link.direction == Direction.BACKWARD) {
                    Collections.reverse(nodes);
                }
            } else if (way.isClosed() && way.hasTag("junction", "roundabout") && !way.hasTag("oneway", "no")
                    && i > 0 && i < run.size() - 1 && link.linkPrev && link.linkNext) {
                nodes.addAll(roundaboutArc(way, run.get(i - 1).getWay(), run.get(i + 1).getWay()));
            }
            ways.add(new WayOccurrence(run.get(i), firstIndex + i, nodes, link.linkPrev));
        }
    }

    private static List<Node> roundaboutArc(Way roundabout, Way incoming, Way outgoing) {
        List<Node> ring = new ArrayList<>(roundabout.getNodes());
        ring.remove(ring.size() - 1);
        if (roundabout.isOneway() == -1) {
            Collections.reverse(ring);
        }
        int start = roundaboutJunction(ring, incoming);
        int end = roundaboutJunction(ring, outgoing);
        List<Node> arc = new ArrayList<>();
        if (start >= 0 && end >= 0 && start != end) {
            for (int i = start; i != end; i = (i + 1) % ring.size()) {
                arc.add(ring.get(i));
            }
            arc.add(ring.get(end));
        }
        return arc;
    }

    private static int roundaboutJunction(List<Node> ring, Way approach) {
        int first = ring.indexOf(approach.firstNode());
        int last = ring.indexOf(approach.lastNode());
        if (first >= 0 && last >= 0 && first != last) {
            return -1;
        }
        return Math.max(first, last);
    }

    private static List<PathEntry> composePath(List<WayOccurrence> ways, Map<DirectedWay, DirectedWay> sharedJoins,
            Map<List<DirectedWay>, Subroute> subroutes) {
        List<PathEntry> path = new ArrayList<>();
        for (int start = 0; start < ways.size();) {
            int end = start + 1;
            while (end < ways.size() && ways.get(end - 1).connectsTo(ways.get(end))
                    && ways.get(end).key.equals(sharedJoins.get(ways.get(end - 1).key))) {
                end++;
            }
            List<WayOccurrence> section = ways.subList(start, end);
            Subroute subroute = null;
            if (section.size() > 1) {
                List<DirectedWay> key = new ArrayList<>();
                section.forEach(way -> key.add(way.key));
                subroute = subroutes.computeIfAbsent(key, ignored -> new Subroute(section));
            }
            path.add(new PathEntry(section, subroute));
            start = end;
        }
        return path;
    }

    private static List<StopCall> readStops(List<RelationMember> members, List<WayOccurrence> ways,
            Set<Integer> sharedMembers) {
        Map<Node, List<Location>> locations = new HashMap<>();
        int position = 0;
        for (int wayIndex = 0; wayIndex < ways.size(); wayIndex++) {
            WayOccurrence way = ways.get(wayIndex);
            for (int nodeIndex = 0; nodeIndex < way.nodes.size(); nodeIndex++) {
                if (nodeIndex == 0 && wayIndex > 0 && ways.get(wayIndex - 1).connectsTo(way)
                        && !preferOutgoing(ways.get(wayIndex - 1), way, sharedMembers)) {
                    continue;
                }
                if (nodeIndex == way.nodes.size() - 1 && wayIndex + 1 < ways.size()
                        && way.connectsTo(ways.get(wayIndex + 1))
                        && preferOutgoing(way, ways.get(wayIndex + 1), sharedMembers)) {
                    continue;
                }
                Node node = way.nodes.get(nodeIndex);
                locations.computeIfAbsent(node, ignored -> new ArrayList<>())
                        .add(new Location(node, way.memberIndex, nodeIndex, position++));
            }
        }
        List<StopCall> calls = new ArrayList<>();
        List<List<Location>> options = new ArrayList<>();
        for (int index = 0; index < members.size(); index++) {
            RelationMember member = members.get(index);
            // a member that is not downloaded is a stop by its role: it still takes its number
            if (StopRoles.kindOf(member) != null) {
                calls.add(new StopCall(member, index, null));
                options.add(stopLocations(members, index, locations));
            }
        }
        List<Location> earliest = matchInOrder(options, false);
        List<Location> latest = matchInOrder(options, true);
        for (int i = 0; i < calls.size(); i++) {
            Location location = earliest.get(i);
            if (location != null && location == latest.get(i)) {
                StopCall call = calls.get(i);
                calls.set(i, new StopCall(call.member, call.memberIndex, location));
            }
        }
        return calls;
    }

    // Attribute a join to one way, preferring the shared subroute at its boundary.
    private static boolean preferOutgoing(WayOccurrence incoming, WayOccurrence outgoing, Set<Integer> sharedMembers) {
        return !sharedMembers.contains(incoming.memberIndex) && sharedMembers.contains(outgoing.memberIndex);
    }

    private static List<Location> stopLocations(List<RelationMember> members, int index, Map<Node, List<Location>> locations) {
        RelationMember member = members.get(index);
        if (member.getMember().isIncomplete()) {
            return new ArrayList<>();
        }
        if (member.isNode() && locations.containsKey(member.getNode())) {
            return locations.get(member.getNode());
        }
        Set<Location> candidates = new LinkedHashSet<>();
        if (PTStop.isPTPlatform(member)) {
            for (OsmPrimitive parent : member.getMember().getReferrers(true)) {
                if (parent instanceof Relation r && StopUtils.isStopArea(r)) {
                    for (RelationMember stop : r.getMembers()) {
                        if (PTStop.isPTStopPosition(stop)) {
                            candidates.addAll(locations.getOrDefault(stop.getNode(), Collections.emptyList()));
                        }
                    }
                }
            }
            if (candidates.isEmpty() && index > 0) {
                RelationMember previous = members.get(index - 1);
                String name = member.getMember().getName();
                if (PTStop.isPTStopPosition(previous) && name != null
                        && name.equalsIgnoreCase(previous.getMember().getName())
                        && member.getRole().replaceFirst("^platform", "stop").equals(previous.getRole())) {
                    candidates.addAll(locations.getOrDefault(previous.getNode(), Collections.emptyList()));
                }
            }
        }
        List<Location> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparingInt(location -> location.position));
        return ordered;
    }

    private static List<Location> matchInOrder(List<List<Location>> options, boolean reverse) {
        List<Location> matches = new ArrayList<>(Collections.nCopies(options.size(), null));
        int boundary = reverse ? Integer.MAX_VALUE : -1;
        for (int step = 0; step < options.size(); step++) {
            int index = reverse ? options.size() - 1 - step : step;
            List<Location> candidates = options.get(index);
            for (int attempt = 0; attempt < candidates.size(); attempt++) {
                Location location = candidates.get(reverse ? candidates.size() - 1 - attempt : attempt);
                if (reverse ? location.position <= boundary : location.position >= boundary) {
                    matches.set(index, location);
                    boundary = location.position;
                    break;
                }
            }
        }
        return matches;
    }

    private static final class Uses {
        private final Set<Relation> routes = new LinkedHashSet<>();
        private final Map<DirectedWay, Integer> successors = new HashMap<>();
        private int count;
    }

    private static final class DirectedWay {
        private final Way way;
        private final Node first;
        private final Node second;
        private final Node last;
        private final int size;
        private final int hashCode;

        private DirectedWay(Way way, List<Node> nodes) {
            this.way = way;
            this.size = nodes.size();
            this.first = nodes.get(0);
            this.second = nodes.get(1);
            this.last = nodes.get(size - 1);
            this.hashCode = Objects.hash(way, first, second, last, size);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof DirectedWay directed)) {
                return false;
            }
            return hashCode == directed.hashCode && size == directed.size
                    && way.equals(directed.way) && first.equals(directed.first)
                    && second.equals(directed.second) && last.equals(directed.last);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class Location {
        private final Node node;
        private final int wayMemberIndex;
        private final int nodeIndex;
        private final int position;

        private Location(Node node, int wayMemberIndex, int nodeIndex, int position) {
            this.node = node;
            this.wayMemberIndex = wayMemberIndex;
            this.nodeIndex = nodeIndex;
            this.position = position;
        }
    }

    public static final class Route {
        private final Relation relation;
        private final List<RelationMember> members;
        private final List<PathEntry> path;
        private final List<StopCall> stops;

        private Route(Relation relation, List<RelationMember> members, List<PathEntry> path, List<StopCall> stops) {
            this.relation = relation;
            this.members = List.copyOf(members);
            this.path = List.copyOf(path);
            this.stops = List.copyOf(stops);
        }

        public Relation relation() {
            return relation;
        }

        public List<PathEntry> path() {
            return path;
        }

        public List<StopCall> stops() {
            return stops;
        }

        /** Expand shared and inline ways into the original member positions. */
        public List<RelationMember> expandMembers() {
            List<RelationMember> expanded = new ArrayList<>(members);
            for (PathEntry entry : path) {
                for (int i = 0; i < entry.ways.size(); i++) {
                    WayOccurrence occurrence = entry.ways.get(i);
                    Way way = entry.subroute == null ? occurrence.way() : entry.subroute.ways.get(i);
                    expanded.set(occurrence.memberIndex, new RelationMember(occurrence.member.getRole(), way));
                }
            }
            return expanded;
        }
    }

    public static final class PathEntry {
        private final List<WayOccurrence> ways;
        private final Subroute subroute;

        private PathEntry(List<WayOccurrence> ways, Subroute subroute) {
            this.ways = List.copyOf(ways);
            this.subroute = subroute;
        }

        public List<WayOccurrence> ways() {
            return ways;
        }

        public Subroute subroute() {
            return subroute;
        }
    }

    public static final class WayOccurrence {
        private final RelationMember member;
        private final int memberIndex;
        private final List<Node> nodes;
        private final DirectedWay key;
        private final boolean linkedToPrevious;

        private WayOccurrence(RelationMember member, int memberIndex, List<Node> nodes, boolean linkedToPrevious) {
            this.member = member;
            this.memberIndex = memberIndex;
            this.nodes = Collections.unmodifiableList(nodes);
            this.key = nodes.size() < 2 ? null : new DirectedWay(member.getWay(), this.nodes);
            this.linkedToPrevious = linkedToPrevious;
        }

        public Way way() {
            return member.getWay();
        }

        public int memberIndex() {
            return memberIndex;
        }

        public List<Node> nodes() {
            return nodes;
        }

        /** Returns whether {@code next} directly follows this way on the route, joined at this way's exit node. */
        public boolean connectsTo(WayOccurrence next) {
            return key != null && next.key != null && next.linkedToPrevious
                    && memberIndex + 1 == next.memberIndex && nodes.get(nodes.size() - 1).equals(next.nodes.get(0));
        }
    }

    public static final class StopCall {
        private final RelationMember member;
        private final int memberIndex;
        private final Location location;

        private StopCall(RelationMember member, int memberIndex, Location location) {
            this.member = member;
            this.memberIndex = memberIndex;
            this.location = location;
        }

        public RelationMember member() {
            return member;
        }

        public int memberIndex() {
            return memberIndex;
        }

        public Node node() {
            return location == null ? null : location.node;
        }

        public int wayMemberIndex() {
            return location == null ? -1 : location.wayMemberIndex;
        }

        public int nodeIndex() {
            return location == null ? -1 : location.nodeIndex;
        }
    }

    public static final class Subroute {
        private final List<Way> ways;
        private final List<Node> nodes;
        private final List<SubrouteUse> uses = new ArrayList<>();
        private final List<ServedStop> servedStops = new ArrayList<>();

        private Subroute(List<WayOccurrence> section) {
            List<Way> geometry = new ArrayList<>();
            List<Node> path = new ArrayList<>();
            for (WayOccurrence occurrence : section) {
                geometry.add(occurrence.way());
                path.addAll(occurrence.nodes.subList(path.isEmpty() ? 0 : 1, occurrence.nodes.size()));
            }
            ways = Collections.unmodifiableList(geometry);
            nodes = Collections.unmodifiableList(path);
        }

        public List<Way> ways() {
            return ways;
        }

        public List<Node> nodes() {
            return nodes;
        }

        public List<SubrouteUse> uses() {
            return Collections.unmodifiableList(uses);
        }

        public List<ServedStop> servedStops() {
            return Collections.unmodifiableList(servedStops);
        }

        private void addUse(Route route, PathEntry entry, Map<Integer, List<StopCall>> callsByWay) {
            uses.add(new SubrouteUse(route, entry));
            for (int offset = 0; offset < entry.ways.size(); offset++) {
                for (StopCall call : callsByWay.getOrDefault(entry.ways.get(offset).memberIndex, Collections.emptyList())) {
                    servedStops.add(new ServedStop(route, entry, call, offset));
                }
            }
        }

        private void orderStops() {
            servedStops.sort(Comparator.comparingInt(ServedStop::wayOffset)
                    .thenComparingInt(stop -> stop.call.nodeIndex()));
        }
    }

    public static final class SubrouteUse {
        private final Route route;
        private final PathEntry entry;

        private SubrouteUse(Route route, PathEntry entry) {
            this.route = route;
            this.entry = entry;
        }

        public Route route() {
            return route;
        }

        public PathEntry entry() {
            return entry;
        }
    }

    public static final class ServedStop {
        private final Route route;
        private final PathEntry use;
        private final StopCall call;
        private final int wayOffset;

        private ServedStop(Route route, PathEntry use, StopCall call, int wayOffset) {
            this.route = route;
            this.use = use;
            this.call = call;
            this.wayOffset = wayOffset;
        }

        public Route route() {
            return route;
        }

        public PathEntry use() {
            return use;
        }

        public StopCall call() {
            return call;
        }

        public int wayOffset() {
            return wayOffset;
        }
    }
}
