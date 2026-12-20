// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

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

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.StopUpdateTarget;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;

/**
 * Compares cached OSM stops against GTFS stops inside a bounding box and produces a table of:
 * <ul>
 *   <li>tag changes ({@code name}, {@code name:<Op>}, {@code route_ref:<Op>}/{@code route_ref},
 *       {@code ref:<Op>}/{@code ref}),</li>
 *   <li>redundant {@code name:<Op>} tags to remove when {@code name} and {@code name:<Op>} are or become equal,</li>
 *   <li>disappeared OSM stops whose operator ref is no longer in the GTFS feed,</li>
 *   <li>possible {@code ref:<Op>} changes vs. two distinct stops with the same name, scored by exclusivity,
 *       travel direction, {@code route_ref} overlap, geographic distance, and neighbor stops.</li>
 * </ul>
 */
public final class GtfsStopChangeAnalyzer {

    /** Maximum distance (metres) when matching an OSM stop to a GTFS stop by ref. */
    public static final double MAX_REF_MATCH_METERS = 500.0;
    /** Default maximum distance (metres) for flagging same-name stops with different refs. */
    public static final double DEFAULT_REF_CHANGE_MAX_METERS = 100.0;
    /** Distance threshold (metres) for high-confidence ref-change candidates. */
    public static final double HIGH_CONFIDENCE_MAX_METERS = 30.0;
    /** Radius (metres) within which a platform suppresses a stop_position under PLATFORMS_OR_STOP_POSITIONS. */
    static final double PLATFORM_NEAR_STOP_POSITION_METERS = 40.0;

    /** High-level classification of a stop change row. */
    public enum ChangeKind {
        TAG_CHANGE,
        DISAPPEARED,
        LIKELY_REF_CHANGE,
        POSSIBLE_REF_CHANGE,
        AMBIGUOUS_TWO_STOPS
    }

    /** One row in the stop changes table. */
    public record StopChangeRow(
        ChangeKind kind,
        CachedStopRow osmStop,
        GtfsStopRow gtfsStop,
        boolean nameChanged,
        boolean routeRefChanged,
        boolean refChanged,
        boolean removeRedundantOpName,
        String osmName,
        String proposedName,
        String osmOpName,
        String proposedOpName,
        String osmRouteRef,
        String proposedRouteRef,
        String osmRef,
        String proposedRef,
        double distanceMeters,
        double bearingDiffDeg,
        double routeRefOverlap,
        int sharedNeighbors,
        Map<String, String> tagsToSet,
        Set<String> tagsToRemove,
        String note
    ) {
        public boolean hasTagEdits() {
            return !tagsToSet.isEmpty() || !tagsToRemove.isEmpty();
        }
    }

    /** Complete analysis result for a bounding box. */
    public record AnalysisResult(
        List<StopChangeRow> rows,
        int osmStopsScanned,
        int gtfsStopsScanned,
        String operatorRefKey,
        String operatorNameKey,
        String routeRefKey
    ) {
    }

    private GtfsStopChangeAnalyzer() {
    }

    /**
     * Loads cached OSM and GTFS stops for {@code bbox} from {@link OsmCacheDb} and analyzes all stop changes.
     */
    public static AnalysisResult analyzeFromCache(
        String feedId, GtfsOperatorProfile profile, BBox bbox
    ) throws SQLException {
        return analyzeFromCache(feedId, profile, bbox, DEFAULT_REF_CHANGE_MAX_METERS);
    }

    /**
     * Loads cached OSM and GTFS stops for {@code bbox} from {@link OsmCacheDb} and analyzes all stop changes.
     */
    public static AnalysisResult analyzeFromCache(
        String feedId, GtfsOperatorProfile profile, BBox bbox, double refChangeMaxMeters
    ) throws SQLException {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        List<CachedStopRow> osmStops = OsmCacheDb.loadCachedStopsInBbox(bbox);
        List<GtfsStopRow> gtfsStops = OsmCacheDb.loadGtfsStopsInBbox(feedId, active.getId(), bbox);
        Map<ObjRef, Double> osmBearings = OsmCacheDb.loadOsmStopBearingsInBbox(bbox);
        Map<ObjRef, Set<String>> osmNeighbors = OsmCacheDb.loadOsmStopNeighborRefsInBbox(feedId, bbox);
        return analyze(osmStops, gtfsStops, osmBearings, osmNeighbors, active, refChangeMaxMeters);
    }

    /**
     * Pure in-memory analyzer (directly unit-testable without a database).
     */
    public static AnalysisResult analyze(
        List<CachedStopRow> osmStops,
        List<GtfsStopRow> gtfsStops,
        Map<ObjRef, Double> osmBearings,
        Map<ObjRef, Set<String>> osmNeighbors,
        GtfsOperatorProfile profile,
        double refChangeMaxMeters
    ) {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        String opRefKey = active.getOperatorRefKey();
        String opNameKey = active.getStopOperatorNameKey();
        String routeRefKey = active.getStopRouteRefKey();
        List<String> stopRefKeys = active.getStopRefKeys();
        String primaryKey = !opRefKey.isEmpty() ? opRefKey
            : (stopRefKeys.isEmpty() ? "ref" : stopRefKeys.get(0));
        StopUpdateTarget target = active.getStopUpdateTarget();

        List<CachedStopRow> eligibleOsm = filterByTarget(osmStops, target);

        // Index GTFS stops by stop_id and by stop_ref
        Map<String, GtfsStopRow> gtfsById = new HashMap<>();
        Map<String, List<GtfsStopRow>> gtfsByRef = new HashMap<>();
        Set<String> allGtfsRefs = new HashSet<>();
        for (GtfsStopRow g : gtfsStops) {
            if (!safe(g.stopId()).isEmpty()) {
                gtfsById.put(g.stopId(), g);
            }
            if (!safe(g.stopRef()).isEmpty()) {
                gtfsByRef.computeIfAbsent(g.stopRef(), k -> new ArrayList<>()).add(g);
                allGtfsRefs.add(g.stopRef());
            }
        }

        // 1. Match OSM stops to GTFS stops by ref keys
        Map<ObjRef, GtfsStopRow> matchedGtfsByOsm = new HashMap<>();
        Set<String> mappedGtfsStopIds = new HashSet<>();
        List<CachedStopRow> unmatchedWithPrimaryRef = new ArrayList<>();

        for (CachedStopRow o : eligibleOsm) {
            if (o.lifecycle() != null && !o.lifecycle().isBlank()) {
                continue;
            }
            GtfsStopRow match = matchByRefKeys(o, stopRefKeys, gtfsById, gtfsByRef);
            if (match != null) {
                matchedGtfsByOsm.put(o.objRef(), match);
                mappedGtfsStopIds.add(match.stopId());
            } else if (hasPrimaryRef(o, primaryKey)) {
                unmatchedWithPrimaryRef.add(o);
            }
        }

        List<StopChangeRow> rows = new ArrayList<>();

        // 2. Tag changes on matched stops
        for (CachedStopRow o : eligibleOsm) {
            GtfsStopRow g = matchedGtfsByOsm.get(o.objRef());
            if (g == null) {
                continue;
            }
            if (g.tripCount() == 0) {
                // In stops.txt but 0 trips serve it — treat as disappeared/unused
                String oRef = primaryRefValue(o, primaryKey, opRefKey);
                rows.add(new StopChangeRow(
                    ChangeKind.DISAPPEARED, o, g,
                    false, false, false, false,
                    safe(o.tags().get("name")), safe(o.tags().get("name")),
                    opNameKey.isEmpty() ? "" : safe(o.tags().get(opNameKey)),
                    opNameKey.isEmpty() ? "" : safe(o.tags().get(opNameKey)),
                    safe(o.tags().get(routeRefKey)), "",
                    oRef, "",
                    haversineMeters(o.lat(), o.lon(), g.lat(), g.lon()),
                    Double.NaN, Double.NaN, 0,
                    Map.of(), Set.of(),
                    "In GTFS stops.txt but served by 0 trips"
                ));
                continue;
            }
            StopChangeRow diff = buildTagChangeRow(o, g, opRefKey, opNameKey, routeRefKey, primaryKey);
            if (diff != null) {
                rows.add(diff);
            }
        }

        // 3. Same-name, same-direction, close, different ref:<Op> (ref-change vs. 2 separate stops)
        Map<String, List<GtfsStopRow>> gtfsByNormName = new HashMap<>();
        for (GtfsStopRow g : gtfsStops) {
            if (g.tripCount() == 0) {
                continue;
            }
            String norm = normalizeNameForMatch(g.normalizedName());
            if (!norm.isEmpty()) {
                gtfsByNormName.computeIfAbsent(norm, k -> new ArrayList<>()).add(g);
            }
            String rawNorm = normalizeNameForMatch(g.stopName());
            if (!rawNorm.isEmpty() && !rawNorm.equals(norm)) {
                gtfsByNormName.computeIfAbsent(rawNorm, k -> new ArrayList<>()).add(g);
            }
        }

        Set<ObjRef> explainedDisappeared = new HashSet<>();
        for (CachedStopRow o : eligibleOsm) {
            if (o.lifecycle() != null && !o.lifecycle().isBlank()) {
                continue;
            }
            GtfsStopRow matched = matchedGtfsByOsm.get(o.objRef());
            boolean oldRefDisappeared = matched == null && hasPrimaryRef(o, primaryKey);
            if (!oldRefDisappeared && matched == null) {
                continue;
            }
            String oRef = primaryRefValue(o, primaryKey, opRefKey);
            Set<String> osmNames = new LinkedHashSet<>();
            String n1 = normalizeNameForMatch(o.tags().get("name"));
            if (!n1.isEmpty()) {
                osmNames.add(n1);
            }
            if (!opNameKey.isEmpty()) {
                String n2 = normalizeNameForMatch(o.tags().get(opNameKey));
                if (!n2.isEmpty()) {
                    osmNames.add(n2);
                }
            }
            if (osmNames.isEmpty()) {
                continue;
            }

            Set<GtfsStopRow> candidates = new LinkedHashSet<>();
            for (String nm : osmNames) {
                candidates.addAll(gtfsByNormName.getOrDefault(nm, List.of()));
            }
            if (candidates.isEmpty()) {
                continue;
            }

            StopChangeRow bestCandidate = null;
            double bestScore = -1.0;
            for (GtfsStopRow g : candidates) {
                if (matched != null && matched.stopId().equals(g.stopId())) {
                    continue;
                }
                if (!safe(g.stopRef()).isEmpty() && containsToken(oRef, g.stopRef())) {
                    continue;
                }
                double dist = haversineMeters(o.lat(), o.lon(), g.lat(), g.lon());
                if (!Double.isFinite(dist) || dist > refChangeMaxMeters) {
                    continue;
                }
                boolean newRefUnmapped = !mappedGtfsStopIds.contains(g.stopId());
                Double oBearing = osmBearings == null ? null : osmBearings.get(o.objRef());
                double bDiff = (oBearing != null && Double.isFinite(g.bearingDeg()))
                    ? angularDiffDeg(oBearing, g.bearingDeg())
                    : Double.NaN;
                if (Double.isFinite(bDiff) && bDiff >= 135.0) {
                    // Opposite direction -> opposite side of the street, not a ref change
                    continue;
                }
                String oRouteRef = readOsmRouteRef(o, routeRefKey);
                double overlap = routeRefJaccard(oRouteRef, g.routeRef());
                int sharedNb = countSharedNeighbors(
                    osmNeighbors == null ? null : osmNeighbors.get(o.objRef()), g.prevRefs(), g.nextRefs());

                // If both old ref and new ref are active in GTFS simultaneously, skip unless strong conflict
                if (!oldRefDisappeared && !newRefUnmapped) {
                    if (!(dist <= HIGH_CONFIDENCE_MAX_METERS
                        && Double.isFinite(bDiff) && bDiff <= 45.0
                        && Double.isFinite(overlap) && overlap >= 0.5)) {
                        continue;
                    }
                }

                ChangeKind ck = classifyRefChange(
                    oldRefDisappeared, newRefUnmapped, dist, bDiff, overlap, sharedNb);
                double score = scoreCandidate(ck, dist, overlap, sharedNb);
                if (score > bestScore) {
                    bestScore = score;
                    bestCandidate = buildRefChangeRow(
                        ck, o, g, opRefKey, opNameKey, routeRefKey, primaryKey,
                        oRef, oRouteRef, dist, bDiff, overlap, sharedNb,
                        oldRefDisappeared, newRefUnmapped);
                }
            }
            if (bestCandidate != null) {
                rows.add(bestCandidate);
                if (oldRefDisappeared && bestCandidate.kind() != ChangeKind.AMBIGUOUS_TWO_STOPS) {
                    explainedDisappeared.add(o.objRef());
                }
            }
        }

        // 4. Disappeared stops (that were not already paired with a High/Medium ref-change candidate)
        for (CachedStopRow o : unmatchedWithPrimaryRef) {
            if (explainedDisappeared.contains(o.objRef())) {
                continue;
            }
            String oRef = primaryRefValue(o, primaryKey, opRefKey);
            if (!oRef.isEmpty() && allGtfsRefs.contains(oRef)) {
                // Ref exists in GTFS (just >500 m away) — don't falsely call it disappeared
                continue;
            }
            rows.add(new StopChangeRow(
                ChangeKind.DISAPPEARED, o, null,
                false, false, false, false,
                safe(o.tags().get("name")), "",
                opNameKey.isEmpty() ? "" : safe(o.tags().get(opNameKey)), "",
                readOsmRouteRef(o, routeRefKey), "",
                oRef, "",
                Double.NaN, Double.NaN, Double.NaN, 0,
                Map.of(), Set.of(),
                primaryKey + " not found in GTFS feed"
            ));
        }

        rows.sort(Comparator
            .comparingInt((StopChangeRow r) -> sortOrder(r.kind()))
            .thenComparing(r -> safe(r.osmName()), String.CASE_INSENSITIVE_ORDER)
            .thenComparingLong(r -> r.osmStop().osmId()));

        return new AnalysisResult(rows, eligibleOsm.size(), gtfsStops.size(), opRefKey, opNameKey, routeRefKey);
    }

    private static int sortOrder(ChangeKind kind) {
        return switch (kind) {
            case LIKELY_REF_CHANGE -> 0;
            case POSSIBLE_REF_CHANGE -> 1;
            case DISAPPEARED -> 2;
            case TAG_CHANGE -> 3;
            case AMBIGUOUS_TWO_STOPS -> 4;
        };
    }

    private static List<CachedStopRow> filterByTarget(List<CachedStopRow> osmStops, StopUpdateTarget target) {
        if (target == StopUpdateTarget.BOTH) {
            return osmStops;
        }
        List<CachedStopRow> platforms = new ArrayList<>();
        List<CachedStopRow> stopPositions = new ArrayList<>();
        for (CachedStopRow s : osmStops) {
            if ("stop_position".equals(s.kind())) {
                stopPositions.add(s);
            } else {
                platforms.add(s);
            }
        }
        if (target == StopUpdateTarget.PLATFORMS) {
            return platforms;
        }
        if (target == StopUpdateTarget.STOP_POSITIONS) {
            return stopPositions;
        }
        // PLATFORMS_OR_STOP_POSITIONS: include all platforms + stop_positions that have no nearby platform
        List<CachedStopRow> out = new ArrayList<>(platforms);
        for (CachedStopRow sp : stopPositions) {
            boolean hasNearbyPlatform = false;
            for (CachedStopRow pl : platforms) {
                if (haversineMeters(sp.lat(), sp.lon(), pl.lat(), pl.lon()) <= PLATFORM_NEAR_STOP_POSITION_METERS) {
                    hasNearbyPlatform = true;
                    break;
                }
            }
            if (!hasNearbyPlatform) {
                out.add(sp);
            }
        }
        return out;
    }

    private static GtfsStopRow matchByRefKeys(
        CachedStopRow osm,
        List<String> stopRefKeys,
        Map<String, GtfsStopRow> gtfsById,
        Map<String, List<GtfsStopRow>> gtfsByRef
    ) {
        for (String key : stopRefKeys) {
            String raw = osm.tags().get(key);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            for (String token : parseTokens(raw)) {
                if ("gtfs:stop_id".equals(key)) {
                    GtfsStopRow g = gtfsById.get(token);
                    if (g != null && haversineMeters(osm.lat(), osm.lon(), g.lat(), g.lon()) <= MAX_REF_MATCH_METERS) {
                        return g;
                    }
                } else {
                    List<GtfsStopRow> list = gtfsByRef.get(token);
                    if (list != null) {
                        GtfsStopRow closest = closest(osm, list, MAX_REF_MATCH_METERS);
                        if (closest != null) {
                            return closest;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static GtfsStopRow closest(CachedStopRow osm, List<GtfsStopRow> candidates, double maxMeters) {
        GtfsStopRow best = null;
        double bestDist = maxMeters;
        for (GtfsStopRow g : candidates) {
            double d = haversineMeters(osm.lat(), osm.lon(), g.lat(), g.lon());
            if (Double.isFinite(d) && d <= bestDist) {
                bestDist = d;
                best = g;
            }
        }
        return best;
    }

    private static StopChangeRow buildTagChangeRow(
        CachedStopRow osm,
        GtfsStopRow gtfs,
        String opRefKey,
        String opNameKey,
        String routeRefKey,
        String primaryKey
    ) {
        Map<String, String> tags = osm.tags();
        Map<String, String> toSet = new LinkedHashMap<>();
        Set<String> toRemove = new LinkedHashSet<>();

        boolean nameChanged = false;
        boolean routeRefChanged = false;
        boolean refChanged = false;
        boolean removeRedundantOpName = false;

        // 1. name & name:<Op>
        String osmName = safe(tags.get("name"));
        String osmOpName = opNameKey.isEmpty() ? "" : safe(tags.get(opNameKey));
        String gtfsName = safe(gtfs.normalizedName());
        String proposedName = osmName;
        String proposedOpName = osmOpName;

        if (!opNameKey.isEmpty() && !osmOpName.isEmpty()) {
            if (osmOpName.equals(osmName)) {
                // Already identical -> remove redundant name:<Op>, and update name if GTFS differs
                toRemove.add(opNameKey);
                proposedOpName = "";
                removeRedundantOpName = true;
                nameChanged = true;
                if (!gtfsName.isEmpty() && !osmName.equals(gtfsName)) {
                    toSet.put("name", gtfsName);
                    proposedName = gtfsName;
                }
            } else {
                String targetOpName = !gtfsName.isEmpty() ? gtfsName : osmOpName;
                String targetName = osmName;
                if (!gtfsName.isEmpty() && shouldUpdateBaseName(osmName, osmOpName, gtfsName)) {
                    targetName = gtfsName;
                }
                if (!targetName.equals(osmName)) {
                    toSet.put("name", targetName);
                    proposedName = targetName;
                    nameChanged = true;
                }
                if (targetName.equals(targetOpName)) {
                    // name and name:<Op> became the same -> remove name:<Op>
                    toRemove.add(opNameKey);
                    proposedOpName = "";
                    removeRedundantOpName = true;
                    nameChanged = true;
                } else if (!targetOpName.equals(osmOpName)) {
                    toSet.put(opNameKey, targetOpName);
                    proposedOpName = targetOpName;
                    nameChanged = true;
                }
            }
        } else if (!gtfsName.isEmpty() && !osmName.equals(gtfsName)) {
            toSet.put("name", gtfsName);
            proposedName = gtfsName;
            nameChanged = true;
        }

        // 2. route_ref:<Op> / route_ref
        String osmRouteRef = readOsmRouteRef(osm, routeRefKey);
        String gtfsRouteRef = safe(gtfs.routeRef());
        String proposedRouteRef = osmRouteRef;
        if (!gtfsRouteRef.isEmpty()) {
            Set<String> osmTokens = parseTokens(osmRouteRef);
            Set<String> gtfsTokens = parseTokens(gtfsRouteRef);
            if (!osmTokens.equals(gtfsTokens)) {
                toSet.put(routeRefKey, gtfsRouteRef);
                proposedRouteRef = gtfsRouteRef;
                routeRefChanged = true;
            }
        }

        // 3. ref:<Op> / ref
        String gtfsRef = safe(gtfs.stopRef());
        String osmRef = primaryRefValue(osm, primaryKey, opRefKey);
        String proposedRef = osmRef;
        if (!gtfsRef.isEmpty()) {
            if (!opRefKey.isEmpty()) {
                String currentOpRef = safe(tags.get(opRefKey));
                if (!containsToken(currentOpRef, gtfsRef)) {
                    toSet.put(opRefKey, gtfsRef);
                    proposedRef = gtfsRef;
                    refChanged = true;
                }
            } else {
                String currentRef = safe(tags.get("ref"));
                if (!containsToken(currentRef, gtfsRef)) {
                    toSet.put("ref", gtfsRef);
                    proposedRef = gtfsRef;
                    refChanged = true;
                }
            }
        }

        if (!nameChanged && !routeRefChanged && !refChanged && !removeRedundantOpName) {
            return null;
        }

        List<String> notes = new ArrayList<>();
        if (removeRedundantOpName) {
            notes.add("remove " + opNameKey + " (= name)");
        }
        if (nameChanged && !removeRedundantOpName) {
            notes.add("name changed");
        }
        if (routeRefChanged) {
            notes.add(routeRefKey + " changed");
        }
        if (refChanged) {
            notes.add((opRefKey.isEmpty() ? "ref" : opRefKey) + " changed");
        }

        return new StopChangeRow(
            ChangeKind.TAG_CHANGE, osm, gtfs,
            nameChanged, routeRefChanged, refChanged, removeRedundantOpName,
            osmName, proposedName,
            osmOpName, proposedOpName,
            osmRouteRef, proposedRouteRef,
            osmRef, proposedRef,
            haversineMeters(osm.lat(), osm.lon(), gtfs.lat(), gtfs.lon()),
            Double.NaN, routeRefJaccard(osmRouteRef, gtfsRouteRef), 0,
            Collections.unmodifiableMap(toSet), Collections.unmodifiableSet(toRemove),
            String.join("; ", notes)
        );
    }

    /**
     * Decides whether {@code name} should also be updated alongside {@code name:<Op>}: true when {@code name} is empty
     * or looks like an earlier spelling / capitalization / abbreviation variant of {@code gtfsName} (rather than a
     * completely distinct local/multi-operator name).
     */
    static boolean shouldUpdateBaseName(String osmName, String osmOpName, String gtfsName) {
        if (osmName.isEmpty()) {
            return true;
        }
        if (osmName.equalsIgnoreCase(gtfsName)) {
            return true;
        }
        String a = simplifyForSpellingCheck(osmName);
        String b = simplifyForSpellingCheck(gtfsName);
        if (a.equals(b)) {
            return true;
        }
        // Prefix/abbreviation expansion or small spelling edit (normalized Levenshtein <= 0.30)
        int maxLen = Math.max(a.length(), b.length());
        if (maxLen > 0) {
            int dist = levenshtein(a, b);
            if ((double) dist / maxLen <= 0.30) {
                return true;
            }
        }
        // If osmName was itself a close variant of the old osmOpName, updating osmOpName should update name too
        String c = simplifyForSpellingCheck(osmOpName);
        if (!c.isEmpty()) {
            int maxAc = Math.max(a.length(), c.length());
            if (maxAc > 0 && (double) levenshtein(a, c) / maxAc <= 0.25) {
                return true;
            }
        }
        return false;
    }

    private static ChangeKind classifyRefChange(
        boolean oldRefDisappeared,
        boolean newRefUnmapped,
        double distMeters,
        double bearingDiffDeg,
        double routeRefOverlap,
        int sharedNeighbors
    ) {
        boolean sameDir = Double.isFinite(bearingDiffDeg) && bearingDiffDeg <= 45.0;
        boolean overlapHigh = Double.isFinite(routeRefOverlap) && routeRefOverlap >= 0.5;
        boolean overlapDisjoint = Double.isFinite(routeRefOverlap) && routeRefOverlap == 0.0;

        if (!oldRefDisappeared && !newRefUnmapped) {
            return ChangeKind.AMBIGUOUS_TWO_STOPS;
        }
        if (overlapDisjoint && sharedNeighbors == 0) {
            return ChangeKind.AMBIGUOUS_TWO_STOPS;
        }
        if (oldRefDisappeared && newRefUnmapped && distMeters <= HIGH_CONFIDENCE_MAX_METERS
            && (overlapHigh || sharedNeighbors > 0 || (Double.isNaN(routeRefOverlap) && sameDir))) {
            return ChangeKind.LIKELY_REF_CHANGE;
        }
        if (oldRefDisappeared && newRefUnmapped && distMeters <= HIGH_CONFIDENCE_MAX_METERS
            && Double.isNaN(routeRefOverlap) && Double.isNaN(bearingDiffDeg)) {
            return ChangeKind.POSSIBLE_REF_CHANGE;
        }
        if (oldRefDisappeared || newRefUnmapped) {
            return ChangeKind.POSSIBLE_REF_CHANGE;
        }
        return ChangeKind.AMBIGUOUS_TWO_STOPS;
    }

    private static double scoreCandidate(ChangeKind ck, double dist, double overlap, int sharedNeighbors) {
        double base = switch (ck) {
            case LIKELY_REF_CHANGE -> 300.0;
            case POSSIBLE_REF_CHANGE -> 200.0;
            default -> 100.0;
        };
        if (Double.isFinite(overlap)) {
            base += 40.0 * overlap;
        }
        base += Math.min(3, sharedNeighbors) * 20.0;
        return base - dist * 0.2;
    }

    private static StopChangeRow buildRefChangeRow(
        ChangeKind kind,
        CachedStopRow osm,
        GtfsStopRow gtfs,
        String opRefKey,
        String opNameKey,
        String routeRefKey,
        String primaryKey,
        String osmRef,
        String osmRouteRef,
        double dist,
        double bearingDiffDeg,
        double overlap,
        int sharedNeighbors,
        boolean oldRefDisappeared,
        boolean newRefUnmapped
    ) {
        Map<String, String> toSet = new LinkedHashMap<>();
        Set<String> toRemove = new LinkedHashSet<>();
        String refKeyToWrite = !opRefKey.isEmpty() ? opRefKey : "ref";
        String newRef = safe(gtfs.stopRef());
        if (!newRef.isEmpty()) {
            toSet.put(refKeyToWrite, newRef);
        }
        if (osm.tags().containsKey("gtfs:stop_id") && !safe(gtfs.stopId()).isEmpty()) {
            toSet.put("gtfs:stop_id", gtfs.stopId());
        }
        // Also carry over route_ref update if different
        boolean routeRefChanged = false;
        String gtfsRouteRef = safe(gtfs.routeRef());
        if (!gtfsRouteRef.isEmpty() && !parseTokens(osmRouteRef).equals(parseTokens(gtfsRouteRef))) {
            toSet.put(routeRefKey, gtfsRouteRef);
            routeRefChanged = true;
        }
        // And check redundant name:<Op>
        String osmName = safe(osm.tags().get("name"));
        String osmOpName = opNameKey.isEmpty() ? "" : safe(osm.tags().get(opNameKey));
        boolean removeRedundant = !opNameKey.isEmpty() && !osmOpName.isEmpty() && osmOpName.equals(osmName);
        if (removeRedundant) {
            toRemove.add(opNameKey);
        }

        List<String> notes = new ArrayList<>();
        if (oldRefDisappeared && newRefUnmapped) {
            notes.add("old ref disappeared & new ref unmapped");
        } else if (oldRefDisappeared) {
            notes.add("old ref disappeared");
        } else if (newRefUnmapped) {
            notes.add("new ref unmapped");
        } else {
            notes.add("both refs active in GTFS (likely 2 stops)");
        }
        if (Double.isFinite(bearingDiffDeg)) {
            notes.add(String.format(Locale.ROOT, "dir Δ%.0f°", bearingDiffDeg));
        }
        if (Double.isFinite(overlap)) {
            notes.add(String.format(Locale.ROOT, "route_ref overlap %.0f%%", overlap * 100.0));
        }
        if (sharedNeighbors > 0) {
            notes.add(sharedNeighbors + " shared neighbor(s)");
        }

        return new StopChangeRow(
            kind, osm, gtfs,
            removeRedundant, routeRefChanged, true, removeRedundant,
            osmName, osmName,
            osmOpName, removeRedundant ? "" : osmOpName,
            osmRouteRef, routeRefChanged ? gtfsRouteRef : osmRouteRef,
            osmRef, newRef,
            dist, bearingDiffDeg, overlap, sharedNeighbors,
            Collections.unmodifiableMap(toSet), Collections.unmodifiableSet(toRemove),
            String.join("; ", notes)
        );
    }

    private static boolean hasPrimaryRef(CachedStopRow osm, String primaryKey) {
        String v = osm.tags().get(primaryKey);
        return v != null && !v.isBlank();
    }

    private static String primaryRefValue(CachedStopRow osm, String primaryKey, String opRefKey) {
        String v = safe(osm.tags().get(primaryKey));
        if (!v.isEmpty()) {
            return v;
        }
        if (!opRefKey.isEmpty()) {
            v = safe(osm.tags().get(opRefKey));
            if (!v.isEmpty()) {
                return v;
            }
        }
        v = safe(osm.tags().get("ref"));
        if (!v.isEmpty()) {
            return v;
        }
        return safe(osm.tags().get("gtfs:stop_id"));
    }

    private static String readOsmRouteRef(CachedStopRow osm, String routeRefKey) {
        String v = safe(osm.tags().get(routeRefKey));
        if (v.isEmpty() && !"route_ref".equals(routeRefKey)) {
            // Only fall back to generic route_ref if operator-specific key is absent
            v = safe(osm.tags().get("route_ref"));
        }
        return v;
    }

    static Set<String> parseTokens(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split(";")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static boolean containsToken(String raw, String wanted) {
        if (raw == null || raw.isBlank() || wanted == null || wanted.isBlank()) {
            return false;
        }
        return parseTokens(raw).contains(wanted.trim());
    }

    static double routeRefJaccard(String a, String b) {
        Set<String> sa = parseTokens(a);
        Set<String> sb = parseTokens(b);
        if (sa.isEmpty() || sb.isEmpty()) {
            return Double.NaN;
        }
        int inter = 0;
        for (String t : sa) {
            if (sb.contains(t)) {
                inter++;
            }
        }
        int union = sa.size() + sb.size() - inter;
        return union == 0 ? Double.NaN : (double) inter / union;
    }

    private static int countSharedNeighbors(Set<String> osmNeighbors, String prevRefs, String nextRefs) {
        if (osmNeighbors == null || osmNeighbors.isEmpty()) {
            return 0;
        }
        Set<String> gtfsNb = new HashSet<>();
        gtfsNb.addAll(parseTokens(prevRefs));
        gtfsNb.addAll(parseTokens(nextRefs));
        int shared = 0;
        for (String n : osmNeighbors) {
            if (gtfsNb.contains(n)) {
                shared++;
            }
        }
        return shared;
    }

    static double angularDiffDeg(double a, double b) {
        double d = Math.abs(a - b) % 360.0;
        return d > 180.0 ? 360.0 - d : d;
    }

    static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        if (!Double.isFinite(lat1) || !Double.isFinite(lon1) || !Double.isFinite(lat2) || !Double.isFinite(lon2)) {
            return Double.NaN;
        }
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double sinLat = Math.sin(dLat / 2.0);
        double sinLon = Math.sin(dLon / 2.0);
        double a = sinLat * sinLat + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * sinLon * sinLon;
        return 2.0 * 6371000.0 * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    private static String normalizeNameForMatch(String s) {
        if (s == null) {
            return "";
        }
        return s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String simplifyForSpellingCheck(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd}]+", "");
    }

    private static int levenshtein(String a, String b) {
        int n = a.length();
        int m = b.length();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[m];
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
