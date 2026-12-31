// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.stream.Collectors;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeNodesCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;
import org.openstreetmap.josm.tools.Geometry;

/**
 * The part of a road, railway or waterway between two points, over as many ways as it takes. It can get a tag of its
 * own: the ways are then split at the two points.
 *
 * <p>Where the stretch has a bus bay already, one on the other side is added to it.
 */
final class RoadStretch {
    static final String BRIDGE = "bridge";
    static final String BUS_BAY = "bus_bay";
    static final String TRAFFIC_CALMING = "traffic_calming";
    static final String TUNNEL = "tunnel";
    static final String LEFT = "left";
    static final String RIGHT = "right";
    static final String BOTH = "both";

    /** A stop this near to the stretch makes it likely that a bus bay is meant. */
    private static final double STOP_METRES = 25;
    /** How much longer than the straight line between the points the stretch may be. */
    private static final double MAX_DETOUR = 3;
    private static final double MAX_DETOUR_METRES = 200;
    private static final String LAYER = "layer";
    private static final List<String> KINDS = List.of("waterway", "railway", "highway");

    /**
     * One of the two points.
     *
     * @param way the way it is on
     * @param node its node; this is not in the data set yet if the point is not at an existing node
     * @param a the node before it on the way, or null if it is at an existing node
     * @param b the node after it on the way, or null if it is at an existing node
     */
    record End(Way way, Node node, Node a, Node b) {
        boolean isNew() {
            return a != null;
        }

        boolean isOn(Node n1, Node n2) {
            return isNew() && ((a == n1 && b == n2) || (a == n2 && b == n1));
        }

        private boolean isStillThere() {
            return way.isUsable() && (isNew() ? segments(way).stream().anyMatch(s -> isOn(s.get(0), s.get(1)))
                : node.isUsable() && way.containsNode(node));
        }
    }

    /**
     * The part of the stretch on one way.
     *
     * @param way the way
     * @param nodes the nodes from the first point to the second; at least two
     */
    record Piece(Way way, List<Node> nodes) {
        /** Returns whether the way runs from the first point to the second. */
        boolean isForward() {
            List<Node> ofWay = way.getNodes();
            // the first and the last node of the stretch may be new: any two that the way has will do
            List<Node> known = nodes.stream().filter(n -> n.getDataSet() != null && ofWay.contains(n)).toList();
            if (known.size() >= 2) {
                int next = ofWay.indexOf(known.get(0)) + 1;
                return next < ofWay.size() && ofWay.get(next) == known.get(1);
            }
            Node[] segment = {null, null};
            double nearest = Double.MAX_VALUE;
            LatLon middle = nodes.get(0).getCoor().getCenter(nodes.get(1).getCoor());
            for (List<Node> s : segments(way)) {
                double d = GeometryUtils.segmentMetres(middle, s.get(0).getCoor(), s.get(1).getCoor());
                if (d < nearest) {
                    nearest = d;
                    segment[0] = s.get(0);
                    segment[1] = s.get(1);
                }
            }
            double[] along = GeometryUtils.eastNorthMetres(segment[0].getCoor(), segment[1].getCoor());
            double[] here = GeometryUtils.eastNorthMetres(nodes.get(0).getCoor(), nodes.get(1).getCoor());
            return along[0] * here[0] + along[1] * here[1] >= 0;
        }
    }

    /**
     * What the stretch probably is.
     *
     * @param key the key of its tag
     * @param sides the values for a bus bay, the likely one first
     */
    record Proposal(String key, List<String> sides) {
    }

    /**
     * The result of {@link #tag}.
     *
     * @param command the change, which is not in the data yet
     * @param ways the ways of the stretch once the command is executed
     */
    record Edit(Command command, List<Way> ways) {
    }

    /** A place on the way to the second point. */
    private record Step(Node node, Way way, Step previous, double metres) {
    }

    private final End from;
    private final End to;
    private final List<Piece> pieces;

    private RoadStretch(End from, End to, List<Piece> pieces) {
        this.from = from;
        this.to = to;
        this.pieces = pieces;
    }

    List<Piece> pieces() {
        return pieces;
    }

    /** Returns whether the ways do not all run in the same direction, so that left and right depend on the way. */
    boolean hasMixedDirections() {
        return pieces.stream().map(Piece::isForward).distinct().count() > 1;
    }

    /** Returns the point of a way that is nearest to some place. */
    static End at(Way way, EastNorth place) {
        List<Node> nearest = null;
        EastNorth onWay = null;
        for (List<Node> s : segments(way)) {
            EastNorth p = Geometry.closestPointToSegment(s.get(0).getEastNorth(), s.get(1).getEastNorth(), place);
            if (onWay == null || p.distance(place) < onWay.distance(place)) {
                onWay = p;
                nearest = s;
            }
        }
        if (nearest == null) {
            return null;
        }
        for (Node n : nearest) {
            if (n.getEastNorth().distance(onWay) < 1e-3) {
                return at(way, n);
            }
        }
        return new End(way, new Node(onWay), nearest.get(0), nearest.get(1));
    }

    static End at(Way way, Node node) {
        return new End(way, node, null, null);
    }

    /** Returns whether a way can have a stretch of its own: a road, a railway or a waterway, but not a platform. */
    static boolean isRoad(OsmPrimitive p) {
        return p instanceof Way w && w.isUsable() && !kind(w).isEmpty();
    }

    private static String kind(Way way) {
        return StopUtils.verifyStopAreaPlatform(way) ? ""
            : KINDS.stream().filter(way::hasKey).findFirst().orElse("");
    }

    /**
     * Finds the shortest way from one point to the other, over ways of the same kind.
     *
     * @return the stretch, or null if the points are the same or not connected
     */
    static RoadStretch between(End from, End to) {
        if (from.node() == to.node() || !kind(from.way()).equals(kind(to.way()))) {
            return null;
        }
        double direct = from.node().greatCircleDistance(to.node());
        if (direct < 0.01) {
            return null;
        }
        double most = MAX_DETOUR * direct + MAX_DETOUR_METRES;
        PriorityQueue<Step> queue = new PriorityQueue<>(Comparator.comparingDouble(Step::metres));
        Map<Node, Step> done = new HashMap<>();
        queue.add(new Step(from.node(), null, null, 0));
        while (!queue.isEmpty()) {
            Step step = queue.poll();
            if (step.metres() > most || done.putIfAbsent(step.node(), step) != null) {
                continue;
            }
            if (step.node() == to.node()) {
                return new RoadStretch(from, to, pieces(step));
            }
            addNext(step, from, to, queue);
        }
        return null;
    }

    private static void addNext(Step step, End from, End to, Collection<Step> queue) {
        Node node = step.node();
        if (from.isNew() && node == from.node()) {
            if (to.isOn(from.a(), from.b())) {
                addStep(step, from.way(), to.node(), queue);
            }
            addStep(step, from.way(), from.a(), queue);
            addStep(step, from.way(), from.b(), queue);
            return;
        }
        if (to.isNew() && (node == to.a() || node == to.b())) {
            addStep(step, to.way(), to.node(), queue);
        }
        String kind = kind(from.way());
        for (Way way : node.getParentWays()) {
            if (way.isUsable() && (way == from.way() || way == to.way() || kind(way).equals(kind))) {
                for (List<Node> s : segments(way)) {
                    if (s.get(0) == node) {
                        addStep(step, way, s.get(1), queue);
                    } else if (s.get(1) == node) {
                        addStep(step, way, s.get(0), queue);
                    }
                }
            }
        }
    }

    private static void addStep(Step step, Way way, Node next, Collection<Step> queue) {
        queue.add(new Step(next, way, step, step.metres() + step.node().greatCircleDistance(next)));
    }

    private static List<Piece> pieces(Step last) {
        List<Piece> out = new ArrayList<>();
        for (Step s = last; s.previous() != null; s = s.previous()) {
            if (out.isEmpty() || out.get(out.size() - 1).way() != s.way()) {
                out.add(new Piece(s.way(), new ArrayList<>(List.of(s.node()))));
            }
            out.get(out.size() - 1).nodes().add(s.previous().node());
        }
        out.forEach(p -> Collections.reverse(p.nodes()));
        Collections.reverse(out);
        return out;
    }

    private static List<List<Node>> segments(Way way) {
        List<Node> nodes = way.getNodes();
        List<List<Node>> out = new ArrayList<>();
        for (int i = 1; i < nodes.size(); i++) {
            if (nodes.get(i - 1).isLatLonKnown() && nodes.get(i).isLatLonKnown()) {
                out.add(List.of(nodes.get(i - 1), nodes.get(i)));
            }
        }
        return out;
    }

    /** Proposes a tag: a bus bay where there is one already or where a stop is near, a bridge where something crosses. */
    Proposal propose() {
        boolean rightHand = TrafficSide.isRightHand(from.node().getCoor());
        String kind = kind(from.way());
        if ("waterway".equals(kind)) {
            return new Proposal(TUNNEL, sides(rightHand));
        }
        Set<String> present = pieces.stream().map(p -> turned(p.way().get(BUS_BAY), p)).filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (present.contains(RIGHT) != present.contains(LEFT)) {
            return new Proposal(BUS_BAY, sides(present.contains(LEFT)));
        }
        if (present.contains(LEFT) || present.contains(BOTH)) {
            return new Proposal(BUS_BAY, sides(rightHand));
        }
        Set<Integer> stops = "highway".equals(kind) ? sidesOfStops() : Set.of();
        if (!stops.isEmpty()) {
            return new Proposal(BUS_BAY, sides(stops.contains(1) == stops.contains(-1) ? rightHand : stops.contains(1)));
        }
        return new Proposal(hasCrossing() ? BRIDGE : BUS_BAY, sides(rightHand));
    }

    private static List<String> sides(boolean rightFirst) {
        return rightFirst ? List.of(RIGHT, LEFT, BOTH) : List.of(LEFT, RIGHT, BOTH);
    }

    /** Returns a side of one of the ways as seen in the direction of the first one, or the other way round. */
    private String turned(String side, Piece piece) {
        if (piece.isForward() == pieces.get(0).isForward()) {
            return side;
        }
        return LEFT.equals(side) ? RIGHT : RIGHT.equals(side) ? LEFT : side;
    }

    /** Returns where the stops near the stretch are: 1 for the right side of the first way, -1 for the left, 0 for on it. */
    private Set<Integer> sidesOfStops() {
        Set<Integer> out = new HashSet<>();
        DataSet ds = from.way().getDataSet();
        BBox box = box(STOP_METRES);
        List<OsmPrimitive> near = new ArrayList<>(ds.searchNodes(box));
        near.addAll(ds.searchWays(box));
        for (OsmPrimitive p : near) {
            LatLon at = GeometryUtils.primitiveCenter(p);
            if (at == null || !p.isUsable() || (!StopUtils.verifyStopAreaPlatform(p) && !StopUtils.isStopPosition(p))) {
                continue;
            }
            double nearest = STOP_METRES;
            Integer side = null;
            for (Piece piece : pieces) {
                for (int i = 1; i < piece.nodes().size(); i++) {
                    LatLon a = piece.nodes().get(i - 1).getCoor();
                    LatLon b = piece.nodes().get(i).getCoor();
                    double d = GeometryUtils.segmentMetres(at, a, b);
                    if (d <= nearest) {
                        nearest = d;
                        side = TrafficSide.of(a, b, at, true);
                    }
                }
            }
            if (side != null) {
                out.add(pieces.get(0).isForward() ? side : -side);
            }
        }
        return out;
    }

    /** Returns whether another road, railway or waterway goes over or under the stretch: a junction does not count. */
    private boolean hasCrossing() {
        Set<Way> own = pieces.stream().map(Piece::way).collect(Collectors.toSet());
        for (Way other : from.way().getDataSet().searchWays(box(1))) {
            if (!isRoad(other) || own.contains(other)) {
                continue;
            }
            for (List<Node> s : segments(other)) {
                for (Piece piece : pieces) {
                    for (int i = 1; i < piece.nodes().size(); i++) {
                        Node a = piece.nodes().get(i - 1);
                        Node b = piece.nodes().get(i);
                        if (!s.contains(a) && !s.contains(b) && null != Geometry.getSegmentSegmentIntersection(
                                a.getEastNorth(), b.getEastNorth(), s.get(0).getEastNorth(), s.get(1).getEastNorth())) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private BBox box(double metres) {
        BBox box = new BBox();
        for (Piece piece : pieces) {
            piece.nodes().forEach(n -> box.add(GeometryUtils.bboxAround(n.getCoor(), metres)));
        }
        return box;
    }

    /**
     * Splits the ways at the two points and tags what is between them.
     *
     * @param key the key of the tag; empty to only split
     * @param value its value; a side is that of the first way
     * @return the change; null if the ways changed meanwhile, if there is nothing to do or if the mapper stopped it
     */
    Edit tag(String key, String value) {
        DataSet ds = from.way().getDataSet();
        if (ds == null || !from.isStillThere() || !to.isStillThere() || !pieces.stream().allMatch(p -> p.way().isUsable())) {
            return null;
        }
        List<Command> done = new ArrayList<>();
        List<Way> ways = new ArrayList<>();
        try {
            List<String> values = pieces.stream().map(p -> turned(value, p)).toList();
            addNode(ds, from, done);
            addNode(ds, to, done);
            for (int i = 0; i < pieces.size(); i++) {
                Way way = cutOut(pieces.get(i), done);
                if (way == null) {
                    ways.clear();
                    break;
                }
                ways.add(way);
                Map<String, String> tags = tags(way, key, BUS_BAY.equals(key) ? values.get(i) : value);
                tags.entrySet().removeIf(t -> t.getValue().equals(way.get(t.getKey())));
                if (!tags.isEmpty()) {
                    execute(done, new ChangePropertyCommand(ds, List.of(way), tags));
                }
            }
        } finally {
            for (int i = done.size() - 1; i >= 0; i--) {
                done.get(i).undoCommand();
            }
        }
        return done.isEmpty() || ways.isEmpty() ? null
            : new Edit(new SequenceCommand(ds, tr("Double Split"), done, false), ways);
    }

    private static void execute(List<Command> done, Command command) {
        command.executeCommand();
        done.add(command);
    }

    private static void addNode(DataSet ds, End end, List<Command> done) {
        if (!end.isNew()) {
            return;
        }
        execute(done, new AddCommand(ds, end.node()));
        // the other point may have been put on the same segment just now
        End now = at(end.way(), end.node().getEastNorth());
        for (Way way : now.isNew() ? now.a().getParentWays() : List.<Way>of()) {
            // every way that shares the segment gets the node, as JOSM's "join node to way" does
            List<Node> nodes = new ArrayList<>();
            for (Node n : way.getNodes()) {
                if (!nodes.isEmpty() && now.isOn(nodes.get(nodes.size() - 1), n)) {
                    nodes.add(end.node());
                }
                nodes.add(n);
            }
            if (nodes.size() > way.getNodesCount()) {
                execute(done, new ChangeNodesCommand(way, nodes));
            }
        }
    }

    /** Splits off a piece, unless it is a whole way. */
    private static Way cutOut(Piece piece, List<Command> done) {
        if (isSame(piece.way(), piece.nodes())) {
            return piece.way();
        }
        SplitWayCommand split = SplitWayCommand.split(piece.way(),
            List.of(piece.nodes().get(0), piece.nodes().get(piece.nodes().size() - 1)), Collections.emptyList());
        if (split == null) {
            return null;
        }
        execute(done, split);
        List<Way> parts = new ArrayList<>(split.getNewWays());
        parts.add(split.getOriginalWay());
        return parts.stream().filter(w -> isSame(w, piece.nodes())).findFirst().orElse(null);
    }

    private static boolean isSame(Way way, List<Node> nodes) {
        List<Node> reversed = new ArrayList<>(nodes);
        Collections.reverse(reversed);
        return way.getNodes().equals(nodes) || way.getNodes().equals(reversed);
    }

    private static Map<String, String> tags(Way way, String key, String value) {
        Map<String, String> out = new HashMap<>();
        if (key.isEmpty()) {
            return out;
        }
        out.put(key, value);
        switch (key) {
            case BRIDGE -> out.put(LAYER, "1");
            case TUNNEL -> {
                if (!"building_passage".equals(value)) {
                    out.put(LAYER, "-1");
                }
            }
            case TRAFFIC_CALMING -> out.put("maxspeed", "30");
            case BUS_BAY -> {
                String present = way.get(BUS_BAY);
                if (Set.of(LEFT, RIGHT, BOTH).contains(present == null ? "" : present) && !present.equals(value)) {
                    out.put(BUS_BAY, BOTH);
                }
            }
            default -> { }
        }
        return out;
    }
}
