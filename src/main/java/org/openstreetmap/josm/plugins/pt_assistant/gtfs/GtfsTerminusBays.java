// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * Takes the variants of a GTFS route together that differ only in the bay where they start or end. A bus station has
 * a stop for each bay, so the feed has a variant for each bay that is used, while OSM has one route.
 */
final class GtfsTerminusBays {

    /** How far apart two bays of one station may be, when only their name tells that they belong together. */
    static final double MAX_BAY_DISTANCE_METRES = 250;

    private GtfsTerminusBays() {
    }

    /** Returns the ids of the first and the last stops: the only stops {@link #fold} looks at. */
    static Set<String> terminusIds(List<GtfsVariant> variants) {
        Set<String> ids = new LinkedHashSet<>();
        for (GtfsVariant v : variants) {
            if (!v.getStopIds().isEmpty()) {
                ids.add(v.getStopIds().get(0));
                ids.add(v.getStopIds().get(v.getStopIds().size() - 1));
            }
        }
        return ids;
    }

    /**
     * Replaces the variants that differ only in a bay of the terminus by one variant.
     *
     * @param variants the variants, the one to prefer first (most trips)
     * @param stops the stops by id, at least those of {@link #terminusIds}
     * @return the variants in the same order; one that stands for several has them in
     *     {@link GtfsVariant#getBayVariants()} and counts the trips of all of them
     */
    static List<GtfsVariant> fold(List<GtfsVariant> variants, Map<String, GtfsStop> stops) {
        List<List<GtfsVariant>> groups = new ArrayList<>();
        Map<String, List<List<GtfsVariant>>> groupsByRoute = new HashMap<>();
        for (GtfsVariant v : variants) {
            List<List<GtfsVariant>> ofRoute = groupsByRoute.computeIfAbsent(v.getRouteId(), k -> new ArrayList<>());
            List<GtfsVariant> group = ofRoute.stream()
                .filter(g -> differOnlyInBay(g.get(0).getStopIds(), v.getStopIds(), stops)).findFirst().orElse(null);
            if (group == null) {
                group = new ArrayList<>();
                groups.add(group);
                ofRoute.add(group);
            }
            group.add(v);
        }
        List<GtfsVariant> out = new ArrayList<>(groups.size());
        for (List<GtfsVariant> group : groups) {
            out.add(group.size() == 1 ? group.get(0) : group.get(0).withBayVariants(group));
        }
        return out;
    }

    static boolean differOnlyInBay(List<String> a, List<String> b, Map<String, GtfsStop> stops) {
        int last = a.size() - 1;
        return last >= 1 && b.size() == a.size()
            && a.subList(1, last).equals(b.subList(1, last))
            && sameStation(a.get(0), b.get(0), stops)
            && sameStation(a.get(last), b.get(last), stops);
    }

    private static boolean sameStation(String idA, String idB, Map<String, GtfsStop> stops) {
        if (idA.equals(idB)) {
            return true;
        }
        GtfsStop a = stops.get(idA);
        GtfsStop b = stops.get(idB);
        if (a == null || b == null) {
            return false;
        }
        if (!a.getParentStation().isEmpty() && !b.getParentStation().isEmpty()) {
            return a.getParentStation().equals(b.getParentStation());
        }
        String name = nameWithoutBay(a);
        return !name.isEmpty() && name.equalsIgnoreCase(nameWithoutBay(b)) && areClose(a, b);
    }

    /** Returns whether two stops are close enough to be bays of one station. */
    static boolean areClose(GtfsStop a, GtfsStop b) {
        return a.hasValidCoords() && b.hasValidCoords()
            && GtfsStopChangeAnalyzer.haversineMeters(a.getLat(), a.getLon(), b.getLat(), b.getLon())
                <= MAX_BAY_DISTANCE_METRES;
    }

    static String nameWithoutBay(GtfsStop stop) {
        PlatformInName.Split split = PlatformInName.DEFAULT.split(stop.getStopName());
        return split == null ? stop.getStopName() : split.name();
    }
}
