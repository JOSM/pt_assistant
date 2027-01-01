// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;

/**
 * A place where ways are missing between those that have a role already: the directions part and join, and there are ways of this
 * direction, but one cannot ride from one end to the other.
 *
 * @param first the index of the first member with a role
 * @param count how many members the stretch has
 * @param there the ways of the way there, in the order in which they are taken
 * @param back those of the way back, in the order in which they are taken
 * @param isThere whether the gap is in the way there
 * @param at before which way of this direction it is
 * @param from where it starts, in the direction in which people ride
 * @param to where it ends
 */
public record DirectionGap(int first, int count, List<Step> there, List<Step> back, boolean isThere, int at, Node from, Node to) {

    /** Ways that follow on each other, and that are all taken there, or all back. */
    private record Piece(List<Integer> members, Node from, Node to) {
        boolean isRising() {
            return IntStream.range(1, members.size()).allMatch(i -> members.get(i - 1) < members.get(i));
        }

        boolean isFalling() {
            return IntStream.range(1, members.size()).allMatch(i -> members.get(i - 1) > members.get(i));
        }
    }

    /**
     * Returns the members of the stretch with other ways in the gap.
     *
     * @param ways these ways, in the order in which they are taken
     * @param otherDirection the ways of the other direction as they are now
     */
    public List<RelationMember> filledWith(List<Step> ways, List<Step> otherDirection) {
        List<Step> whole = new ArrayList<>(isThere ? there : back);
        whole.addAll(at, ways);
        return isThere ? ThereAndBack.arrange(whole, otherDirection) : ThereAndBack.arrange(otherDirection, whole);
    }

    /** Returns the indices of the members with a role that belong to a stretch with a gap. */
    static Set<Integer> membersAround(List<RelationMember> members) {
        Set<Integer> around = new HashSet<>();
        for (int i = 1; i < members.size(); i++) {
            DirectionGap gap = ThereAndBack.hasDirection(members.get(i)) && !ThereAndBack.hasDirection(members.get(i - 1))
                ? find(members, i) : null;
            if (gap != null) {
                IntStream.range(i, i + gap.count()).forEach(around::add);
            }
        }
        return around;
    }

    /**
     * Finds the first gap in a stretch where the directions part.
     *
     * @param members the ways of the route
     * @param first the index of its first member with a role
     * @return the gap; null if there is none, or if it is not clear which ways go there and which back
     */
    public static DirectionGap find(List<RelationMember> members, int first) {
        Map<Integer, Step> steps = new LinkedHashMap<>();
        int after = first;
        for (; after < members.size() && ThereAndBack.hasDirection(members.get(after)); after++) {
            if (!ThereAndBack.isKnownWay(members.get(after))) {
                return null;
            }
            steps.put(after, ThereAndBack.step(members.get(after)));
        }
        List<StepChain> chains = StepChain.of(steps);
        Node part = nearEnd(members, first - 1, -1, chains);
        Node join = nearEnd(members, after, 1, chains);
        if (part == null || join == null || part.equals(join) || chains.isEmpty() || chains.stream().anyMatch(StepChain::isCircle)) {
            return null;
        }
        List<Piece> there = new ArrayList<>();
        List<Piece> back = new ArrayList<>();
        List<Piece> unknown = new ArrayList<>();
        for (StepChain chain : chains) {
            for (Piece piece : cut(chain, part, join)) {
                boolean goes = piece.from().equals(part) || piece.to().equals(join);
                boolean returns = piece.from().equals(join) || piece.to().equals(part);
                (goes ? there : returns ? back : unknown).add(piece);
            }
        }
        for (Piece piece : List.copyOf(unknown)) {
            (isThere(piece, there, back, part) ? there : back).add(piece);
        }
        there.sort(Comparator.comparing(p -> p.members().get(0)));
        back.sort(Comparator.comparing(p -> -p.members().get(0)));
        if (!there.stream().allMatch(Piece::isRising) || !back.stream().allMatch(Piece::isFalling)) {
            return null;
        }
        List<Step> stepsThere = steps(there, steps);
        List<Step> stepsBack = steps(back, steps);
        for (boolean isThere : new boolean[] {true, false}) {
            List<Step> ways = isThere ? stepsThere : stepsBack;
            Node end = isThere ? join : part;
            Node at = isThere ? part : join;
            // without any way in this direction it is not a gap: the mapper chooses where the directions part and join
            for (int i = 0; i <= ways.size() && !ways.isEmpty(); i++) {
                Node next = i < ways.size() ? ways.get(i).from() : end;
                if (!at.equals(next)) {
                    return new DirectionGap(first, steps.size(), stepsThere, stepsBack, isThere, i, at, next);
                }
                at = i < ways.size() ? ways.get(i).to() : at;
            }
        }
        return null;
    }

    private static List<Step> steps(List<Piece> pieces, Map<Integer, Step> steps) {
        return pieces.stream().flatMap(p -> p.members().stream()).map(steps::get).toList();
    }

    /** Cuts a chain where the directions part and join. */
    private static List<Piece> cut(StepChain chain, Node part, Node join) {
        List<Integer> places = Stream.concat(Stream.of(0, chain.members().size()), chain.placesOf(Set.of(part, join)).stream())
            .distinct().sorted().toList();
        return IntStream.range(1, places.size()).mapToObj(i -> new Piece(chain.between(places.get(i - 1), places.get(i)),
            chain.nodes().get(places.get(i - 1)), chain.nodes().get(places.get(i)))).toList();
    }

    /** For ways that are loose on both sides, their place in the list tells in which direction they are taken. */
    private static boolean isThere(Piece piece, List<Piece> there, List<Piece> back, Node part) {
        int place = piece.members().get(0);
        if (back.stream().flatMap(p -> p.members().stream()).anyMatch(i -> i < place)) {
            return false;
        } else if (there.stream().flatMap(p -> p.members().stream()).anyMatch(i -> i > place)) {
            return true;
        }
        return piece.members().size() > 1 ? piece.isRising()
            : part.greatCircleDistance(piece.from()) < part.greatCircleDistance(piece.to());
    }

    /**
     * Returns the end of the way next to the stretch that is on the side of the stretch.
     *
     * @param side -1 for the way before the stretch, 1 for the one after it
     */
    private static Node nearEnd(List<RelationMember> members, int i, int side, List<StepChain> chains) {
        if (!isShared(members, i)) {
            return null;
        }
        Way way = members.get(i).getWay();
        List<Node> ends = List.of(way.firstNode(), way.lastNode());
        List<Node> reached = ends.stream().filter(n -> chains.stream().anyMatch(c -> c.nodes().contains(n))).toList();
        if (reached.isEmpty() && isShared(members, i + side)) {
            reached = ends.stream().filter(n -> !members.get(i + side).getWay().isFirstLastNode(n)).toList();
        } else if (reached.isEmpty()) {
            reached = ends.stream().min(Comparator.comparingDouble(n -> chains.stream().flatMap(c -> c.nodes().stream())
                .mapToDouble(n::greatCircleDistance).min().orElse(0))).stream().toList();
        }
        return reached.size() == 1 ? reached.get(0) : null;
    }

    private static boolean isShared(List<RelationMember> members, int i) {
        return i >= 0 && i < members.size() && ThereAndBack.isKnownWay(members.get(i)) && members.get(i).getRole().isEmpty()
            && !members.get(i).getWay().isClosed();
    }
}
