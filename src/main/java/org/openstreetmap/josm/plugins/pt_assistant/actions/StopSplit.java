// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteMembers;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * A way that was split in two at a stop position: a vehicle arrives there on one piece and departs on the other. A
 * route that passes the stop has both, one that starts there only the piece it departs on, and one that ends there
 * only the piece it arrives on.
 *
 * @param original the way that was split, which is now one of the pieces
 * @param added the other piece
 * @param stopPosition the node where they meet
 */
record StopSplit(Way original, Way added, Node stopPosition) {

    /**
     * How far the ways may go on past the first or last stop to be taken out with the piece there. Where they go on
     * for longer, the route more likely has stops there that were not added to it yet.
     */
    static final double MAX_TAIL_METRES = 500;

    /** Returns the members with both pieces, in the order they are driven, wherever the way was before the split. */
    List<RelationMember> withBothPieces(List<RelationMember> members) {
        List<RelationMember> out = new ArrayList<>(members);
        if (members.stream().anyMatch(m -> m.getMember().equals(added))) {
            return out;
        }
        for (int i = members.size() - 1; i >= 0; i--) {
            RelationMember m = members.get(i);
            if (m.getMember().equals(original)) {
                boolean originalFirst = isOriginalFirst(wayFrom(members, i - 1, -1), wayFrom(members, i + 1, 1));
                out.add(originalFirst ? i + 1 : i, new RelationMember(m.getRole(), added));
            }
        }
        return out;
    }

    private boolean isOriginalFirst(Way previous, Way next) {
        if (next != null && reaches(original, added, next) != reaches(added, original, next)) {
            return reaches(added, original, next);
        }
        if (previous != null && reaches(original, added, previous) != reaches(added, original, previous)) {
            return reaches(original, added, previous);
        }
        return original.lastNode() == stopPosition;
    }

    /** Returns the members as they were before the split: the original way in the place of its pieces. */
    List<RelationMember> joined(List<RelationMember> members) {
        List<RelationMember> out = new ArrayList<>();
        boolean previousWasPiece = false;
        for (RelationMember m : members) {
            boolean piece = isPiece(m);
            if (!piece) {
                out.add(m);
            } else if (!previousWasPiece) {
                out.add(new RelationMember(m.getRole(), original));
            }
            previousWasPiece = piece;
        }
        return out;
    }

    /**
     * Returns the members without the piece before the first stop and the one after the last stop, if the route
     * starts or ends at the stop position. A piece stays if it is not known which of them the route goes on from, or
     * if the first or last stop is beside it: then the split is at another stop on the same way. A few more ways past
     * the piece go with it, if the first or last stop is at the stop position.
     */
    List<RelationMember> withoutStubs(List<RelationMember> members) {
        List<RelationMember> out = new ArrayList<>(members);
        for (boolean atStart : new boolean[] {true, false}) {
            int stub = stub(out, atStart);
            List<Integer> outside = stub >= 0 ? List.of(stub) : tail(out, atStart);
            outside.stream().sorted(Comparator.reverseOrder()).forEach(i -> out.remove(i.intValue()));
        }
        return out;
    }

    /**
     * Returns whether a route with these members, both pieces among them, starts or ends at the stop position: there is
     * something to take out past it, or its first or last stop is there, on the first or last way.
     */
    boolean isEndOf(List<RelationMember> members) {
        if (withoutStubs(members).size() < members.size()) {
            return true;
        }
        List<RelationMember> stops = members.stream().filter(RouteMembers::isStopOrPlatform).toList();
        if (stops.stream().allMatch(m -> isAtStopPosition(m.getMember()))) {
            return false; // the only stop says nothing about where the route ends
        }
        int first = indexOfWay(members, 0, 1);
        int last = indexOfWay(members, members.size() - 1, -1);
        return first >= 0 && ((isPiece(members.get(first)) && isAtStopPosition(stops.get(0).getMember()))
            || (isPiece(members.get(last)) && isAtStopPosition(stops.get(stops.size() - 1).getMember())));
    }

    /**
     * Returns the indexes of the piece that lies outside the route at that end and of the ways past it, or nothing if
     * no way follows the piece, or if it is not clear that the route starts or ends at the stop position.
     */
    private List<Integer> tail(List<RelationMember> members, boolean atStart) {
        List<RelationMember> stops = members.stream().filter(RouteMembers::isStopOrPlatform).toList();
        if (stops.isEmpty() || !isAtStopPosition(stops.get(atStart ? 0 : stops.size() - 1).getMember())
            || stops.stream().allMatch(m -> isAtStopPosition(m.getMember()))) {
            return List.of();
        }
        int step = atStart ? 1 : -1;
        List<Integer> tail = new ArrayList<>();
        int i = indexOfWay(members, atStart ? 0 : members.size() - 1, step);
        while (i >= 0 && !isPiece(members.get(i))) {
            tail.add(i);
            i = indexOfWay(members, i + step, step);
        }
        int inner = i < 0 ? -1 : indexOfWay(members, i + step, step);
        if (tail.isEmpty() || inner < 0 || !isPiece(members.get(inner))) {
            return List.of();
        }
        Way next = members.get(tail.get(tail.size() - 1)).getWay();
        tail.add(i);
        Way outerPiece = members.get(i).getWay();
        Way innerPiece = members.get(inner).getWay();
        if (outerPiece.equals(innerPiece) || !reaches(outerPiece, innerPiece, next) || reaches(innerPiece, outerPiece, next)
            || tail.stream().anyMatch(t -> members.get(t).getWay().isIncomplete())) {
            return List.of();
        }
        double length = tail.stream().mapToDouble(t -> members.get(t).getWay().getLength()).sum();
        double all = members.stream().filter(m -> m.isWay() && !PTStop.isPTPlatform(m))
            .mapToDouble(m -> m.getWay().getLength()).sum();
        return length <= MAX_TAIL_METRES && length < all - length ? tail : List.of();
    }

    private boolean isAtStopPosition(OsmPrimitive stop) {
        return stopPosition.isLatLonKnown() && points(stop).stream()
            .anyMatch(p -> p.greatCircleDistance(stopPosition.getCoor()) <= StopAdjacency.STOP_POSITION_RADIUS_METRES);
    }

    private static List<LatLon> points(OsmPrimitive stop) {
        return (stop instanceof Node n ? List.of(n) : stop instanceof Way w ? w.getNodes() : List.<Node>of())
            .stream().filter(Node::isLatLonKnown).map(Node::getCoor).toList();
    }

    /** Returns the index of the piece that lies outside the route at that end, or -1. */
    private int stub(List<RelationMember> members, boolean atStart) {
        int step = atStart ? 1 : -1;
        int first = indexOfWay(members, atStart ? 0 : members.size() - 1, step);
        int second = first < 0 ? -1 : indexOfWay(members, first + step, step);
        if (second < 0 || !isPiece(members.get(first)) || !isPiece(members.get(second))
            || members.get(first).getMember().equals(members.get(second).getMember())) {
            return -1;
        }
        // the route may go on from the end of the piece or from somewhere along the next way
        Way neighbour = wayFrom(members, second + step, step);
        Way one = members.get(first).getWay();
        Way two = members.get(second).getWay();
        if (neighbour == null || isPiece(neighbour) || reaches(one, two, neighbour) == reaches(two, one, neighbour)) {
            return -1;
        }
        boolean oneIsStub = reaches(two, one, neighbour);
        return isEndStopBeside(members, atStart, oneIsStub ? one : two, oneIsStub ? two : one) ? -1
            : oneIsStub ? first : second;
    }

    /** Whether the first or last stop is at the stub instead of at the stop position. */
    private boolean isEndStopBeside(List<RelationMember> members, boolean atStart, Way stub, Way kept) {
        List<RelationMember> stops = members.stream().filter(RouteMembers::isStopOrPlatform).toList();
        if (stops.isEmpty()) {
            return false;
        }
        OsmPrimitive stop = stops.get(atStart ? 0 : stops.size() - 1).getMember();
        List<LatLon> points = points(stop);
        if (points.isEmpty() || !stopPosition.isLatLonKnown() || isAtStopPosition(stop)) {
            return false;
        }
        return distance(points, stub) < distance(points, kept);
    }

    private static double distance(List<LatLon> points, Way way) {
        return points.stream().mapToDouble(p -> StopWayFinder.distanceMetres(p, way)).min().orElse(Double.POSITIVE_INFINITY);
    }

    private boolean isPiece(RelationMember m) {
        return m.isWay() && isPiece(m.getWay());
    }

    private boolean isPiece(Way w) {
        return w.equals(original) || w.equals(added);
    }

    /** Whether the end of {@code piece} away from {@code other}, the other piece, is on {@code neighbour}. */
    private static boolean reaches(Way piece, Way other, Way neighbour) {
        for (Node end : List.of(piece.firstNode(), piece.lastNode())) {
            if (!other.isFirstLastNode(end) && neighbour.containsNode(end)) {
                return true;
            }
        }
        return false;
    }

    private static Way wayFrom(List<RelationMember> members, int from, int step) {
        int i = indexOfWay(members, from, step);
        return i < 0 || members.get(i).getWay().getNodesCount() == 0 ? null : members.get(i).getWay();
    }

    private static int indexOfWay(List<RelationMember> members, int from, int step) {
        for (int i = from; i >= 0 && i < members.size(); i += step) {
            if (members.get(i).isWay() && !PTStop.isPTPlatform(members.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
