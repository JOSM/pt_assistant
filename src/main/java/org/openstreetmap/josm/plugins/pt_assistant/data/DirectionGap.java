// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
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

    /**
     * A stretch where the directions part, as far as its ways are there.
     *
     * @param there the indices of the members of the way there, in the order in which they are taken
     * @param back those of the way back, in the order in which they are taken
     * @param part where the directions part; null if the route starts with the stretch
     * @param join where they join; null if it ends with the stretch
     * @param gaps where ways are missing, in the order in which people come by there and back
     */
    record Stretch(List<Integer> there, List<Integer> back, Node part, Node join, List<DirectionGap> gaps) {
    }

    /** Ways that follow on each other in the list, in the order in which they are taken. */
    private record Piece(List<Integer> members, Node from, Node to) {
        boolean isRising() {
            return members.get(0) < members.get(members.size() - 1);
        }

        boolean isLong() {
            return members.size() > 1;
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
        for (int i = 0; i < members.size(); i++) {
            DirectionGap gap = ThereAndBack.hasDirection(members.get(i)) && (i == 0 || !ThereAndBack.hasDirection(members.get(i - 1)))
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
        Stretch stretch = read(members, first);
        return stretch == null ? null : stretch.gaps().stream().findFirst().orElse(null);
    }

    /** Finds out which ways of a stretch go there and which back; null if that is not clear. */
    static Stretch read(List<RelationMember> members, int first) {
        List<Step> steps = new ArrayList<>();
        int after = first;
        for (; after < members.size() && ThereAndBack.hasDirection(members.get(after)); after++) {
            // shortcut: a ring in the stretch is not understood, as it can be entered anywhere
            if (!ThereAndBack.isKnownWay(members.get(after)) || members.get(after).getWay().isClosed()) {
                return null;
            }
            steps.add(ThereAndBack.step(members.get(after)));
        }
        Node part = nearEnd(members, first - 1, -1, steps);
        Node join = nearEnd(members, after, 1, steps);
        // the route can start or end with the stretch, but one of its ends has to be known
        if ((part == null && first > 0) || (join == null && after < members.size()) || Objects.equals(part, join)) {
            return null;
        }
        List<Piece> there = new ArrayList<>();
        List<Piece> back = new ArrayList<>();
        List<Piece> unknown = new ArrayList<>();
        for (Piece piece : pieces(steps, first, part, join)) {
            boolean goes = piece.from().equals(part) || piece.to().equals(join) || (piece.isLong() && piece.isRising());
            boolean returns = piece.from().equals(join) || piece.to().equals(part) || (piece.isLong() && !piece.isRising());
            if (goes && returns) {
                return null;
            }
            (goes ? there : returns ? back : unknown).add(piece);
        }
        for (Piece piece : unknown) {
            (isThere(piece, there, back, part, join) ? there : back).add(piece);
        }
        List<Integer> goes = there.stream().flatMap(p -> p.members().stream()).sorted().toList();
        List<Integer> returns = back.stream().flatMap(p -> p.members().stream()).sorted(Comparator.reverseOrder()).toList();
        // at an open end, ways in only one direction can just as well be out of place
        if ((part == null || join == null) && (goes.isEmpty() || returns.isEmpty())) {
            return null;
        }
        boolean isApart = goes.isEmpty() || returns.isEmpty() || goes.get(goes.size() - 1) < returns.get(returns.size() - 1)
            || returns.get(0) < goes.get(0);
        return isApart ? stretch(goes, returns, part, join, steps, first) : null;
    }

    private static Stretch stretch(List<Integer> there, List<Integer> back, Node part, Node join, List<Step> steps, int first) {
        List<Step> goes = there.stream().map(i -> steps.get(i - first)).toList();
        List<Step> returns = back.stream().map(i -> steps.get(i - first)).toList();
        Node start = part;
        Node end = join;
        if (!goes.isEmpty() && !returns.isEmpty()) {
            // where both are there, it is not the stretch that has a gap, but what is before or after it
            start = goes.get(0).from().equals(returns.get(returns.size() - 1).to()) ? goes.get(0).from() : part;
            end = goes.get(goes.size() - 1).to().equals(returns.get(0).from()) ? returns.get(0).from() : join;
        }
        List<DirectionGap> gaps = new ArrayList<>();
        for (boolean isThere : new boolean[] {true, false}) {
            List<Step> ways = isThere ? goes : returns;
            // without any way in this direction it is not a gap: the mapper chooses where the directions part and join
            for (int i = 0; i <= ways.size() && !ways.isEmpty(); i++) {
                Node at = i > 0 ? ways.get(i - 1).to() : isThere ? start : end;
                Node next = i < ways.size() ? ways.get(i).from() : isThere ? end : start;
                if (at == null || next == null || at.equals(next)) {
                    continue;
                }
                // one does not come by the same place twice in one direction: then they are in the wrong order
                if (ways.stream().anyMatch(s -> s.from().equals(at) || s.to().equals(next))) {
                    return null;
                }
                gaps.add(new DirectionGap(first, steps.size(), goes, returns, isThere, i, at, next));
            }
        }
        return new Stretch(there, back, start, end, gaps);
    }

    /** Returns the ways that follow on each other in the list, there or back, up to the places where the directions part and join. */
    private static List<Piece> pieces(List<Step> steps, int first, Node part, Node join) {
        List<Piece> pieces = new ArrayList<>();
        int i = 0;
        while (i < steps.size()) {
            int from = i++;
            boolean rises = i < steps.size() && steps.get(from).to().equals(steps.get(i).from());
            while (i < steps.size() && (rises ? steps.get(i - 1).to().equals(steps.get(i).from())
                    : steps.get(i).to().equals(steps.get(i - 1).from()))) {
                i++;
            }
            List<Integer> run = new ArrayList<>(IntStream.range(from, i).boxed().toList());
            if (!rises) {
                Collections.reverse(run);
            }
            // the only way in one direction can look like the last one in the other
            Node end = join == null && rises ? part : part == null && !rises ? join : null;
            int cut = 0;
            for (int k = 1; k <= run.size(); k++) {
                Node at = steps.get(run.get(k - 1)).to();
                boolean isLastOther = k == run.size() - 1 && steps.get(run.get(k)).to().equals(end);
                if (k == run.size() || at.equals(part) || at.equals(join) || isLastOther) {
                    pieces.add(new Piece(run.subList(cut, k).stream().map(m -> m + first).toList(), steps.get(run.get(cut)).from(), at));
                    cut = k;
                }
            }
        }
        return pieces;
    }

    /** For a way that is loose on both sides, its place in the list tells in which direction it is taken. */
    private static boolean isThere(Piece piece, List<Piece> there, List<Piece> back, Node part, Node join) {
        int place = piece.members().get(0);
        if (back.stream().flatMap(p -> p.members().stream()).anyMatch(i -> i < place)) {
            return false;
        } else if (there.stream().flatMap(p -> p.members().stream()).anyMatch(i -> i > place)) {
            return true;
        }
        return part != null ? part.greatCircleDistance(piece.from()) < part.greatCircleDistance(piece.to())
            : join.greatCircleDistance(piece.to()) < join.greatCircleDistance(piece.from());
    }

    /**
     * Returns the end of the way next to the stretch that is on the side of the stretch.
     *
     * @param side -1 for the way before the stretch, 1 for the one after it
     */
    private static Node nearEnd(List<RelationMember> members, int i, int side, List<Step> steps) {
        if (!isShared(members, i)) {
            return null;
        }
        Way way = members.get(i).getWay();
        List<Node> ends = List.of(way.firstNode(), way.lastNode());
        Set<Node> nodes = steps.stream().flatMap(s -> Stream.of(s.from(), s.to())).collect(Collectors.toSet());
        List<Node> reached = ends.stream().filter(nodes::contains).toList();
        if (reached.isEmpty() && isShared(members, i + side)) {
            reached = ends.stream().filter(n -> !members.get(i + side).getWay().isFirstLastNode(n)).toList();
        } else if (reached.isEmpty()) {
            reached = ends.stream().min(Comparator.comparingDouble(n -> nodes.stream()
                .mapToDouble(n::greatCircleDistance).min().orElse(0))).stream().toList();
        }
        return reached.size() == 1 ? reached.get(0) : null;
    }

    private static boolean isShared(List<RelationMember> members, int i) {
        return i >= 0 && i < members.size() && ThereAndBack.isKnownWay(members.get(i)) && members.get(i).getRole().isEmpty()
            && !members.get(i).getWay().isClosed();
    }
}
