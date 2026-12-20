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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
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

    /** Normalized stop keys for one GTFS stop in a variant. */
    public record GtfsStopKey(String stopId, String stopRef, String normalizedName) {
    }

    /** Input describing one GTFS variant with its resolved stop keys and schedule summary. */
    public record GtfsVariantInput(
        GtfsRoute route,
        GtfsVariant variant,
        List<GtfsStopKey> stops,
        boolean temporary,
        String openingHours
    ) {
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

    /** One row in the trip/route changes table. */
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

    /** Complete analysis result for a bounding box. */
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
     * Loads cached OSM routes and GTFS variants touching {@code bbox}, then analyzes all trip/route changes.
     */
    public static AnalysisResult analyzeFromCache(
        String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile, BBox bbox
    ) throws SQLException {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        List<CachedRouteRow> osmRoutes = OsmCacheDb.loadCachedRoutesInBbox(bbox);
        Set<String> bboxRouteIds = feed.loadRouteIdsInBbox(bbox);
        if (bboxRouteIds.isEmpty()) {
            return analyze(osmRoutes, List.of(), active);
        }

        Map<String, GtfsRoute> routesById = new HashMap<>();
        for (GtfsRoute r : feed.loadRoutes()) {
            if (bboxRouteIds.contains(r.getRouteId())) {
                routesById.put(r.getRouteId(), r);
            }
        }
        List<GtfsVariant> variants = feed.loadStopPatterns(routesById.keySet(), false, 1);
        Set<String> stopIds = new LinkedHashSet<>();
        for (GtfsVariant v : variants) {
            stopIds.addAll(v.getStopIds());
        }
        Map<String, GtfsStop> stopsById = feed.loadStops(stopIds);
        List<GtfsVariantSchedule> schedules = feed.loadSchedules(routesById.keySet(), variants);
        Map<Integer, GtfsVariantSchedule> schedByIndex = new HashMap<>();
        for (GtfsVariantSchedule s : schedules) {
            schedByIndex.put(s.getVariantIndex(), s);
        }
        int tempMaxDays = active.getScheduleOptions().temporaryMaxDays();

        List<GtfsVariantInput> inputs = new ArrayList<>(variants.size());
        for (int i = 0; i < variants.size(); i++) {
            GtfsVariant v = variants.get(i);
            GtfsRoute route = routesById.get(v.getRouteId());
            if (route == null) {
                continue;
            }
            List<GtfsStopKey> stopKeys = new ArrayList<>(v.getStopIds().size());
            for (String sid : v.getStopIds()) {
                GtfsStop st = stopsById.get(sid);
                String ref = st != null ? st.getEffectiveRef() : "";
                String name = st != null ? active.normalizeStopName(st) : "";
                stopKeys.add(new GtfsStopKey(sid, ref, name));
            }
            GtfsVariantSchedule sched = schedByIndex.get(i);
            boolean temp = sched != null && sched.isShortLived(tempMaxDays);
            String hours = sched != null ? safe(sched.getOpeningHours()) : "";
            inputs.add(new GtfsVariantInput(route, v, List.copyOf(stopKeys), temp, hours));
        }

        return analyze(osmRoutes, inputs, active);
    }

    /**
     * Pure in-memory analyzer (directly unit-testable without a database).
     */
    public static AnalysisResult analyze(
        List<CachedRouteRow> osmRoutes,
        List<GtfsVariantInput> gtfsVariants,
        GtfsOperatorProfile profile
    ) {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        String opRefKey = active.getOperatorRefKey();
        String opTag = active.getOperatorTag();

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
        Set<GtfsVariantInput> claimedVariants = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Map<GtfsVariantInput, CachedRouteRow> ownerByVariant = new java.util.IdentityHashMap<>();

        // Pass 1: Exact ordered stop-sequence match (including dedicated shorter OSM relations)
        // Sort active variants longest & most frequent first so the primary variant is chosen deterministically
        List<GtfsVariantInput> sortedActive = new ArrayList<>(activeVariants);
        sortedActive.sort(Comparator
            .comparingInt((GtfsVariantInput v) -> v.stops().size()).reversed()
            .thenComparingInt((GtfsVariantInput v) -> v.variant().getTripCount()).reversed());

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
                    } else {
                        // Dedicated OSM relation reused for another variant with the exact same stop sequence
                        coveredByOsm.computeIfAbsent(r.osmId(), k -> new ArrayList<>()).add(v);
                    }
                    claimedVariants.add(v);
                    ownerByVariant.putIfAbsent(v, r);
                }
            }
        }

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
                double score = scorePair(r, oStops, v, lcs, ratio);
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
        }

        // Pass 3: Shorter sub-variant rollup (contiguous subsequence of a matched OSM route)
        // Prefer an exact-length dedicated relation (already handled in Pass 1) or the longest covering OSM route
        List<CachedRouteRow> matchedOsm = osmRoutes.stream()
            .filter(r -> primaryByOsm.containsKey(r.osmId()))
            .sorted(Comparator
                .comparingInt((CachedRouteRow r) -> osmStopKeysById.get(r.osmId()).size()).reversed()
                .thenComparingInt((CachedRouteRow r) -> primaryByOsm.get(r.osmId()).variant().getTripCount()).reversed())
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

        // Pass 4: Build TripChangeRow list
        List<TripChangeRow> rows = new ArrayList<>();

        // 4a. Matched OSM routes
        for (CachedRouteRow r : osmRoutes) {
            GtfsVariantInput primary = primaryByOsm.get(r.osmId());
            if (primary == null) {
                continue;
            }
            List<OsmStopKeys> oStops = osmStopKeysById.get(r.osmId());
            List<GtfsVariantInput> subs = coveredByOsm.getOrDefault(r.osmId(), List.of());
            double ratio = matchRatioByOsm.getOrDefault(r.osmId(), 1.0);
            TripChangeRow row = buildMatchedRow(r, oStops, primary, subs, ratio, active);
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
                String ownerDesc = owner != null ? "r" + owner.osmId() : "";
                rows.add(new TripChangeRow(
                    ChangeKind.AMBIGUOUS, r, competing, List.of(),
                    false, false, false, false,
                    effectiveLineRef(r), formatFromTo(r.fromTag(), r.toTag()),
                    oStops.size(), competing.stops().size(), 0, 0, 0, bestCompRatio,
                    Map.of(), Set.of(),
                    tr("Competes with {0} for variant {1}", ownerDesc, competing.variantKey())
                ));
            } else if (belongsToFeedOperator(r, opRefKey, opTag, gtfsVariants)) {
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
        for (GtfsVariantInput v : sortedActive) {
            if (claimedVariants.contains(v)) {
                continue;
            }
            rows.add(new TripChangeRow(
                ChangeKind.UNMAPPED_VARIANT, null, v, List.of(),
                false, false, false, false,
                safe(v.route().getShortName()), formatFromTo(v.fromName(), v.toName()),
                0, v.stops().size(), v.stops().size(), 0, 0, 0.0,
                Map.of(), Set.of(),
                trn("{0} trip; not matched or covered by any OSM route",
                    "{0} trips; not matched or covered by any OSM route",
                    v.variant().getTripCount(), v.variant().getTripCount())
            ));
        }

        // 4d. Temporary GTFS variants (flagged temporary=true so UI hides them by default)
        for (GtfsVariantInput v : tempVariants) {
            rows.add(new TripChangeRow(
                ChangeKind.UNMAPPED_VARIANT, null, v, List.of(),
                false, false, false, true,
                safe(v.route().getShortName()), formatFromTo(v.fromName(), v.toName()),
                0, v.stops().size(), v.stops().size(), 0, 0, 0.0,
                Map.of(), Set.of(),
                tr("Temporary variant ({0} trips)", v.variant().getTripCount())
            ));
        }

        rows.sort(Comparator
            .comparing((TripChangeRow r) -> r.temporary())
            .thenComparingInt(r -> sortOrder(r.kind()))
            .thenComparing(TripChangeRow::lineRef, String.CASE_INSENSITIVE_ORDER));

        return new AnalysisResult(rows, osmRoutes.size(), gtfsVariants.size(), tempVariants.size());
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
        String fromName = safe(primary.fromName());
        String toName = safe(primary.toName());

        if (!ref.isEmpty() && !ref.equals(safe(r.tags().get("ref")))) {
            toSet.put("ref", ref);
        }
        if (!fromName.isEmpty() && !fromName.equals(safe(r.tags().get("from")))) {
            toSet.put("from", fromName);
        }
        if (!toName.isEmpty() && !toName.equals(safe(r.tags().get("to")))) {
            toSet.put("to", toName);
        }
        if (!ref.isEmpty() && !fromName.isEmpty() && !toName.isEmpty()) {
            String expectedName = GtfsModels.capitalize(mode) + " " + ref + ": " + fromName + " => " + toName;
            if (!expectedName.equals(safe(r.tags().get("name")))) {
                toSet.put("name", expectedName);
            }
        }
        String gtfsRouteId = safe(primary.route().getRouteId());
        if (!gtfsRouteId.isEmpty() && !gtfsRouteId.equals(safe(r.tags().get("gtfs:route_id")))) {
            toSet.put("gtfs:route_id", gtfsRouteId);
        }
        String shapeId = safe(primary.variant().getShapeId());
        if (!shapeId.isEmpty() && !shapeId.equals(safe(r.tags().get("gtfs:shape_id")))) {
            toSet.put("gtfs:shape_id", shapeId);
        }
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

        // Check sub-variant tags (gtfs:shape_id:1..N)
        Set<String> existingSubKeys = new LinkedHashSet<>();
        for (Map.Entry<String, String> e : r.tags().entrySet()) {
            if (e.getKey().matches("gtfs:shape_id[:_]\\d+")) {
                String v = safe(e.getValue());
                int semi = v.indexOf(';');
                existingSubKeys.add(semi >= 0 ? v.substring(0, semi).trim() : v);
            }
        }
        Set<String> expectedSubKeys = new LinkedHashSet<>();
        for (GtfsVariantInput sv : subs) {
            String k = safe(sv.variantKey());
            if (!k.isEmpty()) {
                expectedSubKeys.add(k);
            }
        }
        boolean subVariantsChanged = !existingSubKeys.equals(expectedSubKeys);
        if (subVariantsChanged) {
            // Propose removing old gtfs:shape_id:N keys and writing the new ones
            for (String k : r.tags().keySet()) {
                if (k.matches("gtfs:shape_id[:_]\\d+")) {
                    toRemove.add(k);
                }
            }
            int idx = 1;
            for (GtfsVariantInput sv : subs) {
                String key = GtfsOsmIntegrator.SUB_VARIANT_KEY + idx++;
                toRemove.remove(key);
                String val = formatSubVariantTag(sv, profile.getScheduleOptions().shorterVariantOpeningHours());
                if (!val.equals(safe(r.tags().get(key)))) {
                    toSet.put(key, val);
                }
            }
        }

        boolean tagsChanged = !toSet.isEmpty() || !toRemove.isEmpty();
        if (!stopsChanged && !subVariantsChanged && !tagsChanged) {
            return null;
        }

        ChangeKind kind = stopsChanged ? ChangeKind.STOPS_CHANGED
            : (subVariantsChanged ? ChangeKind.SUBVARIANTS_CHANGED : ChangeKind.TAGS_CHANGED);

        List<String> notes = new ArrayList<>();
        if (stopsChanged) {
            notes.add(String.format(Locale.ROOT, "+%d / -%d / ~%d stops", added, removed, reordered));
        }
        if (subVariantsChanged) {
            notes.add(tr("sub-variants: {0} -> {1}", existingSubKeys.size(), expectedSubKeys.size()));
        }
        if (tagsChanged && !toSet.isEmpty()) {
            notes.add(tr("tags: {0}", String.join(", ", toSet.keySet())));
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

    private static String formatSubVariantTag(GtfsVariantInput sv, boolean includeHours) {
        String key = sv.variantKey().replace(';', ',').trim();
        String from = sv.fromName().replace(';', ',').trim();
        String to = sv.toName().replace(';', ',').trim();
        String hours = includeHours ? sv.openingHours().trim().replaceAll("\\s*;\\s*", ";") : "";
        return String.join(";", List.of(key, "", "", from, to, hours));
    }

    private static boolean sameLine(CachedRouteRow osm, GtfsVariantInput gtfs, GtfsOperatorProfile profile) {
        String gRouteId = safe(gtfs.route().getRouteId());
        String oRouteId = safe(osm.gtfsRouteId());
        if (!oRouteId.isEmpty() && !gRouteId.isEmpty()) {
            return oRouteId.equals(gRouteId);
        }
        String opRefKey = profile.getOperatorRefKey();
        if (!opRefKey.isEmpty()) {
            String gLineId = profile.resolveLineId(gRouteId);
            String oLineId = firstNonEmpty(osm.tags().get(opRefKey), osm.masterTags().get(opRefKey));
            if (!gLineId.isEmpty() && !oLineId.isEmpty()) {
                return gLineId.equals(oLineId);
            }
        }
        String gRef = safe(gtfs.route().getShortName());
        String oRef = effectiveLineRef(osm);
        if (gRef.isEmpty() || oRef.isEmpty() || !gRef.equalsIgnoreCase(oRef)) {
            return false;
        }
        // If both sides declare an operator, require them to agree
        String profOp = safe(profile.getOperatorTag());
        String oOp = firstNonEmpty(osm.operator(), osm.masterTags().get("operator"));
        if (!profOp.isEmpty() && !oOp.isEmpty() && !profOp.equalsIgnoreCase(oOp)) {
            return false;
        }
        return true;
    }

    private static boolean belongsToFeedOperator(
        CachedRouteRow osm, String opRefKey, String opTag, List<GtfsVariantInput> gtfsVariants
    ) {
        if (!safe(osm.gtfsRouteId()).isEmpty()) {
            return true;
        }
        if (!opRefKey.isEmpty() && !firstNonEmpty(osm.tags().get(opRefKey), osm.masterTags().get(opRefKey)).isEmpty()) {
            return true;
        }
        String oOp = firstNonEmpty(osm.operator(), osm.masterTags().get("operator"));
        if (!opTag.isEmpty() && !oOp.isEmpty()) {
            return opTag.equalsIgnoreCase(oOp);
        }
        // Generic feed without operator tag: only flag routes whose ref appears in the feed
        String oRef = effectiveLineRef(osm);
        if (opTag.isEmpty() && !oRef.isEmpty()) {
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
        if (sub.isEmpty() || sub.size() > full.size()) {
            return false;
        }
        for (int start = 0; start + sub.size() <= full.size(); start++) {
            boolean ok = true;
            for (int j = 0; j < sub.size(); j++) {
                if (!stopMatches(full.get(start + j), sub.get(j))) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return true;
            }
        }
        return false;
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
        CachedRouteRow r, List<OsmStopKeys> oStops, GtfsVariantInput v, int lcs, double ratio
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
        String oShape = safe(r.gtfsShapeId());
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
