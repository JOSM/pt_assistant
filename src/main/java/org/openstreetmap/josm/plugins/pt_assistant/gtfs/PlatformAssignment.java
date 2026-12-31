// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.tools.Geometry;

/**
 * Finds the platforms of several GTFS stops together, so that no platform is given to two of them. A stop whose
 * nearest platform belongs to its neighbour gets the next one, where each stop on its own would take the nearest.
 *
 * <p>Only platforms that a tag gives to several stops, and stops at the very same place, are shared.
 */
final class PlatformAssignment {

    /** Stops of the feed this close together are one pole, listed twice. */
    private static final double SAME_SPOT_METRES = 5;
    /** A platform node this close to a platform way is the same platform. */
    private static final double SAME_PLATFORM_METRES = 5;
    /** A platform this near to a stop, with no stop nearer to it, is not given away to help another stop. */
    private static final double SURE_METRES = 10;
    /** Goes on top of the distance of what is only taken if there is no platform node: more than any distance. */
    private static final double SECOND_CHOICE = 100_000;
    private static final double IMPOSSIBLE = 1e9;

    private final Map<String, List<OsmPrimitive>> platformsByRef;
    private final DataSet dataSet;
    private final GtfsOperatorProfile profile;
    private final double maxDistance;
    private final Map<String, List<GtfsStop>> stopsByName = new HashMap<>();
    private final Map<String, Integer> stopsWithRef = new HashMap<>();
    private final IdentityHashMap<Way, Node> nodeOfWay = new IdentityHashMap<>();
    private final Map<String, OsmPrimitive> result = new HashMap<>();

    private PlatformAssignment(Map<String, List<OsmPrimitive>> platformsByRef, DataSet dataSet,
        GtfsOperatorProfile profile) {
        this.platformsByRef = platformsByRef;
        this.dataSet = dataSet;
        this.profile = profile;
        this.maxDistance = (profile != null ? profile : GtfsOperatorProfile.GENERIC).getStopMatchDistanceMeters();
    }

    /**
     * Finds the platforms of the stops.
     *
     * @param stops the stops of the lines that are looked at
     * @param platformsByRef the platforms in the data, by each of their references
     * @param dataSet the data
     * @param profile the operator profile, or null
     * @return the platform of each stop that has one, by stop_id
     */
    static Map<String, OsmPrimitive> of(Collection<GtfsStop> stops, Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet, GtfsOperatorProfile profile) {
        PlatformAssignment assignment = new PlatformAssignment(platformsByRef, dataSet, profile);
        assignment.assign(stops);
        return assignment.result;
    }

    private void assign(Collection<GtfsStop> stops) {
        Set<OsmPrimitive> taken = Collections.newSetFromMap(new IdentityHashMap<>());
        List<GtfsStop> open = new ArrayList<>();
        List<GtfsStop> known = new ArrayList<>();
        // a stop_code can be 01 or 02 at every stop of a feed: then it is no reference, whatever tag it is in
        stops.forEach(stop -> stopsWithRef.merge(ref(stop), 1, Integer::sum));
        for (GtfsStop stop : stops) {
            stopsByName.computeIfAbsent(stop.getStopName(), k -> new ArrayList<>()).add(stop);
            OsmPrimitive own = GtfsOsmIntegrator.platformWithReference(stop, platformsByRef, profile, hasUniqueRef(stop));
            if (own == null) {
                open.add(stop);
            } else {
                result.put(stop.getStopId(), own);
                taken.add(own);
                known.add(stop);
            }
        }
        Map<GtfsStop, Map<OsmPrimitive, Double>> options = new LinkedHashMap<>();
        Map<GtfsStop, GtfsStop> sameSpot = new LinkedHashMap<>();
        for (GtfsStop stop : open) {
            Map<OsmPrimitive, Double> own = numbered(stop);
            GtfsStop twin = own.isEmpty() ? twin(stop, known) : null;
            if (twin != null) {
                sameSpot.put(stop, twin);
                continue;
            }
            known.add(stop);
            addNearby(stop, own);
            own.keySet().removeAll(taken);
            options.put(stop, own);
        }
        assignSure(options);
        for (List<GtfsStop> group : rivals(options)) {
            assignTogether(group, options);
        }
        sameSpot.forEach((stop, twin) -> {
            OsmPrimitive platform = result.get(twin.getStopId());
            if (platform != null) {
                result.put(stop.getStopId(), platform);
            }
        });
    }

    private static GtfsStop twin(GtfsStop stop, List<GtfsStop> others) {
        if (!stop.hasValidCoords()) {
            return null;
        }
        LatLon at = new LatLon(stop.getLat(), stop.getLon());
        return others.stream().filter(o -> o.hasValidCoords() && Math.abs(o.getLat() - stop.getLat()) < 0.0001
            && at.greatCircleDistance(new LatLon(o.getLat(), o.getLon())) <= SAME_SPOT_METRES).findFirst().orElse(null);
    }

    private String ref(GtfsStop stop) {
        return profile != null ? profile.stopRef(stop) : stop.getEffectiveRef();
    }

    private boolean hasUniqueRef(GtfsStop stop) {
        return stopsWithRef.getOrDefault(ref(stop), 0) <= 1;
    }

    /**
     * Returns the platforms with the number of the stop, in {@code local_ref} mostly. Another one goes first only if it
     * is much nearer.
     */
    private Map<OsmPrimitive, Double> numbered(GtfsStop stop) {
        Map<OsmPrimitive, Double> out = new LinkedHashMap<>();
        String ref = ref(stop);
        for (OsmPrimitive p : ref.isEmpty() ? List.<OsmPrimitive>of() : platformsByRef.getOrDefault(ref, List.of())) {
            double metres = GtfsOsmIntegrator.distanceMetres(stop, p);
            if (metres <= maxDistance) {
                out.put(p, metres <= GtfsOsmIntegrator.OTHER_NUMBERING_METRES ? 0 : metres / 2);
            }
        }
        return out;
    }

    private void addNearby(GtfsStop stop, Map<OsmPrimitive, Double> out) {
        if (dataSet == null || !stop.hasValidCoords()) {
            return;
        }
        Map<String, GtfsStop> sameName = new HashMap<>();
        stopsByName.get(stop.getStopName()).forEach(s -> sameName.put(s.getStopId(), s));
        GtfsOsmIntegrator.platformsAround(stop, dataSet, maxDistance, sameName).forEach((p, metres) -> {
            boolean first = p instanceof Node && !GtfsOsmIntegrator.refersToOtherStop(p, stop, profile, hasUniqueRef(stop));
            if (p instanceof Way way) {
                Node node = nodeOfWay.computeIfAbsent(way, this::platformNodeAt);
                if (node != null && GtfsOsmIntegrator.distanceMetres(stop, node) < maxDistance) {
                    // one platform, mapped as both: the node stands for it
                    return;
                }
            }
            out.merge(p, first ? metres : SECOND_CHOICE + metres, Math::min);
        });
    }

    /** Returns the node that is mapped for the same platform as the way, or null. */
    private Node platformNodeAt(Way way) {
        BBox box = new BBox(way.getBBox());
        LatLon center = box.getCenter();
        double reach = center.greatCircleDistance(box.getTopLeft()) + SAME_PLATFORM_METRES;
        for (Node n : dataSet.searchNodes(GeometryUtils.bboxAround(center, reach))) {
            if (GtfsOsmIntegrator.isOsmPlatform(n) && n.isLatLonKnown()
                && (StopWayFinder.distanceMetres(n.getCoor(), way) <= SAME_PLATFORM_METRES
                    || (way.isClosed() && Geometry.nodeInsidePolygon(n, way.getNodes())))) {
                return n;
            }
        }
        return null;
    }

    /** Gives stops the platform right beside them, if they are also the nearest stop to it. */
    private void assignSure(Map<GtfsStop, Map<OsmPrimitive, Double>> options) {
        IdentityHashMap<OsmPrimitive, GtfsStop> nearestStop = new IdentityHashMap<>();
        options.forEach((stop, own) -> own.forEach((p, cost) -> nearestStop.merge(p, stop,
            (a, b) -> options.get(a).get(p) <= options.get(b).get(p) ? a : b)));
        Set<OsmPrimitive> given = Collections.newSetFromMap(new IdentityHashMap<>());
        for (GtfsStop stop : List.copyOf(options.keySet())) {
            Map.Entry<OsmPrimitive, Double> best = options.get(stop).entrySet().stream()
                .min(Map.Entry.comparingByValue()).orElse(null);
            if (best != null && best.getValue() % SECOND_CHOICE <= SURE_METRES && nearestStop.get(best.getKey()) == stop) {
                result.put(stop.getStopId(), best.getKey());
                given.add(best.getKey());
                options.remove(stop);
            }
        }
        options.values().forEach(own -> own.keySet().removeAll(given));
    }

    /** Returns the stops in groups that have platforms in common, directly or through other stops of the group. */
    private static List<List<GtfsStop>> rivals(Map<GtfsStop, Map<OsmPrimitive, Double>> options) {
        IdentityHashMap<OsmPrimitive, List<GtfsStop>> stopsOf = new IdentityHashMap<>();
        options.forEach((stop, own) -> own.keySet()
            .forEach(p -> stopsOf.computeIfAbsent(p, k -> new ArrayList<>()).add(stop)));
        List<List<GtfsStop>> groups = new ArrayList<>();
        Set<GtfsStop> seen = new HashSet<>();
        for (GtfsStop start : options.keySet()) {
            if (options.get(start).isEmpty() || !seen.add(start)) {
                continue;
            }
            List<GtfsStop> group = new ArrayList<>();
            Deque<GtfsStop> todo = new ArrayDeque<>(List.of(start));
            while (!todo.isEmpty()) {
                GtfsStop stop = todo.remove();
                group.add(stop);
                for (OsmPrimitive p : options.get(stop).keySet()) {
                    stopsOf.get(p).stream().filter(seen::add).forEach(todo::add);
                }
            }
            groups.add(group);
        }
        return groups;
    }

    /**
     * Gives the stops of a group platforms so that the sum of the distances is the smallest. A stop may be left
     * without one, which counts as somewhat more than the greatest distance: a platform is worth a small detour of
     * another stop, but not that every stop shifts to the platform of the next.
     */
    private void assignTogether(List<GtfsStop> group, Map<GtfsStop, Map<OsmPrimitive, Double>> options) {
        List<OsmPrimitive> platforms = group.stream().flatMap(s -> options.get(s).keySet().stream()).distinct().toList();
        int real = platforms.size();
        double[][] cost = new double[group.size()][real + group.size()];
        for (int i = 0; i < group.size(); i++) {
            Map<OsmPrimitive, Double> own = options.get(group.get(i));
            for (int j = 0; j < real; j++) {
                cost[i][j] = own.getOrDefault(platforms.get(j), IMPOSSIBLE);
            }
            Arrays.fill(cost[i], real, cost[i].length, SECOND_CHOICE + 1.5 * maxDistance);
        }
        int[] chosen = cheapest(cost);
        for (int i = 0; i < chosen.length; i++) {
            if (chosen[i] < real) {
                result.put(group.get(i).getStopId(), platforms.get(chosen[i]));
            }
        }
    }

    /**
     * Returns the column for each row, each used once, that together cost the least (the Hungarian algorithm).
     *
     * @param cost the costs, with at least as many columns as rows
     */
    static int[] cheapest(double[][] cost) {
        int rows = cost.length;
        int columns = cost[0].length;
        double[] rowPrice = new double[rows + 1];
        double[] columnPrice = new double[columns + 1];
        // counted from 1, as 0 stands for none
        int[] rowOf = new int[columns + 1];
        int[] cameFrom = new int[columns + 1];
        for (int row = 1; row <= rows; row++) {
            rowOf[0] = row;
            int at = 0;
            double[] least = new double[columns + 1];
            Arrays.fill(least, Double.POSITIVE_INFINITY);
            boolean[] used = new boolean[columns + 1];
            do {
                used[at] = true;
                int r = rowOf[at];
                double delta = Double.POSITIVE_INFINITY;
                int next = 0;
                for (int c = 1; c <= columns; c++) {
                    if (!used[c]) {
                        double reduced = cost[r - 1][c - 1] - rowPrice[r] - columnPrice[c];
                        if (reduced < least[c]) {
                            least[c] = reduced;
                            cameFrom[c] = at;
                        }
                        if (least[c] < delta) {
                            delta = least[c];
                            next = c;
                        }
                    }
                }
                for (int c = 0; c <= columns; c++) {
                    if (used[c]) {
                        rowPrice[rowOf[c]] += delta;
                        columnPrice[c] -= delta;
                    } else {
                        least[c] -= delta;
                    }
                }
                at = next;
            } while (rowOf[at] != 0);
            while (at != 0) {
                rowOf[at] = rowOf[cameFrom[at]];
                at = cameFrom[at];
            }
        }
        int[] out = new int[rows];
        for (int c = 1; c <= columns; c++) {
            if (rowOf[c] > 0) {
                out[rowOf[c] - 1] = c - 1;
            }
        }
        return out;
    }
}
