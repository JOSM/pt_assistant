// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import java.util.ArrayList;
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
     * if the first or last stop is beside it: then the split is at another stop on the same way.
     */
    List<RelationMember> withoutStubs(List<RelationMember> members) {
        List<RelationMember> out = new ArrayList<>(members);
        for (boolean atStart : new boolean[] {true, false}) {
            int stub = stub(out, atStart);
            if (stub >= 0) {
                out.remove(stub);
            }
        }
        return out;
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
        List<LatLon> points = (stop instanceof Node n ? List.of(n) : stop instanceof Way w ? w.getNodes() : List.<Node>of())
            .stream().filter(Node::isLatLonKnown).map(Node::getCoor).toList();
        if (points.isEmpty() || !stopPosition.isLatLonKnown() || points.stream().anyMatch(p ->
                p.greatCircleDistance(stopPosition.getCoor()) <= StopAdjacency.STOP_POSITION_RADIUS_METRES)) {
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
