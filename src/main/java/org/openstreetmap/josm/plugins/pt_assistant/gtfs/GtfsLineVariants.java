// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineInfo;

/** Finds the GTFS variants of an OSM line in the feeds loaded in the GTFS browser. */
public final class GtfsLineVariants {

    /**
     * The variants of one GTFS line.
     *
     * @param feedId the id of the feed the line comes from
     * @param line the GTFS line
     * @param variants the line's variants
     * @param stops the stops of the variants, by GTFS stop id
     * @param operatorRefKey the profile's key for operator stop references, for {@link GtfsTripLinker}
     */
    public record Found(String feedId, GtfsLine line, List<GtfsVariant> variants, Map<String, GtfsStop> stops,
            String operatorRefKey) {

        /** Returns a linker for these variants. */
        public GtfsTripLinker linker() {
            return new GtfsTripLinker(variants, stops, operatorRefKey);
        }
    }

    private GtfsLineVariants() {
    }

    /**
     * Looks up the GTFS lines matching an OSM line. Call on the event dispatch thread; run the returned task on a
     * worker thread, since it reads the feed's database.
     *
     * @return a task giving the matches, empty if no feed is loaded or none matches
     */
    public static Callable<List<Found>> prepare(LineInfo line) {
        List<GtfsRelationMatcher.Feed> feeds = GtfsReferenceLookup.loadedFeeds();
        return () -> {
            List<Found> found = new ArrayList<>();
            for (GtfsRelationMatcher.Feed feed : feeds) {
                for (GtfsLine gtfsLine : matching(feed, line)) {
                    List<GtfsVariant> variants = feed.data().loadStopPatterns(gtfsLine.getRouteIds(), false, 1);
                    Set<String> stopIds = new LinkedHashSet<>();
                    variants.forEach(v -> stopIds.addAll(v.getStopIds()));
                    Map<String, GtfsStop> stops = feed.data().loadStops(stopIds);
                    found.add(new Found(feed.id(), gtfsLine, variants, stops, feed.profile().getOperatorRefKey()));
                }
            }
            return found;
        };
    }

    /** The feed's lines for an OSM line: by operator line id, by gtfs:route_id, else by a unique public number. */
    static List<GtfsLine> matching(GtfsRelationMatcher.Feed feed, LineInfo line) {
        List<GtfsLine> out = new ArrayList<>();
        String refKey = feed.profile().getOperatorRefKey();
        for (GtfsLine l : feed.lines()) {
            boolean byOperatorRef = !refKey.isEmpty() && refKey.equals(line.operatorRefKey())
                && line.operatorRef() != null && line.operatorRef().equals(l.getLineId());
            boolean byRouteId = line.gtfsRouteId() != null && l.getRouteIds().contains(line.gtfsRouteId());
            if (byOperatorRef || byRouteId) {
                out.add(l);
            }
        }
        if (!out.isEmpty() || line.ref() == null) {
            return out;
        }
        String ref = line.ref().trim().toLowerCase(Locale.ROOT);
        List<GtfsLine> sameRef = feed.lines().stream()
            .filter(l -> l.getShortName() != null && l.getShortName().trim().toLowerCase(Locale.ROOT).equals(ref))
            .toList();
        if (sameRef.size() == 1) {
            return sameRef;
        }
        return sameRef.stream()
            .filter(l -> line.network() != null && l.getNetwork() != null
                && l.getNetwork().equalsIgnoreCase(line.network()))
            .toList();
    }
}
