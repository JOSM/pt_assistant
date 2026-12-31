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
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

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
     * @param join where the directions join
     */
    public record Repair(int first, int count, List<RelationMember> members, List<Integer> elsewhere, Node join) {
        /** Returns the ways of the stretch. */
        public Set<Way> ways() {
            Set<Way> ways = new LinkedHashSet<>();
            members.forEach(m -> ways.add(m.getWay()));
            return ways;
        }
    }

    /** A way with its ends; those on a closed way, such as a roundabout, are all the same place. */
    private record Edge(Way way, Node from, Node to) {
        Node other(Node node) {
            return node.equals(from) ? to : from;
        }
    }

    private final Relation route;
    private final List<RelationMember> members;
    /** For the nodes of closed ways: the node that stands for all of them. */
    private final Map<Node, Node> onRing = new HashMap<>();
    private final Map<Node, List<Edge>> edges = new HashMap<>();
    /** The indices of the members that touch a place. */
    private final Map<Node, Set<Integer>> touching = new HashMap<>();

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
        if (!RouteUtils.isBicycleRoute(route) || route.hasTag("roundtrip", "yes")) {
            return List.of();
        }
        DirectionSorter sorter = new DirectionSorter(route, members);
        return sorter.circles().stream().map(sorter::repair).filter(Objects::nonNull).toList();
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
                    || (elsewhere.isEmpty() && (now.equals(arranged) || isRight(first, after)))) {
                return null;
            }
            return new Repair(first, now.size(), arranged, elsewhere, exit(side(circle, nodes, part, join)));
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

    private static Node exit(List<Step> steps) {
        return steps.get(steps.size() - 1).to();
    }

    private boolean isRight(int first, int after) {
        ThereAndBack read = ThereAndBack.of(route, members);
        return IntStream.range(first, after).allMatch(i -> read.problems(i).isEmpty() && read.use(i) != ThereAndBack.Use.BOTH);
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
        List<Step> there = reversed(other);
        List<Step> back = reversed(one);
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

    private static List<Step> reversed(List<Step> steps) {
        List<Step> reversed = new ArrayList<>(steps.stream().map(s -> new Step(s.way(), s.to(), s.from())).toList());
        Collections.reverse(reversed);
        return reversed;
    }

    private static boolean isAllowed(List<Step> steps) {
        return steps.stream().noneMatch(ThereAndBack::isAgainstOneway);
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
     * Finds the members that interrupt the route: they do not join what is before and after them, while that would join
     * without them.
     *
     * @param members the members
     * @return their indices
     */
    public static List<Integer> loose(List<RelationMember> members) {
        List<Integer> found = new ArrayList<>();
        int from = 0;
        for (int i = 1; i < members.size(); i++) {
            if (!isJoined(members, i - 1, i)) {
                if (from > 0 && isJoined(members, from - 1, i)) {
                    IntStream.range(from, i).forEach(found::add);
                }
                from = i;
            }
        }
        return found;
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
        Way way = members.get(one).getWay();
        Way other = members.get(next).getWay();
        if (way.isClosed() || other.isClosed()) {
            return way.getNodes().stream().anyMatch(other::containsNode);
        }
        return way.isFirstLastNode(other.firstNode()) || way.isFirstLastNode(other.lastNode());
    }
}
