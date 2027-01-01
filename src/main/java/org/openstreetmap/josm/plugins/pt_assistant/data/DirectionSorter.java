// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Finds where the directions of a bicycle route part and join, from the ways that the route has, whatever their order and
 * their roles.
 *
 * <p>Ways that go there and back between two places form a circle. The rest of the route touches it at two nodes: there the
 * directions part and join. The oneway streets tell which side goes there and which goes back; if there are none, the roles
 * do. Nothing is said about a circle for which this is not certain.
 */
public final class DirectionSorter {

    /**
     * A stretch where the members need other roles, or another order.
     *
     * @param first the index of the first member that is replaced
     * @param count how many members are replaced there; it can be 0
     * @param members what comes there
     * @param elsewhere the indices of members in other places that have to go, as these ways are now in the stretch
     */
    public record Repair(int first, int count, List<RelationMember> members, List<Integer> elsewhere) {
        /** Returns the ways of the stretch. */
        public Set<Way> ways() {
            Set<Way> ways = new LinkedHashSet<>();
            members.stream().filter(RelationMember::isWay).forEach(m -> ways.add(m.getWay()));
            return ways;
        }
    }

    /** A way with its ends; those on a closed way, such as a roundabout, are all the same place. */
    private record Edge(Way way, Node from, Node to) {
        Node other(Node node) {
            return node.equals(from) ? to : from;
        }
    }

    /** How many ways on a row can be out of place; with more of them it is not clear which ones are. */
    private static final int MOST_STRAYS = 10;
    private final Relation route;
    private final List<RelationMember> members;
    /** For the nodes of closed ways: the node that stands for all of them. */
    private final Map<Node, Node> onRing = new HashMap<>();
    private final Map<Node, List<Edge>> edges = new HashMap<>();
    /** The indices of the members that touch a place. */
    private final Map<Node, Set<Integer>> touching = new HashMap<>();
    /** For the indices of members in a stretch that is right, as far as that is known: this stretch. They stay where they are. */
    private Map<Integer, ThereAndBack.Split> settled = Map.of();

    private DirectionSorter(Relation route, List<RelationMember> members) {
        this.route = route;
        this.members = members;
        for (int i = 0; i < members.size(); i++) {
            Way way = known(i);
            if (way != null && way.isClosed()) {
                Node place = place(way.firstNode());
                way.getNodes().forEach(n -> onRing.put(n, place));
                touching.computeIfAbsent(place, n -> new TreeSet<>()).add(i);
            }
        }
        Set<Way> seen = new HashSet<>();
        for (int i = 0; i < members.size(); i++) {
            Way way = known(i);
            if (way == null || way.isClosed()) {
                continue;
            }
            Edge edge = new Edge(way, place(way.firstNode()), place(way.lastNode()));
            for (Node end : List.of(edge.from(), edge.to())) {
                touching.computeIfAbsent(end, n -> new TreeSet<>()).add(i);
            }
            if (seen.add(way) && !edge.from().equals(edge.to())) {
                edges.computeIfAbsent(edge.from(), n -> new ArrayList<>()).add(edge);
                edges.computeIfAbsent(edge.to(), n -> new ArrayList<>()).add(edge);
            }
        }
    }

    /**
     * Finds the stretches that need other roles or another order.
     *
     * @param route the route, of which only the tags are used
     * @param members its members
     * @return the stretches; each holds for the members as they are, so after changing one the others have to be found again
     */
    public static List<Repair> repairs(Relation route, List<RelationMember> members) {
        if (!RouteUtils.isRiddenThereAndBack(route)) {
            return List.of();
        }
        DirectionSorter sorter = new DirectionSorter(route, members);
        List<Repair> circles = sorter.circles().stream().filter(sorter::needsDirections).map(sorter::repair)
            .filter(Objects::nonNull).toList();
        ThereAndBack read = ThereAndBack.of(route, members);
        List<RelationMember> sorted = read.inOrder();
        Stream<Repair> wrongOrder = read.splits().stream().filter(read::isWrongOrder)
            .map(s -> new Repair(s.first(), s.last() + 1 - s.first(), sorted.subList(s.first(), s.last() + 1), List.of()))
            .filter(r -> circles.stream().noneMatch(c -> !Collections.disjoint(c.ways(), r.ways())));
        return Stream.concat(circles.stream(), wrongOrder).toList();
    }

    /** Returns the way of a member that belongs to the route itself; null for others and for ways that are not downloaded. */
    private Way known(int i) {
        return isKnown(members.get(i)) ? members.get(i).getWay() : null;
    }

    private static boolean isKnown(RelationMember member) {
        return RouteUtils.isRouteWayMember(member) && member.getWay().isUsable() && member.getWay().getNodesCount() > 1;
    }

    private Node place(Node node) {
        return onRing.getOrDefault(node, node);
    }

    // ------------------------------------------------------------------ the circles

    /** Returns the circles that share no way with another circle, each in order. */
    private List<List<Edge>> circles() {
        Map<Node, Integer> depth = new HashMap<>();
        Map<Node, Edge> up = new HashMap<>();
        Map<Edge, Integer> used = new HashMap<>();
        List<List<Edge>> all = new ArrayList<>();
        for (Node start : edges.keySet()) {
            if (depth.putIfAbsent(start, 0) != null) {
                continue;
            }
            // depth first: a way to a place that was seen already then always leads back to where the search came from
            Deque<Node> path = new ArrayDeque<>(List.of(start));
            Map<Node, Iterator<Edge>> next = new HashMap<>(Map.of(start, edges.get(start).iterator()));
            while (!path.isEmpty()) {
                Node at = path.peek();
                if (!next.get(at).hasNext()) {
                    path.pop();
                    continue;
                }
                Edge edge = next.get(at).next();
                Node other = edge.other(at);
                if (!depth.containsKey(other)) {
                    depth.put(other, depth.get(at) + 1);
                    up.put(other, edge);
                    next.put(other, edges.get(other).iterator());
                    path.push(other);
                } else if (edge != up.get(at) && depth.get(other) < depth.get(at)) {
                    List<Edge> circle = new ArrayList<>(List.of(edge));
                    for (Node n = at; !n.equals(other); n = up.get(n).other(n)) {
                        circle.add(up.get(n));
                    }
                    circle.forEach(e -> used.merge(e, 1, Integer::sum));
                    all.add(circle);
                }
            }
        }
        return all.stream().filter(c -> c.stream().allMatch(e -> used.get(e) == 1)).toList();
    }

    /** Returns the nodes of a circle; the way with the same index goes from it to the next one. */
    private static List<Node> nodes(List<Edge> circle) {
        Edge first = circle.get(0);
        Edge second = circle.get(1);
        Node at = circle.size() > 2 && List.of(second.from(), second.to()).contains(first.from()) ? first.to() : first.from();
        List<Node> nodes = new ArrayList<>();
        for (Edge edge : circle) {
            nodes.add(at);
            at = edge.other(at);
        }
        return nodes;
    }

    // ------------------------------------------------------------------ the roles and the order

    /** People walk in both directions along both sides of most circles; only a role tells that they do not. */
    private boolean needsDirections(List<Edge> circle) {
        Set<Way> ways = circle.stream().map(Edge::way).collect(Collectors.toSet());
        return RouteUtils.isBicycleRoute(route)
            || members.stream().anyMatch(m -> ThereAndBack.hasDirection(m) && m.isWay() && ways.contains(m.getWay()));
    }

    private Repair repair(List<Edge> circle) {
        List<Node> nodes = nodes(circle);
        Set<Way> ways = new HashSet<>();
        circle.forEach(e -> ways.add(e.way()));
        // where the rest of the route touches it
        List<Integer> ends = IntStream.range(0, nodes.size())
            .filter(n -> !outside(nodes.get(n), ways).isEmpty()).boxed().toList();
        if (ends.size() != 2) {
            return null;
        }
        Repair one = between(circle, nodes, ends.get(0), ends.get(1), ways);
        Repair other = between(circle, nodes, ends.get(1), ends.get(0), ways);
        return one == null ? other : other == null ? one : null;
    }

    private List<Integer> outside(Node node, Set<Way> ways) {
        return touching.get(node).stream().filter(i -> !ways.contains(members.get(i).getWay())).toList();
    }

    /** Returns the repair if the route reaches the circle at the one node and leaves it at the other, and it needs one. */
    private Repair between(List<Edge> circle, List<Node> nodes, int part, int join, Set<Way> ways) {
        for (int before : outside(nodes.get(part), ways)) {
            int after = before + 1;
            while (after < members.size() && isIn(after, ways)) {
                after++;
            }
            if (!outside(nodes.get(join), ways).contains(after)) {
                continue;
            }
            List<RelationMember> arranged = arrange(side(circle, nodes, part, join), side(circle, nodes, join, part), ways);
            int first = before + 1;
            int end = after;
            List<Integer> elsewhere = IntStream.range(0, members.size())
                .filter(i -> (i < first || i >= end) && isIn(i, ways)).boxed().toList();
            List<RelationMember> now = members.subList(first, after);
            // a way that has its place somewhere else as well is taken twice: that is another kind of route
            if (arranged == null || !leftoversAfter(first, end, arranged, ways).equals(elsewhere)
                    || (elsewhere.isEmpty() && now.equals(arranged))
                    || isRight(IntStream.concat(IntStream.range(first, after), elsewhere.stream().mapToInt(i -> i)))) {
                return null;
            }
            return new Repair(first, now.size(), arranged, elsewhere);
        }
        return null;
    }

    /** Returns what is superfluous when the stretch is as it should be, with the indices that these members have now. */
    private List<Integer> leftoversAfter(int first, int end, List<RelationMember> arranged, Set<Way> ways) {
        List<RelationMember> then = new ArrayList<>(members.subList(0, first));
        then.addAll(arranged);
        then.addAll(members.subList(end, members.size()));
        return leftovers(then, first, arranged.size(), ways).stream()
            .map(i -> i < first ? i : i - arranged.size() + end - first).toList();
    }

    private boolean isIn(int i, Set<Way> ways) {
        return known(i) != null && ways.contains(known(i));
    }

    private boolean isRight(IntStream indices) {
        ThereAndBack read = ThereAndBack.of(route, members);
        return indices.allMatch(i -> read.problems(i).isEmpty() && read.use(i) != ThereAndBack.Use.BOTH);
    }

    /** Returns the ways along the circle from one node to another. */
    private List<Step> side(List<Edge> circle, List<Node> nodes, int from, int to) {
        List<Step> steps = new ArrayList<>();
        for (int i = from; i != to; i = (i + 1) % circle.size()) {
            Way way = circle.get(i).way();
            steps.add(new Step(way, place(way.firstNode()).equals(nodes.get(i)) ? way.firstNode() : way.lastNode()));
        }
        return steps;
    }

    /** Returns the members with the side as the way there that can be, or null if both can be, or none. */
    private List<RelationMember> arrange(List<Step> one, List<Step> other, Set<Way> ways) {
        // going around the circle one way, or the other way
        List<Step> there = ThereAndBack.reversed(other);
        List<Step> back = ThereAndBack.reversed(one);
        boolean canBe = isAllowed(one) && isAllowed(other);
        boolean canBeReversed = isAllowed(there) && isAllowed(back);
        if (canBe && canBeReversed) {
            int agree = agreeing(one, ways) + agreeing(other, ways);
            int agreeReversed = agreeing(there, ways) + agreeing(back, ways);
            canBe = agree > agreeReversed;
            canBeReversed = agree < agreeReversed;
        }
        return canBe ? ThereAndBack.arrange(one, other) : canBeReversed ? ThereAndBack.arrange(there, back) : null;
    }

    private boolean isAllowed(List<Step> steps) {
        return steps.stream().noneMatch(s -> ThereAndBack.isAgainstOneway(TravelMode.of(route), s));
    }

    private int agreeing(List<Step> steps, Set<Way> ways) {
        return (int) members.stream().filter(m -> m.isWay() && ways.contains(m.getWay()))
            .filter(m -> steps.stream().anyMatch(s -> s.way().equals(m.getWay()) && m.hasRole(s.role()))).count();
    }

    // ------------------------------------------------------------------ what is left somewhere else

    /**
     * Finds the members that are superfluous now that their ways are in a stretch: in the place where they are, they do not
     * join what is before and after them.
     *
     * @param members the members
     * @param first the index of the first member of the stretch
     * @param count how many members it has
     * @param ways the ways of the stretch
     * @return the indices of the superfluous members, none of them in the stretch
     */
    public static List<Integer> leftovers(List<RelationMember> members, int first, int count, Collection<Way> ways) {
        List<Integer> found = new ArrayList<>();
        int i = 0;
        while (i < members.size()) {
            int from = i;
            while (i < members.size() && (i < first || i >= first + count) && isKnown(members.get(i))
                    && ways.contains(members.get(i).getWay())) {
                i++;
            }
            if (i == from) {
                i++;
            } else if (!(isReached(members, from, -1, i == members.size()) && isReached(members, i - 1, 1, from == 0))) {
                IntStream.range(from, i).forEach(found::add);
            }
        }
        return found;
    }

    /**
     * The ways of the route that are not on its line, and may be a part of the other direction somewhere.
     *
     * @param between the indices of members that interrupt the route: what is before and after them joins without them
     * @param atEnd how many members at the end of the list lead away from a place that the route passes
     * @param apart the ways at the end of the list that touch nothing: the route can also go on there after a gap
     */
    public record Strays(List<Integer> between, int atEnd, Set<Way> apart) {
    }

    /**
     * Finds the ways of the route that are not on its line.
     *
     * @param route the route, of which only the tags are used
     * @param members its members
     * @return these ways
     */
    public static Strays strays(Relation route, List<RelationMember> members) {
        return new DirectionSorter(route, members).strays();
    }

    private void findSettled() {
        ThereAndBack read = ThereAndBack.of(route, members);
        settled = new HashMap<>();
        for (ThereAndBack.Split split : read.splits()) {
            List<Integer> all = split.all();
            if (read.isComplete(split) && all.stream().flatMap(i -> read.problems(i).stream())
                    .noneMatch(p -> p == ThereAndBack.Problem.ROLE_NOT_NEEDED || p == ThereAndBack.Problem.WRONG_ORDER)) {
                all.forEach(i -> settled.put(i, split));
            }
        }
        // the other ways of these stretches are missing
        DirectionGap.membersAround(members).forEach(i -> settled.put(i, null));
        // there or back: that is not known, but they have their roles
        IntStream.range(0, members.size()).filter(i -> read.use(i) == ThereAndBack.Use.UNKNOWN).forEach(i -> settled.put(i, null));
    }

    private Strays strays() {
        findSettled();
        Set<Way> deadEnds = deadEnds();
        TreeSet<Integer> off = new TreeSet<>();
        Set<Integer> tail = new HashSet<>();
        List<Integer> line = new ArrayList<>(IntStream.range(0, members.size()).boxed().toList());
        for (List<Integer> run = interruption(line, deadEnds); !run.isEmpty(); run = interruption(line, deadEnds)) {
            if (run.get(run.size() - 1).equals(line.get(line.size() - 1))) {
                tail.addAll(run);
            }
            off.addAll(run);
            line.removeAll(run);
        }
        int atEnd = 0;
        while (tail.contains(members.size() - 1 - atEnd)) {
            atEnd++;
            off.remove(members.size() - atEnd);
        }
        Set<Way> apart = new LinkedHashSet<>();
        List<Integer> breaks = breaks(line);
        if (!breaks.isEmpty()) {
            int last = breaks.get(breaks.size() - 1);
            List<Integer> piece = line.subList(last, line.size());
            if (piece.size() <= MOST_STRAYS && piece.stream().allMatch(i -> isAway(i, deadEnds))
                    && line.subList(0, last).stream().noneMatch(i -> known(i) != null
                        && piece.stream().anyMatch(p -> touch(known(i), known(p))))) {
                piece.forEach(p -> apart.add(known(p)));
            }
        }
        return new Strays(List.copyOf(off), atEnd, apart);
    }

    /**
     * Returns how many of the breaks are left without the pieces at the end of the line that start at a place that the route
     * passed before.
     */
    private int breaksBeforeTail(List<Integer> line, List<Integer> breaks, Set<Way> deadEnds) {
        int left = breaks.size();
        for (int k = breaks.size() - 1; k >= 0 && line.size() - breaks.get(k) <= MOST_STRAYS; k--) {
            int first = breaks.get(k);
            if (!isDownloadedAround(line, first, line.size() - first)) {
                break;
            }
            boolean isTail = IntStream.range(k, breaks.size()).allMatch(p -> leadsAway(line, first,
                line.subList(breaks.get(p), p + 1 < breaks.size() ? breaks.get(p + 1) : line.size()), deadEnds));
            if (isTail && endsBefore(line, first)) {
                left = k;
            }
        }
        return left;
    }

    /** Returns whether a piece starts at a place that the first members of the line pass. */
    private boolean leadsAway(List<Integer> line, int count, List<Integer> piece, Set<Way> deadEnds) {
        return piece.stream().allMatch(i -> isAway(i, deadEnds)) && IntStream.range(1, count)
            .anyMatch(i -> piece.stream().anyMatch(p -> isPassed(line.get(i - 1), line.get(i), known(p))));
    }

    /** Returns whether the first members of the line end somewhere: not in a place where they were, as at the end of a circle. */
    private boolean endsBefore(List<Integer> line, int count) {
        Way end = known(line.get(count - 1));
        Way before = count > 1 ? known(line.get(count - 2)) : null;
        if (settled.containsKey(line.get(count - 1))) {
            return true;
        }
        return end != null && !end.isClosed() && Stream.of(end.firstNode(), end.lastNode())
            .filter(n -> before == null || !before.isFirstLastNode(n))
            .anyMatch(n -> line.subList(0, count - 1).stream().noneMatch(touching.get(place(n))::contains));
    }

    /** A way without a role can also close a circle for which it is not clear which side goes there. */
    private boolean isAway(int i, Set<Way> deadEnds) {
        return known(i) != null && !settled.containsKey(i) && (deadEnds.contains(known(i)) || members.get(i).getRole().isEmpty());
    }

    /** Returns whether the route goes from a member to the next one at a place that the way touches. */
    private boolean isPassed(int one, int next, Way way) {
        return known(one) != null && known(next) != null && Stream.of(way.firstNode(), way.lastNode()).map(this::place)
            .anyMatch(n -> touching.get(n).contains(one) && touching.get(n).contains(next));
    }

    /**
     * Finds members that interrupt the line: those before and after them join, or they are the last ones and start at a place
     * before them. There are the fewest interruptions without them. If that can be said of ways in the middle as well as of the last
     * ones, the route is what goes farthest: a part of the other direction leads back.
     */
    private List<Integer> interruption(List<Integer> line, Set<Way> deadEnds) {
        List<Integer> best = List.of();
        int fewest = breaks(line).size();
        List<Integer> breaks = breaks(line);
        for (int broken : breaks) {
            for (int count = 1; count <= MOST_STRAYS; count++) {
                for (int from = Math.max(1, broken - count); from <= broken && from + count < line.size(); from++) {
                    List<Integer> run = line.subList(from, from + count);
                    if (!isJoined(members, line.get(from - 1), line.get(from + count)) || known(line.get(from - 1)) == null
                            || known(line.get(from + count)) == null || !isOff(line, from, count, deadEnds)) {
                        continue;
                    }
                    List<Integer> without = new ArrayList<>(line);
                    without.subList(from, from + count).clear();
                    int left = breaks(without).size();
                    if (left < fewest || (left == fewest && count < best.size())) {
                        fewest = left;
                        best = List.copyOf(run);
                    }
                }
            }
        }
        int left = breaksBeforeTail(line, breaks, deadEnds);
        if (left == breaks.size() || fewest < left) {
            return best;
        }
        int tail = breaks.get(left);
        return fewest == left && !best.isEmpty() && farthest(line, line.size() - 1) > farthest(line, tail - 1)
            ? best : List.copyOf(line.subList(tail, line.size()));
    }

    /** Returns how far the end of a member of the line is from the first one. */
    private double farthest(List<Integer> line, int i) {
        Way first = known(line.get(0));
        Way way = known(line.get(i));
        return first == null || way == null ? 0 : Stream.of(way.firstNode(), way.lastNode())
            .mapToDouble(n -> n.greatCircleDistance(first.firstNode())).max().orElse(0);
    }

    /** Returns whether members can be off the line: they are no part of a circle, or do not join what is around them. */
    private boolean isOff(List<Integer> line, int from, int count, Set<Way> deadEnds) {
        List<Integer> run = line.subList(from, from + count);
        boolean isLoose = !isJoined(members, line.get(from - 1), run.get(0))
            && !isJoined(members, run.get(count - 1), line.get(from + count));
        return run.stream().allMatch(i -> known(i) != null && !settled.containsKey(i) && (isLoose || deadEnds.contains(known(i))))
            && isDownloadedAround(line, from, count);
    }

    /** Returns whether no way is hidden near these members: one that is not downloaded can be what they belong to. */
    private boolean isDownloadedAround(List<Integer> line, int from, int count) {
        return line.subList(Math.max(0, from - MOST_STRAYS), Math.min(line.size(), from + count + MOST_STRAYS)).stream()
            .allMatch(i -> known(i) != null || !RouteUtils.isRouteWayMember(members.get(i)));
    }

    /** Returns where in the line one cannot go on from what is before: the places in the line. */
    private List<Integer> breaks(List<Integer> line) {
        List<Integer> breaks = new ArrayList<>();
        Set<Node> at = null;
        for (int i = 0; i < line.size(); i++) {
            int index = i;
            Way way = known(line.get(i));
            if (way == null || settled.containsKey(line.get(i))) {
                ThereAndBack.Split split = settled.get(line.get(i));
                boolean isLast = split != null && split.join() != null && split.all().stream().allMatch(m -> m <= line.get(index));
                at = isLast ? Set.of(split.join()) : null;
                continue;
            }
            Set<Node> ends = WayUtils.entrances(way);
            Set<Node> on = new HashSet<>(ends);
            if (at != null && Collections.disjoint(at, ends)) {
                breaks.add(i);
            } else if (at != null && !way.isClosed()) {
                on.removeAll(at);
            }
            at = on.isEmpty() ? ends : on;
        }
        return breaks;
    }

    /**
     * Ways that the route has more than once.
     *
     * @param extra the indices of the members that are superfluous
     * @param bothWays the indices of those that stay, but without their role: an extra one had the role for the other direction
     */
    public record Copies(List<Integer> extra, List<Integer> bothWays) {
    }

    /**
     * Finds members whose way the route has in another place as well, and that interrupt the route: it hardly ever uses a way
     * twice.
     *
     * @param route the route, of which only the tags are used
     * @param members its members
     * @param after only members after this index can be superfluous
     * @return these members
     */
    public static Copies copies(Relation route, List<RelationMember> members, int after) {
        return new DirectionSorter(route, members).copies(after);
    }

    private Copies copies(int after) {
        Map<Way, Integer> times = new HashMap<>();
        members.stream().filter(DirectionSorter::isKnown).forEach(m -> times.merge(m.getWay(), 1, Integer::sum));
        List<Integer> extra = new ArrayList<>();
        if (times.values().stream().allMatch(n -> n == 1)) {
            return new Copies(extra, List.of());
        }
        findSettled();
        List<Integer> line = new ArrayList<>(IntStream.range(0, members.size()).boxed().toList());
        // the last ones first: ways that are added go to the end of the list
        for (int end = members.size(); end > after + 1; end--) {
            int last = end - 1;
            if (known(last) == null || times.get(known(last)) < 2) {
                continue;
            }
            int from = last;
            while (from > after + 1 && known(from - 1) != null && times.get(known(from - 1)) > 1
                    && members.subList(from, end).stream().noneMatch(sameWay(from - 1))) {
                from--;
            }
            boolean isNextToCopy = last > 0 && known(last).equals(known(last - 1));
            for (int first : isNextToCopy ? new int[] {last} : new int[] {from, last}) {
                List<Integer> run = IntStream.range(first, end).boxed().toList();
                List<Integer> without = new ArrayList<>(line);
                without.removeAll(run);
                if (isNextToCopy || breaks(without).size() < breaks(line).size()) {
                    line.removeAll(run);
                    extra.addAll(run);
                    run.forEach(i -> times.merge(known(i), -1, Integer::sum));
                    end = first + 1;
                    break;
                }
            }
        }
        List<Integer> bothWays = line.stream().filter(i -> known(i) != null && !settled.containsKey(i) && hasDirection(i)
            && extra.stream().anyMatch(x -> known(x).equals(known(i)) && hasDirection(x)
                && !members.get(x).getRole().equals(members.get(i).getRole()))).toList();
        return new Copies(extra.stream().sorted().toList(), bothWays);
    }

    private boolean hasDirection(int i) {
        return !members.get(i).getRole().isEmpty();
    }

    private Predicate<RelationMember> sameWay(int i) {
        return m -> m.isWay() && m.getWay().equals(known(i));
    }

    /** Returns the ways that do not lie on a circle or between two of them. */
    private Set<Way> deadEnds() {
        Map<Node, Set<Edge>> left = new HashMap<>();
        edges.forEach((node, all) -> left.put(node, new HashSet<>(all)));
        Set<Way> dead = new HashSet<>();
        Deque<Node> check = new ArrayDeque<>(left.keySet());
        while (!check.isEmpty()) {
            Node node = check.pop();
            if (left.get(node).size() == 1) {
                Edge edge = left.get(node).iterator().next();
                left.get(node).clear();
                left.get(edge.other(node)).remove(edge);
                dead.add(edge.way());
                check.push(edge.other(node));
            }
        }
        return dead;
    }

    /**
     * Finds the ways with a role of which the other direction is missing, or only there for a part.
     *
     * @param route the route, of which only the tags are used
     * @param members its members
     * @return these ways, each with the node where people enter it according to its role
     */
    public static Map<Way, Node> open(Relation route, List<RelationMember> members) {
        ThereAndBack read = ThereAndBack.of(route, members);
        Map<Way, Node> open = new HashMap<>();
        read.splits().stream().filter(s -> !read.isComplete(s)).flatMap(s -> s.all().stream()).map(members::get)
            .filter(DirectionSorter::isKnown).forEach(m -> open.put(m.getWay(),
                m.hasRole(ThereAndBack.BACKWARD) ? m.getWay().lastNode() : m.getWay().firstNode()));
        return open;
    }

    /**
     * Returns whether the route joins a run of members on one side.
     *
     * @param side -1 for what is before it, 1 for what is after it
     * @param isEnd whether there is nothing on the other side: then what is on this side also has to lead there
     */
    private static boolean isReached(List<RelationMember> members, int i, int side, boolean isEnd) {
        int near = i + side;
        int far = near + side;
        if (near < 0 || near >= members.size()) {
            return true;
        }
        if (!isJoined(members, near, i)) {
            return false;
        }
        if (!isEnd || far < 0 || far >= members.size() || !isKnown(members.get(far)) || !isKnown(members.get(near))
                || members.get(near).getWay().isClosed()) {
            return true;
        }
        Way way = members.get(near).getWay();
        Way farther = members.get(far).getWay();
        return Stream.of(way.firstNode(), way.lastNode()).anyMatch(n -> !farther.containsNode(n)
            && members.get(i).getWay().containsNode(n));
    }

    /** Returns whether two members touch, as far as that is known. */
    private static boolean isJoined(List<RelationMember> members, int one, int next) {
        if (!isKnown(members.get(one)) || !isKnown(members.get(next))) {
            return true;
        }
        return touch(members.get(one).getWay(), members.get(next).getWay());
    }

    private static boolean touch(Way way, Way other) {
        if (way.isClosed() || other.isClosed()) {
            return way.getNodes().stream().anyMatch(other::containsNode);
        }
        return way.isFirstLastNode(other.firstNode()) || way.isFirstLastNode(other.lastNode());
    }
}
