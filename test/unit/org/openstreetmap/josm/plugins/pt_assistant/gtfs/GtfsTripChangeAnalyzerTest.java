// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.AnalysisResult;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.ChangeKind;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.GtfsStopKey;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.GtfsVariantInput;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.TripChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedRouteRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedRouteStopMember;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsTripChangeAnalyzerTest {

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
    }

    private static GtfsOperatorProfile deLijn() {
        return new GtfsOperatorProfile(
            "be-delijn", "De Lijn", "gr:delijn:", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn", "gtfs:stop_id", "ref"),
            null, Map.of(), GtfsNameConverter.IDENTITY,
            50.0, "route_ref:De_Lijn", Map.of("highway", "bus_stop"), ""
        );
    }

    private static CachedRouteRow osmRoute(long id, String ref, String operator, String shapeId, List<String> stopRefs) {
        List<CachedRouteStopMember> members = new ArrayList<>();
        for (int i = 0; i < stopRefs.size(); i++) {
            String sr = stopRefs.get(i);
            members.add(new CachedRouteStopMember(
                i + 1, "n", 1000L + i, "platform", "Stop " + sr, 50.88 + i * 0.001, 4.70,
                Map.of("ref:De_Lijn", sr, "name", "Stop " + sr)));
        }
        String from = stopRefs.isEmpty() ? "" : "Stop " + stopRefs.get(0);
        String to = stopRefs.isEmpty() ? "" : "Stop " + stopRefs.get(stopRefs.size() - 1);
        Map<String, String> tags = new java.util.LinkedHashMap<>();
        tags.put("type", "route");
        tags.put("route", "bus");
        tags.put("ref", ref);
        tags.put("operator", operator);
        tags.put("from", from);
        tags.put("to", to);
        tags.put("name", "Bus " + ref + ": " + from + " => " + to);
        tags.put("gtfs:route_id", "gr:delijn:3001");
        if (shapeId != null && !shapeId.isEmpty()) {
            tags.put("gtfs:shape_id", shapeId);
        }
        return new CachedRouteRow(id, 1, tags.get("name"), ref, "bus", from, to, operator, "DLVB",
            tags.get("gtfs:route_id"), shapeId, tags, Instant.now(), null, Map.of(), members);
    }

    private static GtfsVariantInput gtfsVariant(
        String routeId, String shortName, String shapeId, int trips, boolean temporary, List<String> stopRefs
    ) {
        GtfsRoute r = new GtfsRoute(routeId, shortName, "", 3, "", "");
        List<String> stopIds = stopRefs.stream().map(s -> "dl:" + s).toList();
        GtfsVariant v = new GtfsVariant(routeId, stopIds, trips, shapeId, "Stop " + stopRefs.get(stopRefs.size() - 1));
        List<GtfsStopKey> keys = stopRefs.stream()
            .map(s -> new GtfsStopKey("dl:" + s, s, "Stop " + s)).toList();
        return new GtfsVariantInput(r, v, keys, temporary, "");
    }

    @Test
    void reusesDedicatedShorterOsmRelationAcrossVariantsWithSameStopSequence() {
        GtfsOperatorProfile dl = deLijn();
        CachedRouteRow fullOsm = osmRoute(10, "2", "De Lijn", "sh-full", List.of("1", "2", "3", "4"));
        CachedRouteRow shortOsm = osmRoute(11, "2", "De Lijn", "sh-short-a", List.of("2", "3"));

        GtfsVariantInput fullGtfs = gtfsVariant("gr:delijn:3001", "2", "sh-full", 40, false, List.of("1", "2", "3", "4"));
        GtfsVariantInput shortA = gtfsVariant("gr:delijn:3001", "2", "sh-short-a", 15, false, List.of("2", "3"));
        GtfsVariantInput shortB = gtfsVariant("gr:delijn:3001", "2", "sh-short-b", 10, false, List.of("2", "3"));

        AnalysisResult res = GtfsTripChangeAnalyzer.analyze(
            List.of(fullOsm, shortOsm), List.of(fullGtfs, shortA, shortB), dl);

        // Neither shortA nor shortB should be flagged as UNMAPPED_VARIANT; shortOsm covers both!
        assertFalse(res.rows().stream().anyMatch(r -> r.kind() == ChangeKind.UNMAPPED_VARIANT));
        TripChangeRow shortRow = res.rows().stream()
            .filter(r -> r.osmRoute() != null && r.osmRoute().osmId() == 11L).findFirst().orElseThrow();
        assertEquals(ChangeKind.SUBVARIANTS_CHANGED, shortRow.kind());
        assertEquals(1, shortRow.coveredSubVariants().size());
        assertEquals("sh-short-b", shortRow.coveredSubVariants().get(0).variantKey());
    }

    @Test
    void rollsUpContiguousShorterSubVariantUnderLongestCoveringRoute() {
        GtfsOperatorProfile dl = deLijn();
        CachedRouteRow fullOsm = osmRoute(20, "2", "De Lijn", "sh-full", List.of("1", "2", "3", "4"));

        GtfsVariantInput fullGtfs = gtfsVariant("gr:delijn:3001", "2", "sh-full", 40, false, List.of("1", "2", "3", "4"));
        GtfsVariantInput subGtfs = gtfsVariant("gr:delijn:3001", "2", "sh-sub", 12, false, List.of("2", "3"));

        AnalysisResult res = GtfsTripChangeAnalyzer.analyze(
            List.of(fullOsm), List.of(fullGtfs, subGtfs), dl);

        assertEquals(1, res.rows().size());
        TripChangeRow row = res.rows().get(0);
        assertEquals(ChangeKind.SUBVARIANTS_CHANGED, row.kind());
        assertEquals(1, row.coveredSubVariants().size());
        assertTrue(row.tagsToSet().containsKey("gtfs:shape_id:1"));
    }

    @Test
    void separatesOutboundAndInboundDirectionsAndDetectsStopDiffs() {
        GtfsOperatorProfile dl = deLijn();
        CachedRouteRow outboundOsm = osmRoute(30, "2", "De Lijn", "sh-out-old", List.of("1", "2", "3", "4"));
        CachedRouteRow inboundOsm = osmRoute(31, "2", "De Lijn", "sh-in", List.of("4", "3", "2", "1"));

        // Outbound changed stop 3 -> 99
        GtfsVariantInput outboundGtfs = gtfsVariant("gr:delijn:3001", "2", "sh-out-new", 30, false, List.of("1", "2", "99", "4"));
        GtfsVariantInput inboundGtfs = gtfsVariant("gr:delijn:3001", "2", "sh-in", 30, false, List.of("4", "3", "2", "1"));

        AnalysisResult res = GtfsTripChangeAnalyzer.analyze(
            List.of(outboundOsm, inboundOsm), List.of(outboundGtfs, inboundGtfs), dl);

        // Inbound is an exact match with no tag diffs -> 0 rows for inbound; outbound has 1 STOPS_CHANGED row
        assertEquals(1, res.rows().size());
        TripChangeRow outRow = res.rows().get(0);
        assertEquals(30L, outRow.osmRoute().osmId());
        assertEquals(ChangeKind.STOPS_CHANGED, outRow.kind());
        assertEquals(1, outRow.addedStops());
        assertEquals(1, outRow.removedStops());
        assertEquals(0, outRow.reorderedStops());
    }

    @Test
    void flagsTemporaryVariantsSeparatelyAndIgnoresOtherOperatorRoutes() {
        GtfsOperatorProfile dl = deLijn();
        // Other operator (NMBS) route with no gtfs:route_id should not be flagged as disappeared
        CachedRouteRow nmbs = new CachedRouteRow(40, 1, "IC 1", "IC1", "train", "A", "B", "NMBS", "",
            "", "", Map.of("type", "route", "route", "train", "operator", "NMBS", "ref", "IC1"),
            Instant.now(), null, Map.of(), List.of());
        CachedRouteRow goneDeLijn = osmRoute(41, "99", "De Lijn", "sh-old", List.of("1", "2"));

        GtfsVariantInput tempDetour = gtfsVariant("gr:delijn:3001", "2", "sh-roadworks", 5, true, List.of("1", "99", "4"));

        AnalysisResult res = GtfsTripChangeAnalyzer.analyze(
            List.of(nmbs, goneDeLijn), List.of(tempDetour), dl);

        assertEquals(1, res.temporaryVariantsHidden());
        assertTrue(res.rows().stream().noneMatch(r -> r.osmRoute() != null && r.osmRoute().osmId() == 40L));
        assertTrue(res.rows().stream().anyMatch(r -> r.kind() == ChangeKind.DISAPPEARED_ROUTE
            && r.osmRoute().osmId() == 41L));
        assertTrue(res.rows().stream().anyMatch(r -> r.kind() == ChangeKind.UNMAPPED_VARIANT && r.temporary()));
    }

    @Test
    void tagUpdaterAppliesUndoablyAndSkipsStaleRelations() {
        GtfsOperatorProfile dl = deLijn();
        CachedRouteRow cached = osmRoute(50, "2", "De Lijn", "sh-old", List.of("1", "2", "3"));
        GtfsVariantInput gtfs = gtfsVariant("gr:delijn:3001", "2", "sh-new", 20, false, List.of("1", "2", "3"));

        AnalysisResult res = GtfsTripChangeAnalyzer.analyze(List.of(cached), List.of(gtfs), dl);
        assertEquals(1, res.rows().size());
        assertEquals(ChangeKind.TAGS_CHANGED, res.rows().get(0).kind());

        // Matching layer state -> applies cleanly and is undoable
        DataSet ds = new DataSet();
        Relation rel = new Relation(50, 1);
        cached.tags().forEach(rel::put);
        ds.addPrimitive(rel);

        GtfsTripTagUpdater.BuildResult built = GtfsTripTagUpdater.buildUpdateCommand(ds, res.rows());
        assertNotNull(built.command());
        assertEquals(0, built.skippedStale());
        assertTrue(built.command().executeCommand());
        assertEquals("sh-new", rel.get("gtfs:shape_id"));
        built.command().undoCommand();
        assertEquals("sh-old", rel.get("gtfs:shape_id"));

        // Diverged layer state -> skipped safely
        rel.put("gtfs:shape_id", "sh-manual-edit");
        GtfsTripTagUpdater.BuildResult stale = GtfsTripTagUpdater.buildUpdateCommand(ds, res.rows());
        assertNull(stale.command());
        assertEquals(1, stale.skippedStale());
    }

    @Test
    void loadChoicesDialogDefaultsAllSelectedAndRemembersOnlyWhenTicked() {
        GtfsLoadChoicesDialog.LoadChoices def = GtfsLoadChoicesDialog.loadInitialChoices();
        assertTrue(def.loadOsm());
        assertTrue(def.loadGpx());
        assertTrue(def.createReference());
        assertTrue(def.applyOsm());
        assertTrue(def.selectOsm());
        assertFalse(def.remember());

        // Persist custom subset with remember=true
        GtfsLoadChoicesDialog.persistChoices(new GtfsLoadChoicesDialog.LoadChoices(
            true, false, true, false, false, true));
        GtfsLoadChoicesDialog.LoadChoices remembered = GtfsLoadChoicesDialog.loadInitialChoices();
        assertTrue(remembered.loadOsm());
        assertFalse(remembered.loadGpx());
        assertTrue(remembered.createReference());
        assertFalse(remembered.applyOsm());
        assertFalse(remembered.selectOsm());
        assertTrue(remembered.remember());

        // Unticking remember reverts next open back to all selected
        GtfsLoadChoicesDialog.persistChoices(new GtfsLoadChoicesDialog.LoadChoices(
            false, true, false, false, false, false));
        GtfsLoadChoicesDialog.LoadChoices reset = GtfsLoadChoicesDialog.loadInitialChoices();
        assertTrue(reset.loadOsm());
        assertTrue(reset.loadGpx());
        assertTrue(reset.createReference());
        assertTrue(reset.applyOsm());
        assertTrue(reset.selectOsm());
        assertFalse(reset.remember());
    }
}
