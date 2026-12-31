// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteMembers;

/**
 * The times that routes pass a stop. A route that goes to a loop and back over the same road passes the stops on both
 * sides of that road twice, but serves each of them once. Which time that is follows from the order of the stops, and
 * else from the side of the road that the stop is on.
 */
final class RoutePasses {

    /**
     * One time that a route passes a stop.
     *
     * @param from the place of the arrival way among the ways of the route
     * @param to the place of the departure way
     * @param turn what is driven there
     */
    record Pass(int from, int to, Turn turn) {
    }

    /**
     * What is driven at a stop.
     *
     * @param arrive the way a vehicle arrives on; null for a route that starts there
     * @param arriveForward whether it drives in the direction of that way; null if not known
     * @param depart the way it departs on; null for a route that ends there
     * @param departForward whether it drives in the direction of that way; null if not known
     */
    record Turn(Way arrive, Boolean arriveForward, Way depart, Boolean departForward) {
        /** Returns whether the other one is the same road, driven in the other direction. */
        boolean isReverseOf(Turn other) {
            return arrive != null && arrive == other.depart && depart == other.arrive
                && arriveForward != null && other.departForward != null && !arriveForward.equals(other.departForward)
                && departForward != null && other.arriveForward != null && !departForward.equals(other.arriveForward);
        }
    }

    /** The ways of a route in order, null for those that are not loaded, and its stops in order. */
    private static final class Path {
        private final List<Way> ways = new ArrayList<>();
        private final List<OsmPrimitive> stops = new ArrayList<>();
        /** The first and last way near a stop, or an empty array if it is not known which time it is passed. */
        private final IdentityHashMap<OsmPrimitive, int[]> near = new IdentityHashMap<>();

        Path(Relation route) {
            for (RelationMember m : route.getMembers()) {
                if (RouteMembers.isStopOrPlatform(m)) {
                    stops.add(m.getMember());
                } else if (m.isWay()) {
                    ways.add(StopAdjacency.usable(m.getWay()) ? m.getWay() : null);
                }
            }
        }

        private Way way(int i) {
            return i < 0 || i >= ways.size() ? null : ways.get(i);
        }

        /** Returns whether the way is driven in its own direction, judged by the ways before and after it. */
        private Boolean forward(int i) {
            Way w = way(i);
            if (!w.isClosed()) {
                Way next = way(i + 1);
                if (next != null && next.containsNode(w.firstNode()) != next.containsNode(w.lastNode())) {
                    return next.containsNode(w.lastNode());
                }
                Way previous = way(i - 1);
                if (previous != null && previous.containsNode(w.firstNode()) != previous.containsNode(w.lastNode())) {
                    return previous.containsNode(w.firstNode());
                }
            }
            return onewayForward(w);
        }

        private List<Pass> along(Way w) {
            List<Pass> out = new ArrayList<>();
            for (int i = 0; i < ways.size(); i++) {
                if (ways.get(i) == w) {
                    out.add(through(i));
                }
            }
            return out;
        }

        private Pass through(int i) {
            Boolean forward = forward(i);
            return new Pass(i, i, new Turn(way(i), forward, way(i), forward));
        }

        private List<Pass> at(Node joint) {
            List<Pass> out = new ArrayList<>();
            for (int i = 0; i < ways.size(); i++) {
                Way w = ways.get(i);
                if (w == null || !w.containsNode(joint)) {
                    continue;
                }
                if (!w.isFirstLastNode(joint)) {
                    out.add(through(i));
                    continue;
                }
                Way next = way(i + 1);
                if (next != null && next != w && next.containsNode(joint) && leavesAt(i, joint) && entersAt(i + 1, joint)) {
                    out.add(new Pass(i, i + 1, new Turn(w, w.isClosed() ? forward(i) : (Boolean) (w.lastNode() == joint),
                        next, (next.isClosed() || !next.isFirstLastNode(joint)) ? forward(i + 1)
                            : (Boolean) (next.firstNode() == joint))));
                } else if (i == 0 && ways.size() > 1 && entersAt(i, joint)) {
                    // the route starts here: it only departs
                    out.add(new Pass(i, i, new Turn(null, null, w, w.isClosed() ? forward(i)
                        : (Boolean) (w.firstNode() == joint))));
                } else if (i == ways.size() - 1 && i > 0 && leavesAt(i, joint)) {
                    // the route ends here: it only arrives
                    out.add(new Pass(i, i, new Turn(w, w.isClosed() ? forward(i)
                        : (Boolean) (w.lastNode() == joint), null, null)));
                }
            }
            return out;
        }

        private boolean leavesAt(int i, Node joint) {
            Way w = way(i);
            Boolean forward = w.isClosed() ? null : forward(i);
            return forward == null || (forward ? w.lastNode() : w.firstNode()) == joint;
        }

        private boolean entersAt(int i, Node joint) {
            Way w = way(i);
            Boolean forward = (w.isClosed() || !w.isFirstLastNode(joint)) ? null : forward(i);
            return forward == null || (forward ? w.firstNode() : w.lastNode()) == joint;
        }

        /** Returns the passes that lie between the stops before and after the one in this place, or all of them. */
        private List<Pass> inOrder(List<Pass> passes, int place, OsmPrimitive stop, Node position) {
            int from = 0;
            for (int i = place - 1; i >= 0; i--) {
                int[] known = near(stops.get(i), stop, position);
                if (known.length > 0) {
                    from = known[0];
                    break;
                }
            }
            int to = Integer.MAX_VALUE;
            for (int i = place + 1; i < stops.size(); i++) {
                int[] known = near(stops.get(i), stop, position);
                if (known.length > 0) {
                    to = known[1];
                    break;
                }
            }
            int first = from;
            int last = to;
            List<Pass> kept = passes.stream().filter(p -> p.to() >= first && p.from() <= last).toList();
            return kept.isEmpty() ? passes : kept;
        }

        private int[] near(OsmPrimitive other, OsmPrimitive stop, Node position) {
            return other == stop || other == position ? new int[0] : near.computeIfAbsent(other, o -> {
                int min = Integer.MAX_VALUE;
                int max = -1;
                for (int i = 0; i < ways.size(); i++) {
                    if (ways.get(i) != null && StopAdjacency.isNextTo(o, ways.get(i))) {
                        min = Math.min(min, i);
                        max = i;
                    }
                }
                return max < 0 || max - min > 1 ? new int[0] : new int[] {min, max};
            });
        }
    }

    private final IdentityHashMap<Relation, Path> paths = new IdentityHashMap<>();

    /** Returns the direction that a oneway street or a roundabout is driven in, or null. */
    static Boolean onewayForward(Way w) {
        int oneway = w.isOneway();
        return oneway != 0 ? (Boolean) (oneway > 0) : w.hasTag("junction", "roundabout", "circular") ? Boolean.TRUE : null;
    }

    /**
     * Returns what a route drives where it serves a stop: more than one turn if it serves the stop more than once.
     *
     * @param route the route
     * @param stop the stop
     * @param position its stop_position, or null
     * @param joint the node where the vehicle stops, or null if that is somewhere along {@code along}
     * @param along the way next to the stop; not used if there is a node
     * @param side tells on which side of the vehicle the stop is, as {@code TrafficSide.of} does
     * @return the turns
     */
    Set<Turn> turns(Relation route, OsmPrimitive stop, Node position, Node joint, Way along, ToIntFunction<Turn> side) {
        Path path = paths.computeIfAbsent(route, Path::new);
        List<Pass> passes = joint != null ? path.at(joint) : path.along(along);
        Set<Turn> out = new LinkedHashSet<>();
        if (passes.size() < 2) {
            passes.forEach(p -> out.add(p.turn()));
            return out;
        }
        for (int i = 0; i < path.stops.size(); i++) {
            if (path.stops.get(i) == stop) {
                out.add(bestSide(path.inOrder(passes, i, stop, position), side));
            }
        }
        if (out.isEmpty()) {
            // it only has the stop_position, which can be the one of the stops on both sides
            out.add(bestSide(passes, side));
        }
        return out;
    }

    private static Turn bestSide(List<Pass> passes, ToIntFunction<Turn> side) {
        Turn best = null;
        int bestSide = Integer.MIN_VALUE;
        for (Pass p : passes) {
            int s = side.applyAsInt(p.turn());
            if (s > bestSide) {
                best = p.turn();
                bestSide = s;
            }
        }
        return best;
    }
}
