// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.openstreetmap.josm.data.SystemOfMeasurement;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/** The different ways that routes take between the same two stops, and what tells them apart. */
final class LegSolutions {

    /**
     * The ways between two stops, and the routes that take them.
     *
     * @param ways the ways in the order they are driven
     * @param routes the other routes that take them; empty for what only the route itself has, or is to get
     */
    record Solution(List<Way> ways, List<Relation> routes) {
    }

    /** By route, the solutions that the mapper saw and did not choose, as way ids: they are not asked about again. */
    private static final Map<Long, Set<List<Long>>> REJECTED = new ConcurrentHashMap<>();

    private LegSolutions() {
    }

    /**
     * Finds how other loaded routes of the same mode go from one stop directly to the next.
     *
     * @param known the ways between the two stops' ways that the route has, or that are proposed for it
     * @return the other solutions: the ways between the two stops' ways, all joined up; those most routes take first
     */
    static List<Solution> others(Relation route, StopLegConnector.Anchor from, StopLegConnector.Anchor to, List<Way> known) {
        DataSet data = route.getDataSet();
        if (data == null || from.way() == to.way()) {
            return List.of();
        }
        PtNetwork network = PtNetwork.forRoute(route);
        if (network.stop(from.stop()) == null || network.stop(to.stop()) == null) {
            // a stop that the route in the data does not have yet
            network = PtNetwork.forDataSet(data);
        }
        PtStop first = network.stop(from.stop());
        PtStop second = network.stop(to.stop());
        if (first == null || second == null) {
            return List.of();
        }
        Map<List<Way>, List<Relation>> found = new LinkedHashMap<>();
        for (Leg leg : network.legsBetween(first, second)) {
            Relation other = leg.trip().relation();
            if (other == route || other.isDeleted() || !other.hasTag("route", route.get("route"))) {
                continue;
            }
            List<Way> ways = waysBetween(route, leg, from.way(), to.way());
            if (ways != null && !ways.equals(known)) {
                List<Relation> routes = found.computeIfAbsent(ways, k -> new ArrayList<>());
                if (!routes.contains(other)) {
                    routes.add(other);
                }
            }
        }
        List<Solution> out = new ArrayList<>();
        found.forEach((ways, routes) -> out.add(new Solution(ways, List.copyOf(routes))));
        out.sort((a, b) -> Integer.compare(b.routes().size(), a.routes().size()));
        return out;
    }

    /** Returns the ways of the leg between the two ways if it goes over both and joins up; else null. */
    private static List<Way> waysBetween(Relation route, Leg leg, Way from, Way to) {
        List<TripWay> trip = leg.trip().ways();
        if (leg.gap() || leg.fromWay() < 0 || leg.toWay() < leg.fromWay() || leg.toWay() >= trip.size()) {
            return null;
        }
        // a stop at the node where two ways meet lies on either: the way before and the way after go along
        int start = leg.fromWay() > 0 && trip.get(leg.fromWay()).linkedToPrevious() ? leg.fromWay() - 1 : leg.fromWay();
        int end = leg.toWay() + 1 < trip.size() && trip.get(leg.toWay() + 1).linkedToPrevious() ? leg.toWay() + 1 : leg.toWay();
        List<Way> ways = new ArrayList<>();
        for (int i = start; i <= end; i++) {
            Way way = trip.get(i).way().way();
            if (!way.isUsable() || way.getNodesCount() < 2 || !StopWayFinder.isWaySuitableForMode(route, way)
                    || (i > start && !trip.get(i).linkedToPrevious())) {
                return null;
            }
            ways.add(way);
        }
        int a = ways.indexOf(from);
        int b = ways.lastIndexOf(to);
        return a < 0 || b <= a ? null : List.copyOf(ways.subList(a + 1, b));
    }

    /** Remembers that the mapper saw these ways for the route and chose others. */
    static void reject(Relation route, List<Way> ways) {
        if (!ways.isEmpty()) {
            REJECTED.computeIfAbsent(route.getUniqueId(), k -> ConcurrentHashMap.newKeySet()).add(ids(ways));
        }
    }

    /** Returns whether the mapper saw these ways for the route before, on their own or as part of a longer path. */
    static boolean rejected(Relation route, List<Way> ways) {
        List<Long> all = ids(ways);
        return REJECTED.getOrDefault(route.getUniqueId(), Set.of()).stream()
            .anyMatch(seen -> Collections.indexOfSubList(all, seen) >= 0);
    }

    /** Forgets what the mapper chose; for tests. */
    static void forgetRejected() {
        REJECTED.clear();
    }

    private static List<Long> ids(List<Way> ways) {
        return ways.stream().map(Way::getUniqueId).toList();
    }

    /** Returns the lines these routes are of, for a label: "line 12", "lines 12, 14". */
    static String lines(Collection<Relation> routes) {
        Set<String> refs = new TreeSet<>(new PTAssistantPaintVisitor.RefTagComparator());
        for (Relation route : routes) {
            String ref = route.get("ref");
            refs.add(ref != null && !ref.isBlank() ? ref : route.getDisplayName(DefaultNameFormatter.getInstance()));
        }
        return trn("line {0}", "lines {0}", refs.size(), String.join(", ", refs));
    }

    /**
     * Describes the solutions so that they can be compared: who takes them, how long they are and how much of them
     * lies on the GPX track of this route and on those of the other routes. Only the ways that are not in all of the
     * solutions count for that, as the others do not help to choose.
     *
     * @param route the route that is being edited
     * @param solutions the solutions, that of the route itself first
     * @param ownLabel what the first solution is; null if it is one of the others too
     * @param tracks the GPX tracks that are loaded
     * @return a label for each solution
     */
    static List<String> labels(Relation route, List<Solution> solutions, String ownLabel, List<TrackEntry> tracks) {
        Map<TrackEntry, String> named = tracksToCompare(route, solutions, tracks);
        Set<Way> shared = new HashSet<>(solutions.get(0).ways());
        solutions.forEach(s -> shared.retainAll(new HashSet<>(s.ways())));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < solutions.size(); i++) {
            Solution solution = solutions.get(i);
            boolean own = i == 0 && ownLabel != null;
            StringBuilder label = new StringBuilder(own ? ownLabel : solution.routes().isEmpty() ? "" : lines(solution.routes()));
            if (own && !solution.routes().isEmpty()) {
                label.append(", ").append(lines(solution.routes()));
            }
            int count = solution.ways().size();
            label.append(label.isEmpty() ? "" : ": ").append(trn("{0} way, {1}", "{0} ways, {1}", count, count,
                SystemOfMeasurement.getSystemOfMeasurement().getDistText(metres(solution.ways()))));
            List<Way> compared = solution.ways().stream().filter(way -> !shared.contains(way)).toList();
            named.forEach((track, name) -> {
                double share = new GpxGuide(track).followShare(compared);
                if (!Double.isNaN(share)) {
                    label.append(" · ").append(tr("{0}% on the GPX track of {1}", Math.round(100 * share), name));
                }
            });
            out.add(label.toString());
        }
        return out;
    }

    /** Returns the track of this route and those of the other routes, each with the name of its route. */
    private static Map<TrackEntry, String> tracksToCompare(Relation route, List<Solution> solutions, List<TrackEntry> tracks) {
        Map<TrackEntry, String> named = new LinkedHashMap<>();
        if (tracks.isEmpty()) {
            return named;
        }
        GpxGuide own = GpxGuide.forRelation(route, tracks);
        if (own != null) {
            named.put(own.track(), tr("this route"));
        }
        for (Solution solution : solutions) {
            // one track for each solution is enough to see whether it is right for the routes that take it
            for (Relation other : new LinkedHashSet<>(solution.routes())) {
                GpxGuide guide = GpxGuide.forRelation(other, tracks);
                if (guide != null) {
                    named.putIfAbsent(guide.track(), lines(List.of(other)));
                    break;
                }
            }
        }
        return named;
    }

    private static double metres(List<Way> ways) {
        return ways.stream().mapToDouble(Way::getLength).sum();
    }

    /** Returns the name of a stop, as the questions show it. */
    static String nameOf(OsmPrimitive stop) {
        return stop.getName() != null ? stop.getName() : stop.getDisplayName(DefaultNameFormatter.getInstance());
    }
}
