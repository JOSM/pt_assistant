// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;

/**
 * Finds out under which tag the stops in the OSM data carry the stop_id or stop_code of a GTFS feed.
 *
 * <p>Stops are matched by the tags an operator profile names. When the mappers of a region used another tag
 * (plain {@code ref}, {@code ref:<operator>}, {@code gtfs:stop_id} ...), the stops only match by distance, which
 * goes wrong where stops are close together. Looking at the data shows which tag it is.
 */
public final class GtfsStopKeyDetector {

    /** A tag has to hold a stop of the feed on at least this many platforms to be proposed. */
    static final int MIN_MATCHES = 5;
    /** ... and on at least this share of the platforms that have the tag, or of the feed's stops if those are fewer. */
    static final double MIN_SHARE = 0.5;

    /**
     * What was found under one tag.
     *
     * @param key the tag
     * @param byStopId platforms whose value is the stop_id of a stop of the feed
     * @param byCode platforms whose value is a stop_code (and not a stop_id)
     * @param platforms platforms that have the tag at all
     */
    public record Finding(String key, int byStopId, int byCode, int platforms) {
        /** Returns platforms on which the tag holds a stop of the feed. */
        public int matches() {
            return byStopId + byCode;
        }
    }

    private GtfsStopKeyDetector() {
    }

    /** Returns whether the tag may hold an identifier of a stop: {@code ref}, {@code ref:*}, {@code gtfs:*} and the like. */
    static boolean isIdKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return k.equals("ref") || k.startsWith("ref:") || k.endsWith(":ref") || k.endsWith("_ref")
            || k.contains("gtfs") || k.contains("stop_id") || k.contains("stop_code") || k.equals("code");
    }

    /**
     * Counts, for each identifier tag on the platforms in the data, how often it holds one of the stops.
     *
     * @param data the OSM data
     * @param stops stops of the feed
     * @return for each identifier tag on the platforms in the data, how often it holds one of the stops; the tag
     * with the most matches first
     */
    public static List<Finding> scan(DataSet data, Collection<GtfsStop> stops) {
        Set<String> ids = new HashSet<>();
        Set<String> codes = new HashSet<>();
        for (GtfsStop stop : stops) {
            if (stop.getStopId() != null && !stop.getStopId().isBlank()) {
                ids.add(stop.getStopId().trim());
            }
            if (stop.getStopCode() != null && !stop.getStopCode().isBlank()) {
                codes.add(stop.getStopCode().trim());
            }
        }
        Map<String, int[]> counts = new LinkedHashMap<>();
        if (data == null || ids.isEmpty()) {
            return List.of();
        }
        for (OsmPrimitive primitive : data.allNonDeletedPrimitives()) {
            if (!GtfsOsmIntegrator.isOsmPlatform(primitive)) {
                continue;
            }
            for (String key : primitive.keySet()) {
                if (!isIdKey(key)) {
                    continue;
                }
                int[] count = counts.computeIfAbsent(key, k -> new int[3]);
                count[2]++;
                boolean id = false;
                boolean code = false;
                for (String value : primitive.get(key).split(";")) {
                    id |= ids.contains(value.trim());
                    code |= codes.contains(value.trim());
                }
                if (id) {
                    count[0]++;
                } else if (code) {
                    count[1]++;
                }
            }
        }
        List<Finding> out = new ArrayList<>();
        counts.forEach((key, count) -> out.add(new Finding(key, count[0], count[1], count[2])));
        out.sort(Comparator.comparingInt(Finding::matches).reversed().thenComparing(Finding::key));
        return out;
    }

    /**
     * Proposes an identifier tag that holds the feed's stops, if the profile does not look at it yet.
     *
     * @param data the OSM data
     * @param stops stops of the feed
     * @param profile the profile in use
     * @return the tag that holds the feed's stops on the platforms in the data and that the profile does not look
     * at, if it matches more stops than any tag the profile does look at; else null
     */
    public static Finding propose(DataSet data, Collection<GtfsStop> stops, GtfsOperatorProfile profile) {
        List<Finding> found = scan(data, stops);
        int known = found.stream().filter(f -> profile.getStopRefKeys().contains(f.key()))
            .mapToInt(Finding::matches).max().orElse(0);
        for (Finding finding : found) {
            if (profile.getStopRefKeys().contains(finding.key())) {
                continue;
            }
            int against = Math.max(1, Math.min(finding.platforms(), stops.size()));
            boolean clear = finding.matches() >= MIN_MATCHES && finding.matches() >= MIN_SHARE * against;
            return clear && finding.matches() > known ? finding : null;
        }
        return null;
    }
}
