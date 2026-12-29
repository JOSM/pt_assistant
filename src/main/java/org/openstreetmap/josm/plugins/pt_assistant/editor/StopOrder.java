// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;

/**
 * Compares the order of a route's stop members with the order in which its ways pass those stops, and puts the stops
 * in that order. A route can pass a stop more than once, so a stop has all the places where it fits; the stops are
 * in order if one place can be picked for each of them without going back.
 */
public final class StopOrder {

    /** What there is to say about the order of the stops. */
    public enum State {
        /** The stops are in the order of the ways, or too little is known to tell. */
        IN_ORDER,
        /** Some stops are listed too early or too late. */
        MISPLACED,
        /** The stops are in order, but a stop_position and its platform are not next to each other. */
        PAIRS_APART,
        /**
         * The ways pass stops in another order than they are listed, and on the wrong side of the road, or from the
         * last one to the first one: it is the ways that need work, not the stops.
         */
        WAYS_DIFFER
    }

    /** How far a platform can be from the way that serves it, in metres. */
    private static final double REACH_METRES = 60;
    /** A place this much farther away than the nearest one does not count, in metres. */
    private static final double MUCH_FARTHER_METRES = 25;
    /** Stops that are listed the wrong way round are ignored if they are this close along the route, in metres. */
    private static final double SLACK_METRES = 20;
    /** A stop_position and a platform with the same name can be this far apart, in metres. */
    private static final double SAME_NAME_METRES = 100;
    /** A platform this close to the line of the way lies on neither side of it, in metres. */
    private static final double ON_THE_LINE_METRES = 2;
    /** A place this close to the end of a way is where the route goes on to the next one, in metres. */
    private static final double AT_A_NODE_METRES = 1;

    /**
     * A place on the route where a stop fits.
     *
     * @param at the distance from the start of the route, in metres
     * @param metres how far the stop is from the way
     * @param side 1 if the platform is on the side of the road where one gets on, -1 on the other side, 0 unknown
     */
    private record Fit(double at, double metres, int side, Way way) {
    }

    /**
     * A place where the route passes an object.
     *
     * @param at the distance from the start of the route, in metres
     * @param metres how far the object is from the way
     * @param side 1 if it is on the side of the road where one gets on, -1 on the other side, 0 unknown
     * @param way the way that passes it
     */
    public record Place(double at, double metres, int side, Way way) {
    }

    /** A segment of the route's path. */
    private record Segment(LatLon a, LatLon b, double at, boolean directed) {
    }

    /** One time the route takes a way. */
    private record Pass(Way way, List<Node> nodes, List<Double> at, boolean directed) {
    }

    /** One stop of the route: a member, or a stop_position and its platform. */
    private record Unit(List<Integer> members, List<Fit> fits) {
    }

    private final List<RelationMember> members;
    private final List<Pass> passes = new ArrayList<>();
    private final int wantedSide;
    private State state = State.IN_ORDER;
    private List<Unit> units;
    private List<Double> positions;
    private final Set<Integer> misplaced = new LinkedHashSet<>();
    private final String from;
    private final String to;
    /** Whether the last stop stays the last one, wherever the ways pass it. */
    private boolean lastStays;

    private StopOrder(Relation route) {
        this.members = route.getMembers();
        this.wantedSide = DrivingSide.isLeftHand(route) ? 1 : -1;
        this.from = route.get("from");
        this.to = route.get("to");
        readPath(route);
        units = adjacentUnits();
        List<Integer> chain = chain(units);
        if (chain.size() < placeable(units)) {
            compare();
        } else {
            positions = positions(units, pick(units, chain));
        }
    }

    /**
     * Compares the stops of a route with its ways. The ways have to be in order: where they are not, the place of a
     * stop along them says nothing.
     *
     * @param route a route relation
     * @return what was found
     */
    public static StopOrder of(Relation route) {
        return new StopOrder(route);
    }

    /** Returns what was found. */
    public State state() {
        return state;
    }

    /** Returns the indices of the members that are not where they belong, in member order. */
    public List<Integer> misplaced() {
        return misplaced.stream().sorted().toList();
    }

    /**
     * Returns the members with the stops in the order in which the route passes them, each stop_position before its
     * platform, then the ways, then anything else. If it is the ways that are wrong, the stops keep their order.
     */
    public List<RelationMember> sorted() {
        RouteMemberWriter.Stops stops = new RouteMemberWriter.Stops(members, units.stream().map(Unit::members).toList());
        return RouteMemberWriter.sortAlongPath(stops, positions);
    }

    /** Returns the stops of the route: each a stop_position, a platform, or a stop_position and its platform. */
    public List<List<RelationMember>> stops() {
        return units.stream().map(u -> u.members().stream().map(members::get).toList()).toList();
    }

    /** Returns where the route passes each of {@link #stops()}, as in {@link Place#at()}; NaN if that is not known. */
    public List<Double> positions() {
        return List.copyOf(positions);
    }

    /**
     * Returns the ways on which the route comes to a place and leaves it. These differ if the place is where two ways
     * of the route meet.
     *
     * @param at the place, as in {@link Place#at()}
     * @return the numbers of the two ways among the ways of the route, from 0; -1 if there are none
     */
    public int[] waysAt(double at) {
        int[] found = {-1, -1};
        for (int i = 0; i < passes.size(); i++) {
            List<Double> along = passes.get(i).at();
            if (along.isEmpty()) {
                continue;
            }
            if (found[0] < 0 && along.get(along.size() - 1) >= at - AT_A_NODE_METRES) {
                found[0] = i;
            }
            if (along.get(0) <= at + AT_A_NODE_METRES) {
                found[1] = i;
            }
        }
        return found;
    }

    /** Returns the places where the route passes an object, whether that is one of its stops or not. */
    public List<Place> places(OsmPrimitive p) {
        return fits(p, center(p), false).stream().map(f -> new Place(f.at(), f.metres(), f.side(), f.way())).toList();
    }

    /**
     * Returns the members with new stops at their place among the ones there are, which keep their order. Of each
     * stop, the stop_position comes before the platform.
     *
     * @param groups the members of each new stop
     * @param at where the route passes each of them, as in {@link Place#at()}
     */
    public List<RelationMember> insert(List<List<RelationMember>> groups, List<Double> at) {
        // a stop that is not in order says nothing about the place of the others
        Map<Integer, Double> picked = pick(units, chain(units));
        List<Double> known = new ArrayList<>();
        for (int u = 0; u < units.size(); u++) {
            known.add(picked.getOrDefault(u, Double.NaN));
        }
        return RouteMemberWriter.insertStops(
            new RouteMemberWriter.Stops(members, units.stream().map(Unit::members).toList()), known, groups, at);
    }

    // ------------------------------------------------------------------ the path

    private void readPath(Relation route) {
        double at = 0;
        LatLon previous = null;
        for (ComposedBusRoutes.Route composed : ComposedBusRoutes.buildAllPtRoutes(List.of(route)).routes()) {
            for (ComposedBusRoutes.PathEntry entry : composed.path()) {
                for (WayOccurrence o : entry.ways()) {
                    boolean directed = o.nodes().size() > 1;
                    List<Node> nodes = new ArrayList<>();
                    List<Double> distances = new ArrayList<>();
                    for (Node n : directed ? o.nodes() : o.way().getNodes()) {
                        if (!n.isLatLonKnown()) {
                            continue;
                        }
                        if (previous != null) {
                            at += previous.greatCircleDistance(n.getCoor());
                        }
                        previous = n.getCoor();
                        nodes.add(n);
                        distances.add(at);
                    }
                    passes.add(new Pass(o.way(), nodes, distances, directed));
                }
            }
        }
    }

    // ------------------------------------------------------------------ stops and where they fit

    /** Each stop member, a stop_position and a platform that are one stop and next to each other together. */
    private List<Unit> adjacentUnits() {
        List<Integer> stops = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            if (StopRoles.kindOf(members.get(i)) != null) {
                stops.add(i);
            }
        }
        List<Unit> found = new ArrayList<>();
        for (int k = 0; k < stops.size(); k++) {
            int i = stops.get(k);
            int next = k + 1 < stops.size() ? stops.get(k + 1) : -1;
            if (next >= 0 && StopRoles.sameStop(members.get(i), members.get(next))
                    && !(k + 2 < stops.size() && fitsBetter(next, stops.get(k + 2), i))) {
                found.add(unit(i, next));
                k++;
            } else {
                found.add(new Unit(List.of(i), fits(i, -1)));
            }
        }
        return found;
    }

    /** Whether {@code stop} is one stop with {@code after} rather than with {@code before}: same name, or closer. */
    private boolean fitsBetter(int stop, int after, int before) {
        if (!StopRoles.sameStop(members.get(stop), members.get(after))) {
            return false;
        }
        boolean nameAfter = sameName(stop, after);
        boolean nameBefore = sameName(stop, before);
        return nameAfter == nameBefore ? metres(stop, after) < metres(stop, before) : nameAfter;
    }

    private Unit unit(int a, int b) {
        boolean first = StopRoles.kindOf(members.get(a)) == StopRoles.Kind.STOP_POSITION;
        int position = first ? a : b;
        int platform = first ? b : a;
        return new Unit(List.of(position, platform), fits(position, platform));
    }

    private boolean sameName(int a, int b) {
        String name = members.get(a).getMember().getName();
        return name != null && name.equalsIgnoreCase(members.get(b).getMember().getName());
    }

    private double metres(int a, int b) {
        LatLon p = center(members.get(a).getMember());
        LatLon q = center(members.get(b).getMember());
        return p == null || q == null ? Double.MAX_VALUE : p.greatCircleDistance(q);
    }

    /**
     * Returns the places where a stop fits.
     *
     * @param member the index of a stop_position, or of a platform if there is no other member
     * @param platform the index of the platform that goes with the stop_position, or -1
     */
    private List<Fit> fits(int member, int platform) {
        OsmPrimitive p = members.get(member).getMember();
        return fits(p, center(platform < 0 ? p : members.get(platform).getMember()), platform >= 0);
    }

    /**
     * Returns the places where a stop fits.
     *
     * @param p a stop_position or a platform
     * @param at where the platform is, or {@code p} itself if there is no other member
     * @param paired whether {@code at} is that of a platform that goes with the stop_position {@code p}
     */
    private List<Fit> fits(OsmPrimitive p, LatLon at, boolean paired) {
        List<Fit> found = new ArrayList<>();
        if (p instanceof Node node) {
            for (Pass pass : passes) {
                for (int i = 0; i < pass.nodes().size(); i++) {
                    if (pass.nodes().get(i) == node) {
                        Segment s = segment(pass, i + 1 < pass.nodes().size() ? i : i - 1);
                        found.add(new Fit(pass.at().get(i), 0, !paired || s == null ? 0 : side(s, at), pass.way()));
                    }
                }
            }
        }
        if (found.isEmpty() && at != null) {
            passes.forEach(pass -> addNearest(found, pass, at));
        }
        double best = found.stream().mapToDouble(Fit::metres).min().orElse(0);
        found.removeIf(f -> f.metres() > best + MUCH_FARTHER_METRES);
        // out and back over one road: the stop is served in the direction it is on the right side for
        Set<Way> goodSide = new HashSet<>();
        found.stream().filter(f -> f.side() > 0).forEach(f -> goodSide.add(f.way()));
        found.removeIf(f -> f.side() < 0 && goodSide.contains(f.way()));
        return found;
    }

    private void addNearest(List<Fit> found, Pass pass, LatLon at) {
        Fit best = null;
        for (int i = 0; i + 1 < pass.nodes().size(); i++) {
            Segment s = segment(pass, i);
            double[] d = project(at, s);
            if (d[0] <= REACH_METRES && (best == null || d[0] < best.metres())) {
                best = new Fit(s.at() + d[1], d[0], side(s, at), pass.way());
            }
        }
        if (best != null) {
            found.add(best);
        }
    }

    private static Segment segment(Pass pass, int i) {
        return i < 0 || i + 1 >= pass.nodes().size() ? null : new Segment(pass.nodes().get(i).getCoor(),
            pass.nodes().get(i + 1).getCoor(), pass.at().get(i), pass.directed());
    }

    /** Returns how far the point is from the segment, and how far along it the nearest point is, in metres. */
    private static double[] project(LatLon p, Segment s) {
        double scale = Math.cos(Math.toRadians(p.lat()));
        double dx = (s.b().lon() - s.a().lon()) * scale;
        double dy = s.b().lat() - s.a().lat();
        double lengthSq = dx * dx + dy * dy;
        double t = lengthSq == 0 ? 0 : Math.max(0, Math.min(1,
            ((p.lon() - s.a().lon()) * scale * dx + (p.lat() - s.a().lat()) * dy) / lengthSq));
        LatLon nearest = new LatLon(s.a().lat() + t * dy, s.a().lon() + t * (s.b().lon() - s.a().lon()));
        return new double[] {p.greatCircleDistance(nearest), s.a().greatCircleDistance(nearest)};
    }

    private int side(Segment s, LatLon p) {
        if (p == null || !s.directed() || project(p, s)[0] < ON_THE_LINE_METRES) {
            return 0;
        }
        double cross = (s.b().lon() - s.a().lon()) * (p.lat() - s.a().lat())
            - (s.b().lat() - s.a().lat()) * (p.lon() - s.a().lon());
        return cross == 0 ? 0 : (cross > 0 ? 1 : -1) == wantedSide ? 1 : -1;
    }

    static LatLon center(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.getCoor();
        }
        BBox box = p.getBBox();
        return box != null && box.isValid() ? box.getCenter() : null;
    }

    // ------------------------------------------------------------------ the order

    /** Looks for what is wrong, once it is clear that the members are not in order as they are. */
    private void compare() {
        Set<Integer> joined = joinPairs();
        keepEnds();
        List<Integer> chain = chain(units);
        List<Integer> outside = new ArrayList<>();
        for (int u = 0; u < units.size(); u++) {
            if (!chain.contains(u) && !units.get(u).fits().isEmpty()) {
                outside.add(u);
            }
        }
        for (int u = 0; u < units.size(); u++) {
            if (joined.contains(u) || outside.contains(u)) {
                misplaced.addAll(units.get(u).members());
            }
        }
        if (areWaysWrong(chain, outside)) {
            state = State.WAYS_DIFFER;
            positions = new ArrayList<>(Collections.nCopies(units.size(), Double.NaN));
            return;
        }
        if (!outside.isEmpty()) {
            state = State.MISPLACED;
        } else if (!joined.isEmpty()) {
            state = State.PAIRS_APART;
        }
        positions = positions(units, pick(units, chain));
        if (lastStays) {
            positions.set(units.size() - 1, Double.MAX_VALUE);
        }
    }

    /**
     * The first stop that is named in the from tag is the first one, and the last one in the to tag the last one. If
     * the ways only pass it elsewhere, the ways to it are missing, and that is not for this check to tell.
     */
    private void keepEnds() {
        List<Integer> chain = chain(units);
        if (isNamed(0, from) && !chain.contains(0)) {
            units.set(0, new Unit(units.get(0).members(), List.of()));
        }
        int last = units.size() - 1;
        if (isNamed(last, to) && !chain.contains(last)) {
            units.set(last, new Unit(units.get(last).members(), List.of()));
            lastStays = true;
        }
    }

    private boolean isNamed(int unit, String name) {
        return name != null && units.get(unit).members().stream()
            .anyMatch(m -> name.equalsIgnoreCase(members.get(m).getMember().getName()));
    }

    /**
     * Whether the ways are wrong rather than the stops: most of the stops outside the order are on the side of the
     * road where one cannot get on; or, where no side is known, more stops are in order the other way.
     */
    private boolean areWaysWrong(List<Integer> chain, List<Integer> outside) {
        int good = 0;
        int bad = 0;
        for (int u : outside) {
            int side = units.get(u).fits().stream().min(Comparator.comparingDouble(Fit::metres)).map(Fit::side).orElse(0);
            if (side > 0) {
                good++;
            } else if (side < 0) {
                bad++;
            }
        }
        if (good + bad > 0) {
            return bad > good;
        }
        List<Unit> backwards = new ArrayList<>(units);
        Collections.reverse(backwards);
        return chain(backwards).size() > chain.size();
    }

    private static int placeable(List<Unit> units) {
        return (int) units.stream().filter(u -> !u.fits().isEmpty()).count();
    }

    /**
     * Joins each stop_position to its platform where the route lists them apart.
     *
     * @return the indices of the stops that were joined
     */
    private Set<Integer> joinPairs() {
        record Pair(Unit a, Unit b, double metres) {
        }
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < units.size(); i++) {
            for (int k = i + 1; k < units.size(); k++) {
                Unit a = units.get(i);
                Unit b = units.get(k);
                if (a.members().size() == 1 && b.members().size() == 1
                        && isOneStop(a.members().get(0), b.members().get(0)) && meet(a, b)) {
                    pairs.add(new Pair(a, b, metres(a.members().get(0), b.members().get(0))));
                }
            }
        }
        pairs.sort(Comparator.comparingDouble(Pair::metres));
        Map<Unit, Unit> joined = new HashMap<>();
        Set<Unit> gone = new HashSet<>();
        for (Pair p : pairs) {
            if (!joined.containsKey(p.a()) && !joined.containsKey(p.b()) && !gone.contains(p.a()) && !gone.contains(p.b())) {
                joined.put(p.a(), unit(p.a().members().get(0), p.b().members().get(0)));
                gone.add(p.b());
            }
        }
        List<Unit> out = new ArrayList<>();
        Set<Integer> indices = new HashSet<>();
        for (Unit u : units) {
            if (joined.containsKey(u)) {
                indices.add(out.size());
                out.add(joined.get(u));
            } else if (!gone.contains(u)) {
                out.add(u);
            }
        }
        units = out;
        return indices;
    }

    private boolean isOneStop(int a, int b) {
        RelationMember m = members.get(a);
        RelationMember n = members.get(b);
        // of what is not downloaded only the role is known, and that does not say which stop it is
        return !m.getMember().isIncomplete() && !n.getMember().isIncomplete() && StopRoles.sameStop(m, n)
            && metres(a, b) <= SAME_NAME_METRES;
    }

    /** Whether there is a place on the route where both fit. */
    private static boolean meet(Unit a, Unit b) {
        return a.fits().stream().anyMatch(f -> b.fits().stream().anyMatch(g -> Math.abs(f.at() - g.at()) <= SAME_NAME_METRES));
    }

    /** Returns the most stops that are in order, by index. The stops that fit nowhere are not among them. */
    private static List<Integer> chain(List<Unit> units) {
        int n = units.size();
        int[][] length = new int[n][];
        int[][][] from = new int[n][][];
        int best = 0;
        int[] end = null;
        for (int u = 0; u < n; u++) {
            List<Fit> fits = units.get(u).fits();
            length[u] = new int[fits.size()];
            from[u] = new int[fits.size()][];
            for (int f = 0; f < fits.size(); f++) {
                length[u][f] = 1;
                for (int v = 0; v < u; v++) {
                    List<Fit> before = units.get(v).fits();
                    for (int g = 0; g < before.size(); g++) {
                        if (length[v][g] >= length[u][f] && before.get(g).at() <= fits.get(f).at() + SLACK_METRES) {
                            length[u][f] = length[v][g] + 1;
                            from[u][f] = new int[] {v, g};
                        }
                    }
                }
                if (length[u][f] > best) {
                    best = length[u][f];
                    end = new int[] {u, f};
                }
            }
        }
        List<Integer> chain = new ArrayList<>();
        for (int[] step = end; step != null; step = from[step[0]][step[1]]) {
            chain.add(0, step[0]);
        }
        return chain;
    }

    /** Picks a place for each stop of the chain: the first one that is not before the stop in front of it. */
    private static Map<Integer, Double> pick(List<Unit> units, List<Integer> chain) {
        Map<Integer, Double> picked = new HashMap<>();
        double last = Double.NEGATIVE_INFINITY;
        for (int u : chain) {
            double from = last - SLACK_METRES;
            double at = units.get(u).fits().stream().mapToDouble(Fit::at).filter(d -> d >= from).min().orElse(last);
            last = Math.max(last, at);
            picked.put(u, last);
        }
        return picked;
    }

    /** Returns the place of each stop: that of the chain, else where it fits best, NaN if it fits nowhere. */
    private List<Double> positions(List<Unit> all, Map<Integer, Double> picked) {
        List<Double> out = new ArrayList<>();
        for (int u = 0; u < all.size(); u++) {
            Unit unit = all.get(u);
            Double at = picked.get(u);
            if (at == null) {
                Collection<Double> taken = takenBySameStop(all, picked, unit);
                Comparator<Fit> free = Comparator.comparing(f -> taken.stream().anyMatch(t -> Math.abs(t - f.at()) <= SLACK_METRES));
                at = unit.fits().stream().min(free.thenComparing(Fit::side, Comparator.reverseOrder())
                    .thenComparingDouble(Fit::metres).thenComparingDouble(Fit::at)).map(Fit::at).orElse(Double.NaN);
            }
            out.add(at);
        }
        return out;
    }

    /** Returns the places taken by the other times the route calls at this stop. */
    private Collection<Double> takenBySameStop(List<Unit> all, Map<Integer, Double> picked, Unit unit) {
        List<Double> taken = new ArrayList<>();
        picked.forEach((other, at) -> {
            if (all.get(other).members().stream().anyMatch(a -> unit.members().stream()
                    .anyMatch(b -> members.get(a).getMember() == members.get(b).getMember()))) {
                taken.add(at);
            }
        });
        return taken;
    }
}
