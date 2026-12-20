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
        int parts = 5;
        progress.detail(tr("Cached OSM stops"), 0, parts);
        List<CachedStopRow> osmStops = OsmCacheDb.loadCachedStopsInBbox(bbox);
        progress.detail(tr("GTFS stops"), 1, parts);
        List<GtfsStopRow> gtfsStops = OsmCacheDb.loadGtfsStopsInBbox(feedId, metaProfileKey(active),
            gtfsSearchBox(bbox));
        progress.detail(tr("Directions of the OSM stops"), 2, parts);
        Map<ObjRef, Double> osmBearings = OsmCacheDb.loadOsmStopBearingsInBbox(bbox);
        progress.detail(tr("Neighbouring stops in the OSM routes"), 3, parts);
        Map<ObjRef, Set<String>> osmNeighbors = OsmCacheDb.loadOsmStopNeighborRefsInBbox(feedId, bbox);
        progress.detail(trn("Comparing {0} OSM stop with {1} GTFS stops",
            "Comparing {0} OSM stops with {1} GTFS stops", osmStops.size(), osmStops.size(), gtfsStops.size()),
            4, parts);
        return analyze(osmStops, gtfsStops, osmBearings, osmNeighbors, active, refChangeMaxMeters);
    }

    /**
     * Pure in-memory analyzer (directly unit-testable without a database).
     */
    public static AnalysisResult analyze(
        List<CachedStopRow> osmStops,
        List<GtfsStopRow> allGtfsStops,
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
            } else if (hasPrimaryRef(o, primaryKey)) {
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
                    tr("In GTFS stops.txt but served by no trip")
                ));
                continue;
            }
            StopChangeRow diff = buildTagChangeRow(o, g, opRefKey, opNameKey, routeRefKey, primaryKey, allGtfsRefs);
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
                double score = scoreCandidate(ck, dist, overlap, sharedNb);
                if (score > bestScore) {
                    bestScore = score;
                    bestCandidate = buildRefChangeRow(
                        ck, o, g, opRefKey, opNameKey, routeRefKey,
                        oRef, oRouteRef, dist, bDiff, overlap, sharedNb,
                        oldRefDisappeared, newRefUnmapped, allGtfsRefs);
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
                tr("{0} not found in the GTFS feed", primaryKey)
            ));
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

    /** What {@link #nameEdit} proposes for {@code name} and {@code name:<Op>}. */
    private record NameEdit(boolean changed, boolean removeRedundantOpName, String osmName, String osmOpName,
                            String proposedName, String proposedOpName) {
    }

    /**
     * Works out the {@code name} and {@code name:<Op>} edits that bring a stop with {@code tags} in line with the
     * GTFS name, adding them to {@code toSet} and {@code toRemove}. {@code name:<Op>} is removed where it would equal
     * {@code name}.
     */
    private static NameEdit nameEdit(Map<String, String> tags, String opNameKey, String gtfsName,
                                     Map<String, String> toSet, Set<String> toRemove) {
        String osmName = safe(tags.get("name"));
        String osmOpName = opNameKey.isEmpty() ? "" : safe(tags.get(opNameKey));
        String proposedName = osmName;
        String proposedOpName = osmOpName;
        boolean changed = false;
        boolean removeRedundant = false;

        if (!opNameKey.isEmpty() && !osmOpName.isEmpty()) {
            if (osmOpName.equals(osmName)) {
                // Already identical -> remove redundant name:<Op>, and update name if GTFS differs
                toRemove.add(opNameKey);
                proposedOpName = "";
                removeRedundant = true;
                changed = true;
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
                    changed = true;
                }
                if (targetName.equals(targetOpName)) {
                    // name and name:<Op> became the same -> remove name:<Op>
                    toRemove.add(opNameKey);
                    proposedOpName = "";
                    removeRedundant = true;
                    changed = true;
                } else if (!targetOpName.equals(osmOpName)) {
                    toSet.put(opNameKey, targetOpName);
                    proposedOpName = targetOpName;
                    changed = true;
                }
            }
        } else if (!gtfsName.isEmpty() && !osmName.equals(gtfsName)) {
            toSet.put("name", gtfsName);
            proposedName = gtfsName;
            changed = true;
        }
        return new NameEdit(changed, removeRedundant, osmName, osmOpName, proposedName, proposedOpName);
    }

    private static StopChangeRow buildTagChangeRow(
        CachedStopRow osm,
        GtfsStopRow gtfs,
        String opRefKey,
        String opNameKey,
        String routeRefKey,
        String primaryKey,
        Set<String> activeRefs
    ) {
        Map<String, String> tags = osm.tags();
        Map<String, String> toSet = new LinkedHashMap<>();
        Set<String> toRemove = new LinkedHashSet<>();

        boolean routeRefChanged = false;
        boolean refChanged = false;

        // 1. name & name:<Op>
        NameEdit names = nameEdit(tags, opNameKey, safe(gtfs.normalizedName()), toSet, toRemove);
        boolean nameChanged = names.changed();
        boolean removeRedundantOpName = names.removeRedundantOpName();
        String osmName = names.osmName();
        String osmOpName = names.osmOpName();
        String proposedName = names.proposedName();
        String proposedOpName = names.proposedOpName();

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
            String refKey = !opRefKey.isEmpty() ? opRefKey : "ref";
            String currentRef = safe(tags.get(refKey));
            if (!containsToken(currentRef, gtfsRef)) {
                String merged = replaceRefTokens(currentRef, gtfsRef, activeRefs);
                toSet.put(refKey, merged);
                proposedRef = merged;
                refChanged = true;
            }
        }

        if (!nameChanged && !routeRefChanged && !refChanged && !removeRedundantOpName) {
            return null;
        }

        List<String> notes = new ArrayList<>();
        if (removeRedundantOpName) {
            notes.add(tr("remove {0} (same as name)", opNameKey));
        }
        if (nameChanged && !removeRedundantOpName) {
            notes.add(tr("name changed"));
        }
        if (routeRefChanged) {
            notes.add(tr("{0} changed", routeRefKey));
        }
        if (refChanged) {
            notes.add(tr("{0} changed", opRefKey.isEmpty() ? "ref" : opRefKey));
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
        boolean overlapDisjoint = Double.isFinite(routeRefOverlap) && routeRefOverlap == 0.0;
        if (overlapDisjoint && sharedNeighbors == 0) {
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

    private static StopChangeRow buildRefChangeRow(
        ChangeKind kind,
        CachedStopRow osm,
        GtfsStopRow gtfs,
        String opRefKey,
        String opNameKey,
        String routeRefKey,
        String osmRef,
        String osmRouteRef,
        double dist,
        double bearingDiffDeg,
        double overlap,
        int sharedNeighbors,
        boolean oldRefDisappeared,
        boolean newRefUnmapped,
        Set<String> activeRefs
    ) {
        Map<String, String> toSet = new LinkedHashMap<>();
        Set<String> toRemove = new LinkedHashSet<>();
        String newRef = safe(gtfs.stopRef());
        boolean proposesEdits = kind == ChangeKind.LIKELY_REF_CHANGE || kind == ChangeKind.POSSIBLE_REF_CHANGE;
        boolean refChanged = false;
        boolean routeRefChanged = false;
        String proposedRef = osmRef;
        String gtfsRouteRef = safe(gtfs.routeRef());
        // the stop takes over the GTFS stop's name too; without edits only the current names are shown
        NameEdit names = proposesEdits
            ? nameEdit(osm.tags(), opNameKey, safe(gtfs.normalizedName()), toSet, toRemove)
            : nameEdit(osm.tags(), opNameKey, "", new LinkedHashMap<>(), new LinkedHashSet<>());

        if (proposesEdits) {
            String refKeyToWrite = !opRefKey.isEmpty() ? opRefKey : "ref";
            if (!newRef.isEmpty()) {
                proposedRef = replaceRefTokens(safe(osm.tags().get(refKeyToWrite)), newRef, activeRefs);
                toSet.put(refKeyToWrite, proposedRef);
                refChanged = true;
            }
            if (osm.tags().containsKey("gtfs:stop_id") && !safe(gtfs.stopId()).isEmpty()) {
                toSet.put("gtfs:stop_id", gtfs.stopId());
            }
            // Also carry over route_ref update if different
            if (!gtfsRouteRef.isEmpty() && !parseTokens(osmRouteRef).equals(parseTokens(gtfsRouteRef))) {
                toSet.put(routeRefKey, gtfsRouteRef);
                routeRefChanged = true;
            }
        }

        List<String> notes = new ArrayList<>();
        if (!oldRefDisappeared) {
            notes.add(newRefUnmapped
                ? tr("GTFS stop {0} with the same name nearby is not in OSM", newRef)
                : tr("both refs are in the GTFS feed (likely 2 stops)"));
        } else if (newRefUnmapped) {
            notes.add(tr("old ref left the GTFS feed and the new ref is not in OSM"));
        } else {
            notes.add(tr("old ref left the GTFS feed, but another OSM stop already has the new ref"));
        }
        if (Double.isFinite(bearingDiffDeg)) {
            notes.add(tr("direction differs by {0}°", Math.round(bearingDiffDeg)));
        }
        if (Double.isFinite(overlap)) {
            notes.add(tr("route_ref overlap {0}%", Math.round(overlap * 100.0)));
        }
        if (sharedNeighbors > 0) {
            notes.add(trn("{0} shared neighbor", "{0} shared neighbors", sharedNeighbors, sharedNeighbors));
        }
        if (proposesEdits && !names.proposedName().equals(names.osmName())) {
            notes.add(tr("name changed"));
        }
        if (routeRefChanged) {
            notes.add(tr("{0} changed", routeRefKey));
        }

        return new StopChangeRow(
            kind, osm, gtfs,
            proposesEdits && names.changed(), routeRefChanged, refChanged,
            proposesEdits && names.removeRedundantOpName(),
            names.osmName(), names.proposedName(),
            names.osmOpName(), names.proposedOpName(),
            osmRouteRef, routeRefChanged ? gtfsRouteRef : osmRouteRef,
            osmRef, proposesEdits ? proposedRef : newRef,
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
