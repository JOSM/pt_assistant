// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.BBox;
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
        /** It is there, but not in its place in the list. */
        WRONG_ORDER,
        /** The first way of a stretch that is only there in one direction. */
        NO_WAY_BACK,
        /** The last way of a way back that does not start where the way there ends, nor at the same junction. */
        NOT_JOINED
    }

    /**
     * A stretch between the places where the directions part and join.
     *
     * @param there the indices of the members of the way there, in the order in which they are taken
     * @param back those of the way back, in the order in which they have to be listed: the last one is taken first
     * @param part where the directions part, for a ring one of its nodes; null if the route starts with this stretch
     * @param join where they join again, for a ring the node where the way there reaches it; null if they do not
     */
    public record Split(List<Integer> there, List<Integer> back, Node part, Node join) {
        /** Returns the indices of all members, in the order in which they have to be listed. */
        public List<Integer> all() {
            return Stream.concat(there.stream(), back.stream()).toList();
        }

        /** Returns the index of the first member. */
        public int first() {
            return Collections.min(all());
        }

        /** Returns the index of the last member. */
        public int last() {
            return Collections.max(all());
        }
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

    /** How far apart the nodes of one junction can be: farther away the same number is that of another junction. */
    private static final double JUNCTION_METRES = 1000;
    private static final Pattern JUNCTION_NUMBER = Pattern.compile("[ilnr][chimpw]n_ref");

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
                int after = readWhole(i);
                after = after > i ? after : readWithGaps(i);
                i = after > i ? after : readSplit(i);
            } else {
                readShared(i++, member.getWay());
            }
        }
    }

    private static boolean isKnown(RelationMember member) {
        return member.getWay().isUsable() && member.getWay().getNodesCount() > 1;
    }

    static boolean hasDirection(RelationMember member) {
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
        } else if (!joined && !back.isEmpty() && !backStart.isEmpty()
                && (goesOn || (i == members.size() && !isSameJunction(anyOf(thereEnd), anyOf(backStart))))) {
            add(back.get(back.size() - 1), Problem.NOT_JOINED);
        }
        findTakenBothWays(there, back);
        splits.add(new Split(List.copyOf(there), List.copyOf(back), part == null ? null : anyOf(part),
            joined ? anyOf(thereEnd) : null));
        boolean isEndKnown = back.isEmpty() ? i == members.size() || goesOn : !backStart.isEmpty();
        goesOnAt = isEndKnown ? new HashSet<>(thereEnd) : null;
        if (isEndKnown && !back.isEmpty()) {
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
     * Reads the ways with a role from here on if none is missing, whatever the order in which they are listed.
     *
     * @return the index after them; the given one if that is not certain
     */
    private int readWhole(int first) {
        Map<Integer, Step> steps = new LinkedHashMap<>();
        int i = first;
        for (; i < members.size() && (!RouteUtils.isRouteWayMember(members.get(i)) || hasDirection(members.get(i))); i++) {
            if (RouteUtils.isRouteWayMember(members.get(i))) {
                if (!isKnown(members.get(i))) {
                    return first;
                }
                steps.put(i, step(members.get(i)));
            }
        }
        List<StepChain> chains = StepChain.of(steps);
        boolean goesOn = i < members.size();
        if (chains.size() != 1 || (goesOn && !isKnown(members.get(i)))
                || (goesOnAt == null && IntStream.range(0, first).anyMatch(k -> uses[k] != Use.OTHER))) {
            return first;
        }
        List<Integer> listed = List.copyOf(steps.keySet());
        Split split = splitsOf(chains.get(0), goesOnAt, goesOn ? ends(members.get(i).getWay()) : null).stream()
            .max(Comparator.<Split>comparingInt(s -> inPlace(s.all()).size()).thenComparing(s -> !s.back().isEmpty())).orElse(null);
        if (split == null || (!chains.get(0).isCircle() && isRatherGap(first, listed.size() - inPlace(split.all()).size()))) {
            return first;
        }
        for (int k : listed) {
            uses[k] = split.there().contains(k) ? Use.THERE : Use.BACK;
            checkOneway(k, steps.get(k));
        }
        for (int k = first; k < i; k++) {
            uses[k] = uses[k] == null ? Use.OTHER : uses[k];
        }
        // the way back can also be listed before the way there
        if (!Stream.concat(split.back().stream(), split.there().stream()).toList().equals(listed)) {
            // listed in the order in which it is taken, the way back is wrong as a whole
            boolean isTurned = split.back().size() > 1
                && split.back().equals(split.back().stream().sorted(Comparator.reverseOrder()).toList());
            List<Integer> right = isTurned ? split.there() : inPlace(split.all());
            split.all().stream().filter(k -> !right.contains(k)).forEach(k -> add(k, Problem.WRONG_ORDER));
        }
        findTakenBothWays(split.there(), split.back());
        List<Node> nodes = chains.get(0).nodes();
        if (!goesOn && !chains.get(0).isCircle() && !isSameJunction(nodes.get(0), nodes.get(nodes.size() - 1))) {
            add(split.back().get(split.back().size() - 1), Problem.NOT_JOINED);
        }
        splits.add(split);
        goesOnAt = split.join() == null ? null : Set.of(split.join());
        return i;
    }

    /** Returns whether fewer ways are missing than are out of place, if the directions do not end or start in two places. */
    private boolean isRatherGap(int first, int outOfPlace) {
        DirectionGap.Stretch stretch = outOfPlace == 0 ? null : DirectionGap.read(members, first);
        return stretch != null && !stretch.gaps().isEmpty() && stretch.gaps().size() <= outOfPlace;
    }

    /**
     * Reads the ways with a role from here on if it is clear where the other ones are missing.
     *
     * @return the index after them; the given one if it is not
     */
    private int readWithGaps(int first) {
        DirectionGap.Stretch stretch = DirectionGap.read(members, first);
        if (stretch == null || stretch.gaps().isEmpty()) {
            return first;
        }
        List<Integer> back = new ArrayList<>(stretch.back());
        Collections.reverse(back);
        Split split = new Split(stretch.there(), back, stretch.part(), stretch.join());
        for (int i : split.all()) {
            uses[i] = stretch.there().contains(i) ? Use.THERE : Use.BACK;
            checkOneway(i, step(members.get(i)));
        }
        if (goesOnAt != null && stretch.part() != null && !goesOnAt.contains(stretch.part())) {
            add(first, Problem.NOT_CONNECTED);
        }
        for (DirectionGap gap : stretch.gaps()) {
            // the list of the way back starts where the directions part
            int place = gap.isThere() ? gap.at() : back.size() - gap.at();
            List<Integer> ways = gap.isThere() ? stretch.there() : back;
            if (place == ways.size()) {
                add(split.all().get(split.all().size() - 1), Problem.NOT_JOINED);
            } else {
                add(ways.get(place), Problem.NOT_CONNECTED);
            }
        }
        splits.add(split);
        goesOnAt = stretch.join() == null ? null : Set.of(stretch.join());
        return split.last() + 1;
    }

    /**
     * Returns the stretches that a chain can be.
     *
     * @param before where the route comes from; null if it starts here
     * @param next where it goes on; null if it ends here
     */
    private static List<Split> splitsOf(StepChain chain, Set<Node> before, Set<Node> next) {
        List<Integer> parts = before == null ? List.of() : chain.placesOf(before);
        List<Integer> joins = next == null ? List.of() : chain.placesOf(next);
        // it has to be certain where at least one of them is
        if ((before != null && parts.size() != 1) || (next != null && joins.size() != 1) || (before == null && next == null)) {
            return List.of();
        }
        int last = chain.members().size();
        if (chain.isCircle()) {
            List<Integer> all = IntStream.range(0, last).boxed().toList();
            return (before == null ? all : parts).stream().flatMap(part -> (next == null ? all : joins).stream()
                .map(join -> split(chain, chain.between(part, join), part.equals(join) ? List.of() : chain.between(join, part),
                    before == null ? null : part, next == null ? null : join))).toList();
        }
        if (next == null && parts.get(0) > 0 && parts.get(0) < last) {
            return List.of(split(chain, chain.between(parts.get(0), last), chain.between(0, parts.get(0)), parts.get(0), null));
        }
        return before == null && joins.get(0) > 0 && joins.get(0) < last
            ? List.of(split(chain, chain.between(0, joins.get(0)), chain.between(joins.get(0), last), null, joins.get(0))) : List.of();
    }

    /** Makes a stretch of the way there and the way back, both in the order in which they are taken. */
    private static Split split(StepChain chain, List<Integer> there, List<Integer> back, Integer part, Integer join) {
        List<Integer> listedBack = new ArrayList<>(back);
        Collections.reverse(listedBack);
        return new Split(List.copyOf(there), List.copyOf(listedBack), part == null ? null : chain.nodes().get(part),
            join == null ? null : chain.nodes().get(join));
    }

    /** Returns the most members that can stay where they are if they are put in this order. */
    private static List<Integer> inPlace(List<Integer> order) {
        // for each length the last member of a rising row that is as low as possible, and for each member the one before it
        List<Integer> ends = new ArrayList<>();
        Map<Integer, Integer> before = new HashMap<>();
        for (int i : order) {
            int length = -1 - Collections.binarySearch(ends, i);
            if (length > 0) {
                before.put(i, ends.get(length - 1));
            }
            if (length == ends.size()) {
                ends.add(i);
            } else {
                ends.set(length, i);
            }
        }
        List<Integer> row = new ArrayList<>();
        for (Integer i = ends.get(ends.size() - 1); i != null; i = before.get(i)) {
            row.add(i);
        }
        return row;
    }

    /** Returns the members with the ways that are in the wrong order where they have to be listed. */
    public List<RelationMember> inOrder() {
        List<RelationMember> sorted = new ArrayList<>(members);
        for (Split split : splits.stream().filter(this::isWrongOrder).toList()) {
            List<Integer> places = split.all().stream().sorted().toList();
            for (int i = 0; i < places.size(); i++) {
                sorted.set(places.get(i), members.get(split.all().get(i)));
            }
        }
        return sorted;
    }

    /** Returns whether members of a stretch are not in their place in the list. */
    public boolean isWrongOrder(Split split) {
        return split.all().stream().anyMatch(i -> problems.get(i).contains(Problem.WRONG_ORDER));
    }

    /** Returns the other nodes of a numbered junction: its roads can meet the route in several places. */
    public static List<Node> otherNodesOfJunction(Node node) {
        if (node.getDataSet() == null || node.keys().noneMatch(k -> JUNCTION_NUMBER.matcher(k).matches())) {
            return List.of();
        }
        double degrees = JUNCTION_METRES / 111_000;
        BBox around = new BBox(node);
        around.addLatLon(node.getCoor(), degrees / Math.cos(Math.toRadians(node.lat())));
        return node.getDataSet().searchNodes(around).stream()
            .filter(n -> n.isUsable() && !n.equals(node) && isSameJunction(node, n)).toList();
    }

    /** Returns whether two nodes are parts of one junction of a network, with the same number. */
    public static boolean isSameJunction(Node one, Node other) {
        return one.keys().anyMatch(k -> JUNCTION_NUMBER.matcher(k).matches() && one.get(k).equals(other.get(k)))
            && one.isLatLonKnown() && other.isLatLonKnown() && one.greatCircleDistance(other) < JUNCTION_METRES;
    }

    /** Returns whether nothing is missing in a stretch, as far as that is known. At its end a route can end in two places. */
    public boolean isComplete(Split split) {
        boolean isAtEnd = split.last() == members.size() - 1;
        return split.all().stream().flatMap(i -> problems.get(i).stream())
            .noneMatch(p -> INCOMPLETE.contains(p) && !(p == Problem.NOT_JOINED && isAtEnd && !split.there().isEmpty()));
    }

    /** Returns whether the route starts with a stretch. */
    public boolean isAtStart(Split split) {
        return wayBefore(split) == null;
    }

    /** Returns whether the route ends with a stretch, in two places that belong to the same junction. */
    public boolean endsInTwoPlaces(Split split) {
        return split.join() == null && !split.there().isEmpty() && !split.back().isEmpty() && isComplete(split)
            && members.stream().skip(split.last() + 1L).noneMatch(RouteUtils::isRouteWayMember)
            && split.all().stream().noneMatch(i -> problems.get(i).contains(Problem.NOT_JOINED)) && !isJoinHidden(split);
    }

    /** Returns whether a way that is not downloaded hides where the directions part. */
    public boolean isPartHidden(Split split) {
        RelationMember before = wayBefore(split);
        return split.part() == null && before != null && !isKnown(before);
    }

    /** Returns whether a way that is not downloaded hides where the directions join. */
    public boolean isJoinHidden(Split split) {
        int last = split.last();
        return split.join() == null && (!isKnown(members.get(last)) || members.stream().skip(last + 1L)
            .filter(RouteUtils::isRouteWayMember).findFirst().filter(m -> !isKnown(m)).isPresent());
    }

    private RelationMember wayBefore(Split split) {
        return members.subList(0, split.first()).stream().filter(RouteUtils::isRouteWayMember).reduce((a, b) -> b).orElse(null);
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

    static boolean isKnownWay(RelationMember member) {
        return RouteUtils.isRouteWayMember(member) && isKnown(member);
    }

    private static boolean joined(List<Integer> there, List<Integer> back, Set<Node> thereEnd, Set<Node> backStart) {
        return !there.isEmpty() && !back.isEmpty() && touch(thereEnd, backStart);
    }

    static Step step(RelationMember member) {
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
