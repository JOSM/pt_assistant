// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.AgencyTags;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsStopRow;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests a feed in which each agency has its own {@code operator} and {@code ref:<operator>}. */
class GtfsAgenciesTest {

    private static final GtfsRoute CONIFERAL_10 = new GtfsRoute("c10", "10", "", 3, "", "", "5");
    private static final GtfsRoute ERSA_10 = new GtfsRoute("e10", "10", "", 3, "", "", "6");

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
    }

    /** Coniferal calls at stops 1 and 2, ERSA at 2 and 3. */
    private static GtfsOperatorProfile cordoba() {
        return GtfsOperatorProfile.GENERIC.asProfileFor("cordoba", "Córdoba", "")
            .withAgencies(Map.of("5", AgencyTags.proposedFor("Coniferal"), "6", AgencyTags.proposedFor("ERSA")))
            .withStopAgencies(Map.of("s1", Set.of("5"), "s2", Set.of("5", "6"), "s3", Set.of("6")));
    }

    private static GtfsLine line(GtfsRoute route) {
        return GtfsLine.groupRoutes(List.of(route), cordoba()).get(0);
    }

    @Test
    void theAgenciesAreSavedWithTheProfileAndASingleOperatorIsSavedAsBefore() throws Exception {
        assertFalse(GtfsOperatorProfile.GENERIC.toJsonString().contains("agencies"));
        assertSame(GtfsOperatorProfile.GENERIC, GtfsOperatorProfile.GENERIC.forRoute(ERSA_10));

        GtfsOperatorProfile read = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            cordoba().withLeftHandTraffic(true).toJsonString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(cordoba().getAgencies(), read.getAgencies());
        assertEquals("ERSA", read.forRoute(ERSA_10).getOperatorTag());
        assertEquals("ref:ERSA", read.forRoute(ERSA_10).getOperatorRefKey());
        assertEquals("name:ERSA", read.forRoute(ERSA_10).getStopOperatorNameKey());
        assertEquals("ref:De_Lijn", AgencyTags.proposedFor("De Lijn").refKey());
    }

    @Test
    void anEmptyCellStandsForTheProfilesOwnValue() {
        GtfsOperatorProfile p = GtfsOperatorProfile.GENERIC
            .withAgencies(Map.of("5", new AgencyTags("Coniferal", "Coniferal", ""), "8", new AgencyTags("TAMSE", "", "")));
        assertEquals(Set.of("5"), p.getAgencies().keySet());
        assertEquals("Coniferal", p.forAgency("5").getOperatorTag());
        assertEquals("", p.forAgency("5").getOperatorRefKey());
        assertSame(p, p.forAgency("8"));
    }

    @Test
    void newRoutesAndTheirMasterGetTheOperatorOfTheirAgency() {
        for (GtfsRoute route : List.of(CONIFERAL_10, ERSA_10)) {
            String operator = route == ERSA_10 ? "ERSA" : "Coniferal";
            DataSet ds = new DataSet();
            GtfsVariant variant = new GtfsVariant(route.getRouteId(), List.of("s1", "s2"), 5, "sh", "B");
            GtfsOsmIntegrator.buildApplyLine(ds, line(route),
                List.of(new GtfsOsmIntegrator.VariantApplySpec(route, variant, null, null, List.of())),
                Map.of(), false, cordoba(), Map.of()).getCommand().executeCommand();
            assertEquals(2, ds.getRelations().size());
            for (Relation r : ds.getRelations()) {
                assertEquals(operator, r.get("operator"));
                assertEquals("10", r.get("ref"));
                // the route_id is no number of the operator
                assertNull(r.get("ref:" + operator));
            }
        }
    }

    @Test
    void theOperatorsNumberOfTheLineGoesInItsOwnKey() {
        String json = cordoba().toJsonString().replaceAll("\"lineIdRegex\"\\s*:\\s*\"\"", "\"lineIdRegex\":\"^[ce](.+)\"");
        GtfsOperatorProfile p;
        try {
            p = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        DataSet ds = new DataSet();
        GtfsVariant variant = new GtfsVariant("e10", List.of("s1", "s2"), 5, "sh", "B");
        GtfsOsmIntegrator.buildApplyLine(ds, GtfsLine.groupRoutes(List.of(ERSA_10), p).get(0),
            List.of(new GtfsOsmIntegrator.VariantApplySpec(ERSA_10, variant, null, null, List.of())),
            Map.of(), false, p, Map.of()).getCommand().executeCommand();
        assertEquals(2, ds.getRelations().size());
        for (Relation r : ds.getRelations()) {
            assertEquals("10", r.get("ref:ERSA"));
            assertNull(r.get("ref:Coniferal"));
        }
    }

    @Test
    void aMasterWithTheOperatorsNumberIsUsedAlthoughTheFeedHasOnlyARouteId() {
        DataSet ds = new DataSet();
        Relation master = new Relation();
        master.put("type", "route_master");
        master.put("route_master", "bus");
        master.put("ref", "10");
        master.put("ref:ERSA", "10");
        ds.addPrimitive(master);
        assertSame(master, GtfsOsmIntegrator.selectRouteMaster(ds, line(ERSA_10), Set.of(), cordoba()));
    }

    @Test
    void aNewStopGetsTheReferenceOfEachOperatorThatCallsThere() {
        Node shared = GtfsOsmIntegrator.newStopNode(new GtfsStop("s2", "77", "B", -31.4, -64.2, ""), "bus", cordoba(), "10");
        assertEquals("Coniferal;ERSA", shared.get("operator"));
        assertEquals("77", shared.get("ref:Coniferal"));
        assertEquals("77", shared.get("ref:ERSA"));
        assertNull(shared.get("ref"));

        Node own = GtfsOsmIntegrator.newStopNode(new GtfsStop("s3", "78", "C", -31.4, -64.2, ""), "bus", cordoba(), "10");
        assertEquals("ERSA", own.get("operator"));
        assertNull(own.get("ref:Coniferal"));

        // who calls there is not known, for example after a restart: the agency of the route
        Node unknown = GtfsOsmIntegrator.newStopNode(new GtfsStop("s9", "79", "D", -31.4, -64.2, ""), "bus", cordoba(),
            "10", "5");
        assertEquals("Coniferal", unknown.get("operator"));
        assertEquals("79", unknown.get("ref:Coniferal"));
    }

    @Test
    void theSameNumberInAnotherTownIsAnotherLine() {
        GtfsLine line = GtfsLine.groupRoutes(List.of(ERSA_10), GtfsOperatorProfile.GENERIC).get(0);
        // the route of the line in OSM stops here, and belongs to somebody
        assertTrue(joinsMaster(line, new LatLon(-31.4005, -64.2), Map.of("operator", "X", "network", "X")));
        assertFalse(joinsMaster(line, new LatLon(-30.4, -64.2), Map.of("operator", "X", "network", "X")));
        assertFalse(joinsMaster(line, new LatLon(-30.4, -64.2), Map.of()));
        // where its routes stop is not loaded: only one that says nothing else is taken for the line
        assertTrue(joinsMaster(line, null, Map.of()));
        assertFalse(joinsMaster(line, null, Map.of("operator", "X")));
        assertFalse(joinsMaster(line, null, Map.of("network", "X")));
    }

    /** Tells whether a new route of the line goes in the route_master with its number whose route stops at a place. */
    private static boolean joinsMaster(GtfsLine line, LatLon osmStop, Map<String, String> tags) {
        DataSet ds = new DataSet();
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        if (osmStop != null) {
            Node platform = new Node(osmStop);
            platform.put("public_transport", "platform");
            ds.addPrimitive(platform);
            route.addMember(new RelationMember("platform", platform));
        }
        ds.addPrimitive(route);
        Relation master = new Relation();
        master.setKeys(tags);
        master.put("type", "route_master");
        master.put("route_master", "bus");
        master.put("ref", "10");
        master.addMember(new RelationMember("", route));
        ds.addPrimitive(master);
        GtfsVariant variant = new GtfsVariant("e10", List.of("s1", "s2"), 5, "sh", "B");
        GtfsOsmIntegrator.buildApplyLine(ds, line,
            List.of(new GtfsOsmIntegrator.VariantApplySpec(ERSA_10, variant, null, null, List.of())),
            Map.of("s1", new GtfsStop("s1", "1", "A", -31.4, -64.2, ""), "s2", new GtfsStop("s2", "2", "B", -31.41, -64.2, "")),
            false, GtfsOperatorProfile.GENERIC, Map.of()).getCommand().executeCommand();
        return master.getMembersCount() == 2;
    }

    @Test
    void theSameNumberOfAnotherOperatorIsAnotherLine() {
        DataSet ds = new DataSet();
        Relation master = new Relation();
        master.put("type", "route_master");
        master.put("route_master", "bus");
        master.put("ref", "10");
        master.put("operator", "ERSA");
        ds.addPrimitive(master);
        assertNull(GtfsOsmIntegrator.selectRouteMaster(ds, line(CONIFERAL_10), Set.of(), cordoba()));
        assertSame(master, GtfsOsmIntegrator.selectRouteMaster(ds, line(ERSA_10), Set.of(), cordoba()));

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("ref", "10");
        route.put("operator", "ERSA");
        assertEquals(GtfsLineIdentity.Verdict.DIFFERENT,
            GtfsLineIdentity.compare(route, "c10", "10", cordoba().forRoute(CONIFERAL_10)));
        assertEquals(GtfsLineIdentity.Verdict.SAME,
            GtfsLineIdentity.compare(route, "e10", "10", cordoba().forRoute(ERSA_10)));
    }

    @Test
    void linesWithTheSameIdStayApartByAgency() {
        // the line id is the number alone, which both have
        GtfsRoute a = new GtfsRoute("10", "10", "", 3, "", "", "5");
        GtfsRoute b = new GtfsRoute("10", "10", "", 3, "", "", "6");
        assertEquals(2, GtfsLine.groupRoutes(List.of(a, b), cordoba()).size());
        assertEquals(1, GtfsLine.groupRoutes(List.of(a, b), GtfsOperatorProfile.GENERIC).size());
    }

    private static CachedStopRow osm(long id, double lon, Map<String, String> tags) {
        return new CachedStopRow("n", id, 1, -31.4, lon, "platform", tags.get("name"), null, null, tags, Instant.now());
    }

    private static GtfsStopRow gtfs(String id, String ref, double lon) {
        return new GtfsStopRow(id, "Stop " + ref, "Stop " + ref, -31.4, lon, ref, "10", 9, Double.NaN, "", "", true);
    }

    @Test
    void aMappedStopGetsTheMissingReferenceAndKeepsThoseOfOthers() {
        List<CachedStopRow> stops = List.of(
            osm(1, -64.21, Map.of("name", "Stop 76", "ref:Coniferal", "76", "ref:ERSA", "5", "route_ref", "10")),
            osm(2, -64.22, Map.of("name", "Stop 77", "ref:Coniferal", "77", "ref:Other", "4", "route_ref", "10")),
            osm(3, -64.23, Map.of("name", "Stop 78", "ref:ERSA", "78", "route_ref", "10")),
            osm(4, -64.29, Map.of("name", "Gone", "ref:ERSA", "99")));
        List<GtfsStopRow> feed = List.of(gtfs("s1", "76", -64.21), gtfs("s2", "77", -64.22), gtfs("s3", "78", -64.23));
        List<StopChangeRow> rows = GtfsStopChangeAnalyzer.analyze(stops, feed, Map.of(), Map.of(), cordoba(), 100).rows();

        StopChangeRow shared = rows.stream().filter(r -> r.osmStop().osmId() == 2).findFirst().orElseThrow();
        assertEquals(Map.of("ref:ERSA", "77"), shared.tagsToSet());
        assertTrue(shared.tagsToRemove().isEmpty());
        assertTrue(rows.stream().noneMatch(r -> r.osmStop().osmId() == 1 || r.osmStop().osmId() == 3), rows.toString());

        StopChangeRow gone = rows.stream().filter(r -> r.osmStop().osmId() == 4).findFirst().orElseThrow();
        assertEquals(GtfsStopChangeAnalyzer.ChangeKind.DISAPPEARED, gone.kind());
        assertTrue(gone.tagsToSet().get("fixme").contains("ERSA"), gone.tagsToSet().toString());
        assertTrue(gone.note().contains("ref:ERSA"), gone.note());
    }

    @Test
    void theTableProposesTagsFromTheNamesAndKeepsWhatWasFilledIn() {
        GtfsProfileEditorDialog.AgencyTableModel table = new GtfsProfileEditorDialog.AgencyTableModel(
            Map.of("6", new AgencyTags("ERSA", "ERSA Urbano", "")), Map.of("5", "Coniferal", "6", "ERSA"));
        table.fill(AgencyTags::proposedFor);
        assertEquals(new AgencyTags("Coniferal", "Coniferal", "ref:Coniferal"), table.agencies().get("5"));
        assertEquals(new AgencyTags("ERSA", "ERSA Urbano", "ref:ERSA"), table.agencies().get("6"));
    }
}
