// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Searches for the ways in one direction of a bicycle route: from a place on the other direction to one of the places where
 * they can part or join again.
 */
final class WayBackFinder {
    /** How many ways to go are proposed. */
    static final int PROPOSALS = 3;
    /** How many junctions a search looks at, so that it ends when there is no way back in a large area. */
    private static final int MOST_STEPS = 50_000;
    /** How much longer the ways that were proposed already count, so that the next proposal is another one. */
    private static final double USED_BEFORE = 4;
    /** How much a way counts that is made for bicycles: a somewhat longer way over it is still better. */
    private static final double CYCLEWAY = 0.8;
    /** How much a way counts that the route has already, in a place where it does not belong. */
    private static final double IN_ROUTE = 0.2;
    /** Which part of a proposal has to be on other ways than those before it. */
    private static final double NEW_PART = 0.3;
    /** How many times as long as the direct way a proposal can be, next to some metres for getting around a block. */
    private static final double MOST_DETOUR = 3;
    private static final double AROUND_BLOCK_METRES = 200;
    /** How far from an old line of the route a way can be to be the same one. */
    private static final double SAME_LINE_METRES = 12;

    /**
     * A part of a way that is taken in one direction.
     *
     * @param way the way
     * @param nodes the nodes of the way that are passed, in the order in which they are passed
     */
    record Piece(Way way, List<Node> nodes) {
        Node from() {
            return nodes.get(0);
        }

        Node to() {
            return nodes.get(nodes.size() - 1);
        }

        double length() {
            return ProposalLines.length(nodes);
        }

        private boolean goesOnIn(Piece next) {
            return way.equals(next.way) && nodes.size() > 1 && next.nodes.size() > 1 && to().equals(next.from())
                && !nodes.get(nodes.size() - 2).equals(next.nodes.get(1));
        }
    }

    /** A piece is reached from the one before it. */
    private record Reached(Piece piece, Reached before, double cost) {
    }

    private final Relation route;
    private final Set<Way> excluded;
    /** Ways that the route has already, but that are not on its line. */
    private final Set<Way> strays;
    private final Set<Node> targets;
    private final Set<Node> passed = new LinkedHashSet<>();
    /** Old lines of the route that the paths have to follow; null if they can go anywhere. */
    private List<List<LatLon>> lines;
    private final Map<Node, Double> offLine = new HashMap<>();
    private boolean isAnyDirection;

    /**
     * Prepares a search.
     *
     * @param route the route
     * @param excluded ways that cannot be used, as the route has them somewhere else
     * @param strays ways that the route has already, but that are not on its line: they are used if possible
     * @param targets the places where the way back can end
     */
    WayBackFinder(Relation route, Collection<Way> excluded, Collection<Way> strays, Collection<Node> targets) {
        this.route = route;
        this.excluded = new HashSet<>(excluded);
        this.strays = new HashSet<>(strays);
        this.targets = new HashSet<>(targets);
    }

    /** Returns a search for the same that follows old lines of the route. */
    WayBackFinder along(List<List<LatLon>> oldLines) {
        WayBackFinder along = new WayBackFinder(route, excluded, strays, targets);
        along.lines = oldLines;
        along.isAnyDirection = isAnyDirection;
        return along;
    }

    /** Returns a search for the same that also goes against oneway streets. */
    WayBackFinder againstOneways() {
        WayBackFinder any = new WayBackFinder(route, excluded, strays, targets);
        any.isAnyDirection = true;
        return any;
    }

    /** Returns how far a node is from the old lines, in metres. */
    private double offLine(Node node) {
        return offLine.computeIfAbsent(node, n -> lines.stream().flatMapToDouble(line -> IntStream.range(1, line.size())
            .mapToDouble(i -> GeometryUtils.segmentMetres(n.getCoor(), line.get(i - 1), line.get(i)))).min()
            .orElse(Double.MAX_VALUE));
    }

    private boolean isOnLine(Piece piece) {
        return lines == null || piece.nodes().stream().allMatch(n -> n.isLatLonKnown() && offLine(n) <= SAME_LINE_METRES);
    }

    /** Returns whether a way back can end here. */
    boolean isTarget(Node node) {
        return targets.contains(node);
    }

    /** Returns the nodes that the last search came by, where other roads may be missing in the data. */
    Set<Node> passed() {
        return passed;
    }

    /**
     * Returns where one can ride from a node: each piece goes up to the next junction, or to a place where the way back
     * can end.
     *
     * @param from the node
     * @param before the piece by which it is reached; null if any direction can be taken
     */
    List<Piece> goOn(Node from, Piece before) {
        List<Piece> pieces = new ArrayList<>();
        for (Way way : from.getParentWays()) {
            if (!isUsable(way) || (before != null && !way.equals(before.way())
                    && PublicTransportMendRelationAction.violatedRestriction(route, way, before.way(), from) != null)) {
                continue;
            }
            int oneway = isAnyDirection ? 0 : RouteUtils.isOnewayForBicycles(way);
            int at = way.getNodes().indexOf(from);
            for (int step : new int[] {1, -1}) {
                Piece piece = oneway == -step ? null : follow(way, at, step);
                if (piece != null && isOnLine(piece)
                        && (before == null || !piece.nodes().get(1).equals(before.nodes().get(before.nodes().size() - 2)))) {
                    pieces.add(piece);
                }
            }
        }
        return pieces;
    }

    private Piece follow(Way way, int from, int step) {
        List<Node> all = way.getNodes();
        // the first node of a ring is also its last one
        int count = way.isClosed() ? all.size() - 1 : all.size();
        List<Node> nodes = new ArrayList<>(List.of(all.get(from)));
        int at = from;
        while (nodes.size() <= count) {
            at += step;
            if (way.isClosed()) {
                at = Math.floorMod(at, count);
            } else if (at < 0 || at >= count) {
                break;
            }
            Node node = all.get(at);
            nodes.add(node);
            if (targets.contains(node) || node.getParentWays().stream().anyMatch(w -> !w.equals(way) && isUsable(w))) {
                break;
            }
        }
        return nodes.size() < 2 || nodes.get(0).equals(nodes.get(nodes.size() - 1)) ? null : new Piece(way, nodes);
    }

    private boolean isUsable(Way way) {
        return way.isUsable() && way.getNodesCount() > 1 && !excluded.contains(way) && WayUtils.isSuitableForBicycle(way);
    }

    private static boolean isCycleway(Way way) {
        return way.hasTag("highway", "cycleway") || way.hasTag("bicycle", "designated");
    }

    /** Returns whether a way can be proposed: the mapper can still choose others. */
    private boolean isProposable(Way way) {
        if (way.hasTag("bicycle", "no", "use_sidepath", "dismount", "private")) {
            return false;
        }
        boolean allowed = way.hasTag("bicycle", "yes", "designated", "permissive");
        return allowed || !(way.hasTag("access", "no", "private")
            || (lines == null && way.hasTag("highway", "footway", "pedestrian", "trunk", "trunk_link")));
    }

    /**
     * Searches for paths to the targets.
     *
     * @param from where they start
     * @param most how many to return at most
     * @return the paths, the shortest first; each next one goes another way for a good part
     */
    List<List<Piece>> find(Node from, int most) {
        passed.clear();
        List<List<Piece>> found = new ArrayList<>();
        Set<Way> used = new HashSet<>();
        for (int attempt = 0; attempt < 2 * most && found.size() < most; attempt++) {
            List<Piece> path = search(from, used);
            if (path.isEmpty()) {
                break;
            }
            if (found.isEmpty() || (isOther(path, used) && !isDetour(path, length(found.get(0))))) {
                found.add(path);
            }
            path.forEach(p -> used.add(p.way()));
        }
        found.sort(Comparator.comparingDouble(this::cost));
        return found;
    }

    /** Returns the first few proposals that go another way than those before them for a good part. */
    static <T> List<T> different(List<T> proposals, Function<T, List<Piece>> path) {
        List<T> different = new ArrayList<>();
        Set<Way> used = new HashSet<>();
        for (T proposal : proposals) {
            if (different.size() < PROPOSALS && (different.isEmpty() || (isOther(path.apply(proposal), used)
                    && !isDetour(path.apply(proposal), length(path.apply(different.get(0))))))) {
                different.add(proposal);
                path.apply(proposal).forEach(p -> used.add(p.way()));
            }
        }
        return different;
    }

    /** Returns whether a good part of a path is on other ways than those. */
    private static boolean isOther(List<Piece> path, Set<Way> used) {
        return path.stream().filter(p -> !used.contains(p.way())).mapToDouble(Piece::length).sum() > NEW_PART * length(path);
    }

    private static boolean isDetour(List<Piece> path, double direct) {
        return length(path) > MOST_DETOUR * direct + AROUND_BLOCK_METRES;
    }

    /** Returns whether a path is much longer than a straight line: people who ride or walk do not go that way. */
    static boolean isDetour(List<Piece> path) {
        return isDetour(path, path.get(0).from().greatCircleDistance(path.get(path.size() - 1).to()));
    }

    /** Returns the nodes of a path. */
    static List<Node> nodes(List<Piece> path) {
        List<Node> nodes = new ArrayList<>();
        path.forEach(p -> nodes.addAll(nodes.isEmpty() ? p.nodes() : p.nodes().subList(1, p.nodes().size())));
        return nodes;
    }

    /** Returns the length of a path, in which cycleways and the ways that the route has already count for less. */
    double cost(List<Piece> path) {
        return path.stream().mapToDouble(this::cost).sum();
    }

    private double cost(Piece piece) {
        return piece.length() * (isCycleway(piece.way()) ? CYCLEWAY : 1) * (strays.contains(piece.way()) ? IN_ROUTE : 1);
    }

    static double length(List<Piece> path) {
        return path.stream().mapToDouble(Piece::length).sum();
    }

    private List<Piece> search(Node from, Set<Way> used) {
        PriorityQueue<Reached> queue = new PriorityQueue<>(Comparator.comparingDouble(Reached::cost));
        // where one can go on from a node depends on the way by which it is reached
        Set<List<Object>> done = new HashSet<>();
        addNext(queue, from, null, used);
        for (int steps = 0; !queue.isEmpty() && steps < MOST_STEPS; steps++) {
            Reached reached = queue.poll();
            List<Node> nodes = reached.piece().nodes();
            if (!done.add(List.of(reached.piece().way(), nodes.get(nodes.size() - 2), reached.piece().to()))) {
                continue;
            }
            passed.addAll(nodes);
            if (targets.contains(reached.piece().to())) {
                return path(reached);
            }
            addNext(queue, reached.piece().to(), reached, used);
        }
        return List.of();
    }

    private void addNext(PriorityQueue<Reached> queue, Node from, Reached before, Set<Way> used) {
        for (Piece piece : goOn(from, before == null ? null : before.piece())) {
            if (isProposable(piece.way())) {
                double weight = (used.contains(piece.way()) ? USED_BEFORE : 1)
                    // of two ways next to each other, the one on the line
                    * (lines == null ? 1 : 1 + piece.nodes().stream().mapToDouble(this::offLine).average().orElse(0));
                queue.add(new Reached(piece, before, (before == null ? 0 : before.cost()) + cost(piece) * weight));
            }
        }
    }

    private static List<Piece> path(Reached last) {
        List<Piece> pieces = new ArrayList<>();
        for (Reached r = last; r != null; r = r.before()) {
            pieces.add(0, r.piece());
        }
        return joined(pieces);
    }

    /** Joins pieces of the same way that follow on each other. */
    static List<Piece> joined(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        for (Piece piece : pieces) {
            Piece last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.goesOnIn(piece)) {
                List<Node> nodes = new ArrayList<>(last.nodes());
                nodes.addAll(piece.nodes().subList(1, piece.nodes().size()));
                out.set(out.size() - 1, new Piece(piece.way(), nodes));
            } else {
                out.add(piece);
            }
        }
        return out;
    }
}
