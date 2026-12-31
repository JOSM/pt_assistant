// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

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
        OTHER
    }

    /** What is wrong with a member. */
    public enum Problem {
        NOT_DOWNLOADED,
        /** It has no role, but it can only be taken in one direction. */
        ROLE_MISSING,
        /** Its role says that it is taken against its oneway direction. */
        AGAINST_ONEWAY,
        /** It does not touch the way before it, or, where the directions part, the one before it in the same direction. */
        NOT_CONNECTED,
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
     * @param part where the directions part; null if the route starts with this stretch
     * @param join where they join again; null if they do not
     */
    public record Split(List<Integer> there, List<Integer> back, Node part, Node join) {
    }

    /**
     * A way that is taken from one of its ends to the other.
     *
     * @param way the way
     * @param from the node where it is entered
     */
    public record Step(Way way, Node from) {
        /** Returns the node where the way is left. */
        public Node to() {
            return from.equals(way.firstNode()) ? way.lastNode() : way.firstNode();
        }

        String role() {
            return from.equals(way.firstNode()) ? FORWARD : BACKWARD;
        }
    }

    private final List<RelationMember> members;
    private final boolean bicycle;
    private final Use[] uses;
    private final List<Set<Problem>> problems = new ArrayList<>();
    private final List<Split> splits = new ArrayList<>();

    /** Where the route can go on; null if that is not known: at its start, and after a way that is not downloaded. */
    private Set<Node> at;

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
            } else if (!isKnown(member)) {
                uses[i] = Use.BOTH;
                add(i++, Problem.NOT_DOWNLOADED);
                at = null;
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
        if (at != null && Collections.disjoint(at, ends)) {
            add(i, Problem.NOT_CONNECTED);
        } else if (at != null && !way.isClosed()) {
            Set<Node> on = new HashSet<>(ends);
            on.removeAll(at);
            // both ends can touch the way before it: then either can be the one where it goes on
            ends = on.isEmpty() ? ends : on;
        }
        at = ends;
    }

    /** Returns where a way can be left: at its ends, or anywhere if it is a ring. */
    private static Set<Node> ends(Way way) {
        return way.isClosed() ? new HashSet<>(way.getNodes()) : new HashSet<>(Arrays.asList(way.firstNode(), way.lastNode()));
    }

    /** Reads the ways with a role from here on, up to where the directions join; returns the index after them. */
    private int readSplit(int first) {
        Set<Node> before = at;
        Step firstStep = step(members.get(first));
        Node part = before == null ? null : before.contains(firstStep.from()) ? firstStep.from()
            : before.contains(firstStep.to()) ? firstStep.to() : null;
        if (before != null && part == null) {
            add(first, Problem.NOT_CONNECTED);
        }
        List<Integer> there = new ArrayList<>();
        List<Integer> back = new ArrayList<>();
        // the way there grows from its end, the way back, which is listed the other way round, from its start
        Node thereEnd = part == null ? firstStep.from() : part;
        Node backStart = thereEnd;
        int i = first;
        for (; i < members.size() && !joined(there, back, thereEnd, backStart); i++) {
            RelationMember member = members.get(i);
            if (!RouteUtils.isRouteWayMember(member)) {
                uses[i] = Use.OTHER;
                continue;
            }
            if (!isKnown(member) || !hasDirection(member)) {
                break;
            }
            Step step = step(member);
            if (step.from().equals(thereEnd) && (there.isEmpty() || !step.to().equals(backStart))) {
                there.add(i);
                thereEnd = step.to();
                uses[i] = Use.THERE;
            } else {
                // a route can also start with this stretch, at two places that are not the same
                if (!step.to().equals(backStart) && (part != null || !back.isEmpty())) {
                    add(i, Problem.NOT_CONNECTED);
                }
                back.add(i);
                backStart = step.from();
                uses[i] = Use.BACK;
            }
            if (bicycle && isAgainstOneway(step)) {
                add(i, Problem.AGAINST_ONEWAY);
            }
        }
        boolean joined = joined(there, back, thereEnd, backStart);
        // what comes next is not known if it is not downloaded, and there is nothing to join at the end of the route
        boolean goesOn = i < members.size() && isKnownWay(members.get(i));
        if (!joined && goesOn && back.isEmpty()) {
            // a route can go around in a circle and come back where it was
            if (before != null && !thereEnd.equals(part)) {
                add(first, Problem.NO_WAY_BACK);
            }
        } else if (!joined && !back.isEmpty() && (goesOn || i == members.size())) {
            add(back.get(back.size() - 1), Problem.NOT_JOINED);
        }
        splits.add(new Split(List.copyOf(there), List.copyOf(back), part, joined ? thereEnd : null));
        at = new HashSet<>(Set.of(thereEnd));
        if (!joined && !back.isEmpty()) {
            at.add(backStart);
        }
        return i;
    }

    private static boolean isKnownWay(RelationMember member) {
        return RouteUtils.isRouteWayMember(member) && isKnown(member);
    }

    private static boolean joined(List<Integer> there, List<Integer> back, Node thereEnd, Node backStart) {
        return !there.isEmpty() && !back.isEmpty() && thereEnd.equals(backStart);
    }

    private static Step step(RelationMember member) {
        Way way = member.getWay();
        return new Step(way, member.hasRole(BACKWARD) ? way.lastNode() : way.firstNode());
    }

    /** Returns whether bicycles may not take the way in this direction. */
    public static boolean isAgainstOneway(Step step) {
        int oneway = RouteUtils.isOnewayForBicycles(step.way());
        return oneway != 0 && !step.way().isClosed() && step.from().equals(oneway == 1 ? step.way().lastNode() : step.way().firstNode());
    }

    private void add(int member, Problem problem) {
        problems.get(member).add(problem);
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
        return there.way().equals(back.way()) && there.from().equals(back.to());
    }

    private static void addSplit(List<RelationMember> members, List<Step> there, List<Step> back) {
        there.forEach(s -> members.add(new RelationMember(s.role(), s.way())));
        back.forEach(s -> members.add(new RelationMember(s.role(), s.way())));
    }
}
