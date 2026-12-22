// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.Utils;

/**
 * Extracts and ranks candidate way sequences across a route gap by inspecting other route relations of the same mode
 * that already bridge the gap, trimming loops that only serve stops foreign to the edited route.
 */
final class DonorRouteExtractor {

    record Result(List<List<Way>> paths, Map<List<Way>, Set<String>> donorLines) {
    }

    /**
     * The ways another route takes across the gap.
     *
     * @param path the ways the other route takes across the gap, in order
     * @param from the other route relation the path was taken from
     * @param cut whether a loop that the other route makes for a stop of its own was left out of the path
     * @param foreign the name of a stop the other route serves on the path and this route does not, or null
     */
    private record Donor(List<Way> path, Relation from, boolean cut, String foreign) {
    }

    private DonorRouteExtractor() {
    }

    static Result extract(
        Relation relation,
        List<RelationMember> members,
        Way current,
        Way next,
        Predicate<RelationMember> isRouteWayMember,
        Predicate<List<Way>> isUsableDonor,
        Function<List<Way>, String> describeWays,
        HelperJournal journal
    ) {
        List<List<Way>> list = new ArrayList<>();
        Map<List<Way>, Set<String>> donorLines = new HashMap<>();
        List<Relation> r1;
        List<Relation> r2;
        try {
            r1 = new ArrayList<>(Utils.filteredCollection(current.getReferrers(), Relation.class));
            r2 = new ArrayList<>(Utils.filteredCollection(next.getReferrers(), Relation.class));
        } catch (Exception e) {
            return new Result(list, donorLines);
        }

        List<Relation> rel = new ArrayList<>();
        String value = relation.get("route");
        if (value == null) {
            return new Result(list, donorLines);
        }

        for (Relation candidate : r1) {
            if (r2.contains(candidate) && value.equals(candidate.get("route"))) {
                rel.add(candidate);
            }
        }
        rel.remove(relation);

        // the same routes as directed trips: this also follows composed routes' sub-relations and travel direction
        PtNetwork network = rel.isEmpty() ? null : PtNetwork.build(rel);
        Set<OsmPrimitive> served = servedStops(members, isRouteWayMember);
        List<Donor> donors = new ArrayList<>();
        for (Relation r : rel) {
            addDonor(donors, searchWaySequence(r, current, next), r, network.trip(r), current, served,
                isUsableDonor, journal);
        }
        if (network != null) {
            for (Trip trip : network.trips()) {
                addDonor(donors, trip.waysBetween(current, next), trip.relation(), trip, current, served,
                    isUsableDonor, journal);
            }
        }

        // a route that serves the same stops here shows the way; one that goes by a stop this route does not serve
        // may go where it goes for that stop
        boolean sameStops = donors.stream().anyMatch(donor -> donor.foreign() == null);
        for (Donor donor : donors) {
            if (sameStops && donor.foreign() != null
                    && donors.stream().noneMatch(d -> d.foreign() == null && d.path().equals(donor.path()))) {
                journal.reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("The way line {0} goes on from {1} is not "
                    + "proposed — it goes by {2}, which this route does not serve, and other lines that serve the "
                    + "same stops as this route go another way", lineOf(donor.from()),
                    describeWays.apply(List.of(current)), donor.foreign()));
                continue;
            }
            List<Way> known = list.stream().filter(donor.path()::equals).findFirst().orElse(null);
            if (known == null) {
                list.add(donor.path());
                known = donor.path();
            }
            String ref = donor.from().get("ref");
            if (ref != null && !ref.isBlank() && !donor.cut()) {
                donorLines.computeIfAbsent(known, k -> new TreeSet<>(new PTAssistantPaintVisitor.RefTagComparator()))
                    .add(ref);
            }
        }

        return new Result(list, donorLines);
    }

    static String donorBadge(Map<List<Way>, Set<String>> donorLines, List<Way> candidate) {
        Set<String> refs = donorLines == null ? null : donorLines.get(candidate);
        if (refs == null || refs.isEmpty()) {
            return "";
        }
        return " \u00b7 " + trn("as line {0}", "as lines {0}", refs.size(), String.join(", ", refs));
    }

    static List<Way> searchWaySequence(Relation r, Way current, Way next) {
        List<RelationMember> member = r.getMembers();
        List<Way> lst = new ArrayList<>();
        boolean canAdd = false;
        Way prev = null;
        for (RelationMember rm : member) {
            if (rm.isWay()) {
                Way w = rm.getWay();
                if (w.equals(current)) {
                    lst.clear();
                    canAdd = true;
                    prev = w;
                } else if (w.equals(next) && !lst.isEmpty()) {
                    return lst;
                } else if (canAdd) {
                    if (WayUtils.findFirstCommonNode(w, prev).isPresent()) {
                        lst.add(w);
                        prev = w;
                    } else {
                        break;
                    }
                }
            }
        }
        return null;
    }

    private static String lineOf(Relation route) {
        String ref = route.get("ref");
        return ref != null && !ref.isBlank() ? ref : route.getDisplayName(DefaultNameFormatter.getInstance());
    }

    private static void addDonor(
        List<Donor> donors,
        List<Way> path,
        Relation from,
        Trip trip,
        Way current,
        Set<OsmPrimitive> served,
        Predicate<List<Way>> isUsableDonor,
        HelperJournal journal
    ) {
        if (path == null || path.isEmpty() || !isUsableDonor.test(path)) {
            return;
        }
        Map<Way, PtStop> foreign = trip == null || served.isEmpty() ? Map.of() : stopsNotServedHere(trip, path, served);
        List<Way> direct = foreign.isEmpty() ? path : withoutLoopsFor(current, path, foreign.keySet(),
            trip == null ? Set.of() : stopWays(trip));
        boolean cut = !direct.equals(path);
        if (cut) {
            if (direct.isEmpty() || !isUsableDonor.test(direct)) {
                return;
            }
            String stops = path.stream().filter(w -> !direct.contains(w)).map(foreign::get).filter(Objects::nonNull)
                .map(PtStop::name).distinct().collect(Collectors.joining(", "));
            journal.reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("The loop line {0} makes past {1} is left "
                + "out of what is proposed — this route does not serve that stop", lineOf(from), stops));
        }
        String left = direct.stream().map(foreign::get).filter(Objects::nonNull).map(PtStop::name).findFirst()
            .orElse(null);
        Donor donor = new Donor(direct, from, cut, left);
        if (!donors.contains(donor)) {
            donors.add(donor);
        }
    }

    /** Returns the stops this route lists, with their stop areas; empty if it lists none. */
    private static Set<OsmPrimitive> servedStops(List<RelationMember> members, Predicate<RelationMember> isRouteWayMember) {
        Set<OsmPrimitive> served = new HashSet<>();
        for (RelationMember member : members) {
            if (isRouteWayMember.test(member) || member.isRelation()) {
                continue;
            }
            OsmPrimitive stop = member.getMember();
            served.add(stop);
            for (Relation area : OsmPrimitive.getParentRelations(List.of(stop))) {
                if (StopUtils.isStopArea(area)) {
                    served.add(area);
                }
            }
        }
        return served;
    }

    private static Set<Way> stopWays(Trip trip) {
        Set<Way> ways = new HashSet<>();
        for (StopVisit visit : trip.visits()) {
            if (visit.placed() && visit.wayIndex() < trip.ways().size()) {
                ways.add(trip.ways().get(visit.wayIndex()).way().way());
            }
        }
        return ways;
    }

    /** Returns the ways of the path on which the trip serves a stop that this route does not list. */
    private static Map<Way, PtStop> stopsNotServedHere(Trip trip, List<Way> path, Set<OsmPrimitive> served) {
        Map<Way, PtStop> foreign = new HashMap<>();
        for (StopVisit visit : trip.visits()) {
            if (!visit.placed() || visit.wayIndex() >= trip.ways().size()) {
                continue;
            }
            Way at = trip.ways().get(visit.wayIndex()).way().way();
            PtStop stop = visit.stop();
            if (path.contains(at) && Stream.of(stop.platform(), stop.stopPosition(), stop.stopArea())
                    .noneMatch(p -> p != null && served.contains(p))) {
                foreign.put(at, stop);
            }
        }
        return foreign;
    }

    /**
     * Removes the loops from a path that only serve stops of the other route.
     *
     * @param foreign the ways of the path with a stop that this route does not serve
     * @param stopWays all the ways on which the other route serves a stop
     * @return the path without its loops (it comes back to a node it passed) that only serve such stops
     */
    private static List<Way> withoutLoopsFor(Way current, List<Way> path, Set<Way> foreign, Set<Way> stopWays) {
        Way first = path.get(0);
        if (first.isClosed()) {
            return path;
        }
        Node at = current.containsNode(first.firstNode()) ? first.firstNode()
            : current.containsNode(first.lastNode()) ? first.lastNode() : null;
        List<Node> nodes = new ArrayList<>();
        nodes.add(at);
        for (Way way : path) {
            if (at == null || way.isClosed() || !way.isFirstLastNode(at)) {
                return path;
            }
            at = WayUtils.getOtherNode(way, at);
            nodes.add(at);
        }
        List<Way> ways = new ArrayList<>(path);
        for (int i = 0; i < nodes.size(); i++) {
            int back = nodes.lastIndexOf(nodes.get(i));
            if (back <= i) {
                continue;
            }
            // ways i to back - 1 leave the node and come back to it
            List<Way> loop = ways.subList(i, back);
            if (loop.stream().anyMatch(foreign::contains)
                    && loop.stream().allMatch(w -> foreign.contains(w) || !stopWays.contains(w))) {
                loop.clear();
                nodes.subList(i + 1, back + 1).clear();
            }
        }
        return ways;
    }
}
