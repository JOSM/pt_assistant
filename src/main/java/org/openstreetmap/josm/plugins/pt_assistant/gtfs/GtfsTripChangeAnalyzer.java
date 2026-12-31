// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.SavedRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedRouteRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedRouteStopMember;

/**
 * Matches cached OSM PTv2 {@code route} relations against GTFS variants inside a bounding box using a tiered
 * pipeline:
 * <ol>
 *   <li>Line scoping ({@code gtfs:route_id}, operator line ref, or {@code ref} + operator/network).</li>
 *   <li>Exact ordered stop-sequence matching (reusing dedicated shorter OSM relations across all variants with that
 *       exact sequence).</li>
 *   <li>1-to-1 optimal primary variant matching via ordered Longest Common Subsequence (LCS), start/end anchors,
 *       hop overlap, and {@code gtfs:shape_id} tie-breaking.</li>
 *   <li>Contiguous subsequence rollup for shorter sub-variants under the longest covering OSM route relation.</li>
 * </ol>
 */
public final class GtfsTripChangeAnalyzer {

    /** Minimum LCS / max-length ratio required to pair an OSM route with a GTFS variant. */
    static final double MIN_LCS_RATIO = 0.45;
    /** Minimum LCS ratio for flagging a second unmatched OSM route as competing/ambiguous. */
    static final double AMBIGUOUS_LCS_RATIO = 0.65;

    /** Classification of a trip/route change row. */
    public enum ChangeKind {
        STOPS_CHANGED,
        SUBVARIANTS_CHANGED,
        TAGS_CHANGED,
        DISAPPEARED_ROUTE,
        UNMAPPED_VARIANT,
        AMBIGUOUS
    }

    /**
     * Normalized stop keys for one GTFS stop in a variant.
     *
     * @param stopId the GTFS stop id
     * @param stopRef the stop's reference as the feed profile gives it, or an empty string
     * @param normalizedName the stop's name, normalized for comparison, or an empty string
     */
    public record GtfsStopKey(String stopId, String stopRef, String normalizedName) {
    }

    /**
     * Input describing one GTFS variant with its resolved stop keys and schedule summary.
     *
     * @param route the GTFS route the variant belongs to
     * @param variant the GTFS variant
     * @param stops the keys of the variant's stops, in order
     * @param temporary whether the variant only runs for a short time
     * @param openingHours when the variant runs, as for the opening_hours tag; may be empty
     * @param bayGroup the same for the variants that differ only in the bay of a terminus, which are one route; an
     *     empty string for a variant that has no such others
     * @param via the names of the stops that tell the variant from others with the same termini
     */
    public record GtfsVariantInput(
        GtfsRoute route,
        GtfsVariant variant,
        List<GtfsStopKey> stops,
        boolean temporary,
        String openingHours,
        String bayGroup,
        List<String> via
    ) {
        public GtfsVariantInput(GtfsRoute route, GtfsVariant variant, List<GtfsStopKey> stops, boolean temporary,
            String openingHours, String bayGroup) {
            this(route, variant, stops, temporary, openingHours, bayGroup, List.of());
        }

        public GtfsVariantInput(GtfsRoute route, GtfsVariant variant, List<GtfsStopKey> stops, boolean temporary,
            String openingHours) {
            this(route, variant, stops, temporary, openingHours, "");
        }

        /** Returns whether the two are one route: they differ at most in the bay of a terminus. */
        boolean sameRouteAs(GtfsVariantInput other) {
            return this == other || (!bayGroup.isEmpty() && bayGroup.equals(other.bayGroup));
        }

        public String fromName() {
            return stops.isEmpty() ? "" : stops.get(0).normalizedName();
        }

        public String toName() {
            return stops.isEmpty() ? "" : stops.get(stops.size() - 1).normalizedName();
        }

        public String variantKey() {
            String shape = variant.getShapeId();
            if (shape != null && !shape.isEmpty()) {
                return shape;
            }
            return variant.getTripIds().isEmpty() ? "" : variant.getTripIds().get(0);
        }
    }

    /**
     * One row in the trip/route changes table.
     *
     * @param kind what kind of change the row shows
     * @param osmRoute the OSM route relation of the row, or null for a GTFS variant without one
     * @param gtfsVariant the GTFS variant matched with the route, or null if there is none
     * @param coveredSubVariants the shorter GTFS variants that run over a part of the route's stops
     * @param stopsChanged whether the GTFS variant has other stops than the route, or the same in another order
     * @param tagsChanged whether tags of the route would be set or removed
     * @param subVariantsChanged whether the route's tags for its shorter variants would change
     * @param temporary whether the GTFS variant only runs for a short time
     * @param lineRef the line's reference, as shown in the table
     * @param fromTo the first and the last stop, as shown in the table
     * @param osmStopCount the number of stops of the OSM route
     * @param gtfsStopCount the number of stops of the GTFS variant
     * @param addedStops the number of GTFS stops the OSM route lacks
     * @param removedStops the number of OSM stops the GTFS variant lacks
     * @param reorderedStops the number of stops both have, but in another order
     * @param matchRatio how well the stops of the two match, from 0 to 1
     * @param tagsToSet the tags to set on the route, with their new values
     * @param tagsToRemove the keys of the tags to remove from the route
     * @param note a short explanation of the row for the mapper
     */
    public record TripChangeRow(
        ChangeKind kind,
        CachedRouteRow osmRoute,
        GtfsVariantInput gtfsVariant,
        List<GtfsVariantInput> coveredSubVariants,
        boolean stopsChanged,
        boolean tagsChanged,
        boolean subVariantsChanged,
        boolean temporary,
        String lineRef,
        String fromTo,
        int osmStopCount,
        int gtfsStopCount,
        int addedStops,
        int removedStops,
        int reorderedStops,
        double matchRatio,
        Map<String, String> tagsToSet,
        Set<String> tagsToRemove,
        String note
    ) {
        public boolean hasTagEdits() {
            return osmRoute != null && (!tagsToSet.isEmpty() || !tagsToRemove.isEmpty());
        }
    }

    /**
     * Complete analysis result for a bounding box.
     *
     * @param rows the rows of the changes table
     * @param osmRoutesScanned the number of OSM route relations compared
     * @param gtfsVariantsScanned the number of GTFS variants compared
     * @param temporaryVariantsHidden the number of temporary GTFS variants, whose rows are hidden by default
     */
    public record AnalysisResult(
        List<TripChangeRow> rows,
        int osmRoutesScanned,
        int gtfsVariantsScanned,
        int temporaryVariantsHidden
    ) {
    }

    private record OsmStopKeys(Set<String> ids, Set<String> refs, String normalizedName) {
    }

    private record CandidateScore(CachedRouteRow osm, GtfsVariantInput gtfs, int lcs, double ratio, double score) {
    }

    private GtfsTripChangeAnalyzer() {
    }

    /**
     * Loads cached OSM routes and GTFS variants touching {@code bbox}, then analyzes all trip/route changes. The
     * GTFS variants and their schedules come from the cache ({@link GtfsTripVariantCache}); routes not in it yet
     * are read from the feed and stored. Needs the feed's stops in the cache ({@link OsmCacheDb#syncGtfsStops}).
     */
    public static AnalysisResult analyzeFromCache(
        String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile, BBox bbox
    ) throws SQLException {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        // routes edited and saved to a file but not uploaded stand in for their server copies
        List<CachedRouteRow> osmRoutes = SavedRoutes.overlay(OsmCacheDb.loadCachedRoutesInBbox(bbox),
            OsmCacheDb.loadSavedRoutes(), bbox);
        Set<String> bboxRouteIds = GtfsTripVariantCache.routeIdsInBbox(feedId, feed, bbox);
        if (bboxRouteIds.isEmpty()) {
            return analyze(osmRoutes, List.of(), active);
        }

        Map<String, GtfsRoute> routesById = new HashMap<>();
        Set<String> feedRouteIds = new HashSet<>();
        for (GtfsRoute r : feed.loadRoutes()) {
            feedRouteIds.add(r.getRouteId());
            if (bboxRouteIds.contains(r.getRouteId())) {
                routesById.put(r.getRouteId(), r);
            }
        }
        List<GtfsTripVariantCache.CachedVariant> variants =
            GtfsTripVariantCache.variants(feedId, feed, routesById.keySet());
        Set<String> stopIds = new LinkedHashSet<>();
        for (GtfsTripVariantCache.CachedVariant cv : variants) {
            stopIds.addAll(cv.variant().getStopIds());
        }
        Map<String, GtfsStop> stopsById = feed.loadStops(stopIds);
        IdentityHashMap<GtfsVariant, String> bayGroups = new IdentityHashMap<>();
        for (GtfsVariant folded : GtfsTerminusBays.fold(
            variants.stream().map(GtfsTripVariantCache.CachedVariant::variant).toList(), stopsById)) {
            String group = folded.getRouteId() + '\u001f' + String.join("\u001f", folded.getStopIds());
            folded.getBayVariants().forEach(v -> bayGroups.put(v, group));
        }
        int tempMaxDays = active.getScheduleOptions().temporaryMaxDays();
        IdentityHashMap<GtfsVariant, List<String>> viaByVariant = new IdentityHashMap<>();
        if (active.getRouteNames().via()) {
            Map<String, GtfsVia.Use> use = feed.loadStationUse();
            Map<String, String> lines = new HashMap<>();
            GtfsModels.GtfsLine.groupRoutes(List.copyOf(routesById.values()), active)
                .forEach(line -> line.getRouteIds().forEach(id -> lines.put(id, line.getRouteIds().get(0))));
            List<List<String>> via = GtfsVia.find(variants.stream().map(cv -> GtfsVia.trail(
                lines.getOrDefault(cv.variant().getRouteId(), cv.variant().getRouteId()), cv.variant(), stopsById, active, use,
                cv.isShortLived(tempMaxDays))).toList());
            for (int i = 0; i < via.size(); i++) {
                viaByVariant.put(variants.get(i).variant(), via.get(i));
            }
        }

        List<GtfsVariantInput> inputs = new ArrayList<>(variants.size());
        Set<GtfsVariantInput> outsideBox = Collections.newSetFromMap(new IdentityHashMap<>());
        for (GtfsTripVariantCache.CachedVariant cv : variants) {
            GtfsVariant v = cv.variant();
            GtfsRoute route = routesById.get(v.getRouteId());
            if (route == null) {
                continue;
            }
            List<GtfsStopKey> stopKeys = new ArrayList<>(v.getStopIds().size());
            for (String sid : v.getStopIds()) {
                GtfsStop st = stopsById.get(sid);
                String ref = st != null ? active.stopRef(st) : "";
                String name = st != null ? active.normalizeStopName(st) : "";
                stopKeys.add(new GtfsStopKey(sid, ref, name));
            }
            boolean temp = cv.isShortLived(tempMaxDays);
            String hours = safe(cv.openingHours());
            GtfsVariantInput input = new GtfsVariantInput(route, v, List.copyOf(stopKeys), temp, hours,
                bayGroups.getOrDefault(v, ""), viaByVariant.getOrDefault(v, List.of()));
            inputs.add(input);
            // a variant of a line that passes through the box may itself stay outside it. It still takes part in
            // the matching (it can be a sub-variant of a route in the box), but if unmatched it is not reported:
            // its own OSM relation is not among the cached routes of the box
            if (!anyStopInside(v.getStopIds(), stopsById, bbox)) {
                outsideBox.add(input);
            }
        }

        return analyze(osmRoutes, inputs, active, feedRouteIds, outsideBox);
    }

    /** Returns whether one of the stops lies inside {@code bbox}. */
    static boolean anyStopInside(List<String> stopIds, Map<String, GtfsStop> stopsById, BBox bbox) {
        for (String sid : stopIds) {
            GtfsStop st = stopsById.get(sid);
            if (st != null && st.getLat() >= bbox.minLat() && st.getLat() <= bbox.maxLat()
                && st.getLon() >= bbox.minLon() && st.getLon() <= bbox.maxLon()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pure in-memory analyzer (directly unit-testable without a database), for which the feed's routes are those of
     * {@code gtfsVariants}.
     */
    public static AnalysisResult analyze(
        List<CachedRouteRow> osmRoutes,
        List<GtfsVariantInput> gtfsVariants,
        GtfsOperatorProfile profile
    ) {
        Set<String> feedRouteIds = new HashSet<>();
        for (GtfsVariantInput v : gtfsVariants) {
            feedRouteIds.add(safe(v.route().getRouteId()));
        }
        return analyze(osmRoutes, gtfsVariants, profile, feedRouteIds, Set.of());
    }

    /**
     * Pure in-memory analyzer (directly unit-testable without a database).
     *
     * @param osmRoutes the cached OSM route relations
     * @param gtfsVariants the GTFS variants to compare them with
     * @param profile the operator profile, or null for the generic one
     * @param feedRouteIds all route_ids of the feed: an OSM route with one of them belongs to the feed
     * @param outsideBox the variants that only take part in the matching: they are not reported as unmapped
     * @return the trip and route changes
     */
    public static AnalysisResult analyze(
        List<CachedRouteRow> osmRoutes,
        List<GtfsVariantInput> gtfsVariants,
        GtfsOperatorProfile profile,
        Set<String> feedRouteIds,
        Set<GtfsVariantInput> outsideBox
    ) {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        List<String> opRefKeys = active.getOperatorRefKeys();
        List<String> opTags = active.getOperatorTags();

        // Precompute stop keys per OSM route
        Map<Long, List<OsmStopKeys>> osmStopKeysById = new HashMap<>(osmRoutes.size());
        for (CachedRouteRow r : osmRoutes) {
            osmStopKeysById.put(r.osmId(), extractOsmStopKeys(r, active));
        }

        // Split active vs. temporary GTFS variants
        List<GtfsVariantInput> activeVariants = new ArrayList<>();
        List<GtfsVariantInput> tempVariants = new ArrayList<>();
        for (GtfsVariantInput v : gtfsVariants) {
            if (v.temporary()) {
                tempVariants.add(v);
            } else {
                activeVariants.add(v);
            }
        }

        Map<Long, GtfsVariantInput> primaryByOsm = new LinkedHashMap<>();
        Map<Long, List<GtfsVariantInput>> coveredByOsm = new HashMap<>();
        Map<Long, Double> matchRatioByOsm = new HashMap<>();
        Set<GtfsVariantInput> claimedVariants = Collections.newSetFromMap(new IdentityHashMap<>());
        IdentityHashMap<GtfsVariantInput, CachedRouteRow> ownerByVariant = new IdentityHashMap<>();

        // Pass 1: Exact ordered stop-sequence match (including dedicated shorter OSM relations)
        // Sort active variants longest & most frequent first so the primary variant is chosen deterministically
        List<GtfsVariantInput> sortedActive = new ArrayList<>(activeVariants);
        // each criterion reversed on its own: a reversed() at the end would reverse the whole chain
        sortedActive.sort(Comparator
            .comparing((GtfsVariantInput v) -> v.stops().size(), Comparator.reverseOrder())
            .thenComparing(v -> v.variant().getTripCount(), Comparator.reverseOrder()));

        for (CachedRouteRow r : osmRoutes) {
            List<OsmStopKeys> oStops = osmStopKeysById.get(r.osmId());
            if (oStops.isEmpty()) {
                continue;
            }
            for (GtfsVariantInput v : sortedActive) {
                if (!sameLine(r, v, active)) {
                    continue;
                }
                if (oStops.size() == v.stops().size() && exactMatch(oStops, v.stops())) {
                    if (!primaryByOsm.containsKey(r.osmId())) {
                        primaryByOsm.put(r.osmId(), v);
                        matchRatioByOsm.put(r.osmId(), 1.0);
                    } else if (!v.sameRouteAs(primaryByOsm.get(r.osmId()))) {
                        // Dedicated OSM relation reused for another variant with the exact same stop sequence
                        coveredByOsm.computeIfAbsent(r.osmId(), k -> new ArrayList<>()).add(v);
                    }
                    claimedVariants.add(v);
                    ownerByVariant.putIfAbsent(v, r);
                }
            }
        }

        claimOtherBays(sortedActive, claimedVariants, ownerByVariant);

        // Pass 2: Optimal 1-to-1 primary variant matching via ordered LCS
        List<CandidateScore> candidates = new ArrayList<>();
        for (CachedRouteRow r : osmRoutes) {
            if (primaryByOsm.containsKey(r.osmId())) {
                continue;
            }
            List<OsmStopKeys> oStops = osmStopKeysById.get(r.osmId());
            if (oStops.isEmpty()) {
                continue;
            }
            for (GtfsVariantInput v : sortedActive) {
                if (claimedVariants.contains(v) || !sameLine(r, v, active)) {
                    continue;
                }
                int lcs = lcsLength(oStops, v.stops());
                int maxLen = Math.max(oStops.size(), v.stops().size());
                double ratio = maxLen == 0 ? 0.0 : (double) lcs / maxLen;
                int minLen = Math.min(oStops.size(), v.stops().size());
                if (ratio < MIN_LCS_RATIO || (minLen >= 2 && lcs < 2)) {
                    continue;
                }
                double score = scorePair(r, oStops, v, ratio, profile.getFeedTags());
                candidates.add(new CandidateScore(r, v, lcs, ratio, score));
            }
        }
        candidates.sort(Comparator.comparingDouble(CandidateScore::score).reversed());
        for (CandidateScore c : candidates) {
            if (primaryByOsm.containsKey(c.osm().osmId()) || claimedVariants.contains(c.gtfs())) {
                continue;
            }
            primaryByOsm.put(c.osm().osmId(), c.gtfs());
            matchRatioByOsm.put(c.osm().osmId(), c.ratio());
            claimedVariants.add(c.gtfs());
            ownerByVariant.put(c.gtfs(), c.osm());
            claimOtherBays(sortedActive, claimedVariants, ownerByVariant);
        }

        // Pass 3: Shorter sub-variant rollup (contiguous subsequence of a matched OSM route)
        // Prefer an exact-length dedicated relation (already handled in Pass 1) or the longest covering OSM route
        List<CachedRouteRow> matchedOsm = osmRoutes.stream()
            .filter(r -> primaryByOsm.containsKey(r.osmId()))
            .sorted(Comparator
                .comparing((CachedRouteRow r) -> osmStopKeysById.get(r.osmId()).size(), Comparator.reverseOrder())
                .thenComparing(r -> primaryByOsm.get(r.osmId()).variant().getTripCount(), Comparator.reverseOrder()))
            .toList();

        for (GtfsVariantInput v : sortedActive) {
            if (claimedVariants.contains(v) || v.stops().isEmpty()) {
                continue;
            }
            for (CachedRouteRow r : matchedOsm) {
                if (!sameLine(r, v, active)) {
                    continue;
                }
                List<OsmStopKeys> oStops = osmStopKeysById.get(r.osmId());
                if (v.stops().size() <= oStops.size() && isContiguousSubsequence(oStops, v.stops())) {
                    coveredByOsm.computeIfAbsent(r.osmId(), k -> new ArrayList<>()).add(v);
                    claimedVariants.add(v);
                    ownerByVariant.put(v, r);
                    break;
                }
            }
        }

        claimOtherBays(sortedActive, claimedVariants, ownerByVariant);

        // Pass 4: Build TripChangeRow list
        List<TripChangeRow> rows = new ArrayList<>();

        // 4a. Matched OSM routes
        for (CachedRouteRow r : osmRoutes) {
            GtfsVariantInput primary = primaryByOsm.get(r.osmId());
            if (primary == null) {
                continue;
            }
            List<OsmStopKeys> oStops = osmStopKeysById.get(r.osmId());
            List<GtfsVariantInput> subs = onePerRoute(coveredByOsm.getOrDefault(r.osmId(), List.of()));
            double ratio = matchRatioByOsm.getOrDefault(r.osmId(), 1.0);
            TripChangeRow row = buildMatchedRow(r, oStops, primary, subs, ratio, active.forRoute(primary.route()));
            if (row != null) {
                rows.add(row);
            }
        }

        // 4b. Unmatched OSM routes -> AMBIGUOUS (if strongly matching a claimed variant) or DISAPPEARED_ROUTE
        for (CachedRouteRow r : osmRoutes) {
            if (primaryByOsm.containsKey(r.osmId())) {
                continue;
            }
            List<OsmStopKeys> oStops = osmStopKeysById.get(r.osmId());
            GtfsVariantInput competing = null;
            double bestCompRatio = 0.0;
            for (GtfsVariantInput v : sortedActive) {
                if (!sameLine(r, v, active) || oStops.isEmpty() || v.stops().isEmpty()) {
                    continue;
                }
                int lcs = lcsLength(oStops, v.stops());
                double ratio = (double) lcs / Math.max(oStops.size(), v.stops().size());
                if (ratio >= AMBIGUOUS_LCS_RATIO && ratio > bestCompRatio) {
                    bestCompRatio = ratio;
                    competing = v;
                }
            }
            if (competing != null) {
                CachedRouteRow owner = ownerByVariant.get(competing);
                String ownerDesc = owner != null ? GtfsTripChangesDialog.osmLabel(owner) : "";
                rows.add(new TripChangeRow(
                    ChangeKind.AMBIGUOUS, r, competing, List.of(),
                    false, false, false, false,
                    effectiveLineRef(r), formatFromTo(r.fromTag(), r.toTag()),
                    oStops.size(), competing.stops().size(), 0, 0, 0, bestCompRatio,
                    Map.of(), Set.of(),
                    tr("Competes with {0} for variant {1}", ownerDesc, competing.variantKey())
                ));
            } else if (belongsToFeedOperator(r, opRefKeys, opTags, gtfsVariants, feedRouteIds, profile.getFeedTags())) {
                rows.add(new TripChangeRow(
                    ChangeKind.DISAPPEARED_ROUTE, r, null, List.of(),
                    false, false, false, false,
                    effectiveLineRef(r), formatFromTo(r.fromTag(), r.toTag()),
                    oStops.size(), 0, 0, oStops.size(), 0, 0.0,
                    Map.of(), Set.of(),
                    tr("No matching active GTFS variant in feed")
                ));
            }
        }

        // 4c. Unmatched active GTFS variants -> UNMAPPED_VARIANT
        for (GtfsVariantInput v : onePerRoute(sortedActive.stream()
            .filter(v -> !claimedVariants.contains(v) && !outsideBox.contains(v)).toList())) {
            int trips = tripsOfAllBays(v, sortedActive);
            rows.add(new TripChangeRow(
                ChangeKind.UNMAPPED_VARIANT, null, v, List.of(),
                false, false, false, false,
                safe(v.route().getShortName()), formatFromTo(v.fromName(), v.toName()),
                0, v.stops().size(), v.stops().size(), 0, 0, 0.0,
                Map.of(), Set.of(),
                trn("{0} trip; not matched or covered by any OSM route",
                    "{0} trips; not matched or covered by any OSM route", trips, trips)
            ));
        }

        // 4d. Temporary GTFS variants (flagged temporary=true so UI hides them by default)
        List<GtfsVariantInput> tempInBox = tempVariants.stream().filter(v -> !outsideBox.contains(v)).toList();
        for (GtfsVariantInput v : onePerRoute(tempInBox)) {
            int trips = tripsOfAllBays(v, tempVariants);
            rows.add(new TripChangeRow(
                ChangeKind.UNMAPPED_VARIANT, null, v, List.of(),
                false, false, false, true,
                safe(v.route().getShortName()), formatFromTo(v.fromName(), v.toName()),
                0, v.stops().size(), v.stops().size(), 0, 0, 0.0,
                Map.of(), Set.of(),
                trn("Temporary variant ({0} trip)", "Temporary variant ({0} trips)", trips, trips)
            ));
        }

        rows.sort(Comparator
            .comparing((TripChangeRow r) -> r.temporary())
            .thenComparingInt(r -> sortOrder(r.kind()))
            .thenComparing(TripChangeRow::lineRef, String.CASE_INSENSITIVE_ORDER));

        return new AnalysisResult(rows, osmRoutes.size(), gtfsVariants.size() - outsideBox.size(), tempInBox.size());
    }

    /** The variants that differ from a claimed one only in the bay of a terminus are mapped by the same route. */
    private static void claimOtherBays(List<GtfsVariantInput> variants, Set<GtfsVariantInput> claimed,
        Map<GtfsVariantInput, CachedRouteRow> ownerByVariant) {
        Map<String, CachedRouteRow> ownerByGroup = new HashMap<>();
        for (GtfsVariantInput v : variants) {
            if (!v.bayGroup().isEmpty() && claimed.contains(v)) {
                ownerByGroup.putIfAbsent(v.bayGroup(), ownerByVariant.get(v));
            }
        }
        for (GtfsVariantInput v : variants) {
            if (ownerByGroup.containsKey(v.bayGroup()) && claimed.add(v)) {
                ownerByVariant.put(v, ownerByGroup.get(v.bayGroup()));
            }
        }
    }

    /** Returns the variants, of those that differ only in the bay of a terminus the first one. */
    private static List<GtfsVariantInput> onePerRoute(List<GtfsVariantInput> variants) {
        Set<String> groups = new HashSet<>();
        return variants.stream().filter(v -> v.bayGroup().isEmpty() || groups.add(v.bayGroup())).toList();
    }

    private static int tripsOfAllBays(GtfsVariantInput variant, List<GtfsVariantInput> variants) {
        return variants.stream().filter(variant::sameRouteAs).mapToInt(v -> v.variant().getTripCount()).sum();
    }

    private static int sortOrder(ChangeKind k) {
        return switch (k) {
            case STOPS_CHANGED -> 0;
            case DISAPPEARED_ROUTE -> 1;
            case UNMAPPED_VARIANT -> 2;
            case AMBIGUOUS -> 3;
            case SUBVARIANTS_CHANGED -> 4;
            case TAGS_CHANGED -> 5;
        };
    }

    private static TripChangeRow buildMatchedRow(
        CachedRouteRow r,
        List<OsmStopKeys> oStops,
        GtfsVariantInput primary,
        List<GtfsVariantInput> subs,
        double ratio,
        GtfsOperatorProfile profile
    ) {
        int lcs = lcsLength(oStops, primary.stops());
        // Count stops that match in any order to separate reordered from truly added/removed
        int matchedInSet = countUnorderedMatches(oStops, primary.stops());
        int reordered = Math.max(0, matchedInSet - lcs);
        int added = Math.max(0, primary.stops().size() - matchedInSet);
        int removed = Math.max(0, oStops.size() - matchedInSet);
        boolean stopsChanged = added > 0 || removed > 0 || reordered > 0;

        Map<String, String> toSet = new LinkedHashMap<>();
        Set<String> toRemove = new LinkedHashSet<>();

        String mode = primary.route().getOsmRouteType();
        String ref = safe(primary.route().getShortName());
        String fromName = profile.getPlatformInName().nameOnly(GtfsModels.singleSpaced(primary.fromName()));
        String toName = profile.getPlatformInName().nameOnly(GtfsModels.singleSpaced(primary.toName()));

        ref = profile.linePrefixesOf(primary.route().getAgencyId()).refOfRoute(safe(r.tags().get("ref")), ref);
        if (!ref.isEmpty() && !ref.equals(safe(r.tags().get("ref")))) {
            toSet.put("ref", ref);
        }
        if (!fromName.isEmpty() && !fromName.equals(safe(r.tags().get("from")))) {
            toSet.put("from", fromName);
        }
        if (!toName.isEmpty() && !toName.equals(safe(r.tags().get("to")))) {
            toSet.put("to", toName);
        }
        RouteNames names = profile.getRouteNames();
        if (names.via() && !primary.via().isEmpty() && safe(r.tags().get("via")).isEmpty()) {
            toSet.put("via", String.join(";", primary.via()));
        }
        String name = safe(r.tags().get("name"));
        Map<String, String> tags = new HashMap<>(r.tags());
        tags.putAll(toSet);
        tags.put("route", mode);
        if (!profile.getOperatorTag().isEmpty()) {
            tags.put("operator", profile.getOperatorTag());
        }
        if (names.removesName()) {
            if (!name.isEmpty() && RouteNames.isComposed(name, r.tags())) {
                toRemove.add("name");
            }
            String note = names.note(r.tags(), tags);
            if (note != null) {
                toSet.put("note", note);
            }
        } else if (names.nameTag() == RouteNames.NameTag.WRITE && !ref.isEmpty() && !fromName.isEmpty() && !toName.isEmpty()) {
            String expectedName = names.compose(tags);
            if (!expectedName.equals(name)) {
                toSet.put("name", expectedName);
            }
        }
        String gtfsRouteId = safe(primary.route().getRouteId());
        boolean noShape = safe(primary.variant().getShapeId()).isEmpty();
        profile.getFeedTags().routeEdits(r.tags(), primary.variant(), false).forEach((key, value) -> {
            if (!value.isEmpty()) {
                toSet.put(key, value);
            } else if (!noShape || !key.startsWith(GtfsFeedTags.SHAPE_ID)) {
                toRemove.add(key);
            }
        });
        String opRefKey = profile.getOperatorRefKey();
        if (!opRefKey.isEmpty()) {
            String lineId = profile.resolveLineId(gtfsRouteId);
            if (!lineId.isEmpty() && !lineId.equals(safe(r.tags().get(opRefKey)))) {
                toSet.put(opRefKey, lineId);
            }
        }
        if (profile.getScheduleOptions().openingHours() && !primary.openingHours().isEmpty()
            && !primary.openingHours().equals(safe(r.tags().get("opening_hours")))) {
            toSet.put("opening_hours", primary.openingHours());
        }

        // Sub-variant tags (gtfs:shape_id:1..N), compared by what GTFS defines: the variant and when it runs. The
        // OSM ids and names of the end stops in between are left as they are when those agree
        boolean withHours = profile.getScheduleOptions().shorterVariantOpeningHours();
        Map<String, String> existingSubTags = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : r.tags().entrySet()) {
            if (e.getKey().matches("gtfs:shape_id[:_]\\d+")) {
                existingSubTags.put(e.getKey(), safe(e.getValue()));
            }
        }
        Map<String, String> expectedSubTags = new LinkedHashMap<>();
        int idx = 1;
        for (GtfsVariantInput sv : subs) {
            if (!safe(sv.variantKey()).isEmpty()) {
                expectedSubTags.put(GtfsOsmIntegrator.SUB_VARIANT_KEY + idx++,
                    subVariantValue(sv, r, oStops, withHours));
            }
        }
        boolean subVariantsChanged = !existingSubTags.keySet().equals(expectedSubTags.keySet());
        for (Map.Entry<String, String> e : expectedSubTags.entrySet()) {
            String existing = existingSubTags.get(e.getKey());
            if (existing == null || !subVariantIdentity(existing).equals(subVariantIdentity(e.getValue()))) {
                toSet.put(e.getKey(), e.getValue());
                subVariantsChanged = true;
            }
        }
        for (String k : existingSubTags.keySet()) {
            if (!expectedSubTags.containsKey(k)) {
                toRemove.add(k);
            }
        }

        boolean tagsChanged = !toSet.isEmpty() || !toRemove.isEmpty();
        if (!stopsChanged && !subVariantsChanged && toRemove.isEmpty() && TagEdits.onlySpaces(r.tags(), toSet)) {
            return null;
        }

        ChangeKind kind = stopsChanged ? ChangeKind.STOPS_CHANGED
            : (subVariantsChanged ? ChangeKind.SUBVARIANTS_CHANGED : ChangeKind.TAGS_CHANGED);

        List<String> notes = new ArrayList<>();
        if (stopsChanged) {
            notes.add(tr("stops: +{0} / -{1} / ~{2}", added, removed, reordered));
        }
        if (subVariantsChanged) {
            notes.add(tr("sub-variants: {0} -> {1}", existingSubTags.size(), expectedSubTags.size()));
        }
        if (tagsChanged && !toSet.isEmpty()) {
            notes.add(tr("tags: {0}", String.join(", ", toSet.keySet())));
        }
        if (toRemove.contains("name")) {
            notes.add(tr("name tag to remove"));
        }

        return new TripChangeRow(
            kind, r, primary, List.copyOf(subs),
            stopsChanged, tagsChanged, subVariantsChanged, false,
            ref.isEmpty() ? effectiveLineRef(r) : ref,
            formatFromTo(fromName, toName),
            oStops.size(), primary.stops().size(),
            added, removed, reordered, ratio,
            Collections.unmodifiableMap(toSet), Collections.unmodifiableSet(toRemove),
            String.join("; ", notes)
        );
    }

    /**
     * Returns the value of a sub-variant tag in the form {@link GtfsOsmIntegrator} writes: the GTFS reference, the OSM
     * ids of the first and the last stop, their names and when it runs. The stops are the members of {@code route}
     * where the sub-variant's stops lie in it.
     */
    private static String subVariantValue(GtfsVariantInput sv, CachedRouteRow route, List<OsmStopKeys> oStops,
                                          boolean includeHours) {
        String[] ids = {"", ""};
        String[] names = {sv.fromName(), sv.toName()};
        int start = contiguousStart(oStops, sv.stops());
        List<CachedRouteStopMember> members = route.stopMembers();
        if (start >= 0 && start + sv.stops().size() <= members.size()) {
            CachedRouteStopMember[] ends = {members.get(start), members.get(start + sv.stops().size() - 1)};
            for (int end = 0; end < 2; end++) {
                // a new stop of a route saved in a file has an id of that file only: it means nothing in a tag
                ids[end] = ends[end].osmId() > 0 ? ends[end].osmType() + ends[end].osmId() : "";
                String name = firstNonEmpty(ends[end].tags().get("name"), ends[end].name());
                if (!name.isEmpty()) {
                    names[end] = name;
                }
            }
        }
        List<String> fields = new ArrayList<>();
        for (String field : new String[] {safe(sv.variantKey()), ids[0], ids[1], safe(names[0]), safe(names[1])}) {
            // a semicolon inside a field would shift the ones after it
            fields.add(field.replace(';', ',').trim());
        }
        fields.add(includeHours ? safe(sv.openingHours()).replaceAll("\\s*;\\s*", ";") : "");
        String value = String.join(";", fields);
        if (value.codePointCount(0, value.length()) > GtfsOsmIntegrator.MAX_TAG_VALUE_LENGTH) {
            value = value.substring(0, value.offsetByCodePoints(0, GtfsOsmIntegrator.MAX_TAG_VALUE_LENGTH)).trim();
        }
        return value;
    }

    /** Returns the GTFS reference and the hours of a sub-variant tag value: what the feed decides. */
    static String subVariantIdentity(String value) {
        String[] fields = safe(value).split(";", 6);
        return fields[0].trim() + "|" + (fields.length > 5 ? fields[5].trim() : "");
    }

    /** Returns where {@code sub} lies in {@code full} as a contiguous run, or -1. */
    private static int contiguousStart(List<OsmStopKeys> full, List<GtfsStopKey> sub) {
        for (int start = 0; !sub.isEmpty() && start + sub.size() <= full.size(); start++) {
            boolean ok = true;
            for (int j = 0; j < sub.size() && ok; j++) {
                ok = stopMatches(full.get(start + j), sub.get(j));
            }
            if (ok) {
                return start;
            }
        }
        return -1;
    }

    private static boolean sameLine(CachedRouteRow osm, GtfsVariantInput gtfs, GtfsOperatorProfile feedProfile) {
        GtfsOperatorProfile profile = feedProfile.forRoute(gtfs.route());
        // a bus and a tram can share a ref and stops: never pair different modes
        if (!compatibleModes(osm.route(), gtfs.route().getOsmRouteType())) {
            return false;
        }
        String opRefKey = profile.getOperatorRefKey();
        return GtfsLineIdentity.compare(profile.getFeedTags().get(osm.tags(), GtfsFeedTags.ROUTE_ID),
            opRefKey.isEmpty() ? "" : firstNonEmpty(osm.tags().get(opRefKey), osm.masterTags().get(opRefKey)),
            effectiveLineRef(osm), firstNonEmpty(osm.operator(), osm.masterTags().get("operator")),
            gtfs.route().getRouteId(), gtfs.route().getShortName(), profile) == GtfsLineIdentity.Verdict.SAME;
    }

    /** Modes that feeds and mappers use for the same service; see {@link #compatibleModes}. */
    private static final List<Set<String>> MODE_GROUPS = List.of(
        Set.of("bus", "trolleybus", "coach", "share_taxi", "minibus"),
        Set.of("tram", "light_rail"),
        Set.of("train", "light_rail", "subway", "monorail"));

    /**
     * Returns whether an OSM {@code route=} value and the mode of a GTFS route can be the same service: equal, or in
     * one group (a trolleybus mapped as a bus route, light rail as tram or train). An empty side is no evidence.
     */
    public static boolean compatibleModes(String osmMode, String gtfsMode) {
        String o = safe(osmMode).toLowerCase(Locale.ROOT);
        String g = safe(gtfsMode).toLowerCase(Locale.ROOT);
        if (o.isEmpty() || g.isEmpty() || o.equals(g)) {
            return true;
        }
        return MODE_GROUPS.stream().anyMatch(group -> group.contains(o) && group.contains(g));
    }

    private static boolean belongsToFeedOperator(
        CachedRouteRow osm, List<String> opRefKeys, List<String> opTags, List<GtfsVariantInput> gtfsVariants,
        Set<String> feedRouteIds, GtfsFeedTags feedTags
    ) {
        // a gtfs:route_id alone says nothing about the feed it is from: only one of this feed counts
        String routeId = feedTags.get(osm.tags(), GtfsFeedTags.ROUTE_ID);
        if (!routeId.isEmpty() && feedRouteIds.contains(routeId)) {
            return true;
        }
        if (opRefKeys.stream().anyMatch(k -> !firstNonEmpty(osm.tags().get(k), osm.masterTags().get(k)).isEmpty())) {
            return true;
        }
        String oOp = firstNonEmpty(osm.operator(), osm.masterTags().get("operator"));
        if (!opTags.isEmpty() && !oOp.isEmpty()) {
            return opTags.stream().anyMatch(oOp::equalsIgnoreCase);
        }
        // Generic feed without operator tag: only flag routes whose ref appears in the feed
        String oRef = effectiveLineRef(osm);
        if (opTags.isEmpty() && !oRef.isEmpty()) {
            for (GtfsVariantInput v : gtfsVariants) {
                if (oRef.equalsIgnoreCase(safe(v.route().getShortName()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<OsmStopKeys> extractOsmStopKeys(CachedRouteRow route, GtfsOperatorProfile profile) {
        List<String> refKeys = profile.getStopRefKeys();
        List<OsmStopKeys> out = new ArrayList<>(route.stopMembers().size());
        for (CachedRouteStopMember m : route.stopMembers()) {
            Set<String> ids = new HashSet<>();
            Set<String> refs = new HashSet<>();
            addTokens(ids, m.tags().get("gtfs:stop_id"));
            for (String k : refKeys) {
                if (!"gtfs:stop_id".equals(k)) {
                    addTokens(refs, m.tags().get(k));
                }
            }
            String nm = normalizeName(firstNonEmpty(m.tags().get("name"), m.name()));
            out.add(new OsmStopKeys(ids, refs, nm));
        }
        return out;
    }

    private static boolean stopMatches(OsmStopKeys o, GtfsStopKey g) {
        if (!g.stopId().isEmpty() && o.ids().contains(g.stopId())) {
            return true;
        }
        if (!g.stopRef().isEmpty() && o.refs().contains(g.stopRef())) {
            return true;
        }
        // Fallback when OSM stop has no ref tags: match by normalized name
        if (o.ids().isEmpty() && o.refs().isEmpty() && !o.normalizedName().isEmpty()) {
            return o.normalizedName().equals(normalizeName(g.normalizedName()));
        }
        return false;
    }

    private static boolean exactMatch(List<OsmStopKeys> oStops, List<GtfsStopKey> gStops) {
        if (oStops.size() != gStops.size()) {
            return false;
        }
        for (int i = 0; i < oStops.size(); i++) {
            if (!stopMatches(oStops.get(i), gStops.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isContiguousSubsequence(List<OsmStopKeys> full, List<GtfsStopKey> sub) {
        return contiguousStart(full, sub) >= 0;
    }

    private static int lcsLength(List<OsmStopKeys> a, List<GtfsStopKey> b) {
        int n = a.size();
        int m = b.size();
        if (n == 0 || m == 0) {
            return 0;
        }
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int i = 1; i <= n; i++) {
            OsmStopKeys oi = a.get(i - 1);
            for (int j = 1; j <= m; j++) {
                if (stopMatches(oi, b.get(j - 1))) {
                    curr[j] = prev[j - 1] + 1;
                } else {
                    curr[j] = Math.max(prev[j], curr[j - 1]);
                }
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
            java.util.Arrays.fill(curr, 0);
        }
        return prev[m];
    }

    private static int countUnorderedMatches(List<OsmStopKeys> a, List<GtfsStopKey> b) {
        boolean[] used = new boolean[b.size()];
        int count = 0;
        for (OsmStopKeys o : a) {
            for (int j = 0; j < b.size(); j++) {
                if (!used[j] && stopMatches(o, b.get(j))) {
                    used[j] = true;
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    private static double scorePair(
        CachedRouteRow r, List<OsmStopKeys> oStops, GtfsVariantInput v, double ratio, GtfsFeedTags feedTags
    ) {
        double score = ratio * 100.0;
        if (!oStops.isEmpty() && !v.stops().isEmpty()) {
            if (stopMatches(oStops.get(0), v.stops().get(0))) {
                score += 10.0;
            }
            if (stopMatches(oStops.get(oStops.size() - 1), v.stops().get(v.stops().size() - 1))) {
                score += 10.0;
            }
        }
        // Shape ID tie-breaker (only applied after MIN_LCS_RATIO passed)
        String oShape = feedTags.get(r.tags(), GtfsFeedTags.SHAPE_ID);
        String gShape = safe(v.variant().getShapeId());
        if (!oShape.isEmpty() && oShape.equals(gShape)) {
            score += 8.0;
        }
        // Prefer more frequent variants slightly on ties
        score += Math.min(5.0, Math.log1p(v.variant().getTripCount()));
        return score;
    }

    private static String effectiveLineRef(CachedRouteRow r) {
        return firstNonEmpty(r.ref(), r.masterTags().get("ref"));
    }

    private static String formatFromTo(String from, String to) {
        String f = safe(from);
        String t = safe(to);
        if (f.isEmpty() && t.isEmpty()) {
            return "";
        }
        return f + " → " + t;
    }

    private static void addTokens(Set<String> out, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String p : raw.split(";")) {
            String t = p.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String normalizeName(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
