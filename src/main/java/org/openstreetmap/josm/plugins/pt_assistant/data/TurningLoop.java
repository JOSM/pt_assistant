// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/**
 * A road with a turning loop at its end, drawn as one way: it goes up the road, around the loop, and ends where the
 * loop began. That is a valid way, but a route can only have all of it or nothing, and does not tell how its vehicles
 * go around. In three parts it can: the road, the two halves of the loop in the order in which they are driven, and
 * the road again.
 */
public final class TurningLoop {

    /** A platform farther than this from the loop, in metres, is not a stop on it. */
    private static final double BESIDE = 30;

    private final Way way;
    /** From the free end of the road to the loop. */
    private final List<Node> road;
    /** Around the loop; the first node is the last one too. */
    private final List<Node> loop;
    private final Node cut;

    private TurningLoop(Way way, List<Node> road, List<Node> loop) {
        this.way = way;
        this.road = road;
        this.loop = loop;
        this.cut = findCut();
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
     * Returns where the loop is to be split in two: where another road or a ferry leaves it, else at a stop_position,
     * else at the stop where a route starts or ends, else in the middle.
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
        List<Node> ends = routes().stream().flatMap(r -> Stream.of(true, false).filter(first -> isEnd(r, first))
            .map(first -> endStop(r, first))).filter(i -> i > 0).map(loop::get).toList();
        List<Predicate<Node>> wanted = List.of(this::isFork, StopUtils::isStopPosition, ends::contains, n -> true);
        return wanted.stream().map(w -> inner.stream().filter(w)
                .min(Comparator.comparingDouble(n -> Math.abs(along.get(loop.indexOf(n)) - middle))))
            .flatMap(Optional::stream).findFirst().orElseThrow();
    }

    private boolean isFork(Node node) {
        return node.getParentWays().stream().anyMatch(w -> w != way && w.isUsable()
            && (w.hasKey("highway") || w.hasTag("route", "ferry")));
    }

    /** Returns whether a route starts, or else ends, with the way. */
    private boolean isEnd(Relation route, boolean first) {
        List<RelationMember> ways = route.getMembers().stream().filter(TurningLoop::isRoad).toList();
        return !ways.isEmpty() && ways.get(first ? 0 : ways.size() - 1).refersTo(way);
    }

    /**
     * Returns the node of the loop at the first or the last stop of a route.
     *
     * @return its index, or -1 if that stop is not beside the loop
     */
    private int endStop(Relation route, boolean first) {
        List<RelationMember> stops = route.getMembers().stream().filter(PTStop::isPTStop).toList();
        LatLon at = stops.isEmpty() ? null
            : GeometryUtils.primitiveCenter(stops.get(first ? 0 : stops.size() - 1).getMember());
        return at == null || !isBeside(at) ? -1 : IntStream.range(1, loop.size() - 1).boxed()
            .min(Comparator.comparingDouble(i -> loop.get(i).greatCircleDistance(at))).orElseThrow();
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
     * in the public transport routes that have the way.
     *
     * @return the command, or null if the way cannot be split
     */
    public Command split() {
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
            if (more || member.hasRole() || twice && before.get(i + 1).hasRole()) {
                return null;
            }
            boolean leaves = twice || next < before.size() && joins(before.get(next));
            boolean arrives = twice || !leaves || i > 0 && joins(before.get(i - 1));
            if (arrives) {
                after.add(new RelationMember("", stick));
            }
            boolean starts = !arrives && isEnd(route, true);
            boolean ends = !leaves && isEnd(route, false);
            int stop = starts || ends ? endStop(route, starts) : -1;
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
