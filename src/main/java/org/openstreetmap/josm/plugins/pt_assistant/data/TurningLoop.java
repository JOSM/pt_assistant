// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.ChangeNodesCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;
import org.openstreetmap.josm.tools.Geometry;

/**
 * A road with a turning loop at its end, drawn as one way: it goes up the road, around the loop, and ends where the
 * loop began. That is a valid way, but a route can only have all of it or nothing, and does not tell how its vehicles
 * go around. In three parts it can: the road, the two halves of the loop in the order in which they are driven, and
 * the road again.
 */
public final class TurningLoop {

    /** A platform farther than this from the loop, in metres, is not a stop on it. */
    private static final double BESIDE = 30;
    /** Points closer together than this, in metres, are one place. */
    private static final double SAME_PLACE = 1;

    private final Way way;
    /** From the free end of the road to the loop. */
    private final List<Node> road;
    /** Around the loop; the first node is the last one too. */
    private final List<Node> loop;
    /** The stop on the loop where it is split, or null. */
    private final OsmPrimitive stopAtCut;
    private final Node cut;

    private TurningLoop(Way way, List<Node> road, List<Node> loop) {
        this.way = way;
        this.road = road;
        this.loop = loop;
        this.stopAtCut = findStop();
        this.cut = stopAtCut == null ? findCut() : nodeAt(stopAtCut);
    }

    /**
     * Finds the loop at the end of a way.
     *
     * @param way a way
     * @return the loop, or empty if the way is not a road with one loop at one of its ends
     */
    public static Optional<TurningLoop> of(Way way) {
        if (way == null || !way.isUsable() || way.isClosed() || !way.hasKey("highway") || way.getNodesCount() < 5
                || way.getNodes().stream().anyMatch(n -> !n.isLatLonKnown())
                || new HashSet<>(way.getNodes()).size() != way.getNodesCount() - 1) {
            return Optional.empty();
        }
        List<Node> nodes = new ArrayList<>(way.getNodes());
        for (int end = 0; end < 2; end++) {
            int join = nodes.indexOf(nodes.get(nodes.size() - 1));
            if (join < nodes.size() - 3) {
                return Optional.of(new TurningLoop(way, List.copyOf(nodes.subList(0, join + 1)),
                    List.copyOf(nodes.subList(join, nodes.size()))));
            }
            Collections.reverse(nodes);
        }
        return Optional.empty();
    }

    /**
     * Returns the way with the loop.
     *
     * @return the way
     */
    public Way way() {
        return way;
    }

    /**
     * Returns where the loop begins and ends.
     *
     * @return the node
     */
    public Node join() {
        return loop.get(0);
    }

    /**
     * Returns where the loop is to be split in two: at the stop on it where a route starts or ends, else where another
     * road or a ferry leaves it, else at another stop on it, else in the middle. If {@link #stopWithoutPosition()} is
     * present, {@link #split()} adds a node for it instead.
     *
     * @return the node
     */
    public Node cut() {
        return cut;
    }

    private Node findCut() {
        List<Node> inner = loop.subList(1, loop.size() - 1);
        List<Double> along = new ArrayList<>(List.of(0.0));
        for (int i = 1; i < loop.size(); i++) {
            along.add(along.get(i - 1) + loop.get(i - 1).greatCircleDistance(loop.get(i)));
        }
        double middle = along.get(along.size() - 1) / 2;
        List<Predicate<Node>> wanted = List.of(this::isFork, StopUtils::isStopPosition, n -> true);
        return wanted.stream().map(w -> inner.stream().filter(w)
                .min(Comparator.comparingDouble(n -> Math.abs(along.get(loop.indexOf(n)) - middle))))
            .flatMap(Optional::stream).findFirst().orElseThrow();
    }

    private boolean isFork(Node node) {
        return node.getParentWays().stream().anyMatch(w -> w != way && w.isUsable()
            && (w.hasKey("highway") || w.hasTag("route", "ferry")));
    }

    /** Returns whether a route starts, or else ends, with the way, and does not go there and back over it. */
    private boolean isEnd(Relation route, boolean first) {
        List<RelationMember> ways = new ArrayList<>(route.getMembers().stream().filter(TurningLoop::isRoad).toList());
        if (!first) {
            Collections.reverse(ways);
        }
        return !ways.isEmpty() && ways.get(0).refersTo(way) && (ways.size() == 1 || !ways.get(1).refersTo(way));
    }

    /** Returns the first or the last stop of a route if it is beside the loop, else null. */
    private OsmPrimitive endStop(Relation route, boolean first) {
        List<RelationMember> stops = route.getMembers().stream().filter(PTStop::isPTStop).toList();
        OsmPrimitive stop = stops.isEmpty() ? null : stops.get(first ? 0 : stops.size() - 1).getMember();
        return stop != null && isOnLoop(stop) ? stop : null;
    }

    private boolean isOnLoop(OsmPrimitive stop) {
        LatLon at = GeometryUtils.primitiveCenter(stop);
        return at != null && isBeside(at) && metres(join().getCoor(), onLoop(at)) > SAME_PLACE;
    }

    /** Returns the stop where the loop is to be split: where a route starts or ends, or any if no road leaves it. */
    private OsmPrimitive findStop() {
        List<OsmPrimitive> ends = endStops();
        if (!ends.isEmpty()) {
            return ends.get(0);
        }
        return loop.subList(1, loop.size() - 1).stream().anyMatch(n -> isFork(n) || StopUtils.isStopPosition(n)) ? null
            : routes().stream().flatMap(r -> r.getMembers().stream()).filter(PTStop::isPTStop).map(RelationMember::getMember)
                .filter(this::isOnLoop)
                // the farther from the road, the closer to the middle
                .max(Comparator.comparingDouble(s -> metres(join().getCoor(), GeometryUtils.primitiveCenter(s)))).orElse(null);
    }

    /**
     * Returns whether the first or the last stop of a route is at the road, on the side for going to the loop (1) or
     * for coming from it (-1); 0 if it is elsewhere or that is not known.
     */
    private int sideAtRoad(Relation route, boolean first) {
        List<OsmPrimitive> platforms = route.getMembers().stream().filter(PTStop::isPTPlatform).map(RelationMember::getMember)
            .toList();
        LatLon at = platforms.isEmpty() ? null
            : GeometryUtils.primitiveCenter(platforms.get(first ? 0 : platforms.size() - 1));
        if (at == null || isBeside(at)) {
            return 0;
        }
        int nearest = nearest(road, at);
        return metres(road, nearest, at) > BESIDE ? 0 : TrafficSide.of(road.get(nearest).getCoor(),
            road.get(nearest + 1).getCoor(), at, TrafficSide.isRightHand(join().getCoor()));
    }

    /** Returns the stops on the loop where a route starts, and after these the ones where a route ends. */
    private List<OsmPrimitive> endStops() {
        return Stream.of(true, false).flatMap(first -> routes().stream().filter(r -> isEnd(r, first))
            .map(r -> endStop(r, first))).filter(Objects::nonNull).toList();
    }

    /** Returns the node of the loop where the vehicles stop: the stop_position if there is one, else the nearest. */
    private Node nodeAt(OsmPrimitive stop) {
        LatLon at = GeometryUtils.primitiveCenter(stop);
        List<Node> inner = loop.subList(1, loop.size() - 1);
        Comparator<Node> nearest = Comparator.comparingDouble(n -> metres(n.getCoor(), at));
        return inner.stream().filter(n -> n == stop || (StopUtils.isStopPosition(n) && metres(n.getCoor(), at) <= BESIDE
                && (!n.hasKey("name") || !stop.hasKey("name") || n.get("name").equals(stop.get("name"))))).min(nearest)
            .orElseGet(() -> inner.stream().min(nearest).orElseThrow());
    }

    /** Returns the point of the loop closest to a stop. */
    private LatLon onLoop(LatLon stop) {
        int segment = nearest(loop, stop);
        return new Node(Geometry.closestPointToSegment(loop.get(segment).getEastNorth(),
            loop.get(segment + 1).getEastNorth(), new Node(stop).getEastNorth())).getCoor();
    }

    /**
     * Returns the stop on the loop where it is to be split, if that has no stop_position yet. {@link #split()} adds
     * that, as the loop is split there.
     *
     * @return the platform, or empty if there is no such stop
     */
    public Optional<OsmPrimitive> stopWithoutPosition() {
        return Optional.ofNullable(stopAtCut).filter(stop -> stop != cut && !StopUtils.isStopPosition(cut));
    }

    /**
     * Returns the public transport routes that have the way.
     *
     * @return the routes
     */
    public List<Relation> routes() {
        return way.getReferrers().stream().filter(Relation.class::isInstance).map(Relation.class::cast)
            .filter(r -> r.isUsable() && RouteUtils.isPTRoute(r)).distinct().toList();
    }

    /**
     * Splits the way into the road and two halves of the loop, and lists these in the order in which they are driven
     * in the public transport routes that have the way. If the loop is split at a stop without a stop_position,
     * it gets one.
     *
     * @return the command, or null if the way cannot be split
     */
    public Command split() {
        OsmPrimitive stop = stopWithoutPosition().orElse(null);
        if (stop == null) {
            return splitAtCut();
        }
        // the split needs the node in the way, so it is there for a moment
        Command position = addStopPosition(stop);
        position.executeCommand();
        Command split = of(way).map(TurningLoop::splitAtCut).orElse(null);
        position.undoCommand();
        return split == null ? null : new SequenceCommand(split.getDescriptionText(), position, split);
    }

    /** Adds a stop_position for a stop, like the map mode for these, on a node that is there or on a new one. */
    private Command addStopPosition(OsmPrimitive stop) {
        LatLon at = onLoop(GeometryUtils.primitiveCenter(stop));
        Map<String, String> tags = new HashMap<>(Map.of("public_transport", "stop_position"));
        routes().stream().filter(r -> r.hasKey("route")).forEach(r -> tags.put(r.get("route"), "yes"));
        if (metres(cut.getCoor(), at) <= SAME_PLACE && !cut.hasKey("public_transport")) {
            return new ChangePropertyCommand(List.of(cut), tags);
        }
        DataSet ds = way.getDataSet();
        Node node = new Node(at);
        node.setKeys(tags);
        List<Command> commands = new ArrayList<>(List.of(new AddCommand(ds, node)));
        int segment = nearest(loop, at);
        Set<Node> ends = Set.of(loop.get(segment), loop.get(segment + 1));
        // every way that has this part of the road gets the node
        for (Way w : new LinkedHashSet<>(loop.get(segment).getParentWays())) {
            List<Node> nodes = new ArrayList<>(w.getNodes());
            for (int i = nodes.size() - 1; i > 0; i--) {
                if (nodes.get(i) != nodes.get(i - 1) && ends.contains(nodes.get(i)) && ends.contains(nodes.get(i - 1))) {
                    nodes.add(i, node);
                }
            }
            if (w.isUsable() && nodes.size() > w.getNodesCount()) {
                commands.add(new ChangeNodesCommand(w, nodes));
            }
        }
        return new SequenceCommand(tr("Add stop position"), commands);
    }

    private Command splitAtCut() {
        SplitWayCommand split = SplitWayCommand.split(way, List.of(join(), cut), List.of());
        if (split == null) {
            return null;
        }
        int at = loop.indexOf(cut);
        Way stick = part(split, road);
        Way first = part(split, loop.subList(0, at + 1));
        Way second = part(split, loop.subList(at, loop.size()));
        List<Command> commands = new ArrayList<>(List.of(split));
        // JOSM lists the parts of a way that is there twice, once for the way back, as road, loop, loop and road
        for (Relation route : routes()) {
            boolean asDrawn = isDrivenAsDrawn(route);
            List<RelationMember> members = members(route, stick, asDrawn ? List.of(first, second) : List.of(second, first),
                asDrawn);
            if (members != null) {
                commands.add(new ChangeMembersCommand(route, members));
            }
        }
        return new SequenceCommand(tr("Split a turning loop"), commands);
    }

    /** Returns the part with these nodes. The way itself only changes when the command is carried out. */
    private static Way part(SplitWayCommand split, List<Node> nodes) {
        List<Node> reversed = new ArrayList<>(nodes);
        Collections.reverse(reversed);
        return split.getNewWays().stream().filter(w -> w.getNodes().equals(nodes) || w.getNodes().equals(reversed))
            .findFirst().orElse(split.getOriginalWay());
    }

    /**
     * Returns the members of a route with the parts instead of the way.
     *
     * @return the members, or null if it is not clear how the route goes there
     */
    private List<RelationMember> members(Relation route, Way stick, List<Way> halves, boolean asDrawn) {
        List<RelationMember> before = route.getMembers();
        List<RelationMember> after = new ArrayList<>();
        for (int i = 0; i < before.size(); i++) {
            RelationMember member = before.get(i);
            if (!member.refersTo(way)) {
                after.add(member);
                continue;
            }
            // there and back, the way is in the route twice
            boolean twice = i + 1 < before.size() && before.get(i + 1).refersTo(way);
            int next = i + (twice ? 2 : 1);
            boolean more = next < before.size() && before.get(next).refersTo(way);
            if (more || member.hasRole() || (twice && before.get(i + 1).hasRole())) {
                return null;
            }
            boolean leaves = twice || (next < before.size() && joins(before.get(next)));
            boolean arrives = twice || !leaves || (i > 0 && joins(before.get(i - 1)));
            boolean starts = !arrives && isEnd(route, true);
            boolean ends = !leaves && isEnd(route, false);
            int side = starts || ends ? sideAtRoad(route, starts) : 0;
            if (side != 0) {
                // the first or last stop is at the road: the route goes around all of the loop, or does not get there
                after.add(new RelationMember("", stick));
                if (side > 0 == starts) {
                    halves.forEach(half -> after.add(new RelationMember("", half)));
                    after.add(new RelationMember("", stick));
                }
                i = next - 1;
                continue;
            }
            if (arrives) {
                after.add(new RelationMember("", stick));
            }
            OsmPrimitive end = starts || ends ? endStop(route, starts) : null;
            int stop = end == null ? -1 : loop.indexOf(nodeAt(end));
            // after the last stop and before the first one, the route does not need the rest of the loop
            int past = (stop - loop.indexOf(cut)) * (asDrawn ? 1 : -1);
            List<Way> driven = stop < 0 ? halves : starts && past >= 0 ? halves.subList(1, 2)
                : ends && past <= 0 ? halves.subList(0, 1) : halves;
            driven.forEach(half -> after.add(new RelationMember("", half)));
            if (leaves) {
                after.add(new RelationMember("", stick));
            }
            i = next - 1;
        }
        return after;
    }

    private boolean joins(RelationMember member) {
        return isRoad(member) && member.getWay().containsNode(road.get(0));
    }

    private static boolean isRoad(RelationMember member) {
        return member.isWay() && !PTStop.isPTStop(member);
    }

    /** Returns whether the vehicles of a route go around the loop in the order of {@link #loop}. */
    private boolean isDrivenAsDrawn(Relation route) {
        int oneway = RouteUtils.isOnewayForPublicTransport(way, route);
        if (oneway != 0) {
            return oneway > 0 == way.firstNode().equals(road.get(0));
        }
        LatLon at = join().getCoor();
        boolean rightHand = TrafficSide.isRightHand(at);
        int sides = route.getMembers().stream().filter(PTStop::isPTPlatform).map(RelationMember::getMember).distinct()
            .map(GeometryUtils::primitiveCenter).filter(p -> p != null).mapToInt(p -> side(p, rightHand)).sum();
        // without a stop there, they go around as on a roundabout
        return sides == 0 ? isCounterclockwise() == rightHand : sides > 0;
    }

    /** Returns 1 if a platform is on the side where one gets on if the loop is driven as drawn, -1 if not, else 0. */
    private int side(LatLon platform, boolean rightHand) {
        int nearest = nearest(loop, platform);
        return !isBeside(platform) ? 0
            : TrafficSide.of(loop.get(nearest).getCoor(), loop.get(nearest + 1).getCoor(), platform, rightHand);
    }

    /** Returns whether a stop is at the loop, not at the road that goes there. */
    private boolean isBeside(LatLon stop) {
        double metres = metres(loop, nearest(loop, stop), stop);
        return metres <= BESIDE && metres <= metres(road, nearest(road, stop), stop);
    }

    private static int nearest(List<Node> line, LatLon at) {
        int best = 0;
        for (int i = 1; i + 1 < line.size(); i++) {
            if (metres(line, i, at) < metres(line, best, at)) {
                best = i;
            }
        }
        return best;
    }

    private static double metres(LatLon a, LatLon b) {
        return a.greatCircleDistance(b);
    }

    private static double metres(List<Node> line, int segment, LatLon at) {
        return GeometryUtils.segmentMetres(at, line.get(segment).getCoor(), line.get(segment + 1).getCoor());
    }

    private boolean isCounterclockwise() {
        double area = 0;
        for (int i = 1; i < loop.size(); i++) {
            double[] a = GeometryUtils.eastNorthMetres(join(), loop.get(i - 1));
            double[] b = GeometryUtils.eastNorthMetres(join(), loop.get(i));
            area += a[0] * b[1] - b[0] * a[1];
        }
        return area > 0;
    }
}
