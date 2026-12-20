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
        return new GtfsStopRow(stopId, name, name, lat, lon, ref, routeRef, 10, bearingDeg, "", "");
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
        Command cmd = GtfsStopTagUpdater.buildUpdateCommand(ds, res.rows(), dl);
        assertNotNull(cmd);

        assertTrue(cmd.executeCommand());
        assertEquals("Leuven Station", n.get("name"));
        assertNull(n.get("name:De_Lijn"));
        assertEquals("2;3", n.get("route_ref:De_Lijn"));

        cmd.undoCommand();
        assertEquals("Leuven Stat.", n.get("name:De_Lijn"));
        assertEquals("2", n.get("route_ref:De_Lijn"));
    }
}
