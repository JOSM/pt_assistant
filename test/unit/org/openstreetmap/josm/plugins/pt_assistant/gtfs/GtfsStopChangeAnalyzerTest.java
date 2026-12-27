// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.StopUpdateTarget;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.AnalysisResult;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.ChangeKind;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsStopChangeAnalyzerTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static GtfsOperatorProfile deLijnProfile() {
        return new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), ""
        );
    }

    private static CachedStopRow osmPlatform(long id, double lat, double lon, Map<String, String> tags) {
        return new CachedStopRow("n", id, 1, lat, lon, "platform",
            tags.get("name"), tags.get("ref"), null, tags, Instant.now());
    }

    private static CachedStopRow osmStopPosition(long id, double lat, double lon, Map<String, String> tags) {
        return new CachedStopRow("n", id, 1, lat, lon, "stop_position",
            tags.get("name"), tags.get("ref"), null, tags, Instant.now());
    }

    private static GtfsStopRow gtfsStop(
        String stopId, String ref, String name, double lat, double lon, String routeRef, double bearingDeg
    ) {
        return new GtfsStopRow(stopId, name, name, lat, lon, ref, routeRef, 10, bearingDeg, "", "", true);
    }

    @Test
    void profileOperatorNameKeyAndStopUpdateTargetRoundTrip() throws Exception {
        GtfsOperatorProfile dl = deLijnProfile();
        assertEquals("name:De_Lijn", dl.getStopOperatorNameKey());
        assertEquals(StopUpdateTarget.PLATFORMS, dl.getStopUpdateTarget());

        GtfsOperatorProfile tec = new GtfsOperatorProfile(
            "be-tec", "TEC", "tec:", "TEC", "ref:TEC",
            List.of("ref:TEC", "ref"), null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:TEC", Map.of(), ""
        ).withStopUpdateTarget(StopUpdateTarget.PLATFORMS_OR_STOP_POSITIONS);
        assertEquals("name:TEC", tec.getStopOperatorNameKey());

        GtfsOperatorProfile restored = GtfsOperatorProfile.fromJson(
            new ByteArrayInputStream(tec.toJsonString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(StopUpdateTarget.PLATFORMS_OR_STOP_POSITIONS, restored.getStopUpdateTarget());
        assertEquals("name:TEC", restored.getStopOperatorNameKey());

        assertEquals("", GtfsOperatorProfile.GENERIC.getStopOperatorNameKey());
    }

    @Test
    void removesRedundantOperatorNameWhenEqualOrBecomesEqual() {
        GtfsOperatorProfile dl = deLijnProfile();

        // Case 1: name already equals GTFS, name:De_Lijn was outdated -> becomes equal -> remove name:De_Lijn
        CachedStopRow s1 = osmPlatform(101, 50.8800, 4.7000, Map.of(
            "ref:De_Lijn", "301001",
            "name", "Leuven Station",
            "name:De_Lijn", "Leuven Stat.",
            "route_ref:De_Lijn", "2;3"
        ));
        // Case 2: spelling/abbreviation fix updates both name and name:De_Lijn -> they become equal -> remove name:De_Lijn
        CachedStopRow s2 = osmPlatform(102, 50.8810, 4.7010, Map.of(
            "ref:De_Lijn", "301002",
            "name", "Kerkstr.",
            "name:De_Lijn", "Kerkstr",
            "route_ref:De_Lijn", "3;2" // same set, different order -> no route_ref change
        ));
        // Case 3: distinct local/multi-operator name stays untouched while name:De_Lijn updates
        CachedStopRow s3 = osmPlatform(103, 50.8820, 4.7020, Map.of(
            "ref:De_Lijn", "301003",
            "name", "Brussels Airport",
            "name:De_Lijn", "Zaventem Luchthaven",
            "route_ref:De_Lijn", "272"
        ));

        List<GtfsStopRow> gtfs = List.of(
            gtfsStop("dl:301001", "301001", "Leuven Station", 50.8800, 4.7000, "2;3", 90.0),
            gtfsStop("dl:301002", "301002", "Kerkstraat", 50.8810, 4.7010, "2;3", 90.0),
            gtfsStop("dl:301003", "301003", "Zaventem Luchthaven Perron A", 50.8820, 4.7020, "272;471", 90.0)
        );

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(s1, s2, s3), gtfs, Map.of(), Map.of(), dl, GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);
        assertEquals(3, res.rows().size());

        StopChangeRow r1 = res.rows().stream().filter(r -> r.osmStop().osmId() == 101).findFirst().orElseThrow();
        assertTrue(r1.removeRedundantOpName());
        assertTrue(r1.tagsToRemove().contains("name:De_Lijn"));
        assertFalse(r1.tagsToSet().containsKey("name:De_Lijn"));
        assertFalse(r1.routeRefChanged());

        StopChangeRow r2 = res.rows().stream().filter(r -> r.osmStop().osmId() == 102).findFirst().orElseThrow();
        assertEquals("Kerkstraat", r2.tagsToSet().get("name"));
        assertTrue(r2.removeRedundantOpName());
        assertTrue(r2.tagsToRemove().contains("name:De_Lijn"));
        assertFalse(r2.routeRefChanged());

        StopChangeRow r3 = res.rows().stream().filter(r -> r.osmStop().osmId() == 103).findFirst().orElseThrow();
        assertFalse(r3.removeRedundantOpName());
        assertFalse(r3.tagsToSet().containsKey("name"));
        assertEquals("Zaventem Luchthaven Perron A", r3.tagsToSet().get("name:De_Lijn"));
        assertTrue(r3.routeRefChanged());
        assertEquals("272;471", r3.tagsToSet().get("route_ref:De_Lijn"));
    }

    @Test
    void flagsDisappearedStopsAndIgnoresDisusedLifecycle() {
        GtfsOperatorProfile dl = deLijnProfile();
        CachedStopRow gone = osmPlatform(201, 50.8800, 4.7000, Map.of(
            "ref:De_Lijn", "399999", "name", "Old Stop"
        ));
        CachedStopRow alreadyDisused = new CachedStopRow("n", 202, 1, 50.8805, 4.7005, "platform",
            "Disused Stop", null, "disused:", Map.of("ref:De_Lijn", "399998", "name", "Disused Stop"), Instant.now());

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(gone, alreadyDisused), List.of(), Map.of(), Map.of(), dl, 100.0);
        assertEquals(1, res.rows().size());
        assertEquals(ChangeKind.DISAPPEARED, res.rows().get(0).kind());
        assertEquals(201L, res.rows().get(0).osmStop().osmId());
    }

    @Test
    void distinguishesLikelyRefChangeFromOppositeDirectionAndDisjointRouteRef() {
        GtfsOperatorProfile dl = deLijnProfile();

        // Same name, disappeared old ref, unmapped new ref, ~15m away, same direction (90° vs 95°), matching route_ref
        CachedStopRow oldStop = osmPlatform(301, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "301100", "name", "Kerk", "route_ref:De_Lijn", "1;2"
        ));
        GtfsStopRow newSameDir = gtfsStop("dl:301900", "301900", "Kerk", 50.88010, 4.70010, "1;2", 95.0);
        // Opposite direction stop (270° vs 90°) — should be ignored
        GtfsStopRow oppositeDir = gtfsStop("dl:301901", "301901", "Kerk", 50.88005, 4.70000, "1;2", 270.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(oldStop), List.of(newSameDir, oppositeDir),
            Map.of(new ObjRef("n", 301), 90.0), Map.of(), dl, 100.0);
        assertEquals(1, res.rows().size());
        StopChangeRow row = res.rows().get(0);
        assertEquals(ChangeKind.LIKELY_REF_CHANGE, row.kind());
        assertEquals("301900", row.proposedRef());
        assertEquals("301900", row.tagsToSet().get("ref:De_Lijn"));

        // Now test disjoint route_ref -> AMBIGUOUS_TWO_STOPS (likely 2 separate bays/stops)
        GtfsStopRow disjointLines = gtfsStop("dl:301902", "301902", "Kerk", 50.88010, 4.70010, "5;6", 95.0);
        AnalysisResult res2 = GtfsStopChangeAnalyzer.analyze(
            List.of(oldStop), List.of(disjointLines),
            Map.of(new ObjRef("n", 301), 90.0), Map.of(), dl, 100.0);
        assertTrue(res2.rows().stream().anyMatch(r -> r.kind() == ChangeKind.AMBIGUOUS_TWO_STOPS));
    }

    @Test
    void respectsStopUpdateTargetConfigForStopPositions() {
        CachedStopRow sp = osmStopPosition(401, 50.8800, 4.7000, Map.of(
            "ref:De_Lijn", "301001", "name", "Old Name"
        ));
        GtfsStopRow gtfs = gtfsStop("dl:301001", "301001", "New Name", 50.8800, 4.7000, "1", 90.0);

        // Default PLATFORMS ignores stop_position
        AnalysisResult platformsOnly = GtfsStopChangeAnalyzer.analyze(
            List.of(sp), List.of(gtfs), Map.of(), Map.of(), deLijnProfile(), 100.0);
        assertTrue(platformsOnly.rows().isEmpty());

        // PLATFORMS_OR_STOP_POSITIONS includes stop_position when no nearby platform exists
        AnalysisResult withFallback = GtfsStopChangeAnalyzer.analyze(
            List.of(sp), List.of(gtfs), Map.of(), Map.of(),
            deLijnProfile().withStopUpdateTarget(StopUpdateTarget.PLATFORMS_OR_STOP_POSITIONS), 100.0);
        assertEquals(1, withFallback.rows().size());
        assertEquals("New Name", withFallback.rows().get(0).proposedName());
    }

    @Test
    void tagUpdaterAppliesChangesAndRemovesDuplicateOperatorNameUndoably() {
        GtfsOperatorProfile dl = deLijnProfile();
        DataSet ds = new DataSet();
        Node n = new Node(501, 1);
        n.setCoor(new LatLon(50.8800, 4.7000));
        n.put("highway", "bus_stop");
        n.put("ref:De_Lijn", "301001");
        n.put("name", "Leuven Station");
        n.put("name:De_Lijn", "Leuven Stat.");
        n.put("route_ref:De_Lijn", "2");
        ds.addPrimitive(n);

        CachedStopRow cached = osmPlatform(501, 50.8800, 4.7000, n.getKeys());
        GtfsStopRow gtfs = gtfsStop("dl:301001", "301001", "Leuven Station", 50.8800, 4.7000, "2;3", 90.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(cached), List.of(gtfs), Map.of(), Map.of(), dl, 100.0);
        Command cmd = GtfsStopTagUpdater.buildUpdate(ds, res.rows(), dl).command();
        assertNotNull(cmd);

        assertTrue(cmd.executeCommand());
        assertEquals("Leuven Station", n.get("name"));
        assertNull(n.get("name:De_Lijn"));
        assertEquals("2;3", n.get("route_ref:De_Lijn"));

        cmd.undoCommand();
        assertEquals("Leuven Stat.", n.get("name:De_Lijn"));
        assertEquals("2", n.get("route_ref:De_Lijn"));
    }

    private static GtfsStopRow gtfsStopTrips(String stopId, String ref, String name, double lat, double lon,
        int tripCount, boolean hasMeta) {
        return new GtfsStopRow(stopId, name, name, lat, lon, ref, "1", tripCount, 90.0, "", "", hasMeta);
    }

    private static Node busStop(DataSet ds, long id, Map<String, String> tags) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(50.8800, 4.7000));
        n.setKeys(tags);
        ds.addPrimitive(n);
        return n;
    }

    @Test
    void matchedStopIsNeverProposedTheRefOfAnUnmappedStopAcrossTheStreet() {
        GtfsOperatorProfile dl = deLijnProfile();
        // correctly mapped stop; its twin across the street (same name, same lines) is not in OSM yet
        CachedStopRow mapped = osmPlatform(601, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "301001", "name", "Kerk", "route_ref:De_Lijn", "1;2"));
        GtfsStopRow own = gtfsStop("dl:301001", "301001", "Kerk", 50.88000, 4.70000, "1;2", 90.0);
        GtfsStopRow twin = gtfsStop("dl:301002", "301002", "Kerk", 50.88015, 4.70005, "1;2", 270.0);

        // no OSM bearing (no cached routes): the GTFS directions of the two stops decide
        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(mapped), List.of(own, twin), Map.of(), Map.of(), dl, 100.0);
        assertTrue(res.rows().isEmpty(), res.rows().toString());

        // directions unknown altogether: still never a ref proposal
        GtfsStopRow ownNoDir = gtfsStop("dl:301001", "301001", "Kerk", 50.88000, 4.70000, "1;2", Double.NaN);
        GtfsStopRow twinNoDir = gtfsStop("dl:301002", "301002", "Kerk", 50.88015, 4.70005, "1;2", Double.NaN);
        AnalysisResult res2 = GtfsStopChangeAnalyzer.analyze(
            List.of(mapped), List.of(ownNoDir, twinNoDir), Map.of(), Map.of(), dl, 100.0);
        assertTrue(res2.rows().isEmpty(), res2.rows().toString());
    }

    @Test
    void unmappedSameDirectionStopNextToAMatchedStopIsReportedWithoutEdits() {
        GtfsOperatorProfile dl = deLijnProfile();
        CachedStopRow mapped = osmPlatform(611, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "301001", "name", "Station", "route_ref:De_Lijn", "1;2"));
        GtfsStopRow own = gtfsStop("dl:301001", "301001", "Station", 50.88000, 4.70000, "1;2", 90.0);
        GtfsStopRow otherBay = gtfsStop("dl:301003", "301003", "Station", 50.88000, 4.70030, "3", 92.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(mapped), List.of(own, otherBay), Map.of(), Map.of(), dl, 100.0);
        assertEquals(1, res.rows().size());
        StopChangeRow row = res.rows().get(0);
        assertEquals(ChangeKind.AMBIGUOUS_TWO_STOPS, row.kind());
        assertFalse(row.hasTagEdits());
        assertFalse(row.refChanged());
    }

    @Test
    void oldRefGoneButNewRefAlreadyMappedElsewhereProposesNothing() {
        GtfsOperatorProfile dl = deLijnProfile();
        CachedStopRow stale = osmPlatform(621, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "399999", "name", "Kerk", "route_ref:De_Lijn", "1"));
        CachedStopRow replacement = osmPlatform(622, 50.88010, 4.70010, Map.of(
            "ref:De_Lijn", "301900", "name", "Kerk", "route_ref:De_Lijn", "1"));
        GtfsStopRow newStop = gtfsStop("dl:301900", "301900", "Kerk", 50.88010, 4.70010, "1", 90.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(stale, replacement), List.of(newStop), Map.of(new ObjRef("n", 621), 90.0), Map.of(), dl, 100.0);
        List<StopChangeRow> forStale = res.rows().stream().filter(r -> r.osmStop().osmId() == 621).toList();
        // no new ref; only the fixme of a stop the feed dropped
        assertTrue(forStale.stream().noneMatch(r -> r.tagsToSet().containsKey("ref:De_Lijn")), forStale.toString());
        assertTrue(forStale.stream().anyMatch(r -> r.kind() == ChangeKind.DISAPPEARED));
    }

    @Test
    void refChangeKeepsOtherStillValidRefs() {
        GtfsOperatorProfile dl = deLijnProfile();
        // a stop with two refs: 301500 is still in the feed (but more than 500 m away), 399999 is gone
        CachedStopRow twoRefs = osmPlatform(631, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "399999;301500", "name", "Markt", "route_ref:De_Lijn", "1"));
        GtfsStopRow farOther = gtfsStop("dl:301500", "301500", "Elders", 50.95000, 4.80000, "9", 0.0);
        GtfsStopRow newRef = gtfsStop("dl:301901", "301901", "Markt", 50.88005, 4.70005, "1", 90.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(twoRefs), List.of(farOther, newRef), Map.of(new ObjRef("n", 631), 90.0), Map.of(), dl, 100.0);
        StopChangeRow row = res.rows().stream()
            .filter(r -> r.kind() == ChangeKind.LIKELY_REF_CHANGE).findFirst().orElseThrow();
        assertEquals("301500;301901", row.tagsToSet().get("ref:De_Lijn"));
        assertEquals("301500;301901", GtfsStopChangeAnalyzer.replaceRefTokens("399999;301500", "301901",
            Set.of("301500", "301901")));
        assertEquals("301901", GtfsStopChangeAnalyzer.replaceRefTokens("", "301901", Set.of()));
    }

    @Test
    void unknownTripsStationsAndMissingMetadataAreNotFlagged() {
        GtfsOperatorProfile dl = deLijnProfile();
        CachedStopRow a = osmPlatform(641, 50.8800, 4.7000, Map.of("ref:De_Lijn", "301001", "name", "A",
            "route_ref:De_Lijn", "1"));
        CachedStopRow b = osmPlatform(642, 50.8900, 4.7100, Map.of("ref:De_Lijn", "301002", "name", "Old B"));
        CachedStopRow c = osmPlatform(643, 50.8700, 4.6900, Map.of("ref:De_Lijn", "301003", "name", "C"));

        List<GtfsStopRow> gtfs = List.of(
            // feed without stop_times: trips unknown, not "served by no trip"
            gtfsStopTrips("dl:301001", "301001", "A", 50.8800, 4.7000, OsmCacheDb.TRIPS_UNKNOWN, true),
            // metadata missing: the raw name is not normalized, so no name proposal
            gtfsStopTrips("dl:301002", "301002", "New B", 50.8900, 4.7100, OsmCacheDb.TRIPS_UNKNOWN, false),
            // a parent station that shares the ref: ignored, so C's ref counts as gone
            gtfsStopTrips("dl:S301003", "301003", "C", 50.8700, 4.6900, OsmCacheDb.TRIPS_NOT_A_STOP, true)
        );
        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(a, b, c), gtfs, Map.of(), Map.of(), dl, 100.0);
        assertTrue(res.rows().stream().noneMatch(r -> r.osmStop().osmId() == 641), res.rows().toString());
        assertTrue(res.rows().stream().noneMatch(r -> r.osmStop().osmId() == 642), res.rows().toString());
        assertEquals(List.of(ChangeKind.DISAPPEARED), res.rows().stream()
            .filter(r -> r.osmStop().osmId() == 643).map(StopChangeRow::kind).toList());

        // nor is a stop still in the feed that no trip calls at: it may still stand, in a detour or roadworks
        AnalysisResult res2 = GtfsStopChangeAnalyzer.analyze(List.of(a),
            List.of(gtfsStopTrips("dl:301001", "301001", "A", 50.8800, 4.7000, 0, true)),
            Map.of(), Map.of(), dl, 100.0);
        assertEquals(List.of(), res2.rows());
    }

    @Test
    void metaKeyFollowsProfileSettingsAndSearchBoxCoversMatchRadius() {
        GtfsOperatorProfile dl = deLijnProfile();
        String key = GtfsStopChangeAnalyzer.metaProfileKey(dl);
        assertTrue(key.startsWith("be-delijn@"), key);
        assertEquals(key, GtfsStopChangeAnalyzer.metaProfileKey(deLijnProfile()));
        assertFalse(key.equals(GtfsStopChangeAnalyzer.metaProfileKey(
            dl.withStopOperatorNameKey("name:Other"))));
        // "name" itself is never the operator name key, or every name would be removed as redundant
        assertEquals("name:De_Lijn", dl.withStopOperatorNameKey("name").getStopOperatorNameKey());

        OsmCacheDb.BBox box = new OsmCacheDb.BBox(50.85, 4.65, 50.90, 4.75);
        OsmCacheDb.BBox grown = GtfsStopChangeAnalyzer.gtfsSearchBox(box);
        // a point 490 m north-east of the corner is inside the grown box
        double dLat = 490.0 / 111_320.0;
        double dLon = 490.0 / (111_320.0 * Math.cos(Math.toRadians(50.90)));
        assertTrue(grown.maxLat() >= box.maxLat() + dLat && grown.maxLon() >= box.maxLon() + dLon, grown.toString());
        assertTrue(grown.minLat() <= box.minLat() - dLat && grown.minLon() <= box.minLon() - dLon, grown.toString());
    }

    @Test
    void tagUpdaterMergesRowsOfOneStopAndSkipsConflictsAndOutdatedStops() {
        GtfsOperatorProfile dl = deLijnProfile();
        DataSet ds = new DataSet();
        Map<String, String> tags = Map.of("highway", "bus_stop", "ref:De_Lijn", "301001", "name", "Kerk",
            "route_ref:De_Lijn", "1");
        Node n = busStop(ds, 701, tags);
        CachedStopRow cached = osmPlatform(701, 50.8800, 4.7000, tags);

        StopChangeRow nameRow = row(cached, Map.of("name", "Kerkplein"), Set.of());
        StopChangeRow routeRow = row(cached, Map.of("route_ref:De_Lijn", "1;2"), Set.of());
        GtfsStopTagUpdater.UpdatePlan plan = GtfsStopTagUpdater.buildUpdate(ds, List.of(nameRow, routeRow), dl);
        assertEquals(1, plan.stopsChanged());
        assertTrue(plan.command().executeCommand());
        assertEquals("Kerkplein", n.get("name"));
        assertEquals("1;2", n.get("route_ref:De_Lijn"));
        plan.command().undoCommand();
        assertEquals("Kerk", n.get("name"));

        // two rows proposing different refs for the same stop: skipped
        GtfsStopTagUpdater.UpdatePlan conflict = GtfsStopTagUpdater.buildUpdate(ds, List.of(
            row(cached, Map.of("ref:De_Lijn", "301900"), Set.of()),
            row(cached, Map.of("ref:De_Lijn", "301901"), Set.of())), dl);
        assertNull(conflict.command());
        assertEquals(1, conflict.stopsConflicting());

        // the mapper renamed the stop after the analysis: the cached name edit is not applied
        n.put("name", "Kerk (Noord)");
        GtfsStopTagUpdater.UpdatePlan outdated = GtfsStopTagUpdater.buildUpdate(ds, List.of(nameRow), dl);
        assertNull(outdated.command());
        assertEquals(1, outdated.stopsOutdated());
        // an edit to a tag the mapper did not touch still applies
        GtfsStopTagUpdater.UpdatePlan unaffected = GtfsStopTagUpdater.buildUpdate(ds, List.of(routeRow), dl);
        assertEquals(1, unaffected.stopsChanged());
    }

    @Test
    void tagUpdaterKeepsOperatorNameThatIsNoLongerRedundant() {
        GtfsOperatorProfile dl = deLijnProfile();
        DataSet ds = new DataSet();
        Map<String, String> tags = Map.of("highway", "bus_stop", "name", "Centraal", "name:De_Lijn", "Centraal");
        Node n = busStop(ds, 711, tags);
        CachedStopRow cached = osmPlatform(711, 50.8800, 4.7000, tags);
        StopChangeRow removeOpName = row(cached, Map.of(), Set.of("name:De_Lijn"));

        n.put("name", "Lokaal Plein");
        GtfsStopTagUpdater.UpdatePlan plan = GtfsStopTagUpdater.buildUpdate(ds, List.of(removeOpName), dl);
        assertNull(plan.command());
        assertEquals("Centraal", n.get("name:De_Lijn"));
    }

    @Test
    void refChangeAlsoCarriesTheNameAndRouteRefOfTheNewStop() {
        GtfsOperatorProfile dl = deLijnProfile();
        // the new stop is matched on its name, ignoring case and spaces: the GTFS spelling is taken over
        CachedStopRow oldStop = osmPlatform(801, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "399999", "name", "kerk dorp", "route_ref:De_Lijn", "1"));
        GtfsStopRow renamed = gtfsStop("dl:301950", "301950", "Kerk Dorp", 50.88010, 4.70010, "1;2", 92.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(oldStop), List.of(renamed), Map.of(new ObjRef("n", 801), 90.0), Map.of(), dl, 100.0);
        StopChangeRow row = res.rows().stream()
            .filter(r -> r.kind() == ChangeKind.LIKELY_REF_CHANGE || r.kind() == ChangeKind.POSSIBLE_REF_CHANGE)
            .findFirst().orElseThrow(() -> new AssertionError(res.rows().toString()));
        assertEquals("301950", row.tagsToSet().get("ref:De_Lijn"));
        assertEquals("1;2", row.tagsToSet().get("route_ref:De_Lijn"));
        assertEquals("Kerk Dorp", row.tagsToSet().get("name"));
        assertEquals("Kerk Dorp", row.proposedName());
        assertTrue(row.nameChanged());
    }

    @Test
    void twoPlatformsWhoseRefsLeftTheFeedEachGetTheRefOfTheirOwnSide() {
        // Averbode De Haak: both GTFS stops are some 60 m from both platforms; the western platform takes the
        // western GTFS stop, as their layouts match, not both the nearest one
        CachedStopRow west = osmPlatform(1, 51.0215518, 4.9882837, Map.of(
            "name", "Averbode De Haak", "ref:De_Lijn", "307097", "route_ref:De_Lijn", "31"));
        CachedStopRow east = osmPlatform(2, 51.0216076, 4.9884172, Map.of(
            "name", "Averbode De Haak", "ref:De_Lijn", "304365", "route_ref:De_Lijn", "31"));
        List<GtfsStopRow> gtfs = List.of(
            gtfsStop("dl:310883", "310883", "Averbode De Haak", 51.02204895, 4.98792982, "31", 151.0),
            gtfsStop("dl:310884", "310884", "Averbode De Haak", 51.02212143, 4.98808002, "31", 330.0));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(west, east), gtfs, Map.of(), Map.of(),
            deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);

        assertEquals("310883", refProposedFor(res, 1));
        assertEquals("310884", refProposedFor(res, 2));
    }

    @Test
    void aNewRefIsProposedForOneStopOnlyAndTheOtherIsShownWithoutEdits() {
        CachedStopRow near = osmPlatform(1, 50.8800, 4.7000, Map.of(
            "name", "Kerk", "ref:De_Lijn", "300001", "route_ref:De_Lijn", "2"));
        CachedStopRow far = osmPlatform(2, 50.8802, 4.7000, Map.of(
            "name", "Kerk", "ref:De_Lijn", "300002", "route_ref:De_Lijn", "2"));
        List<GtfsStopRow> gtfs = List.of(gtfsStop("dl:310001", "310001", "Kerk", 50.88005, 4.7000, "2", 90.0));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(near, far), gtfs, Map.of(), Map.of(),
            deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);

        assertEquals("310001", refProposedFor(res, 1));
        StopChangeRow other = res.rows().stream()
            .filter(r -> r.osmStop().osmId() == 2 && r.gtfsStop() != null).findFirst().orElseThrow();
        assertEquals(ChangeKind.AMBIGUOUS_TWO_STOPS, other.kind());
        assertFalse(other.hasTagEdits());
        assertTrue(other.note().contains("310001"));
    }

    @Test
    void aSameNameStopServingMostlyOtherLinesIsNotProposedAsTheNewRef() {
        // a large station: a platform of the same name, but for one line out of eight
        CachedStopRow osm = osmPlatform(1, 51.2017, 4.435397, Map.of(
            "name", "Berchem Station", "ref:De_Lijn", "170057", "route_ref:De_Lijn", "20;21;30;38;298;420;421;422"));
        List<GtfsStopRow> gtfs = List.of(
            gtfsStop("dl:152060", "152060", "Berchem Station", 51.20232391, 4.43563699, "30", 182.0));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(osm), gtfs, Map.of(), Map.of(),
            deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);

        assertTrue(res.rows().stream().noneMatch(r -> r.tagsToSet().containsKey("ref:De_Lijn")));
        assertTrue(res.rows().stream().anyMatch(r -> r.kind() == ChangeKind.AMBIGUOUS_TWO_STOPS));
    }

    @Test
    void completingAStopEditRemovesTheRedundantOperatorNameAndTheProfilesTagsInOnePlace() {
        GtfsOperatorProfile dl = new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), "", Map.of(), List.of("network", "*:wikidata"));
        Map<String, String> tags = Map.of("name", "Kerk", "name:De_Lijn", "Kerk", "network", "DLVB",
            "operator:wikidata", "Q614819", "ref:De_Lijn", "1");

        Map<String, String> edits = new LinkedHashMap<>(Map.of("ref:De_Lijn", "1"));
        assertFalse(dl.completeStopEdit(Map.of("ref:De_Lijn", "1", "network", "DLVB"), edits));
        assertTrue(edits.isEmpty(), "an edit that changes nothing takes no tag off");

        edits = new LinkedHashMap<>(Map.of("ref:De_Lijn", "2"));
        assertTrue(dl.completeStopEdit(tags, edits));
        Map<String, String> expected = new HashMap<>();
        expected.put("ref:De_Lijn", "2");
        expected.put("name:De_Lijn", null);
        expected.put("network", null);
        expected.put("operator:wikidata", null);
        assertEquals(expected, edits);
    }

    @Test
    void eachPlatformGetsTheRefOfTheDirectionThatDrivesOnItsSide() {
        // an east-west street: the southern platform serves eastbound buses when traffic drives on the right. The
        // GTFS positions have the two the other way round, which the layout alone would follow
        CachedStopRow south = osmPlatform(1, 50.88000, 4.70000, Map.of(
            "name", "Dorp", "ref:De_Lijn", "300001", "route_ref:De_Lijn", "2"));
        CachedStopRow north = osmPlatform(2, 50.88015, 4.70000, Map.of(
            "name", "Dorp", "ref:De_Lijn", "300002", "route_ref:De_Lijn", "2"));
        List<GtfsStopRow> gtfs = List.of(
            gtfsStop("dl:310001", "310001", "Dorp", 50.88020, 4.70010, "2", 90.0),
            gtfsStop("dl:310002", "310002", "Dorp", 50.88005, 4.70010, "2", 270.0));

        AnalysisResult right = GtfsStopChangeAnalyzer.analyze(List.of(south, north), gtfs, Map.of(), Map.of(),
            deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);
        assertEquals("310001", refProposedFor(right, 1));
        assertEquals("310002", refProposedFor(right, 2));

        AnalysisResult left = GtfsStopChangeAnalyzer.analyze(List.of(south, north), gtfs, Map.of(), Map.of(),
            deLijnProfile().withLeftHandTraffic(true), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);
        assertEquals("310002", refProposedFor(left, 1));
        assertEquals("310001", refProposedFor(left, 2));
    }

    @Test
    void staggeredPlatformsAreLeftToTheirLayout() {
        // both platforms on one line along the street: their sides tell nothing, the layout decides
        CachedStopRow west = osmPlatform(1, 50.88000, 4.70000, Map.of(
            "name", "Dorp", "ref:De_Lijn", "300001", "route_ref:De_Lijn", "2"));
        CachedStopRow east = osmPlatform(2, 50.88000, 4.70030, Map.of(
            "name", "Dorp", "ref:De_Lijn", "300002", "route_ref:De_Lijn", "2"));
        List<GtfsStopRow> gtfs = List.of(
            gtfsStop("dl:310001", "310001", "Dorp", 50.88010, 4.70032, "2", 90.0),
            gtfsStop("dl:310002", "310002", "Dorp", 50.88010, 4.70002, "2", 270.0));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(west, east), gtfs, Map.of(), Map.of(),
            deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);
        assertEquals("310002", refProposedFor(res, 1));
        assertEquals("310001", refProposedFor(res, 2));
    }

    @Test
    void platformsFarApartAlongTheStreetAreStaggeredEvenIfOneSeemsOnTheWrongSide() {
        // Lokeren Rozenstraat: 100 m apart along a street heading about 43 degrees, while the GTFS directions are
        // 53 and 231 degrees, so the north-eastern platform seems 17 m to the left. The GTFS stop for the
        // north-eastern platform lies within a metre of it: the layout decides, not the sides
        CachedStopRow southWest = osmPlatform(2259730286L, 51.1180072, 4.0185661, Map.of(
            "name", "Lokeren Rozenstraat", "ref:De_Lijn", "203108", "route_ref:De_Lijn", "82"));
        CachedStopRow northEast = osmPlatform(2259730291L, 51.1186621, 4.0195463, Map.of(
            "name", "Lokeren Rozenstraat", "ref:De_Lijn", "202108", "route_ref:De_Lijn", "82"));
        List<GtfsStopRow> gtfs = List.of(
            gtfsStop("dl:212108", "212108", "Lokeren Rozenstraat", 51.11865997, 4.01953983, "82", 53.0),
            gtfsStop("dl:213108", "213108", "Lokeren Rozenstraat", 51.11835098, 4.01843023, "82", 231.0));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(southWest, northEast), gtfs, Map.of(), Map.of(),
            deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);
        assertEquals("212108", refProposedFor(res, 2259730291L));
        assertEquals("213108", refProposedFor(res, 2259730286L));
    }

    @Test
    void aStopTheFeedDroppedGetsAFixmeLosesItsRouteRefAndTheUninterestingTags() {
        GtfsOperatorProfile dl = new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), "", Map.of(), List.of("network", "*:wikidata"));
        String fixme = GtfsStopChangeAnalyzer.disappearedFixme(dl);
        assertEquals("Not served by De Lijn according to its GTFS feed: remove the stop, or keep it and explain why"
            + " in note", fixme);
        CachedStopRow gone = osmPlatform(1, 50.88, 4.70, Map.of("name", "Kerk", "ref:De_Lijn", "399999",
            "route_ref:De_Lijn", "1;2", "route_ref", "71", "network", "DLVB", "operator:wikidata", "Q614819",
            "fixme", "check the shelter"));
        CachedStopRow kept = osmPlatform(2, 50.89, 4.70, Map.of("name", "Plein", "ref:De_Lijn", "399998",
            "route_ref:De_Lijn", "3", "network", "DLVB", "note", "kept for the school buses"));
        // still in stops.txt, but no trip calls there: it may still stand, so it is left alone
        CachedStopRow unserved = osmPlatform(3, 50.90, 4.70, Map.of("name", "Markt", "ref:De_Lijn", "300003",
            "route_ref:De_Lijn", "4"));
        GtfsStopRow unservedGtfs = new GtfsStopRow("dl:300003", "Markt", "Markt", 50.90, 4.70, "300003", "5", 0, 90.0,
            "", "", true);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(gone, kept, unserved), List.of(unservedGtfs), Map.of(),
            Map.of(), Map.of(new ObjRef("n", 1), Set.of("1", "2")), dl, 100.0);

        StopChangeRow r1 = disappeared(res, 1);
        assertEquals(Map.of("fixme", "check the shelter;" + fixme), r1.tagsToSet());
        // route_ref belongs to another operator and stays
        assertEquals(Set.of("route_ref:De_Lijn", "network", "operator:wikidata"), r1.tagsToRemove());
        assertTrue(r1.routeRefChanged());
        assertEquals("", r1.proposedRouteRef());
        assertTrue(r1.note().contains("1, 2"), r1.note());

        StopChangeRow r2 = disappeared(res, 2);
        assertFalse(r2.hasTagEdits(), "a mapper kept it and said why");

        assertTrue(res.rows().stream().noneMatch(r -> r.osmStop().osmId() == 3), res.rows().toString());

        assertEquals("a;b", GtfsStopChangeAnalyzer.withFixme("a;b", "b"));
        assertEquals("b", GtfsStopChangeAnalyzer.withFixme(" ", "b"));
    }

    @Test
    void linesTheFeedLeavesOutStayInRouteRefAndKeepAStopInUse() {
        GtfsOperatorProfile dl = new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), "F\\d+;Flex");
        // only the on-demand line serves it: not gone, so not listed
        CachedStopRow flexOnly = osmPlatform(1, 50.88, 4.70, Map.of("name", "Veld", "ref:De_Lijn", "399990",
            "route_ref:De_Lijn", "Flex"));
        // its regular line left; the on-demand line stays, and so does the stop
        CachedStopRow flexAndLine = osmPlatform(2, 50.89, 4.70, Map.of("name", "Dorp", "ref:De_Lijn", "399991",
            "route_ref:De_Lijn", "12;Flex"));
        // a served stop keeps Flex when its lines change
        CachedStopRow served = osmPlatform(3, 50.90, 4.70, Map.of("name", "Markt", "ref:De_Lijn", "300003",
            "route_ref:De_Lijn", "4;Flex"));
        GtfsStopRow servedGtfs = gtfsStop("dl:300003", "300003", "Markt", 50.90, 4.70, "4;5", 90.0);

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(flexOnly, flexAndLine, served),
            List.of(servedGtfs), Map.of(), Map.of(), dl, 100.0);

        assertTrue(res.rows().stream().noneMatch(r -> r.osmStop().osmId() == 1), res.rows().toString());
        StopChangeRow r2 = disappeared(res, 2);
        assertEquals(Map.of("route_ref:De_Lijn", "Flex"), r2.tagsToSet());
        assertTrue(r2.note().contains("Flex"), r2.note());
        StopChangeRow r3 = res.rows().stream().filter(r -> r.osmStop().osmId() == 3).findFirst().orElseThrow();
        assertEquals("4;5;Flex", r3.tagsToSet().get("route_ref:De_Lijn"));
    }

    @Test
    void aStopThatHasTheFixmeAlreadyIsUpToAMapper() {
        GtfsOperatorProfile dl = deLijnProfile().withDisappearedFixme("Staat er nog een haltepaal?");
        String standard = deLijnProfile().getDisappearedFixme();
        // flagged before: a mapper leaves it if the pole is still there, or deletes it
        CachedStopRow flagged = osmPlatform(1, 50.88, 4.70, Map.of("name", "Kerk", "ref:De_Lijn", "399999",
            "fixme", "Staat er nog een haltepaal?"));
        // flagged before, but a line of the operator is still in its route_ref: that still goes
        CachedStopRow flaggedWithLine = osmPlatform(2, 50.89, 4.70, Map.of("name", "Plein", "ref:De_Lijn", "399998",
            "route_ref:De_Lijn", "3", "fixme", "Staat er nog een haltepaal?"));
        // flagged with the default text before the profile had its own: it gets the profile's
        CachedStopRow flaggedInEnglish = osmPlatform(3, 50.90, 4.70, Map.of("name", "Markt", "ref:De_Lijn",
            "399997", "fixme", "check the shelter;" + standard));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(flagged, flaggedWithLine, flaggedInEnglish),
            List.of(), Map.of(), Map.of(), dl, 100.0);

        assertTrue(res.rows().stream().noneMatch(r -> r.osmStop().osmId() == 1), res.rows().toString());
        assertEquals(Set.of("route_ref:De_Lijn"), disappeared(res, 2).tagsToRemove());
        assertEquals(Map.of("fixme", "check the shelter;Staat er nog een haltepaal?"),
            disappeared(res, 3).tagsToSet());
    }

    @Test
    void aStopThatRoutesOfOtherOperatorsStillHaveIsNotGone() {
        GtfsOperatorProfile dl = deLijnProfile();
        // other operators' routes have it, and so does the operator's own route_ref: only that changes
        CachedStopRow shared = osmPlatform(1, 50.88, 4.70, Map.of("name", "Station", "ref:De_Lijn", "399990",
            "route_ref:De_Lijn", "12;E"));
        // other operators' routes have it, and nothing of the operator is on it: not listed
        CachedStopRow theirs = osmPlatform(2, 50.89, 4.70, Map.of("name", "Markt", "ref:De_Lijn", "399991"));
        // nobody else's: gone
        CachedStopRow gone = osmPlatform(3, 50.90, 4.70, Map.of("name", "Veld", "ref:De_Lijn", "399992"));
        OsmCacheDb.OtherOperatorRoute tecE = new OsmCacheDb.OtherOperatorRoute("E", "E", "TEC");
        Map<ObjRef, Set<OsmCacheDb.OtherOperatorRoute>> others = Map.of(
            new ObjRef("n", 1), Set.of(tecE),
            new ObjRef("n", 2), Set.of(new OsmCacheDb.OtherOperatorRoute("Flixbus Brussel - Parijs", null,
                "Flixbus")));

        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(shared, theirs, gone), List.of(), Map.of(),
            Map.of(), Map.of(), others, dl, 100.0);

        StopChangeRow r1 = res.rows().stream().filter(r -> r.osmStop().osmId() == 1).findFirst().orElseThrow();
        assertEquals(ChangeKind.TAG_CHANGE, r1.kind());
        // the other operator's line stays, and there is no fixme asking to remove the stop
        assertEquals(Map.of("route_ref:De_Lijn", "E"), r1.tagsToSet());
        assertTrue(r1.note().contains("E (TEC)"), r1.note());
        assertTrue(res.rows().stream().noneMatch(r -> r.osmStop().osmId() == 2), res.rows().toString());
        assertTrue(disappeared(res, 3).tagsToSet().containsKey("fixme"));
    }

    private static StopChangeRow disappeared(AnalysisResult res, long osmId) {
        return res.rows().stream().filter(r -> r.osmStop().osmId() == osmId && r.kind() == ChangeKind.DISAPPEARED)
            .findFirst().orElseThrow();
    }

    private static String refProposedFor(AnalysisResult res, long osmId) {
        List<StopChangeRow> rows = res.rows().stream()
            .filter(r -> r.osmStop().osmId() == osmId && r.hasTagEdits()).toList();
        assertEquals(1, rows.size(), "rows with edits for stop " + osmId);
        return rows.get(0).tagsToSet().get("ref:De_Lijn");
    }

    @Test
    void tagUpdaterRemovesTheProfilesStopTagsOnlyFromStopsItChanges() {
        GtfsOperatorProfile dl = new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), "", Map.of(), List.of("network", "*:wikidata"));
        assertEquals(Set.of("network", "operator:wikidata", "network:wikidata"), dl.stopTagsToRemoveAmong(
            List.of("network", "operator:wikidata", "network:wikidata", "wikidata", "name", "network:short")));

        DataSet ds = new DataSet();
        Map<String, String> tags = Map.of("highway", "bus_stop", "ref:De_Lijn", "399999", "name", "Kerk",
            "network", "DLVB", "operator:wikidata", "Q614993", "network:wikidata", "Q1", "wikidata", "Q42");
        Node changed = busStop(ds, 811, tags);
        Node untouched = busStop(ds, 812, Map.of("highway", "bus_stop", "name", "Plein", "network", "DLVB"));
        CachedStopRow cached = osmPlatform(811, 50.8800, 4.7000, tags);

        GtfsStopTagUpdater.UpdatePlan plan = GtfsStopTagUpdater.buildUpdate(ds,
            List.of(row(cached, Map.of("ref:De_Lijn", "301950"), Set.of())), dl);
        assertTrue(plan.command().executeCommand());
        assertEquals("301950", changed.get("ref:De_Lijn"));
        assertNull(changed.get("network"));
        assertNull(changed.get("operator:wikidata"));
        assertNull(changed.get("network:wikidata"));
        assertEquals("Q42", changed.get("wikidata"));
        assertEquals("DLVB", untouched.get("network"));
        plan.command().undoCommand();
        assertEquals("DLVB", changed.get("network"));

        // nothing to change from GTFS: the stop is left as it is, network included
        GtfsStopTagUpdater.UpdatePlan none = GtfsStopTagUpdater.buildUpdate(ds,
            List.of(row(cached, Map.of("ref:De_Lijn", "399999"), Set.of())), dl);
        assertNull(none.command());
        assertEquals("DLVB", changed.get("network"));
    }

    @Test
    void followUpDownloadsOneBoxForStopsCloseTogetherAndSeparateBoxesAlongAStreet() {
        org.openstreetmap.josm.data.osm.BBox stop = new org.openstreetmap.josm.data.osm.BBox(4.7, 50.88);
        java.awt.geom.Rectangle2D box = GtfsStopFollowUp.boxAround(stop, 100.0);
        assertEquals(200.0 / 111_320.0, box.getHeight(), 1e-9);
        assertTrue(box.getWidth() > box.getHeight(), "a degree of longitude is shorter than one of latitude");

        java.awt.geom.Rectangle2D near = GtfsStopFollowUp.boxAround(
            new org.openstreetmap.josm.data.osm.BBox(4.7002, 50.8801), 100.0);
        assertEquals(1, GtfsStopFollowUp.mergeOverlapping(List.of(box, near)).size());

        // stops 150 m apart in a row: the boxes overlap a little, but one box around all would be mostly empty
        java.util.List<java.awt.geom.Rectangle2D> row = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            row.add(GtfsStopFollowUp.boxAround(new org.openstreetmap.josm.data.osm.BBox(
                4.7 + i * 0.0015, 50.88 + i * 0.0010), 100.0));
        }
        assertEquals(5, GtfsStopFollowUp.mergeOverlapping(row).size());
        assertEquals(1, GtfsStopFollowUp.mergeOverlapping(List.of(box)).size());
    }

    @Test
    void stopPositionLayerHasOneLabelledMarkerPerGtfsStopAtTheGtfsPosition() {
        GtfsOperatorProfile dl = deLijnProfile();
        CachedStopRow oldStop = osmPlatform(821, 50.88000, 4.70000, Map.of(
            "ref:De_Lijn", "399999", "name", "Kerk", "route_ref:De_Lijn", "1"));
        GtfsStopRow newStop = gtfsStop("dl:301960", "301960", "Kerk", 50.88010, 4.70010, "1;2", 92.0);
        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(
            List.of(oldStop), List.of(newStop), Map.of(new ObjRef("n", 821), 90.0), Map.of(), dl, 100.0);
        List<StopChangeRow> rows = new java.util.ArrayList<>(res.rows());
        rows.addAll(res.rows()); // the same stop twice gives one marker

        List<org.openstreetmap.josm.data.gpx.WayPoint> points = GtfsStopPositionLayer.waypoints(rows);
        assertEquals(1, points.size(), points.toString());
        org.openstreetmap.josm.data.gpx.WayPoint p = points.get(0);
        assertEquals(50.88010, p.lat(), 1e-9);
        assertEquals(4.70010, p.lon(), 1e-9);
        assertEquals("301960 Kerk", p.getString(org.openstreetmap.josm.data.gpx.GpxConstants.GPX_NAME));
        String desc = p.getString(org.openstreetmap.josm.data.gpx.GpxConstants.GPX_DESC);
        assertTrue(desc.contains("dl:301960") && desc.contains("1;2") && desc.contains("n821"), desc);
    }

    private static StopChangeRow row(CachedStopRow osm, Map<String, String> toSet, Set<String> toRemove) {
        return new StopChangeRow(ChangeKind.TAG_CHANGE, osm, null, false, false, false, false,
            "", "", "", "", "", "", "", "", 0, Double.NaN, Double.NaN, 0, toSet, toRemove, "");
    }

    @Test
    void doubleSpacesGoWithOtherChangesButAreNoChangeOfTheirOwn() {
        CachedStopRow onlySpaces = osmPlatform(1, 50.88, 4.70,
            Map.of("ref:De_Lijn", "301001", "name", "Leuven  Station", "route_ref:De_Lijn", "2"));
        CachedStopRow otherLines = osmPlatform(2, 50.89, 4.71,
            Map.of("ref:De_Lijn", "301002", "name", "Leuven  Markt", "route_ref:De_Lijn", "2"));
        CachedStopRow tidy = osmPlatform(3, 50.90, 4.72,
            Map.of("ref:De_Lijn", "301003", "name", "Leuven Kerk", "route_ref:De_Lijn", "2"));
        AnalysisResult res = GtfsStopChangeAnalyzer.analyze(List.of(onlySpaces, otherLines, tidy), List.of(
            gtfsStop("dl:301001", "301001", "Leuven Station", 50.88, 4.70, "2", 90.0),
            gtfsStop("dl:301002", "301002", "Leuven Markt", 50.89, 4.71, "2;3", 90.0),
            // also a name that was cached with its double spaces
            gtfsStop("dl:301003", "301003", "Leuven  Kerk", 50.90, 4.72, "2", 90.0)
        ), Map.of(), Map.of(), deLijnProfile(), GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS);

        assertEquals(List.of(2L), res.rows().stream().map(r -> r.osmStop().osmId()).toList());
        assertEquals("Leuven Markt", res.rows().get(0).tagsToSet().get("name"));
    }
}
