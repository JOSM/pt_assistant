// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Which ways of a bicycle, foot or horse route are taken in both directions, and which only on the way there or on the
 * way back.
 *
 * <p>Ways taken both ways have no role. Where the directions part, the relation lists all ways of the way there, and then
 * all ways of the way back, both starting where they part. The role of these ways only tells whether they are taken in
 * the direction in which they are drawn: {@code forward}, or against it: {@code backward}. It does not tell there from
 * back.
 */
public final class ThereAndBack {
    /** The role of a way that is taken in the direction in which it is drawn. */
    public static final String FORWARD = "forward";
    /** The role of a way that is taken against the direction in which it is drawn. */
    public static final String BACKWARD = "backward";

    /** In which direction of the route a member is taken. */
    public enum Use {
        /** In both. */
        BOTH,
        THERE,
        BACK,
        /** Not a way of the route itself: a guidepost, or a way of an alternative. */
        OTHER,
        /** There or back: a way that is not downloaded hides which of them. */
        UNKNOWN
    }

    /** What is wrong with a member. */
    public enum Problem {
        NOT_DOWNLOADED,
        /** It has no role, but it can only be taken in one direction. */
        ROLE_MISSING,
        /** It is listed twice, for the way there and for the way back, although one time without a role is enough. */
        ROLE_NOT_NEEDED,
        /** Its role says that it is taken against its oneway direction. */
        AGAINST_ONEWAY,
        /** It does not touch the way before it, or, where the directions part, the one before it in the same direction. */
        NOT_CONNECTED,
        /** It is a way back, but these are listed in the order in which they are taken. */
        WRONG_ORDER,
        /** The first way of a stretch that is only there in one direction. */
        NO_WAY_BACK,
        /** The last way of a way back that does not start where the way there ends. */
        NOT_JOINED
    }

    /**
     * A stretch between the places where the directions part and join.
     *
     * @param there the indices of the members of the way there, in the order in which they are taken
     * @param back those of the way back, in the order in which they are listed: the last one is taken first
     * @param part where the directions part, for a ring one of its nodes; null if the route starts with this stretch
     * @param join where they join again, for a ring the node where the way there reaches it; null if they do not
     */
    public record Split(List<Integer> there, List<Integer> back, Node part, Node join) {
    }

    /**
     * A way that is taken from one place to another.
     *
     * @param way the way
     * @param from the node where it is entered
     * @param to the node where it is left
     */
    public record Step(Way way, Node from, Node to) {
        /** A way that is taken from one of its ends to the other. */
        public Step(Way way, Node from) {
            this(way, from, WayUtils.getOtherNode(way, from));
        }

        /** Returns the same way, taken in the other direction. */
        public Step reversed() {
            return new Step(way, to, from);
        }

        String role() {
            // a ring can be entered anywhere, and is taken in the direction in which it is drawn
            return way.isClosed() || from.equals(way.firstNode()) ? FORWARD : BACKWARD;
        }
    }

    /** What is wrong with a stretch of which one of the directions is not complete. */
    private static final Set<Problem> INCOMPLETE = EnumSet.of(Problem.NO_WAY_BACK, Problem.NOT_JOINED, Problem.NOT_CONNECTED);

    private final List<RelationMember> members;
    private final boolean bicycle;
    private final Use[] uses;
    private final List<Set<Problem>> problems = new ArrayList<>();
    private final List<Split> splits = new ArrayList<>();

    /** Where the route can go on; null if that is not known: at its start, and after a way that is not downloaded. */
    private Set<Node> goesOnAt;

    private ThereAndBack(Relation route, List<RelationMember> members) {
        this.members = List.copyOf(members);
        this.bicycle = RouteUtils.isBicycleRoute(route);
        this.uses = new Use[members.size()];
        for (int i = 0; i < members.size(); i++) {
            problems.add(EnumSet.noneOf(Problem.class));
        }
        read();
    }

    /**
     * Finds out how the members are taken.
     *
     * @param route the route, of which only the tags are used
     * @param members its members, which can be others than those it has in the data
     * @return how they are taken
     */
    public static ThereAndBack of(Relation route, List<RelationMember> members) {
        return new ThereAndBack(route, members);
    }

    /** Returns in which direction a member is taken. */
    public Use use(int member) {
        return uses[member];
    }

    /** Returns what is wrong with a member, the most important first. */
    public List<Problem> problems(int member) {
        return List.copyOf(problems.get(member));
    }

    /** Returns the stretches where the directions part, in the order of the route. */
    public List<Split> splits() {
        return Collections.unmodifiableList(splits);
    }

    /** Returns the members. */
    public List<RelationMember> members() {
        return members;
    }

    private void read() {
        int i = 0;
        while (i < members.size()) {
            RelationMember member = members.get(i);
            if (!RouteUtils.isRouteWayMember(member)) {
                uses[i++] = Use.OTHER;
            } else if (!isKnown(member) && hasDirection(member)) {
                i = readHidden(i);
            } else if (!isKnown(member)) {
                uses[i] = Use.BOTH;
                add(i++, Problem.NOT_DOWNLOADED);
                goesOnAt = null;
            } else if (hasDirection(member)) {
                i = readSplit(i);
            } else {
                readShared(i++, member.getWay());
            }
        }
    }

    private static boolean isKnown(RelationMember member) {
        return member.getWay().isUsable() && member.getWay().getNodesCount() > 1;
    }

    private static boolean hasDirection(RelationMember member) {
        return member.hasRole(FORWARD, BACKWARD);
    }

    private void readShared(int i, Way way) {
        uses[i] = Use.BOTH;
        if (bicycle && !way.isClosed() && RouteUtils.isOnewayForBicycles(way) != 0) {
            add(i, Problem.ROLE_MISSING);
        }
        Set<Node> ends = ends(way);
        if (goesOnAt != null && Collections.disjoint(goesOnAt, ends)) {
            add(i, Problem.NOT_CONNECTED);
        } else if (goesOnAt != null && !way.isClosed()) {
            Set<Node> on = new HashSet<>(ends);
            on.removeAll(goesOnAt);
            // both ends can touch the way before it: then either can be the one where it goes on
            ends = on.isEmpty() ? ends : on;
        }
        goesOnAt = ends;
    }

    /** Returns where a way can be left: at its ends, or anywhere if it is a ring. */
    private static Set<Node> ends(Way way) {
        return way.isClosed() ? new HashSet<>(way.getNodes()) : new HashSet<>(Arrays.asList(way.firstNode(), way.lastNode()));
    }

    /** Reads the ways with a role from one on that is not downloaded; returns the index after them. */
    private int readHidden(int first) {
        int i = first;
        for (; i < members.size() && (!RouteUtils.isRouteWayMember(members.get(i)) || hasDirection(members.get(i))); i++) {
            RelationMember member = members.get(i);
            uses[i] = RouteUtils.isRouteWayMember(member) ? Use.UNKNOWN : Use.OTHER;
            if (uses[i] == Use.UNKNOWN && !isKnown(member)) {
                add(i, Problem.NOT_DOWNLOADED);
            } else if (uses[i] == Use.UNKNOWN) {
                checkOneway(i, step(member));
            }
        }
        goesOnAt = null;
        return i;
    }

    private void checkOneway(int i, Step step) {
        if (bicycle && isAgainstOneway(step)) {
            add(i, Problem.AGAINST_ONEWAY);
        }
    }

    /** Reads the ways with a role from here on, up to where the directions join; returns the index after them. */
    private int readSplit(int first) {
        Set<Node> before = goesOnAt;
        Step firstStep = step(members.get(first));
        // a ring can be left and reached again at different nodes: then the directions part on all of it
        Set<Node> part = before == null ? null : partOf(before, firstStep);
        if (before != null && part == null) {
            add(first, Problem.NOT_CONNECTED);
        }
        List<Integer> there = new ArrayList<>();
        List<Integer> back = new ArrayList<>();
        // the way there grows from its end, the way back, which is listed the other way round, from its start
        Set<Node> thereEnd = part == null ? entries(firstStep) : part;
        // empty when it is not known, after a way that is not downloaded
        Set<Node> backStart = thereEnd;
        int i = first;
        for (; i < members.size() && !joined(there, back, thereEnd, backStart); i++) {
            RelationMember member = members.get(i);
            if (!RouteUtils.isRouteWayMember(member)) {
                uses[i] = Use.OTHER;
                continue;
            }
            if (!hasDirection(member) || (!isKnown(member) && back.isEmpty())) {
                break;
            }
            if (!isKnown(member)) {
                uses[i] = Use.BACK;
                add(i, Problem.NOT_DOWNLOADED);
                back.add(i);
                backStart = Set.of();
                continue;
            }
            Step step = step(member);
            boolean follows = touch(entries(step), thereEnd) && !backStart.isEmpty()
                && (there.isEmpty() || !touch(exits(step), backStart));
            if (follows || (part != null && !there.isEmpty() && back.isEmpty() && isBeforeBack(i, backStart))) {
                if (!follows) {
                    add(i, Problem.NOT_CONNECTED);
                }
                there.add(i);
                thereEnd = exits(step);
                uses[i] = Use.THERE;
            } else {
                // a route can also start with this stretch, at two places that are not the same
                if (!backStart.isEmpty() && !touch(exits(step), backStart) && (part != null || !back.isEmpty())) {
                    add(i, Problem.NOT_CONNECTED);
                }
                back.add(i);
                backStart = entries(step);
                uses[i] = Use.BACK;
            }
            checkOneway(i, step);
        }
        // what comes next is not known if it is not downloaded, and there is nothing to join at the end of the route
        boolean goesOn = i < members.size() && isKnownWay(members.get(i));
        boolean joined = joined(there, back, thereEnd, backStart)
            || (goesOn && !there.isEmpty() && !back.isEmpty() && joinOnRing(members.get(i), thereEnd, backStart));
        if (!joined && goesOn && back.isEmpty()) {
            // a route can go around in a circle and come back where it was
            if (before != null && (part == null || !touch(thereEnd, part))) {
                add(first, Problem.NO_WAY_BACK);
            }
        } else if (!joined && !back.isEmpty() && !backStart.isEmpty() && (goesOn || i == members.size())) {
            add(back.get(back.size() - 1), Problem.NOT_JOINED);
        } else if (joined && goesOn && !hasDirection(members.get(i))) {
            thereEnd = endBeforeWrongOrder(there, back, thereEnd, ends(members.get(i).getWay()));
        }
        findTakenBothWays(there, back);
        splits.add(new Split(List.copyOf(there), List.copyOf(back), part == null ? null : anyOf(part),
            joined ? anyOf(thereEnd) : null));
        boolean isEndKnown = back.isEmpty() ? i == members.size() || goesOn : !backStart.isEmpty();
        goesOnAt = isEndKnown ? new HashSet<>(thereEnd) : null;
        if (isEndKnown && !back.isEmpty() && !hasWrongOrder(back)) {
            goesOnAt.addAll(backStart);
        }
        return i;
    }

    /** Returns whether a way that does not follow the way there still belongs to it: the way back only starts after it. */
    private boolean isBeforeBack(int i, Set<Node> part) {
        RelationMember member = members.get(i);
        if (touch(exits(step(member)), part)) {
            return false;
        }
        return members.stream().skip(i + 1L).takeWhile(m -> !RouteUtils.isRouteWayMember(m) || hasDirection(m))
            .filter(ThereAndBack::isKnownWay).anyMatch(m -> touch(exits(step(m)), part));
    }

    /**
     * If a way back is listed in the order in which it is taken, it looks like a longer way there. The route then goes on from
     * a place in the middle of it: what comes after that place is moved to the way back.
     *
     * @return the end of the way there
     */
    private Set<Node> endBeforeWrongOrder(List<Integer> there, List<Integer> back, Set<Node> thereEnd, Set<Node> next) {
        if (touch(thereEnd, next)) {
            return thereEnd;
        }
        for (int k = there.size() - 2; k >= 0; k--) {
            Set<Node> end = exits(step(members.get(there.get(k))));
            if (touch(end, next)) {
                List<Integer> moved = there.subList(k + 1, there.size());
                back.addAll(0, moved);
                moved.clear();
                for (int i : back) {
                    uses[i] = Use.BACK;
                    add(i, Problem.WRONG_ORDER);
                }
                return end;
            }
        }
        return thereEnd;
    }

    private boolean hasWrongOrder(List<Integer> back) {
        return problems.get(back.get(0)).contains(Problem.WRONG_ORDER);
    }

    /** Returns whether nothing is missing in a stretch, as far as that is known. At its end a route can end in two places. */
    public boolean isComplete(Split split) {
        boolean isAtEnd = Math.max(last(split.there()), last(split.back())) == members.size() - 1;
        return Stream.concat(split.there().stream(), split.back().stream()).flatMap(i -> problems.get(i).stream())
            .noneMatch(p -> INCOMPLETE.contains(p) && !(p == Problem.NOT_JOINED && isAtEnd && !split.there().isEmpty()));
    }

    /** Returns whether the route starts with a stretch. */
    public boolean isAtStart(Split split) {
        return wayBefore(split) == null;
    }

    /** Returns whether a way that is not downloaded hides where the directions part. */
    public boolean isPartHidden(Split split) {
        RelationMember before = wayBefore(split);
        return split.part() == null && before != null && !isKnown(before);
    }

    /** Returns whether a way that is not downloaded hides where the directions join. */
    public boolean isJoinHidden(Split split) {
        int last = Math.max(last(split.there()), last(split.back()));
        return split.join() == null && (!isKnown(members.get(last)) || members.stream().skip(last + 1L)
            .filter(RouteUtils::isRouteWayMember).findFirst().filter(m -> !isKnown(m)).isPresent());
    }

    private RelationMember wayBefore(Split split) {
        int first = Stream.concat(split.there().stream(), split.back().stream()).min(Integer::compare).orElseThrow();
        return members.subList(0, first).stream().filter(RouteUtils::isRouteWayMember).reduce((a, b) -> b).orElse(null);
    }

    private static int last(List<Integer> indices) {
        return indices.isEmpty() ? -1 : indices.get(indices.size() - 1);
    }

    /** Returns where the directions part: a node, or the ring before the first way; null if that way does not touch it. */
    private static Set<Node> partOf(Set<Node> before, Step first) {
        if (!touch(before, entries(first)) && !touch(before, exits(first))) {
            return null;
        }
        // only a ring can be left at more than two nodes
        if (before.size() > 2) {
            return before;
        }
        Set<Node> part = new HashSet<>(touch(before, entries(first)) ? entries(first) : exits(first));
        part.retainAll(before);
        return part;
    }

    private static boolean joinOnRing(RelationMember next, Set<Node> thereEnd, Set<Node> backStart) {
        Way ring = next.getWay();
        return ring.isClosed() && thereEnd.stream().anyMatch(ring::containsNode) && backStart.stream().anyMatch(ring::containsNode);
    }

    /** A way that is taken there as well as back needs no role, and has its place among the ways that are taken both ways. */
    private void findTakenBothWays(List<Integer> there, List<Integer> back) {
        for (int i : there) {
            for (int j : back) {
                if (members.get(i).getWay().equals(members.get(j).getWay())) {
                    add(i, Problem.ROLE_NOT_NEEDED);
                    add(j, Problem.ROLE_NOT_NEEDED);
                }
            }
        }
    }

    private static Set<Node> entries(Step step) {
        return step.way().isClosed() ? ends(step.way()) : Set.of(step.from());
    }

    private static Set<Node> exits(Step step) {
        return step.way().isClosed() ? ends(step.way()) : Set.of(step.to());
    }

    private static boolean touch(Set<Node> one, Set<Node> other) {
        return !Collections.disjoint(one, other);
    }

    private static Node anyOf(Set<Node> nodes) {
        return nodes.iterator().next();
    }

    private static boolean isKnownWay(RelationMember member) {
        return RouteUtils.isRouteWayMember(member) && isKnown(member);
    }

    private static boolean joined(List<Integer> there, List<Integer> back, Set<Node> thereEnd, Set<Node> backStart) {
        return !there.isEmpty() && !back.isEmpty() && touch(thereEnd, backStart);
    }

    private static Step step(RelationMember member) {
        Way way = member.getWay();
        return new Step(way, member.hasRole(BACKWARD) ? way.lastNode() : way.firstNode());
    }

    /** Returns whether bicycles may not take the way in this direction. */
    public static boolean isAgainstOneway(Step step) {
        return !step.way().isClosed() && RouteUtils.isAgainstOnewayForBicycles(step.way(), step.from());
    }

    private void add(int member, Problem problem) {
        problems.get(member).add(problem);
    }

    /** Returns the same ways, taken in the other direction. */
    public static List<Step> reversed(List<Step> steps) {
        List<Step> reversed = new ArrayList<>(steps.stream().map(Step::reversed).toList());
        Collections.reverse(reversed);
        return reversed;
    }

    /**
     * Makes the members of a stretch of a route from the ways that are taken there and back.
     *
     * @param there the way there
     * @param back the way back, in the order in which it is taken: it starts where the way there ends, and ends where it
     *     starts
     * @return the members, in order: those that are taken both ways have no role
     */
    public static List<RelationMember> arrange(List<Step> there, List<Step> back) {
        List<Step> listedBack = new ArrayList<>(back);
        Collections.reverse(listedBack);
        List<RelationMember> members = new ArrayList<>();
        int nextBack = 0;
        List<Step> onlyThere = new ArrayList<>();
        for (Step step : there) {
            int shared = nextBack;
            while (shared < listedBack.size() && !isSame(step, listedBack.get(shared))) {
                shared++;
            }
            if (shared == listedBack.size()) {
                onlyThere.add(step);
                continue;
            }
            addSplit(members, onlyThere, listedBack.subList(nextBack, shared));
            onlyThere.clear();
            members.add(new RelationMember("", step.way()));
            nextBack = shared + 1;
        }
        addSplit(members, onlyThere, listedBack.subList(nextBack, listedBack.size()));
        return members;
    }

    private static boolean isSame(Step there, Step back) {
        return there.way().equals(back.way()) && (there.way().isClosed() || there.from().equals(back.to()));
    }

    private static void addSplit(List<RelationMember> members, List<Step> there, List<Step> back) {
        there.forEach(s -> members.add(new RelationMember(s.role(), s.way())));
        back.forEach(s -> members.add(new RelationMember(s.role(), s.way())));
    }
}
