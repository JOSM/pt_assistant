// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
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
 * Only {@link ChangeKind#TAG_CHANGE}, {@link ChangeKind#LIKELY_REF_CHANGE} and {@link ChangeKind#POSSIBLE_REF_CHANGE}
 * rows propose tag edits; the other kinds are for the mapper to look at.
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
    /** Direction difference (degrees) from which two stops serve opposite directions. */
    static final double OPPOSITE_DIRECTION_DEG = 135.0;
    /** Direction difference (degrees) up to which two stops serve the same direction. */
    static final double SAME_DIRECTION_DEG = 45.0;
    /** Route_ref overlap below which a same-name stop without shared neighbours is not proposed as the new ref. */
    static final double MIN_ROUTE_REF_OVERLAP = 0.5;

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
        /** Returns whether applying this row changes any tag. */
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
     * Returns the key under which the GTFS stop metadata computed with {@code profile} is cached: the profile id plus
     * a hash of its settings, so that editing the profile (name rules, route exclusions, keys) computes it again.
     */
    public static String metaProfileKey(GtfsOperatorProfile profile) {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(active.toJsonString().getBytes(StandardCharsets.UTF_8));
            return active.getId() + "@" + HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Returns the box in which GTFS stops are compared with the OSM stops of {@code bbox}: grown by
     * {@link #MAX_REF_MATCH_METERS}, so that an OSM stop near the edge still finds its GTFS stop just outside.
     */
    public static BBox gtfsSearchBox(BBox bbox) {
        double latDeg = MAX_REF_MATCH_METERS / 111_320.0;
        double maxAbsLat = Math.min(89.0, Math.max(Math.abs(bbox.minLat()), Math.abs(bbox.maxLat())) + latDeg);
        double lonDeg = MAX_REF_MATCH_METERS / (111_320.0 * Math.cos(Math.toRadians(maxAbsLat)));
        return new BBox(Math.max(-90, bbox.minLat() - latDeg), Math.max(-180, bbox.minLon() - lonDeg),
            Math.min(90, bbox.maxLat() + latDeg), Math.min(180, bbox.maxLon() + lonDeg));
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
        return analyzeFromCache(feedId, profile, bbox, refChangeMaxMeters, StepProgress.NONE);
    }

    /**
     * As {@link #analyzeFromCache(String, GtfsOperatorProfile, BBox, double)}, reporting its progress to
     * {@code progress} with {@link StepProgress#detail}.
     *
     * @param feedId the GTFS feed
     * @param profile the operator profile, or null for the generic one
     * @param bbox the area to compare
     * @param refChangeMaxMeters how far a stop with a new ref may be from the old one
     * @param progress where to report the progress
     * @return the stop changes
     * @throws SQLException if the cache cannot be read
     */
    public static AnalysisResult analyzeFromCache(
        String feedId, GtfsOperatorProfile profile, BBox bbox, double refChangeMaxMeters, StepProgress progress
    ) throws SQLException {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        int parts = 6;
        progress.detail(tr("Cached OSM stops"), 0, parts);
        List<CachedStopRow> osmStops = OsmCacheDb.loadCachedStopsInBbox(bbox);
        progress.detail(tr("GTFS stops"), 1, parts);
        List<GtfsStopRow> gtfsStops = OsmCacheDb.loadGtfsStopsInBbox(feedId, metaProfileKey(active),
            gtfsSearchBox(bbox));
        progress.detail(tr("Directions of the OSM stops"), 2, parts);
        Map<ObjRef, Double> osmBearings = OsmCacheDb.loadOsmStopBearingsInBbox(bbox);
        progress.detail(tr("Neighbouring stops in the OSM routes"), 3, parts);
        Map<ObjRef, Set<String>> osmNeighbors = OsmCacheDb.loadOsmStopNeighborRefsInBbox(feedId, bbox);
        progress.detail(tr("The OSM routes of the stops"), 4, parts);
        Map<ObjRef, Set<String>> osmRoutes = OsmCacheDb.loadOsmStopRouteRefsInBbox(bbox, active.getOperatorTags());
        Map<ObjRef, Set<OsmCacheDb.OtherOperatorRoute>> otherRoutes =
            OsmCacheDb.loadOsmStopOtherOperatorRoutesInBbox(bbox, active.getOperatorTags());
        progress.detail(trn("Comparing {0} OSM stop with {1} GTFS stops",
            "Comparing {0} OSM stops with {1} GTFS stops", osmStops.size(), osmStops.size(), gtfsStops.size()),
            5, parts);
        return analyze(osmStops, gtfsStops, osmBearings, osmNeighbors, osmRoutes, otherRoutes, active,
            refChangeMaxMeters);
    }

    /**
     * As {@link #analyze(List, List, Map, Map, Map, GtfsOperatorProfile, double)}, without knowing which OSM routes
     * the stops are in.
     */
    public static AnalysisResult analyze(
        List<CachedStopRow> osmStops,
        List<GtfsStopRow> allGtfsStops,
        Map<ObjRef, Double> osmBearings,
        Map<ObjRef, Set<String>> osmNeighbors,
        GtfsOperatorProfile profile,
        double refChangeMaxMeters
    ) {
        return analyze(osmStops, allGtfsStops, osmBearings, osmNeighbors, Map.of(), profile, refChangeMaxMeters);
    }

    /**
     * As {@link #analyze(List, List, Map, Map, Map, Map, GtfsOperatorProfile, double)}, without knowing which routes of
     * other operators the stops are in.
     */
    public static AnalysisResult analyze(
        List<CachedStopRow> osmStops,
        List<GtfsStopRow> allGtfsStops,
        Map<ObjRef, Double> osmBearings,
        Map<ObjRef, Set<String>> osmNeighbors,
        Map<ObjRef, Set<String>> osmRoutes,
        GtfsOperatorProfile profile,
        double refChangeMaxMeters
    ) {
        return analyze(osmStops, allGtfsStops, osmBearings, osmNeighbors, osmRoutes, Map.of(), profile,
            refChangeMaxMeters);
    }

    /**
     * Pure in-memory analyzer (directly unit-testable without a database).
     *
     * @param osmStops the cached OSM stops
     * @param allGtfsStops the GTFS stops around them
     * @param osmBearings the travel direction at each OSM stop, from the cached OSM routes
     * @param osmNeighbors the GTFS refs of the stops before and after each OSM stop in the cached OSM routes
     * @param osmRoutes the cached OSM routes of the operator that each OSM stop is in
     * @param otherRoutes the cached OSM routes of other operators that each OSM stop is in: a stop in one is not gone
     * @param profile the operator profile, or null for the generic one
     * @param refChangeMaxMeters how far a stop with a new ref may be from the old one
     * @return the stop changes
     */
    public static AnalysisResult analyze(
        List<CachedStopRow> osmStops,
        List<GtfsStopRow> allGtfsStops,
        Map<ObjRef, Double> osmBearings,
        Map<ObjRef, Set<String>> osmNeighbors,
        Map<ObjRef, Set<String>> osmRoutes,
        Map<ObjRef, Set<OsmCacheDb.OtherOperatorRoute>> otherRoutes,
        GtfsOperatorProfile profile,
        double refChangeMaxMeters
    ) {
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        String opRefKey = active.getOperatorRefKey();
        String opNameKey = active.getStopOperatorNameKey();
        List<String> opNameKeys = active.getStopOperatorNameKeys();
        String routeRefKey = active.getStopRouteRefKey();
        List<String> stopRefKeys = active.getStopRefKeys();
        List<String> primaryKeys = !active.getOperatorRefKeys().isEmpty() ? active.getOperatorRefKeys()
            : List.of(stopRefKeys.isEmpty() ? "ref" : stopRefKeys.get(0));
        StopUpdateTarget target = active.getStopUpdateTarget();

        List<CachedStopRow> eligibleOsm = filterByTarget(osmStops, target);
        // stations, entrances and nodes are no stops: never match them or propose their ref
        List<GtfsStopRow> gtfsStops = allGtfsStops.stream()
            .filter(g -> g.tripCount() != OsmCacheDb.TRIPS_NOT_A_STOP)
            .toList();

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
            } else if (hasPrimaryRef(o, primaryKeys)) {
                unmatchedWithPrimaryRef.add(o);
            }
        }

        List<StopChangeRow> rows = new ArrayList<>();

        // 2. Tag changes on matched stops
        for (CachedStopRow o : eligibleOsm) {
            GtfsStopRow g = matchedGtfsByOsm.get(o.objRef());
            if (g == null || !g.hasMeta()) {
                // without metadata the GTFS name is not normalized and route_ref is unknown: propose nothing
                continue;
            }
            if (g.tripCount() == 0) {
                // still in stops.txt, only no trip calls there in the period the feed covers (a detour, roadworks,
                // a line that was dropped): the stop may well still stand, so nothing is proposed. Only a ref the
                // feed no longer has at all makes a stop disappeared (step 4)
                continue;
            }
            StopChangeRow diff = buildTagChangeRow(o, g, active, primaryKeyOf(o, primaryKeys), allGtfsRefs);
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

        Map<ObjRef, List<RefCandidate>> candidatesByOsm = new LinkedHashMap<>();
        for (CachedStopRow o : eligibleOsm) {
            if (o.lifecycle() != null && !o.lifecycle().isBlank()) {
                continue;
            }
            GtfsStopRow matched = matchedGtfsByOsm.get(o.objRef());
            boolean oldRefDisappeared = matched == null && hasPrimaryRef(o, primaryKeys);
            if (!oldRefDisappeared && matched == null) {
                continue;
            }
            String oRef = primaryRefValue(o, primaryKeyOf(o, primaryKeys));
            Set<String> osmNames = new LinkedHashSet<>();
            String n1 = normalizeNameForMatch(o.tags().get("name"));
            if (!n1.isEmpty()) {
                osmNames.add(n1);
            }
            for (String key : opNameKeys) {
                String n2 = normalizeNameForMatch(o.tags().get(key));
                if (!n2.isEmpty()) {
                    osmNames.add(n2);
                }
            }
            Set<GtfsStopRow> sameName = new LinkedHashSet<>();
            for (String nm : osmNames) {
                sameName.addAll(gtfsByNormName.getOrDefault(nm, List.of()));
            }

            for (GtfsStopRow g : sameName) {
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
                double bDiff = directionDiff(o, matched, g, osmBearings);
                if (Double.isFinite(bDiff) && bDiff >= OPPOSITE_DIRECTION_DEG) {
                    // Opposite direction -> opposite side of the street, not a ref change
                    continue;
                }
                String oRouteRef = readOsmRouteRef(o, routeRefKey);
                double overlap = routeRefJaccard(oRouteRef, g.routeRef());
                int sharedNb = countSharedNeighbors(
                    osmNeighbors == null ? null : osmNeighbors.get(o.objRef()), g.prevRefs(), g.nextRefs());

                if (matched != null) {
                    // The OSM stop's ref is still valid, so g is another stop, never its new ref. Only mention it
                    // when it is known to serve the same direction (otherwise it is usually across the street).
                    boolean sameDir = Double.isFinite(bDiff) && bDiff <= SAME_DIRECTION_DEG;
                    if (!sameDir) {
                        continue;
                    }
                    if (!newRefUnmapped && !(dist <= HIGH_CONFIDENCE_MAX_METERS
                        && Double.isFinite(overlap) && overlap >= 0.5)) {
                        continue;
                    }
                }

                ChangeKind ck = classifyRefChange(
                    oldRefDisappeared, newRefUnmapped, dist, bDiff, overlap, sharedNb);
                candidatesByOsm.computeIfAbsent(o.objRef(), k -> new ArrayList<>()).add(new RefCandidate(
                    ck, o, g, oRef, oRouteRef, dist, bDiff, overlap, sharedNb, oldRefDisappeared, newRefUnmapped,
                    scoreCandidate(ck, dist, overlap, sharedNb)));
            }
        }

        // A new ref goes to one OSM stop only: the stops that compete for the same GTFS stops share them out
        Map<ObjRef, RefCandidate> assigned = assignNewRefs(active.isLeftHandTraffic(), candidatesByOsm.values()
            .stream().flatMap(List::stream).filter(RefCandidate::proposesEdits).toList());
        Set<ObjRef> explainedDisappeared = new HashSet<>();
        for (Map.Entry<ObjRef, List<RefCandidate>> e : candidatesByOsm.entrySet()) {
            RefCandidate chosen = assigned.get(e.getKey());
            if (chosen != null) {
                rows.add(buildRefChangeRow(chosen, active, allGtfsRefs, null));
                explainedDisappeared.add(e.getKey());
                continue;
            }
            RefCandidate best = e.getValue().stream()
                .max(Comparator.comparingDouble(RefCandidate::score)).orElseThrow();
            String extraNote = best.proposesEdits()
                ? tr("GTFS stop {0} fits another OSM stop better", safe(best.gtfs().stopRef())) : null;
            rows.add(buildRefChangeRow(best.asAmbiguous(), active, allGtfsRefs, extraNote));
        }

        // 4. Disappeared stops (that were not already paired with a High/Medium ref-change candidate)
        for (CachedStopRow o : unmatchedWithPrimaryRef) {
            if (explainedDisappeared.contains(o.objRef())) {
                continue;
            }
            String oRef = primaryRefValue(o, primaryKeyOf(o, primaryKeys));
            if (!oRef.isEmpty() && allGtfsRefs.contains(oRef)) {
                // Ref exists in GTFS (just >500 m away) — don't falsely call it disappeared
                continue;
            }
            StopChangeRow gone = buildDisappearedRow(o, active.forStop("", "", o.tags()).get(0), oRef,
                osmRoutes.getOrDefault(o.objRef(), Set.of()), otherRoutes.getOrDefault(o.objRef(), Set.of()),
                tr("{0} not found in the GTFS feed", primaryKeyOf(o, primaryKeys)));
            if (gone != null) {
                rows.add(gone);
            }
        }

        rows.sort(Comparator
            .comparingInt((StopChangeRow r) -> sortOrder(r.kind()))
            .thenComparing(r -> safe(r.osmName()), String.CASE_INSENSITIVE_ORDER)
            .thenComparingLong(r -> r.osmStop().osmId()));

        return new AnalysisResult(rows, eligibleOsm.size(), gtfsStops.size(), opRefKey, opNameKey, routeRefKey);
    }

    /**
     * Returns the travel direction difference between the OSM stop {@code o} and the GTFS stop {@code g}: from the
     * OSM stop's cached routes if known, else from the GTFS stop that {@code o} is matched to, else NaN.
     */
    private static double directionDiff(CachedStopRow o, GtfsStopRow matched, GtfsStopRow g,
        Map<ObjRef, Double> osmBearings) {
        if (!Double.isFinite(g.bearingDeg())) {
            return Double.NaN;
        }
        Double oBearing = osmBearings == null ? null : osmBearings.get(o.objRef());
        if (oBearing != null && Double.isFinite(oBearing)) {
            return angularDiffDeg(oBearing, g.bearingDeg());
        }
        if (matched != null && Double.isFinite(matched.bearingDeg())) {
            return angularDiffDeg(matched.bearingDeg(), g.bearingDeg());
        }
        return Double.NaN;
    }

    /** Where rows of {@code kind} come in the list: the categories of issue, most urgent first. */
    static int sortOrder(ChangeKind kind) {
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

    /**
     * Adds to {@code edits} the {@code name} and {@code name:<Op>} values that bring a stop with {@code tags} in line
     * with the GTFS name. Whether {@code name:<Op>} then comes off is left to
     * {@link GtfsOperatorProfile#completeStopEdit}.
     */
    static void nameEdit(Map<String, String> tags, String opNameKey, String gtfsName, PlatformInName platform,
                         Map<String, String> edits) {
        if (gtfsName.isEmpty()) {
            return;
        }
        String osmName = safe(tags.get("name"));
        String osmOpName = opNameKey.isEmpty() ? "" : safe(tags.get(opNameKey));
        // a stop mapped with the platform number in its name, or in local_ref, stays so, unless the profile says that
        // these change too; else it only decides which way a name goes that changes anyway
        PlatformInName.Split split = platform.split(gtfsName);
        boolean move = split != null && platform.mappedToo();
        String name = gtfsName;
        if (split != null && (move || !osmName.equalsIgnoreCase(gtfsName)
            && (platform.toLocalRef() || osmName.equalsIgnoreCase(split.name())))) {
            name = split.name();
            if (!split.platform().equalsIgnoreCase(safe(tags.get("local_ref")))) {
                edits.put("local_ref", split.platform());
            }
        }
        boolean ownOpName = !osmOpName.isEmpty() && !osmOpName.equals(osmName);
        if (!ownOpName || shouldUpdateBaseName(osmName, osmOpName, name)) {
            edits.put("name", name);
        } else if (move) {
            // a name of its own, which only loses the number
            edits.put("name", platform.nameOnly(osmName));
        }
        if (!osmOpName.isEmpty() || move && !opNameKey.isEmpty()) {
            edits.put(opNameKey, gtfsName);
        }
    }

    /** The current and the proposed values of the tags a row shows, once its edits are complete. */
    private record ShownTags(String osmName, String proposedName, String osmOpName, String proposedOpName,
                             boolean nameChanged, boolean removeRedundantOpName) {

        static ShownTags of(Map<String, String> tags, Map<String, String> edits, String opNameKey,
                            boolean removeRedundantOpName) {
            String osmName = safe(tags.get("name"));
            String osmOpName = opNameKey.isEmpty() ? "" : safe(tags.get(opNameKey));
            String proposedName = TagEdits.after(tags, edits, "name");
            String proposedOpName = opNameKey.isEmpty() ? "" : TagEdits.after(tags, edits, opNameKey);
            return new ShownTags(osmName, proposedName, osmOpName, proposedOpName,
                !proposedName.equals(osmName) || !proposedOpName.equals(osmOpName), removeRedundantOpName);
        }
    }

    /**
     * Returns the route_ref a stop gets: the lines of the GTFS feed, plus the lines of its current route_ref that the
     * profile leaves out of the comparison ({@link GtfsOperatorProfile#isRouteRefExcluded}), such as on-demand lines
     * that the feed does not have.
     */
    static String targetRouteRef(String osmRouteRef, String gtfsRouteRef, GtfsOperatorProfile profile) {
        Set<String> out = new LinkedHashSet<>(parseTokens(gtfsRouteRef));
        for (String line : parseTokens(osmRouteRef)) {
            if (profile.isRouteRefExcluded(line)) {
                out.add(line);
            }
        }
        return String.join(";", out);
    }

    /**
     * Returns the {@code fixme} put on a stop that its operator no longer serves, for a mapper to check whether it is
     * still there: the profile's {@link GtfsOperatorProfile#getDisappearedFixme()}.
     */
    static String disappearedFixme(GtfsOperatorProfile profile) {
        return profile.getDisappearedFixme();
    }

    /**
     * Returns {@code current} without the default fixme of a stop the feed no longer has, when the profile has a
     * text of its own: stops marked before that get the profile's text instead.
     */
    static String withoutDefaultFixme(String current, GtfsOperatorProfile profile) {
        String c = safe(current);
        if (c.isEmpty() || profile.getConfiguredDisappearedFixme().isEmpty()) {
            return c;
        }
        String standard = profile.withDisappearedFixme("").getDisappearedFixme();
        List<String> parts = new ArrayList<>();
        for (String part : c.split(";")) {
            if (!part.trim().equals(standard)) {
                parts.add(part);
            }
        }
        return String.join(";", parts);
    }

    /** Returns {@code current} with {@code fixme} added, keeping a different fixme that is already there. */
    static String withFixme(String current, String fixme) {
        String c = safe(current);
        if (c.isEmpty()) {
            return fixme;
        }
        return c.contains(fixme) ? c : c + ";" + fixme;
    }

    /**
     * Builds the row of a stop that the GTFS feed no longer serves: it gets the {@link #disappearedFixme}, the
     * route_ref of the lines that still call there (none, so it is removed), and loses the tags that the profile
     * removes. A stop with a {@code note} was kept by a mapper, who said why: it is listed without edits. A stop that
     * lines the feed leaves out still serve (on-demand Flex lines) only loses the lines that left. So does a stop
     * that routes of other operators still have: it is not gone, and their lines stay in its route_ref.
     *
     * @param osm the OSM stop
     * @param profile the operator profile
     * @param osmRef the stop's ref
     * @param osmRoutes the OSM routes of the operator that still have the stop
     * @param otherRoutes the OSM routes of other operators that have the stop
     * @param reason why the stop counts as gone
     * @return the row, or null if other lines still serve the stop and nothing changes
     */
    private static StopChangeRow buildDisappearedRow(CachedStopRow osm, GtfsOperatorProfile profile, String osmRef,
                                                     Set<String> osmRoutes,
                                                     Set<OsmCacheDb.OtherOperatorRoute> otherRoutes, String reason) {
        String opNameKey = profile.getStopOperatorNameKey();
        String routeRefKey = profile.getStopRouteRefKey();
        Map<String, String> tags = osm.tags();
        String osmRouteRef = readOsmRouteRef(osm, routeRefKey);
        // the feed has no lines at a stop it no longer has; those it leaves out (on-demand Flex lines) still serve it
        String gtfsRouteRef = targetRouteRef(osmRouteRef, "", profile);
        Set<String> leftOut = new LinkedHashSet<>(parseTokens(gtfsRouteRef));
        // the lines of other operators that call there stay in route_ref
        Set<String> otherRefs = new HashSet<>();
        for (OsmCacheDb.OtherOperatorRoute r : otherRoutes) {
            otherRefs.addAll(parseTokens(r.ref()));
        }
        Set<String> kept = new LinkedHashSet<>();
        for (String line : parseTokens(osmRouteRef)) {
            if (leftOut.contains(line) || otherRefs.contains(line)) {
                kept.add(line);
            }
        }
        gtfsRouteRef = String.join(";", kept);
        boolean stillServed = !leftOut.isEmpty() || !otherRoutes.isEmpty();
        List<String> notes = new ArrayList<>(List.of(reason));
        if (!leftOut.isEmpty()) {
            notes.add(tr("still served by {0}, which the GTFS feed leaves out", String.join(";", leftOut)));
        }
        if (!osmRoutes.isEmpty()) {
            notes.add(tr("still in the OSM routes {0}", String.join(", ", osmRoutes.stream().sorted().toList())));
        }
        if (!otherRoutes.isEmpty()) {
            notes.add(tr("not gone: still in routes of other operators: {0}", String.join(", ", otherRoutes.stream()
                .map(r -> r.label() + " (" + r.operator() + ")").distinct().sorted().toList())));
        }

        Map<String, String> edits = new LinkedHashMap<>();
        boolean removeRedundant = false;
        boolean keptByMapper = !safe(tags.get("note")).isEmpty();
        if (keptByMapper) {
            notes.add(tr("kept by a mapper (see the note)"));
        } else {
            if (!stillServed) {
                edits.put("fixme", withFixme(withoutDefaultFixme(tags.get("fixme"), profile),
                    disappearedFixme(profile)));
            }
            if (!parseTokens(osmRouteRef).equals(parseTokens(gtfsRouteRef))) {
                edits.put(routeRefKey, gtfsRouteRef.isEmpty() ? null : gtfsRouteRef);
            }
            removeRedundant = profile.completeStopEdit(tags, edits);
            if (edits.isEmpty()) {
                // served by lines the feed leaves out (Flex) or by other operators: nothing gone, nothing to do; or
                // it has the fixme already: it is up to a mapper now, who deletes the stop or, if it is still there,
                // leaves it
                return null;
            }
        }
        boolean routeRefChanged = edits.containsKey(routeRefKey);
        if (routeRefChanged) {
            notes.add(gtfsRouteRef.isEmpty() ? tr("{0} emptied", routeRefKey) : tr("{0} changed", routeRefKey));
        }
        if (removeRedundant) {
            notes.add(tr("remove {0} (same as name)", opNameKey));
        }
        ShownTags shown = ShownTags.of(tags, edits, opNameKey, removeRedundant);
        return new StopChangeRow(
            // a stop that other operators still serve is not gone: what changes is only the operator's lines
            otherRoutes.isEmpty() ? ChangeKind.DISAPPEARED : ChangeKind.TAG_CHANGE, osm, null,
            shown.nameChanged(), routeRefChanged, false, removeRedundant,
            shown.osmName(), shown.proposedName(),
            shown.osmOpName(), shown.proposedOpName(),
            osmRouteRef, routeRefChanged ? gtfsRouteRef : osmRouteRef,
            osmRef, "",
            Double.NaN,
            Double.NaN, Double.NaN, 0,
            Collections.unmodifiableMap(TagEdits.toSet(edits)), Collections.unmodifiableSet(TagEdits.toRemove(edits)),
            String.join("; ", notes)
        );
    }

    private static StopChangeRow buildTagChangeRow(
        CachedStopRow osm,
        GtfsStopRow gtfs,
        GtfsOperatorProfile profile,
        String primaryKey,
        Set<String> activeRefs
    ) {
        // one for each operator that calls there
        List<GtfsOperatorProfile> operators = profile.forStop(gtfs.stopId(), "", osm.tags());
        Map<String, String> tags = osm.tags();
        String opNameKey = shownNameKey(tags, operators);
        String routeRefKey = profile.getStopRouteRefKey();
        Map<String, String> edits = new LinkedHashMap<>();

        // 1. name & name:<Op>
        for (GtfsOperatorProfile p : operators) {
            nameEdit(tags, p.getStopOperatorNameKey(), GtfsModels.singleSpaced(gtfs.normalizedName()),
                profile.getPlatformInName(), edits);
        }

        // 2. route_ref:<Op> / route_ref
        String osmRouteRef = readOsmRouteRef(osm, routeRefKey);
        String gtfsRouteRef = targetRouteRef(osmRouteRef, safe(gtfs.routeRef()), profile);
        boolean routeRefChanged = !safe(gtfs.routeRef()).isEmpty()
            && !parseTokens(osmRouteRef).equals(parseTokens(gtfsRouteRef));
        if (routeRefChanged) {
            edits.put(routeRefKey, gtfsRouteRef);
        }

        // 3. ref:<Op> / ref
        String gtfsRef = safe(gtfs.stopRef());
        String osmRef = primaryRefValue(osm, primaryKey);
        String proposedRef = osmRef;
        List<String> changedRefKeys = new ArrayList<>();
        for (GtfsOperatorProfile p : operators) {
            String refKey = refKeyToWrite(p);
            if (!gtfsRef.isEmpty() && !containsToken(tags.get(refKey), gtfsRef)) {
                proposedRef = replaceRefTokens(safe(tags.get(refKey)), gtfsRef, activeRefs);
                edits.put(refKey, proposedRef);
                changedRefKeys.add(refKey);
            }
        }
        boolean refChanged = !changedRefKeys.isEmpty();

        TagEdits.dropNoOps(tags, edits);
        if (TagEdits.onlySpaces(tags, edits)
            && operators.stream().noneMatch(p -> hasRedundantOpName(tags, p.getStopOperatorNameKey()))) {
            return null;
        }
        boolean removeRedundant = profile.completeStopEdit(tags, edits);
        ShownTags shown = ShownTags.of(tags, edits, opNameKey, removeRedundant);

        List<String> notes = new ArrayList<>();
        if (removeRedundant) {
            notes.add(tr("remove {0} (same as name)", opNameKey));
        }
        if (!shown.proposedName().equals(shown.osmName())) {
            notes.add(tr("name changed"));
        }
        if (edits.containsKey("local_ref")) {
            notes.add(tr("platform number {0} in local_ref", safe(edits.get("local_ref"))));
        }
        if (routeRefChanged) {
            notes.add(tr("{0} changed", routeRefKey));
        }
        if (refChanged) {
            notes.add(tr("{0} changed", String.join(", ", changedRefKeys)));
        }

        return new StopChangeRow(
            ChangeKind.TAG_CHANGE, osm, gtfs,
            shown.nameChanged(), routeRefChanged, refChanged, removeRedundant,
            shown.osmName(), shown.proposedName(),
            shown.osmOpName(), shown.proposedOpName(),
            osmRouteRef, routeRefChanged ? gtfsRouteRef : osmRouteRef,
            osmRef, proposedRef,
            haversineMeters(osm.lat(), osm.lon(), gtfs.lat(), gtfs.lon()),
            Double.NaN, routeRefJaccard(osmRouteRef, gtfsRouteRef), 0,
            Collections.unmodifiableMap(TagEdits.toSet(edits)), Collections.unmodifiableSet(TagEdits.toRemove(edits)),
            String.join("; ", notes)
        );
    }

    private static boolean hasRedundantOpName(Map<String, String> tags, String opNameKey) {
        String opName = opNameKey.isEmpty() ? "" : safe(tags.get(opNameKey));
        return !opName.isEmpty() && opName.equals(safe(tags.get("name")));
    }

    /**
     * Returns {@code current} with {@code newRef} added and the refs that are no longer in the GTFS feed dropped, so
     * that the other, still valid refs of a stop with several ({@code 123;456}) are kept.
     */
    static String replaceRefTokens(String current, String newRef, Set<String> activeRefs) {
        Set<String> out = new LinkedHashSet<>();
        for (String token : parseTokens(current)) {
            if (activeRefs.contains(token)) {
                out.add(token);
            }
        }
        out.add(newRef.trim());
        return String.join(";", out);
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

    /**
     * Classifies a same-name GTFS stop near an OSM stop. Only a stop whose own ref left the feed can have a new ref,
     * and only a ref that no other OSM stop carries yet is proposed for it.
     */
    private static ChangeKind classifyRefChange(
        boolean oldRefDisappeared,
        boolean newRefUnmapped,
        double distMeters,
        double bearingDiffDeg,
        double routeRefOverlap,
        int sharedNeighbors
    ) {
        if (!oldRefDisappeared || !newRefUnmapped) {
            return ChangeKind.AMBIGUOUS_TWO_STOPS;
        }
        boolean sameDir = Double.isFinite(bearingDiffDeg) && bearingDiffDeg <= SAME_DIRECTION_DEG;
        boolean overlapHigh = Double.isFinite(routeRefOverlap) && routeRefOverlap >= 0.5;
        // a stop with mostly other lines and no shared neighbour is just another stop of that name
        boolean overlapLow = Double.isFinite(routeRefOverlap) && routeRefOverlap < MIN_ROUTE_REF_OVERLAP;
        if (overlapLow && sharedNeighbors == 0) {
            return ChangeKind.AMBIGUOUS_TWO_STOPS;
        }
        if (distMeters <= HIGH_CONFIDENCE_MAX_METERS
            && (overlapHigh || sharedNeighbors > 0 || (Double.isNaN(routeRefOverlap) && sameDir))) {
            return ChangeKind.LIKELY_REF_CHANGE;
        }
        return ChangeKind.POSSIBLE_REF_CHANGE;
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

    /** A GTFS stop with the same name near an OSM stop, as its new ref or as a second stop. */
    private record RefCandidate(ChangeKind kind, CachedStopRow osm, GtfsStopRow gtfs, String osmRef,
                                String osmRouteRef, double dist, double bearingDiff, double overlap,
                                int sharedNeighbors, boolean oldRefDisappeared, boolean newRefUnmapped, double score) {

        boolean proposesEdits() {
            return kind == ChangeKind.LIKELY_REF_CHANGE || kind == ChangeKind.POSSIBLE_REF_CHANGE;
        }

        RefCandidate asAmbiguous() {
            return new RefCandidate(ChangeKind.AMBIGUOUS_TWO_STOPS, osm, gtfs, osmRef, osmRouteRef, dist, bearingDiff,
                overlap, sharedNeighbors, oldRefDisappeared, newRefUnmapped, score);
        }
    }

    /**
     * Gives each GTFS stop in {@code pool} to one OSM stop at most, and each OSM stop one GTFS stop at most. The OSM
     * stops that compete for the same GTFS stops (the two platforms of a stop whose refs both changed, say) are
     * paired together: as many as can be, then so that each platform is on the side of the street where traffic
     * drives in the direction of its GTFS stop ({@link #wrongSideMetres}), then those whose layout matches that of
     * the GTFS stops best.
     *
     * @param leftHandTraffic whether traffic drives on the left, as the profile says
     * @param pool the candidates that would give an OSM stop a new ref
     * @return the candidate chosen for each OSM stop that gets a new ref
     */
    static Map<ObjRef, RefCandidate> assignNewRefs(boolean leftHandTraffic, List<RefCandidate> pool) {
        Map<ObjRef, List<RefCandidate>> byOsm = new LinkedHashMap<>();
        Map<String, List<RefCandidate>> byGtfs = new HashMap<>();
        for (RefCandidate c : pool) {
            byOsm.computeIfAbsent(c.osm().objRef(), k -> new ArrayList<>()).add(c);
            byGtfs.computeIfAbsent(c.gtfs().stopId(), k -> new ArrayList<>()).add(c);
        }
        Map<ObjRef, RefCandidate> out = new HashMap<>();
        Set<ObjRef> seen = new HashSet<>();
        for (ObjRef start : byOsm.keySet()) {
            if (!seen.add(start)) {
                continue;
            }
            // the OSM stops connected to start through the GTFS stops they could take
            List<ObjRef> osmGroup = new ArrayList<>(List.of(start));
            Set<String> gtfsGroup = new HashSet<>();
            for (int i = 0; i < osmGroup.size(); i++) {
                for (RefCandidate c : byOsm.get(osmGroup.get(i))) {
                    if (gtfsGroup.add(c.gtfs().stopId())) {
                        for (RefCandidate other : byGtfs.get(c.gtfs().stopId())) {
                            if (seen.add(other.osm().objRef())) {
                                osmGroup.add(other.osm().objRef());
                            }
                        }
                    }
                }
            }
            List<List<RefCandidate>> options = osmGroup.stream().map(byOsm::get).toList();
            List<RefCandidate> chosen = osmGroup.size() <= MAX_EXHAUSTIVE_GROUP && gtfsGroup.size() <= MAX_EXHAUSTIVE_GROUP
                ? new Assignment(options, leftHandTraffic).best()
                : greedy(options);
            for (RefCandidate c : chosen) {
                out.put(c.osm().objRef(), c);
            }
        }
        return out;
    }

    /** Largest groups of OSM or GTFS stops that are paired by trying every way. */
    private static final int MAX_EXHAUSTIVE_GROUP = 6;

    /** Pairs the candidates with the best score first, for a group too large to try every way. */
    private static List<RefCandidate> greedy(List<List<RefCandidate>> options) {
        List<RefCandidate> all = new ArrayList<>();
        options.forEach(all::addAll);
        all.sort(Comparator.comparingDouble(RefCandidate::score).reversed());
        Set<ObjRef> osmUsed = new HashSet<>();
        Set<String> gtfsUsed = new HashSet<>();
        List<RefCandidate> out = new ArrayList<>();
        for (RefCandidate c : all) {
            if (!osmUsed.contains(c.osm().objRef()) && !gtfsUsed.contains(c.gtfs().stopId())) {
                osmUsed.add(c.osm().objRef());
                gtfsUsed.add(c.gtfs().stopId());
                out.add(c);
            }
        }
        return out;
    }

    /** Tries every way to pair a small group of OSM stops with GTFS stops. */
    private static final class Assignment {
        private final List<List<RefCandidate>> options;
        private final boolean leftHandTraffic;
        private final RefCandidate[] current;
        private final Set<String> gtfsUsed = new HashSet<>();
        private List<RefCandidate> best = List.of();
        private double bestWrongSide = Double.POSITIVE_INFINITY;
        private double bestCost = Double.POSITIVE_INFINITY;

        Assignment(List<List<RefCandidate>> options, boolean leftHandTraffic) {
            this.options = options;
            this.leftHandTraffic = leftHandTraffic;
            this.current = new RefCandidate[options.size()];
        }

        List<RefCandidate> best() {
            search(0, 0);
            return best;
        }

        private void search(int i, int paired) {
            if (paired + (options.size() - i) < best.size()) {
                return;
            }
            if (i == options.size()) {
                List<RefCandidate> pairs = new ArrayList<>();
                for (RefCandidate c : current) {
                    if (c != null) {
                        pairs.add(c);
                    }
                }
                double wrongSide = wrongSideMetres(pairs, leftHandTraffic);
                double cost = layoutCost(pairs);
                boolean better = pairs.size() != best.size() ? pairs.size() > best.size()
                    : wrongSide != bestWrongSide ? wrongSide < bestWrongSide
                    : cost < bestCost;
                if (better) {
                    best = pairs;
                    bestWrongSide = wrongSide;
                    bestCost = cost;
                }
                return;
            }
            for (RefCandidate c : options.get(i)) {
                if (gtfsUsed.add(c.gtfs().stopId())) {
                    current[i] = c;
                    search(i + 1, paired + 1);
                    gtfsUsed.remove(c.gtfs().stopId());
                }
            }
            current[i] = null;
            search(i + 1, paired);
        }
    }

    /** Sideways distance (metres) below which two platforms count as on the same side: staggered, not facing. */
    static final double SAME_SIDE_TOLERANCE_METERS = 1.0;
    /**
     * How large the sideways distance between two platforms must be, compared with their distance along the street,
     * for them to face each other across it. Platforms far apart along the street are staggered: a bend, or a GTFS
     * direction a few degrees off, already moves one of them sideways by metres.
     */
    static final double FACING_MIN_SIDEWAYS_RATIO = 0.5;

    /**
     * Returns how far platforms in {@code pairs} are on the wrong side of the street, summed over every two of them
     * whose GTFS stops serve opposite directions: with traffic on the right, the platform for one direction lies to
     * the right of the other platform, seen in that direction (on the left with left-hand traffic). Only platforms
     * that face each other count: at least {@link #SAME_SIDE_TOLERANCE_METERS} apart sideways, and sideways at least
     * {@link #FACING_MIN_SIDEWAYS_RATIO} times as far as along the street.
     */
    static double wrongSideMetres(List<RefCandidate> pairs, boolean leftHandTraffic) {
        double wrong = 0;
        for (int i = 0; i < pairs.size(); i++) {
            for (int j = i + 1; j < pairs.size(); j++) {
                RefCandidate a = pairs.get(i);
                RefCandidate b = pairs.get(j);
                double ba = a.gtfs().bearingDeg();
                double bb = b.gtfs().bearingDeg();
                if (!Double.isFinite(ba) || !Double.isFinite(bb) || angularDiffDeg(ba, bb) < OPPOSITE_DIRECTION_DEG) {
                    continue;
                }
                // how far a lies to the right of b, seen in a's direction of travel
                double east = (a.osm().lon() - b.osm().lon()) * 111_320.0 * Math.cos(Math.toRadians(a.osm().lat()));
                double north = (a.osm().lat() - b.osm().lat()) * 111_320.0;
                double right = east * Math.sin(Math.toRadians(ba + 90)) + north * Math.cos(Math.toRadians(ba + 90));
                double along = east * Math.sin(Math.toRadians(ba)) + north * Math.cos(Math.toRadians(ba));
                if (Math.abs(right) < FACING_MIN_SIDEWAYS_RATIO * Math.abs(along)) {
                    // staggered along the street: their sides tell nothing
                    continue;
                }
                double onTrafficSide = leftHandTraffic ? -right : right;
                if (onTrafficSide < -SAME_SIDE_TOLERANCE_METERS) {
                    wrong -= onTrafficSide;
                }
            }
        }
        return wrong;
    }

    /**
     * Returns how badly {@code pairs} fit: GTFS positions are often shifted from the OSM ones by the same offset, so
     * what counts is mostly how each pair differs from the common shift (the OSM platform west of the other should
     * get the GTFS stop west of the other), and a little the shift itself (the nearer stop for a single pair).
     */
    static double layoutCost(List<RefCandidate> pairs) {
        if (pairs.isEmpty()) {
            return 0;
        }
        double metresPerDegLon = 111_320.0 * Math.cos(Math.toRadians(pairs.get(0).osm().lat()));
        double[] dx = new double[pairs.size()];
        double[] dy = new double[pairs.size()];
        double sx = 0;
        double sy = 0;
        for (int i = 0; i < pairs.size(); i++) {
            RefCandidate c = pairs.get(i);
            dx[i] = (c.gtfs().lon() - c.osm().lon()) * metresPerDegLon;
            dy[i] = (c.gtfs().lat() - c.osm().lat()) * 111_320.0;
            sx += dx[i];
            sy += dy[i];
        }
        double tx = sx / pairs.size();
        double ty = sy / pairs.size();
        double cost = 0;
        for (int i = 0; i < pairs.size(); i++) {
            cost += (dx[i] - tx) * (dx[i] - tx) + (dy[i] - ty) * (dy[i] - ty);
        }
        return cost + SHIFT_WEIGHT * pairs.size() * (tx * tx + ty * ty);
    }

    /** How much the common shift between OSM and GTFS positions counts in {@link #layoutCost}. */
    private static final double SHIFT_WEIGHT = 0.1;

    private static StopChangeRow buildRefChangeRow(RefCandidate c, GtfsOperatorProfile profile,
                                                   Set<String> activeRefs, String extraNote) {
        String routeRefKey = profile.getStopRouteRefKey();
        CachedStopRow osm = c.osm();
        GtfsStopRow gtfs = c.gtfs();
        Map<String, String> tags = osm.tags();
        List<GtfsOperatorProfile> operators = profile.forStop(gtfs.stopId(), "", tags);
        String opNameKey = shownNameKey(tags, operators);
        Map<String, String> edits = new LinkedHashMap<>();
        String newRef = safe(gtfs.stopRef());
        boolean proposesEdits = c.proposesEdits();
        boolean refChanged = false;
        boolean routeRefChanged = false;
        String proposedRef = c.osmRef();
        String gtfsRouteRef = targetRouteRef(c.osmRouteRef(), safe(gtfs.routeRef()), profile);
        boolean removeRedundant = false;

        if (proposesEdits) {
            // the stop takes over the GTFS stop's name too
            for (GtfsOperatorProfile p : operators) {
                nameEdit(tags, p.getStopOperatorNameKey(), GtfsModels.singleSpaced(gtfs.normalizedName()),
                    profile.getPlatformInName(), edits);
                if (!newRef.isEmpty()) {
                    proposedRef = replaceRefTokens(safe(tags.get(refKeyToWrite(p))), newRef, activeRefs);
                    edits.put(refKeyToWrite(p), proposedRef);
                    refChanged = true;
                }
            }
            if (tags.containsKey("gtfs:stop_id") && !safe(gtfs.stopId()).isEmpty()) {
                edits.put("gtfs:stop_id", gtfs.stopId());
            }
            if (!safe(gtfs.routeRef()).isEmpty()
                && !parseTokens(c.osmRouteRef()).equals(parseTokens(gtfsRouteRef))) {
                edits.put(routeRefKey, gtfsRouteRef);
                routeRefChanged = true;
            }
            removeRedundant = profile.completeStopEdit(tags, edits);
        }
        ShownTags shown = ShownTags.of(tags, edits, opNameKey, removeRedundant);

        List<String> notes = new ArrayList<>();
        if (extraNote != null) {
            notes.add(extraNote);
        }
        if (!c.oldRefDisappeared()) {
            notes.add(c.newRefUnmapped()
                ? tr("GTFS stop {0} with the same name nearby is not in OSM", newRef)
                : tr("both refs are in the GTFS feed (likely 2 stops)"));
        } else if (c.newRefUnmapped()) {
            notes.add(tr("old ref left the GTFS feed and the new ref is not in OSM"));
        } else {
            notes.add(tr("old ref left the GTFS feed, but another OSM stop already has the new ref"));
        }
        if (Double.isFinite(c.bearingDiff())) {
            notes.add(tr("direction differs by {0}°", Math.round(c.bearingDiff())));
        }
        if (Double.isFinite(c.overlap())) {
            notes.add(tr("route_ref overlap {0}%", Math.round(c.overlap() * 100.0)));
        }
        if (c.sharedNeighbors() > 0) {
            notes.add(trn("{0} shared neighbor", "{0} shared neighbors", c.sharedNeighbors(), c.sharedNeighbors()));
        }
        if (!shown.proposedName().equals(shown.osmName())) {
            notes.add(tr("name changed"));
        }
        if (removeRedundant) {
            notes.add(tr("remove {0} (same as name)", opNameKey));
        }
        if (routeRefChanged) {
            notes.add(tr("{0} changed", routeRefKey));
        }

        return new StopChangeRow(
            c.kind(), osm, gtfs,
            shown.nameChanged(), routeRefChanged, refChanged, removeRedundant,
            shown.osmName(), shown.proposedName(),
            shown.osmOpName(), shown.proposedOpName(),
            c.osmRouteRef(), routeRefChanged ? gtfsRouteRef : c.osmRouteRef(),
            c.osmRef(), proposesEdits ? proposedRef : newRef,
            c.dist(), c.bearingDiff(), c.overlap(), c.sharedNeighbors(),
            Collections.unmodifiableMap(TagEdits.toSet(edits)), Collections.unmodifiableSet(TagEdits.toRemove(edits)),
            String.join("; ", notes)
        );
    }

    /** Returns the key that gets the operator's reference of a stop. */
    private static String refKeyToWrite(GtfsOperatorProfile profile) {
        return profile.getOperatorRefKey().isEmpty() ? "ref" : profile.getOperatorRefKey();
    }

    /** Returns the operator's name key to show for a stop: the first that it has, else the first there is. */
    private static String shownNameKey(Map<String, String> tags, List<GtfsOperatorProfile> operators) {
        return operators.stream().map(GtfsOperatorProfile::getStopOperatorNameKey)
            .filter(k -> !safe(tags.get(k)).isEmpty()).findFirst().orElse(operators.get(0).getStopOperatorNameKey());
    }

    private static boolean hasPrimaryRef(CachedStopRow osm, List<String> primaryKeys) {
        return primaryKeys.stream().anyMatch(k -> !safe(osm.tags().get(k)).isEmpty());
    }

    /** Returns the key with the stop's reference in this feed: the first that the stop has, else the first. */
    private static String primaryKeyOf(CachedStopRow osm, List<String> primaryKeys) {
        return primaryKeys.stream().filter(k -> !safe(osm.tags().get(k)).isEmpty()).findFirst()
            .orElse(primaryKeys.get(0));
    }

    private static String primaryRefValue(CachedStopRow osm, String primaryKey) {
        String v = safe(osm.tags().get(primaryKey));
        if (!v.isEmpty()) {
            return v;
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
