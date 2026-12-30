// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsEngineTest {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @Test
    void loadsRoutesPatternsStopsShapesAndSchedulesFromParquet() throws Exception {
        createSampleParquetFeed(tempDir);

        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);
        List<GtfsRoute> routes = feed.loadRoutes();
        assertEquals(1, routes.size());
        assertEquals("3", routes.get(0).getShortName());
        assertEquals("tram", routes.get(0).getOsmRouteType());

        List<GtfsVariant> allPatterns = feed.loadStopPatterns(List.of("r1"), false, 1);
        assertEquals(2, allPatterns.size());

        // Shorter sub-variant (s1, s2) is contiguous part of (s1, s2, s3) so dropShorter=true keeps only the full variant.
        List<GtfsVariant> fullOnly = feed.loadStopPatterns(List.of("r1"), true, 1);
        // ... which keeps the shorter one with it, for the gtfs:shape_id:1 tag of its route
        assertEquals(List.of(List.of("s1", "s2")), fullOnly.stream().flatMap(v -> v.getSubVariants().stream())
            .map(GtfsVariant::getStopIds).collect(java.util.stream.Collectors.toList()));
        assertTrue(allPatterns.stream().allMatch(v -> v.getSubVariants().isEmpty()));
        assertEquals(1, fullOnly.size());
        assertEquals(List.of("s1", "s2", "s3"), fullOnly.get(0).getStopIds());
        assertEquals(2, fullOnly.get(0).getTripCount());
        assertEquals(List.of("t1", "t2"), fullOnly.get(0).getTripIds());
        assertEquals("sh1", fullOnly.get(0).getShapeId());

        Map<String, GtfsStop> stops = feed.loadStops(fullOnly.get(0).getStopIds());
        assertEquals(3, stops.size());
        assertEquals("101", stops.get("s1").getEffectiveRef());

        Map<String, List<GtfsShapePoint>> shapes = feed.loadShapes(List.of("sh1"));
        assertEquals(4, shapes.get("sh1").size());
        assertEquals(Map.of("sh1", Set.of("r1")), feed.loadRouteIdsForShapes(List.of("sh1", "unknown")));

        List<GtfsVariantSchedule> schedules = feed.loadSchedules(List.of("r1"), fullOnly);
        assertEquals(1, schedules.size());
        // First trip starts at 08:00, last trip finishes at 09:20.
        assertEquals("Mo-Fr 08:00-09:20", schedules.get(0).getOpeningHours());
        // Only 2 trips/day (< 4 trips), so interval is omitted.
        assertEquals("", schedules.get(0).getInterval());
        assertEquals("00:20", schedules.get(0).getDuration());
        assertTrue(schedules.get(0).getDistanceKm() > 2.0);
        assertEquals(5, schedules.get(0).getActiveDates());

        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC;
        var line = GtfsModels.GtfsLine.groupRoutes(routes, profile).get(0);
        var capture = GtfsReferenceCapture.capture(feed, GtfsParquetCache.referenceFeedId(tempDir, tempDir),
            "sample", profile, line, List.of(new GtfsReferenceCapture.Selection(routes.get(0), fullOnly.get(0),
                schedules.get(0), 123)));
        assertEquals(List.of("t1", "t2"), capture.entries().get(0).tripIds());
        assertEquals(123, capture.entries().get(0).relationId());
        assertEquals(3, capture.stops().size());
        assertEquals(4, capture.entries().get(0).shape().size());
        assertTrue(capture.entries().get(0).serviceSummary().contains("Mo-Fr 08:00-09:20"));

        // Interval is omitted for 3 trips/day and populated once there are >= 4 trips/day.
        java.time.LocalDate mon = java.time.LocalDate.of(2026, 12, 7);
        assertEquals("", GtfsScheduleAnalyzer.computeAverageInterval(Map.of(mon, List.of(8 * 3600, 9 * 3600, 10 * 3600))));
        assertEquals("01:00", GtfsScheduleAnalyzer.computeAverageInterval(
            Map.of(mon, List.of(8 * 3600, 9 * 3600, 10 * 3600, 11 * 3600))));

        GpxData gpx = GtfsGpxBuilder.buildGpxData(
            routes.get(0), fullOnly.get(0), shapes.get("sh1"), stops, "test");
        assertEquals(1, gpx.getTracks().size());
        assertEquals(2, gpx.getWaypoints().size());
    }

    @Test
    void rejectsPathTraversalAndEscapesLikeWildcardsInRawTableQuery() throws Exception {
        Path subDir = tempDir.resolve("feed");
        Files.createDirectories(subDir);
        createSampleParquetFeed(subDir);
        // Put a decoy parquet outside the feed directory to ensure traversal is blocked.
        Files.copy(subDir.resolve("stops.parquet"), tempDir.resolve("secret.parquet"));

        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(subDir);
        assertFalse(feed.hasTable("../secret"));
        assertTrue(feed.queryRawTable("../secret", null, null, null, 10).getRows().isEmpty());

        // Case-insensitive filterColumn works.
        var filtered = feed.queryRawTable("stops", "STOP_ID", "s2", null, 10);
        assertEquals(1, filtered.getRows().size());

        // LIKE wildcards '%' and '_' are matched literally, not as wildcards.
        assertTrue(feed.queryRawTable("stops", null, null, "%", 10).getRows().isEmpty());
        assertTrue(feed.queryRawTable("stops", null, null, "s_", 10).getRows().isEmpty());

        assertEquals("", DuckDbBridge.escapeSqlString(null));
        assertEquals("a\\%b\\_c\\\\d", DuckDbBridge.escapeLikePattern("a%b_c\\d"));
    }

    @Test
    void matchesRelationsByShapeIdAndLcsAndAppliesUpdatePreservingWays() {
        DataSet ds = new DataSet();
        Node p1 = new Node(new LatLon(51.21, 4.40));
        p1.setOsmId(1001, 1);
        p1.put("public_transport", "platform");
        p1.put("ref:De_Lijn", "101");
        Node p2 = new Node(new LatLon(51.22, 4.41));
        p2.setOsmId(1002, 1);
        p2.put("public_transport", "platform");
        p2.put("ref:De_Lijn", "102");
        ds.addPrimitive(p1);
        ds.addPrimitive(p2);

        Way road = new Way();
        road.addNode(p1);
        road.addNode(p2);
        ds.addPrimitive(road);

        Relation existing = new Relation();
        existing.setOsmId(5001, 1);
        existing.put("type", "route");
        existing.put("route", "tram");
        existing.addMember(new RelationMember("platform", p1));
        existing.addMember(new RelationMember("platform", p2));
        existing.addMember(new RelationMember("", road));
        ds.addPrimitive(existing);

        GtfsRoute route = new GtfsRoute("r1", "3", "Zwijndrecht - Merksem", 0, "00AAFF");
        GtfsVariant variant = new GtfsVariant("r1", List.of("s1", "s2", "s3"), 10, "sh1", "Merksem");
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "101", "Stop 1", 51.21, 4.40),
            "s2", new GtfsStop("s2", "102", "Stop 2", 51.22, 4.41),
            "s3", new GtfsStop("s3", "103", "Stop 3", 51.23, 4.42)
        );

        List<PlatformKey> keys = List.of(
            new PlatformKey(OsmPrimitiveType.NODE, 1001),
            new PlatformKey(OsmPrimitiveType.NODE, 1002)
        );
        int[] matches = GtfsRouteMatcher.matchRoutes(List.of(variant), List.of(keys), List.of(existing),
            Map.of("r1", route), GtfsOperatorProfile.GENERIC);
        assertEquals(0, matches[0]);

        Command cmd = GtfsOsmIntegrator.buildApplyVariantCommand(ds, route, variant, null, stops, existing, true);
        assertNotNull(cmd);
        assertTrue(cmd.executeCommand());

        assertEquals("sh1", existing.get("gtfs:shape_id"));
        assertEquals("#00AAFF", existing.get("colour"));
        // 3 platform members (2 existing + 1 newly created placeholder) + 1 preserved road way = 4 members
        assertEquals(4, existing.getMembersCount());
        assertEquals(road, existing.getMember(3).getWay());
        assertFalse(existing.getMember(2).getNode().isIncomplete());
    }

    @Test
    void loadsBuiltinDelijnProfileAndNormalizesNames() throws Exception {
        List<GtfsOperatorProfile> profiles = GtfsOperatorProfile.loadAllProfiles();
        GtfsRoute delijnRoute = new GtfsRoute("gr:delijn:10010", "1", "Zuid - Luchtbal", 0, "");
        GtfsOperatorProfile detected = GtfsOperatorProfile.autoDetect(profiles, List.of(delijnRoute));

        assertEquals("be-delijn", detected.getId());
        assertEquals("De Lijn", detected.getOperatorTag());
        assertEquals("ref:De_Lijn", detected.getOperatorRefKey());
        assertEquals("1001", detected.resolveLineId("gr:delijn:10010"));
        assertEquals("DLAn", detected.resolveNetwork("1001"));
        assertTrue(detected.getNameConverter().getRuleCount() > 200);

        assertEquals("Meir", detected.normalizeStopName("Antwerpen Meir"));
        assertEquals("Brussel Noordstation", detected.normalizeStopName("Brussel Noord"));
        assertEquals("Onze-Lieve-Vrouwcollege", detected.normalizeStopName("O.L.V. College"));
        assertEquals("Ernest Claesstraat", detected.normalizeStopName("Antwerpen E. Claesstr."));
        assertEquals(4, detected.getNameConverter().getCacheSize());

        GtfsNameConverter.ConversionTrace trace =
            detected.getNameConverter().convertWithTrace("Antwerpen E. Claesstr.", "");
        assertEquals("Ernest Claesstraat", trace.getResult());
        assertFalse(trace.getMatchedSteps().isEmpty());

        // Round-trip JSON serialization preserves all rules, city omissions, and metadata.
        String json = detected.toJsonString();
        GtfsOperatorProfile reloaded = GtfsOperatorProfile.fromJson(
            new java.io.ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(detected.getId(), reloaded.getId());
        assertEquals(detected.getNameConverter().getRuleCount(), reloaded.getNameConverter().getRuleCount());
        assertEquals(detected.getNameConverter().getCityOmissions().size(),
            reloaded.getNameConverter().getCityOmissions().size());
        assertEquals("Ernest Claesstraat", reloaded.normalizeStopName("Antwerpen E. Claesstr."));

        // Directional route_ids sharing a line_id collapse into a single logical GtfsLine.
        GtfsRoute dir0 = new GtfsRoute("gr:delijn:30160", "16", "Leuven - Lubbeek", 3, "");
        GtfsRoute dir1 = new GtfsRoute("gr:delijn:30161", "16", "Leuven - Lubbeek", 3, "");
        List<GtfsModels.GtfsLine> grouped = GtfsModels.GtfsLine.groupRoutes(List.of(dir0, dir1), detected);
        assertEquals(1, grouped.size());
        assertEquals("3016", grouped.get(0).getLineId());
        assertEquals("DLVB", grouped.get(0).getNetwork());
        assertEquals(List.of("gr:delijn:30160", "gr:delijn:30161"), grouped.get(0).getRouteIds());
    }

    @Test
    void convertsGtfsZipToCachedParquetAutomatically() throws Exception {
        Path zipPath = tempDir.resolve("sample-gtfs.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            writeZipEntry(zos, "routes.txt", "route_id,route_short_name,route_long_name,route_type\nr1,42,Station - Center,3\n");
            writeZipEntry(zos, "stops.txt", "stop_id,stop_code,stop_name,stop_lat,stop_lon\ns1,10,Station,51.2,4.4\ns2,20,Center,51.21,4.41\n");
            writeZipEntry(zos, "trips.txt", "route_id,service_id,trip_id,shape_id\nr1,svc1,t1,sh1\n");
            writeZipEntry(zos, "stop_times.txt", "trip_id,stop_id,stop_sequence,departure_time\nt1,s1,1,08:00:00\nt1,s2,2,08:15:00\n");
        }

        Path cacheRoot = tempDir.resolve("cache");
        DuckDbGtfsFeed feed = DuckDbGtfsFeed.open(zipPath, cacheRoot);
        assertTrue(Files.isRegularFile(feed.getDirectory().resolve("routes.parquet")));
        assertTrue(Files.isRegularFile(feed.getDirectory().resolve("stops.parquet")));
        assertTrue(Files.isRegularFile(feed.getDirectory().resolve(".complete")));

        List<GtfsRoute> routes = feed.loadRoutes();
        assertEquals(1, routes.size());
        assertEquals("42", routes.get(0).getShortName());

        // Second open reuses the exact same cached Parquet directory.
        DuckDbGtfsFeed cachedFeed = DuckDbGtfsFeed.open(zipPath, cacheRoot);
        assertEquals(feed.getDirectory(), cachedFeed.getDirectory());
    }

    @Test
    void newStopGetsAllLinesOfTheFeedAndNoBusTagsOnATramLine() {
        GtfsOperatorProfile delijn = GtfsOperatorProfile.loadAllProfiles().stream()
            .filter(p -> "be-delijn".equals(p.getId())).findFirst().orElseThrow();
        GtfsRoute tram = new GtfsRoute("gr:delijn:10030", "3", "Tram 3", 0, "", "");
        GtfsModels.GtfsLine line = GtfsModels.GtfsLine.groupRoutes(List.of(tram), delijn).get(0);
        GtfsVariant variant = new GtfsVariant("gr:delijn:10030", List.of("s1"), 20, "sh0", "Zwijndrecht");
        DataSet ds = new DataSet();
        GtfsOsmIntegrator.LineApplyResult res = GtfsOsmIntegrator.buildApplyLine(ds, line,
            List.of(new GtfsOsmIntegrator.VariantApplySpec(tram, variant, null, null)),
            Map.of("s1", new GtfsStop("s1", "101", "Antwerpen Groenplaats", 51.219, 4.401)), true, delijn,
            Map.of("s1", "3;5;9"));
        assertTrue(res.getCommand().executeCommand());
        Node stop = ds.getNodes().iterator().next();
        assertEquals("3;5;9", stop.get("route_ref:De_Lijn"));
        assertEquals("De Lijn", stop.get("operator"));
        assertEquals("yes", stop.get("tram"));
        assertNull(stop.get("bus"));
        assertNull(stop.get("highway"));
    }

    @Test
    void aLineWithNoShorterVariantsLosesTheTagsOfThoseItHadBefore() {
        GtfsRoute bus = new GtfsRoute("r1", "7", "Bus 7", 3, "", "");
        GtfsModels.GtfsLine line = GtfsModels.GtfsLine.groupRoutes(List.of(bus), GtfsOperatorProfile.GENERIC).get(0);
        GtfsVariant full = new GtfsVariant("r1", List.of("s1", "s2"), 20, "full", "Two");
        DataSet ds = new DataSet();
        Relation existing = new Relation(500, 1);
        existing.put("type", "route");
        existing.put("route", "bus");
        existing.put("gtfs:shape_id:1", "left from before");
        ds.addPrimitive(existing);
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "101", "Markt", 51.21, 4.40),
            "s2", new GtfsStop("s2", "102", "Kerk", 51.22, 4.41));

        GtfsOsmIntegrator.LineApplyResult res = GtfsOsmIntegrator.buildApplyLine(ds, line,
            List.of(new GtfsOsmIntegrator.VariantApplySpec(bus, full, null, existing, List.of())),
            stops, false, GtfsOperatorProfile.GENERIC);
        assertTrue(res.getCommand().executeCommand());

        assertNull(existing.get("gtfs:shape_id:1"));
    }

    @Test
    void routeNotesItsShorterVariantsInNumberedTags() {
        GtfsRoute bus = new GtfsRoute("r1", "7", "Bus 7", 3, "", "");
        GtfsModels.GtfsLine line = GtfsModels.GtfsLine.groupRoutes(List.of(bus), GtfsOperatorProfile.GENERIC).get(0);
        GtfsVariant full = new GtfsVariant("r1", List.of("s1", "s2", "s3"), 20, "full", "Three");
        GtfsVariant early = new GtfsVariant("r1", List.of("s1", "s2"), 5, "short", "Two");
        GtfsVariant late = new GtfsVariant("r1", List.of("s2", "s3"), 2, "", "Three", List.of("trip9"));
        DataSet ds = new DataSet();
        Node one = new Node(101, 1);
        one.setCoor(new LatLon(51.21, 4.40));
        one.put("public_transport", "platform");
        one.put("gtfs:stop_id", "s1");
        one.put("name", "Markt; kant A");
        Node two = new Node(102, 1);
        two.setCoor(new LatLon(51.22, 4.41));
        two.put("public_transport", "platform");
        two.put("gtfs:stop_id", "s2");
        two.put("name", "Kerk");
        ds.addPrimitive(one);
        ds.addPrimitive(two);
        Relation existing = new Relation(500, 1);
        existing.put("type", "route");
        existing.put("route", "bus");
        existing.put("gtfs:shape_id:1", "old");
        existing.put("gtfs:shape_id_1", "in the earlier spelling");
        existing.put("gtfs:shape_id:3", "left from before");
        ds.addPrimitive(existing);
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "101", "Markt", 51.21, 4.40),
            "s2", new GtfsStop("s2", "102", "Kerk", 51.22, 4.41),
            "s3", new GtfsStop("s3", "103", "Station", 51.23, 4.42));

        GtfsOsmIntegrator.LineApplyResult res = GtfsOsmIntegrator.buildApplyLine(ds, line,
            List.of(new GtfsOsmIntegrator.VariantApplySpec(bus, full, null, existing, List.of(
                new GtfsOsmIntegrator.SubVariant(early, "Mo-Fr 06:00-09:00; Sa 08:00-10:00"),
                new GtfsOsmIntegrator.SubVariant(late, "")))),
            stops, false, GtfsOperatorProfile.GENERIC);
        assertTrue(res.getCommand().executeCommand());

        // reference;first stop;last stop;first name;last name;opening_hours, no spaces around the semicolons
        assertEquals("short;n101;n102;Markt, kant A;Kerk;Mo-Fr 06:00-09:00;Sa 08:00-10:00", existing.get("gtfs:shape_id:1"));
        assertNull(existing.get("gtfs:shape_id_1"));
        // no shape: its first trip; a stop that is not in OSM has no id, and its GTFS name
        assertEquals("trip9;n102;;Kerk;Station;", existing.get("gtfs:shape_id:2"));
        assertNull(existing.get("gtfs:shape_id:3"));

        String longHours = "Mo 00:00-01:00;".repeat(40);
        String cut = GtfsOsmIntegrator.subVariantValue(new GtfsOsmIntegrator.SubVariant(early, longHours), stops,
            GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC), ds, GtfsOperatorProfile.GENERIC);
        assertEquals(255, cut.length());
        assertTrue(cut.startsWith("short;n101;n102;"));
    }

    @Test
    void createsAndUpdatesRouteMasterCopyingSharedTags() {
        List<GtfsOperatorProfile> profiles = GtfsOperatorProfile.loadAllProfiles();
        GtfsRoute dir0 = new GtfsRoute("gr:delijn:30160", "16", "Leuven - Lubbeek", 3, "0099CC", "FFFFFF");
        GtfsRoute dir1 = new GtfsRoute("gr:delijn:30161", "16", "Leuven - Lubbeek", 3, "0099CC", "FFFFFF");
        GtfsOperatorProfile delijn = GtfsOperatorProfile.autoDetect(profiles, List.of(dir0, dir1));
        GtfsModels.GtfsLine line = GtfsModels.GtfsLine.groupRoutes(List.of(dir0, dir1), delijn).get(0);

        DataSet ds = new DataSet();
        GtfsVariant v0 = new GtfsVariant("gr:delijn:30160", List.of("s1", "s2"), 20, "sh0", "Lubbeek");
        GtfsVariant v1 = new GtfsVariant("gr:delijn:30161", List.of("s2", "s1"), 18, "sh1", "Leuven");
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "301", "Leuven Station", 50.881, 4.715),
            "s2", new GtfsStop("s2", "302", "Lubbeek Dorp", 50.882, 4.835)
        );

        List<GtfsOsmIntegrator.VariantApplySpec> specs = List.of(
            new GtfsOsmIntegrator.VariantApplySpec(dir0, v0, null, null),
            new GtfsOsmIntegrator.VariantApplySpec(dir1, v1, null, null)
        );
        Command createCmd = GtfsOsmIntegrator.buildApplyLineCommand(ds, line, specs, stops, true, delijn);
        assertTrue(createCmd.executeCommand());

        // Shared missing stops only create 2 placeholder nodes total (not 4).
        assertEquals(2, ds.getNodes().size());
        // The new stops are tagged as the operator profile says.
        for (Node stop : ds.getNodes()) {
            assertEquals("De Lijn", stop.get("operator"));
            assertEquals("16", stop.get("route_ref:De_Lijn"));
            assertEquals("bus_stop", stop.get("highway"));
            assertEquals("yes", stop.get("bus"));
            assertNull(stop.get("network"), "the profile takes network off stops");
            assertNull(stop.get("route_ref"));
        }
        List<Relation> masters = ds.getRelations().stream()
            .filter(r -> "route_master".equals(r.get("type")))
            .toList();
        assertEquals(1, masters.size());
        Relation master = masters.get(0);
        assertEquals("bus", master.get("route_master"));
        assertEquals("De Lijn", master.get("operator"));
        assertEquals("DLVB", master.get("network"));
        assertEquals("16", master.get("ref"));
        assertEquals("3016", master.get("ref:De_Lijn"));
        assertEquals("#0099CC", master.get("colour"));
        assertEquals("#FFFFFF", master.get("colour:text"));
        assertEquals(2, master.getMembersCount());

        // Add a custom tag & old colour on master and apply an update: GTFS colour overrides and reports a note.
        master.put("network:wikidata", "Q12345");
        master.put("colour", "#FF0000");
        Relation sibling = new Relation();
        sibling.put("type", "route");
        sibling.put("route", "bus");
        ds.addPrimitive(sibling);
        master.addMember(new RelationMember("", sibling));

        GtfsVariant v2 = new GtfsVariant("gr:delijn:30160", List.of("s1", "s2"), 5, "sh2", "Extra");
        GtfsOsmIntegrator.LineApplyResult updateRes = GtfsOsmIntegrator.buildApplyLine(
            ds, line, List.of(new GtfsOsmIntegrator.VariantApplySpec(dir0, v2, null, null)), stops, false, delijn);
        assertTrue(updateRes.getCommand().executeCommand());
        assertEquals("#0099CC", master.get("colour"));
        assertEquals(1, updateRes.getColourChangeNotes().size());
        assertTrue(updateRes.getColourChangeNotes().get(0).contains("#FF0000"));
        assertTrue(updateRes.getColourChangeNotes().get(0).contains("#0099CC"));

        // Still only 1 route_master, now containing 4 members (new v2 + 2 original + sibling).
        assertEquals(1, ds.getRelations().stream().filter(r -> "route_master".equals(r.get("type"))).count());
        assertEquals(4, master.getMembersCount());
        Relation createdV2 = master.getMember(0).getRelation();
        assertEquals("sh2", createdV2.get("gtfs:shape_id"));
        assertEquals("Q12345", createdV2.get("network:wikidata"));
        assertEquals("DLVB", createdV2.get("network"));
        assertEquals("De Lijn", createdV2.get("operator"));
    }

    @Test
    void alignsGtfsAndOsmStopColumnsSideBySideByDirection() {
        GtfsStopAligner.StopColumn colA = new GtfsStopAligner.StopColumn(
            GtfsStopAligner.ColumnKind.GTFS, "GTFS #01", "A -> D", "10 trips", null,
            List.of(
                new GtfsStopAligner.StopCell("node/1", "A", "1", null, false),
                new GtfsStopAligner.StopCell("node/2", "B", "2", null, false),
                new GtfsStopAligner.StopCell("node/4", "D", "4", null, false)
            ), null);
        GtfsStopAligner.StopColumn colB = new GtfsStopAligner.StopColumn(
            GtfsStopAligner.ColumnKind.OSM, "OSM 99", "A -> D", "<-> GTFS #01", null,
            List.of(
                new GtfsStopAligner.StopCell("node/1", "A", "1", null, false),
                new GtfsStopAligner.StopCell("node/3", "C", "3", null, false),
                new GtfsStopAligner.StopCell("node/4", "D", "4", null, false)
            ), null);

        GtfsStopAligner.AlignedGroup aligned = GtfsStopAligner.alignColumns("Direction 1", List.of(colA, colB));
        assertEquals(4, aligned.getRowKeys().size());
        assertEquals("node/1", aligned.getGrid()[0][0].getKey());
        assertEquals("node/1", aligned.getGrid()[0][1].getKey());
        assertEquals("node/4", aligned.getGrid()[3][0].getKey());
        assertEquals("node/4", aligned.getGrid()[3][1].getKey());
    }

    @Test
    void matchesLinkedGpxLayerByShapeIdAndConvertedBy() {
        Relation byShape = new Relation();
        byShape.put("gtfs:shape_id", "gw:delijn:301601");
        assertTrue(GtfsGpxLayerHelper.matchesLayer(byShape, "GTFS Bus 16 (gw:delijn:301601)", List.of()));
        assertTrue(GtfsGpxLayerHelper.matchesLayer(byShape, "tracks", List.of("Bus 16 (gw:delijn:301601)")));
        assertFalse(GtfsGpxLayerHelper.matchesLayer(byShape, "GTFS Bus 16 (gw:delijn:999999)", List.of()));

        Relation byConverted = new Relation();
        byConverted.put("converted_by", "De_Lijn_3016_01_Leuven_to_Lubbeek.gpx");
        assertTrue(GtfsGpxLayerHelper.matchesLayer(byConverted, "De_Lijn_3016_01_Leuven_to_Lubbeek.gpx", List.of()));
        assertTrue(GtfsGpxLayerHelper.matchesLayer(byConverted, "De_Lijn_3016_01_Leuven_to_Lubbeek", List.of()));

        // Token-boundary matching: shape "12" must NOT match "112".
        Relation shortShape = new Relation();
        shortShape.put("gtfs:shape_id", "12");
        assertFalse(GtfsGpxLayerHelper.matchesLayer(shortShape, "GTFS Bus 1 (112)", List.of()));
        assertTrue(GtfsGpxLayerHelper.matchesLayer(shortShape, "GTFS Bus 1 (12)", List.of()));
    }

    @Test
    void routeUpdatePreservesStopPositionsRolesAndClearsObsoleteShapeId() {
        DataSet ds = new DataSet();
        Node stopPos1 = new Node(new LatLon(51.21, 4.40));
        stopPos1.setOsmId(2001, 1);
        stopPos1.put("public_transport", "stop_position");
        Node plat1 = new Node(new LatLon(51.21, 4.40));
        plat1.setOsmId(2002, 1);
        plat1.put("public_transport", "platform");
        plat1.put("ref", "101");
        Node plat2 = new Node(new LatLon(51.22, 4.41));
        plat2.setOsmId(2003, 1);
        plat2.put("public_transport", "platform");
        plat2.put("ref", "102");
        ds.addPrimitive(stopPos1);
        ds.addPrimitive(plat1);
        ds.addPrimitive(plat2);

        Relation existing = new Relation();
        existing.setOsmId(3001, 1);
        existing.put("type", "route");
        existing.put("route", "bus");
        existing.put("gtfs:shape_id", "old_shape");
        existing.addMember(new RelationMember("stop", stopPos1));
        existing.addMember(new RelationMember("platform_entry_only", plat1));
        existing.addMember(new RelationMember("platform_exit_only", plat2));
        ds.addPrimitive(existing);

        GtfsRoute route = new GtfsRoute("r1", "10", "Line 10", 3, "", "");
        // New variant drops shape_id (empty string).
        GtfsVariant variant = new GtfsVariant("r1", List.of("s1", "s2"), 5, "", "End");
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "101", "A", 51.21, 4.40),
            "s2", new GtfsStop("s2", "102", "B", 51.22, 4.41)
        );

        Command cmd = GtfsOsmIntegrator.buildApplyVariantCommand(ds, route, variant, null, stops, existing, false);
        cmd.executeCommand();

        assertEquals(null, existing.get("gtfs:shape_id"));
        assertEquals(3, existing.getMembersCount());
        assertEquals("stop", existing.getMember(0).getRole());
        assertEquals(stopPos1, existing.getMember(0).getMember());
        assertEquals("platform_entry_only", existing.getMember(1).getRole());
        assertEquals("platform_exit_only", existing.getMember(2).getRole());
    }

    @Test
    void endStopRolesAreSetOnlyWhenTheFeedChangesTheRoute() {
        DataSet ds = new DataSet();
        for (int i = 1; i <= 2; i++) {
            Node platform = new Node(new LatLon(51.2 + i * 0.01, 4.40));
            platform.setOsmId(2100 + i, 1);
            platform.put("public_transport", "platform");
            platform.put("ref", "10" + i);
            ds.addPrimitive(platform);
        }
        GtfsRoute route = new GtfsRoute("r1", "10", "Line 10", 3, "", "");
        GtfsVariant variant = new GtfsVariant("r1", List.of("s1", "s2"), 5, "", "End");
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "101", "A", 51.21, 4.40),
            "s2", new GtfsStop("s2", "102", "B", 51.22, 4.40)
        );
        GtfsOsmIntegrator.buildApplyVariantCommand(ds, route, variant, null, stops, null, false).executeCommand();
        Relation created = ds.getRelations().iterator().next();
        assertEquals(List.of("platform", "platform"), created.getMembers().stream().map(RelationMember::getRole).toList());
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withEndStopRoles(true);
        Command nothing = GtfsOsmIntegrator.buildApplyVariantCommand(ds, route, variant, null, stops, created, false, profile);
        assertTrue(nothing.getChildren().isEmpty(), "the roles are no reason to change the route");

        created.put("to", "Elsewhere");
        GtfsOsmIntegrator.buildApplyVariantCommand(ds, route, variant, null, stops, created, false, profile).executeCommand();
        assertEquals(List.of("platform_entry_only", "platform_exit_only"),
            created.getMembers().stream().map(RelationMember::getRole).toList());
    }

    @Test
    void routeMatcherNeverMatchesConflictingGtfsRouteIdAndRejectsDistantRefPlatform() {
        DataSet ds = new DataSet();
        Node p1 = new Node(new LatLon(51.21, 4.40));
        p1.setOsmId(4001, 1);
        p1.put("public_transport", "platform");
        p1.put("ref", "101");
        Node p2 = new Node(new LatLon(51.22, 4.41));
        p2.setOsmId(4002, 1);
        p2.put("public_transport", "platform");
        p2.put("ref", "102");
        // Distant platform 50 km away with same ref "999"
        Node farPlat = new Node(new LatLon(51.70, 4.40));
        farPlat.setOsmId(4003, 1);
        farPlat.put("public_transport", "platform");
        farPlat.put("ref", "999");
        ds.addPrimitive(p1);
        ds.addPrimitive(p2);
        ds.addPrimitive(farPlat);

        Relation otherLine = new Relation();
        otherLine.setOsmId(4010, 1);
        otherLine.put("type", "route");
        otherLine.put("route", "bus");
        otherLine.put("gtfs:route_id", "OTHER_LINE");
        otherLine.addMember(new RelationMember("platform", p1));
        otherLine.addMember(new RelationMember("platform", p2));
        ds.addPrimitive(otherLine);

        GtfsVariant variant = new GtfsVariant("THIS_LINE", List.of("s1", "s2"), 5, "", "End");
        List<PlatformKey> keys = List.of(
            new PlatformKey(OsmPrimitiveType.NODE, 4001),
            new PlatformKey(OsmPrimitiveType.NODE, 4002)
        );
        int[] matches = GtfsRouteMatcher.matchRoutes(List.of(variant), List.of(keys), List.of(otherLine),
            Map.of(), GtfsOperatorProfile.GENERIC);
        assertEquals(-1, matches[0]);

        Map<String, List<org.openstreetmap.josm.data.osm.OsmPrimitive>> idx =
            GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC);
        GtfsStop localStop = new GtfsStop("s999", "999", "Local Stop", 51.25, 4.45);
        assertEquals(null, GtfsOsmIntegrator.findMatchingPlatform(localStop, idx, ds));
    }

    @Test
    void nameConverterHonorsRulePriorityCaseInsensitiveLiteralAndProtectedZones() {
        GtfsNameConverter.Rule lowPriority = new GtfsNameConverter.Rule(20, true, false, false, "Station", "LOW");
        GtfsNameConverter.Rule highPriority = new GtfsNameConverter.Rule(10, true, false, true, "station", "HIGH");
        GtfsNameConverter conv = new GtfsNameConverter(
            List.of(lowPriority, highPriority),
            null,
            java.util.Set.of("KEEP_ZONE"),
            List.of(),
            List.of(new GtfsNameConverter.CityOmission("Leuven", ""))
        );
        // Priority 10 case-insensitive literal rule runs first and stops because it is final.
        assertEquals("Leuven HIGH", conv.convert("Leuven STATION", "KEEP_ZONE"));
        // Outside KEEP_ZONE, city omission strips "Leuven".
        assertEquals("HIGH", conv.convert("Leuven STATION", "OTHER_ZONE"));
    }

    @Test
    void parseGtfsDateHandlesImpossibleCompactDateWithoutThrowing() {
        assertEquals(null, GtfsScheduleAnalyzer.parseGtfsDate("20260230"));
        assertNotNull(GtfsScheduleAnalyzer.parseGtfsDate("20261207"));
    }

    @Test
    void loadSchedulesExpandsFrequenciesAndAveragesIntermittentWeekdays() throws Exception {
        Path freqDir = tempDir.resolve("freq_feed");
        Files.createDirectories(freqDir);
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("COPY (SELECT 'r1' AS route_id, '1' AS route_short_name, 'Freq Line' AS route_long_name, 0 AS route_type) "
                + "TO '" + DuckDbBridge.escapeSqlString(freqDir.resolve("routes.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 'tf' AS trip_id, 'r1' AS route_id, 'svc_mon1' AS service_id, '' AS shape_id, 'End' AS trip_headsign "
                + "UNION ALL SELECT 't2', 'r1', 'svc_mon2', '', 'End'"
                + ") TO '" + DuckDbBridge.escapeSqlString(freqDir.resolve("trips.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 'tf' AS trip_id, 's1' AS stop_id, 1 AS stop_sequence, '00:00:00' AS departure_time "
                + "UNION ALL SELECT 'tf', 's2', 2, '00:15:00' "
                + "UNION ALL SELECT 't2', 's1', 1, '14:00:00' "
                + "UNION ALL SELECT 't2', 's2', 2, '14:15:00'"
                + ") TO '" + DuckDbBridge.escapeSqlString(freqDir.resolve("stop_times.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 's1' AS stop_id, '1' AS stop_code, 'A' AS stop_name, 51.21 AS stop_lat, 4.40 AS stop_lon, 'Z1' AS zone_id "
                + "UNION ALL SELECT 's2', '2', 'B', 51.22, 4.41, 'Z2'"
                + ") TO '" + DuckDbBridge.escapeSqlString(freqDir.resolve("stops.parquet").toString()) + "' (FORMAT PARQUET)");
            // tf runs every 20 minutes from 08:00 to 09:00 -> 3 departures (08:00, 08:20, 08:40) on Monday 2026-12-07.
            stmt.execute("COPY (SELECT 'tf' AS trip_id, '08:00:00' AS start_time, '09:00:00' AS end_time, 1200 AS headway_secs) "
                + "TO '" + DuckDbBridge.escapeSqlString(freqDir.resolve("frequencies.parquet").toString()) + "' (FORMAT PARQUET)");
            // Two Mondays total: 2026-12-07 (svc_mon1) and 2026-12-14 (svc_mon2).
            stmt.execute("COPY ("
                + "SELECT 'svc_mon1' AS service_id, '20261207' AS date, 1 AS exception_type "
                + "UNION ALL SELECT 'svc_mon2', '20261214', 1"
                + ") TO '" + DuckDbBridge.escapeSqlString(freqDir.resolve("calendar_dates.parquet").toString()) + "' (FORMAT PARQUET)");
        }

        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(freqDir);
        Map<String, GtfsStop> stops = feed.loadStops(List.of("s1"));
        assertEquals("Z1", stops.get("s1").getZoneId());

        List<GtfsVariant> variants = feed.loadStopPatterns(List.of("r1"), true, 1);
        List<GtfsVariantSchedule> scheds = feed.loadSchedules(List.of("r1"), variants);
        assertEquals(1, scheds.size());
        GtfsVariantSchedule sc = scheds.get(0);
        // 3 expanded trips from frequencies.txt + 1 trip from t2 = 4 trips total.
        assertEquals(4, sc.getTripCount());
        // Hour 08 has 3 trips across 2 active Mondays -> average 1.5 trips/Monday (not 3.0).
        assertEquals(1.5, sc.getGridAvg()[0][8], 0.01);
        // Hour 14 has 1 trip across 2 active Mondays -> average 0.5 trips/Monday (not 1.0).
        assertEquals(0.5, sc.getGridAvg()[0][14], 0.01);
    }

    @Test
    void matcherChecksModeUsesMaxCardinalityAndMasterRejectsConflictingOperatorId() {
        DataSet ds = new DataSet();
        Node p1 = new Node(new LatLon(51.21, 4.40));
        p1.setOsmId(5001, 1);
        Node p2 = new Node(new LatLon(51.22, 4.41));
        p2.setOsmId(5002, 1);
        Node p3 = new Node(new LatLon(51.23, 4.42));
        p3.setOsmId(5003, 1);
        ds.addPrimitive(p1);
        ds.addPrimitive(p2);
        ds.addPrimitive(p3);

        // Rail route sharing platforms with a bus variant must NOT match when modes differ.
        Relation railRel = new Relation();
        railRel.setOsmId(5010, 1);
        railRel.put("type", "route");
        railRel.put("route", "train");
        railRel.addMember(new RelationMember("platform", p1));
        railRel.addMember(new RelationMember("platform", p2));
        ds.addPrimitive(railRel);

        GtfsVariant busVar = new GtfsVariant("r_bus", List.of("s1", "s2"), 5, "", "End");
        List<PlatformKey> k12 = List.of(
            new PlatformKey(OsmPrimitiveType.NODE, 5001),
            new PlatformKey(OsmPrimitiveType.NODE, 5002)
        );
        int[] modeMismatch = GtfsRouteMatcher.matchRoutes(
            List.of(busVar), List.of(k12), List.of(railRel),
            Map.of("r_bus", new GtfsRoute("r_bus", "1", "", 3, "")), GtfsOperatorProfile.GENERIC);
        assertEquals(-1, modeMismatch[0]);

        // Bipartite augmenting-path check: v0 can match rel0 (perfect) or rel1 (1 extra stop);
        // v1 can ONLY match rel0. Max-cardinality must assign v0->rel1 and v1->rel0.
        Relation rel0 = new Relation();
        rel0.setOsmId(5020, 1);
        rel0.put("type", "route");
        rel0.put("route", "bus");
        rel0.addMember(new RelationMember("platform", p1));
        rel0.addMember(new RelationMember("platform", p2));

        Relation rel1 = new Relation();
        rel1.setOsmId(5021, 1);
        rel1.put("type", "route");
        rel1.put("route", "bus");
        rel1.addMember(new RelationMember("platform", p1));
        rel1.addMember(new RelationMember("platform", p2));
        rel1.addMember(new RelationMember("platform", p3));

        GtfsVariant v0 = new GtfsVariant("r0", List.of("s1", "s2"), 5, "", "A");
        GtfsVariant v1 = new GtfsVariant("r1", List.of("s1", "s2"), 5, "", "B");
        rel1.put("gtfs:route_id", "r0"); // restrict rel1 to r0 so v1 can only match rel0
        int[] bipartite = GtfsRouteMatcher.matchRoutes(
            List.of(v0, v1), List.of(k12, k12), List.of(rel0, rel1),
            Map.of("r0", new GtfsRoute("r0", "1", "", 3, ""), "r1", new GtfsRoute("r1", "2", "", 3, "")),
            GtfsOperatorProfile.GENERIC);
        assertEquals(1, bipartite[0]);
        assertEquals(0, bipartite[1]);

        // selectRouteMaster must NOT match a master with a conflicting operator-specific line ID.
        Relation otherMaster = new Relation();
        otherMaster.setOsmId(5030, 1);
        otherMaster.put("type", "route_master");
        otherMaster.put("route_master", "bus");
        otherMaster.put("ref", "10");
        otherMaster.put("ref:De_Lijn", "OTHER_9999");
        ds.addPrimitive(otherMaster);

        GtfsOperatorProfile deLijn = new GtfsOperatorProfile(
            "test_op", "TestOp", "", "De Lijn", "ref:De_Lijn",
            List.of("ref:De_Lijn"), null, Map.of(), GtfsNameConverter.IDENTITY);
        GtfsModels.GtfsLine line = new GtfsModels.GtfsLine(
            "10010", "", "10", "Line 10", "bus", List.of(new GtfsRoute("gr:delijn:10010", "10", "Line 10", 3, "", "")));
        assertEquals(null, GtfsOsmIntegrator.selectRouteMaster(ds, line, java.util.Set.of(), deLijn));

        // Monorail route_type 12 maps to monorail, and invalid regex replacement '$' doesn't throw.
        assertEquals("monorail", GtfsModels.mapRouteTypeToOsm(12));
        assertEquals("coach", GtfsModels.mapRouteTypeToOsm(200));
        assertEquals("bus", GtfsModels.mapRouteTypeToOsm(3));
        GtfsNameConverter.Rule badRepl = new GtfsNameConverter.Rule(1, false, true, false, "Foo", "$9bad");
        assertEquals("$9bad Bar", badRepl.apply("Foo Bar"));

        // Weekday-only route with early + late clusters does NOT wrap Friday night into Saturday.
        List<java.util.Set<Integer>> wdOnly = new java.util.ArrayList<>();
        for (int d = 0; d < 7; d++) {
            wdOnly.add(d < 5 ? java.util.Set.of(30, 1410) : java.util.Set.of());
        }
        String oh = GtfsScheduleAnalyzer.formatOpeningHours(wdOnly);
        assertTrue(oh.contains("00:30, 23:30"));
        assertFalse(oh.contains("Fr 23:30-00:30"));
    }

    @Test
    void durationUsesOnlyFullAndNearFullRunsExcludingShortTurnbacksAndPartiallyTimedTrips() throws Exception {
        Path durDir = tempDir.resolve("dur_feed");
        Files.createDirectories(durDir);
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("COPY (SELECT 'r1' AS route_id, '5' AS route_short_name, 'Line 5' AS route_long_name, 3 AS route_type) "
                + "TO '" + DuckDbBridge.escapeSqlString(durDir.resolve("routes.parquet").toString()) + "' (FORMAT PARQUET)");
            // t_full: 10/10 stops timed (08:00 -> 08:30 = 30m)
            // t_near: 9/10 stops timed (09:00 -> 09:28 = 28m, 90% of full run -> included)
            // t_short: 5/10 stops (10:00 -> 10:10 = 10m, 50% -> excluded)
            // t_partial_time: 10/10 stops but only stops 5..10 timed (11:10 -> 11:20 = 10m, 60% timed span -> excluded)
            stmt.execute("COPY ("
                + "SELECT 't_full' AS trip_id, 'r1' AS route_id, 'svc1' AS service_id, '' AS shape_id, 'End' AS trip_headsign "
                + "UNION ALL SELECT 't_near', 'r1', 'svc1', '', 'End' "
                + "UNION ALL SELECT 't_short', 'r1', 'svc1', '', 'Mid' "
                + "UNION ALL SELECT 't_partial', 'r1', 'svc1', '', 'End'"
                + ") TO '" + DuckDbBridge.escapeSqlString(durDir.resolve("trips.parquet").toString()) + "' (FORMAT PARQUET)");
            StringBuilder stSql = new StringBuilder("COPY (");
            List<String> rows = new java.util.ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                String dep = i == 1 ? "'08:00:00'" : (i == 10 ? "'08:30:00'" : "NULL");
                rows.add("SELECT 't_full' AS trip_id, 's" + i + "' AS stop_id, " + i + " AS stop_sequence, " + dep + " AS departure_time");
            }
            for (int i = 1; i <= 9; i++) {
                String dep = i == 1 ? "'09:00:00'" : (i == 9 ? "'09:28:00'" : "NULL");
                rows.add("SELECT 't_near', 's" + i + "', " + i + ", " + dep);
            }
            for (int i = 1; i <= 5; i++) {
                String dep = i == 1 ? "'10:00:00'" : (i == 5 ? "'10:10:00'" : "NULL");
                rows.add("SELECT 't_short', 's" + i + "', " + i + ", " + dep);
            }
            for (int i = 1; i <= 10; i++) {
                String dep = i == 5 ? "'11:10:00'" : (i == 10 ? "'11:20:00'" : "NULL");
                rows.add("SELECT 't_partial', 's" + i + "', " + i + ", " + dep);
            }
            stSql.append(String.join(" UNION ALL ", rows))
                .append(") TO '")
                .append(DuckDbBridge.escapeSqlString(durDir.resolve("stop_times.parquet").toString()))
                .append("' (FORMAT PARQUET)");
            stmt.execute(stSql.toString());
            stmt.execute("COPY (SELECT 'svc1' AS service_id, '20261207' AS date, 1 AS exception_type) "
                + "TO '" + DuckDbBridge.escapeSqlString(durDir.resolve("calendar_dates.parquet").toString()) + "' (FORMAT PARQUET)");
        }

        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(durDir);
        List<GtfsVariant> variants = feed.loadStopPatterns(List.of("r1"), true, 1);
        assertEquals(1, variants.size());
        List<GtfsVariantSchedule> scheds = feed.loadSchedules(List.of("r1"), variants);
        // Median of [30m (t_full), 28m (t_near)] = 29m -> "00:29" (t_short 10m & t_partial 10m excluded!).
        assertEquals("00:29", scheds.get(0).getDuration());
        // Departure minutes for the timeline: 08:00 (480) from t_full.
        assertTrue(scheds.get(0).getDepartureMinutes().contains(480));

        // Raw table queries for the linked inspector.
        assertTrue(feed.listAvailableTables().containsAll(List.of("routes", "trips", "stop_times")));
        DuckDbGtfsFeed.RawTableResult tripsRes = feed.queryRawTable("trips", "route_id", "r1", "", 100);
        assertEquals(4, tripsRes.getRows().size());
        DuckDbGtfsFeed.RawTableResult searchRes = feed.queryRawTable("trips", null, null, "t_near", 100);
        assertEquals(1, searchRes.getRows().size());
    }

    private static void parquet(Path dir, String table, String select) throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("COPY (" + select + ") TO '" + DuckDbBridge.escapeSqlString(dir.resolve(table + ".parquet")
                .toString()) + "' (FORMAT PARQUET)");
        }
    }

    /** The raw stops table was empty when the first stops of the feed had no route_ref: they used up the limit. */
    @Test
    void stopsWithoutRouteRefDoNotCountForTheLimit() throws Exception {
        parquet(tempDir, "routes", "SELECT 'r1' AS route_id, '3' AS route_short_name UNION ALL SELECT 'r2', 'X'");
        parquet(tempDir, "trips", "SELECT 't1' AS trip_id, 'r1' AS route_id UNION ALL SELECT 't2', 'r2'");
        // s0-s19 are not served, s20-s39 only by the excluded line X, s40-s49 by line 3
        parquet(tempDir, "stops", "SELECT 's' || i AS stop_id, 'Stop ' || i AS stop_name FROM range(50) r(i) ORDER BY i");
        parquet(tempDir, "stop_times", "SELECT CASE WHEN i < 40 THEN 't2' ELSE 't1' END AS trip_id, 's' || i AS stop_id, "
            + "i AS stop_sequence FROM range(20, 50) r(i)");
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);
        GtfsOperatorProfile profile = new GtfsOperatorProfile("x", "X", "", "X", "ref", List.of("ref"), null, Map.of(),
            GtfsNameConverter.IDENTITY, 50, "route_ref", Map.of(), "X");

        var all = feed.queryRawTable("stops", null, null, null, 5, profile, false);
        assertEquals(5, all.getRows().size());
        assertTrue(all.getRows().stream().allMatch(row -> row.get(2).isEmpty()));

        var served = feed.queryRawTable("stops", null, null, null, 5, profile, true);
        assertEquals(List.of("stop_id", "stop_name", "route_ref"), served.getColumns());
        assertEquals(5, served.getRows().size());
        assertTrue(served.getRows().stream().allMatch(row -> "3".equals(row.get(2))));
        assertEquals(10, feed.queryRawTable("stops", null, null, null, 500, profile, true).getRows().size());
        assertEquals(1, feed.queryRawTable("stops", null, null, "stop 45", 5, profile, true).getRows().size());
        assertTrue(feed.queryRawTable("stops", "stop_id", "s3", null, 5, profile, true).getRows().isEmpty());
        assertEquals(2, feed.queryRawTable("trips", null, null, null, 5, profile, true).getRows().size());
    }

    @Test
    void aStopKeepsItsRouteReferencesWhateverOtherStopsAreAskedForWithIt() throws Exception {
        parquet(tempDir, "routes", "SELECT 'r1' AS route_id, '3' AS route_short_name "
            + "UNION ALL SELECT 'r2', '5'");
        parquet(tempDir, "trips", "SELECT 't1' AS trip_id, 'r1' AS route_id, 'never' AS service_id "
            + "UNION ALL SELECT 't2', 'r2', 'daily'");
        parquet(tempDir, "stop_times", "SELECT 't1' AS trip_id, 'A' AS stop_id, 1 AS stop_sequence "
            + "UNION ALL SELECT 't2', 'B', 1");
        // the first service has no day of the week, the second runs on ten dates
        parquet(tempDir, "calendar", "SELECT 'never' AS service_id, 0 AS monday, 0 AS tuesday, 0 AS wednesday, "
            + "0 AS thursday, 0 AS friday, 0 AS saturday, 0 AS sunday, '20261207' AS start_date, '20261218' AS end_date "
            + "UNION ALL SELECT 'daily', 1, 1, 1, 1, 1, 0, 0, '20261207', '20261218'");
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);

        assertEquals(Map.of(), feed.loadStopRouteRefs(List.of("A")), "a service that never runs gives no reference");
        assertEquals(Map.of("B", "5"), feed.loadStopRouteRefs(List.of("A", "B")),
            "and asking for another stop with it changes nothing");
    }

    @Test
    void theLinesOfOperatorsWithAnAbbreviationSayWhoseTheyAre() throws Exception {
        parquet(tempDir, "routes", "SELECT 'r1' AS route_id, '806' AS route_short_name, '1' AS agency_id "
            + "UNION ALL SELECT 'r2', '806', '2' UNION ALL SELECT 'r3', '57', '3'");
        parquet(tempDir, "trips", "SELECT 't1' AS trip_id, 'r1' AS route_id UNION ALL SELECT 't2', 'r2' "
            + "UNION ALL SELECT 't3', 'r3'");
        parquet(tempDir, "stop_times", "SELECT 't1' AS trip_id, 'A' AS stop_id, 1 AS stop_sequence "
            + "UNION ALL SELECT 't2', 'A', 1 UNION ALL SELECT 't3', 'A', 1");
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withAgencies(Map.of(
            "1", new GtfsOperatorProfile.AgencyTags("SL", "", "", "SL"),
            "2", new GtfsOperatorProfile.AgencyTags("UL", "", "", "UL")));
        assertEquals(Map.of("A", "57;806"), feed.loadStopRouteRefs(List.of("A")));
        assertEquals(Set.of("57", "SL|806", "UL|806"),
            Set.of(feed.loadStopRouteRefs(List.of("A"), profile).get("A").split(";")));
    }

    @Test
    void aRouteWhoseServicesHaveOneDateEachKeepsItsReferenceWhenTheDatesAddUp() throws Exception {
        parquet(tempDir, "routes", "SELECT 'r1' AS route_id, '3' AS route_short_name "
            + "UNION ALL SELECT 'r2', '5'");
        parquet(tempDir, "trips", "SELECT 't1' AS trip_id, 'r1' AS route_id, 's1' AS service_id "
            + "UNION ALL SELECT 't2', 'r1', 's2' UNION ALL SELECT 't3', 'r1', 's3' "
            + "UNION ALL SELECT 't4', 'r1', 's4' UNION ALL SELECT 't5', 'r1', 's5' "
            + "UNION ALL SELECT 't6', 'r2', 's1' UNION ALL SELECT 't7', 'r2', 's2'");
        parquet(tempDir, "stop_times", "SELECT 't1' AS trip_id, 'A' AS stop_id, 1 AS stop_sequence "
            + "UNION ALL SELECT 't2', 'A', 1 UNION ALL SELECT 't3', 'A', 1 UNION ALL SELECT 't4', 'A', 1 "
            + "UNION ALL SELECT 't5', 'A', 1 UNION ALL SELECT 't6', 'A', 1 UNION ALL SELECT 't7', 'A', 1");
        // no calendar.txt: every service is a single date in calendar_dates
        parquet(tempDir, "calendar_dates", "SELECT 's1' AS service_id, '20261207' AS date, 1 AS exception_type "
            + "UNION ALL SELECT 's2', '20261208', 1 UNION ALL SELECT 's3', '20261209', 1 "
            + "UNION ALL SELECT 's4', '20261210', 1 UNION ALL SELECT 's5', '20261211', 1");
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);

        // route 3 runs on five dates together; route 5 on two, which is too few
        assertEquals(Map.of("A", "3"), feed.loadStopRouteRefs(List.of("A")));
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static void createSampleParquetFeed(Path dir) throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("COPY (SELECT 'r1' AS route_id, '3' AS route_short_name, 'Line 3' AS route_long_name, 0 AS route_type, 'FFCC00' AS route_color) "
                + "TO '" + DuckDbBridge.escapeSqlString(dir.resolve("routes.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 't1' AS trip_id, 'r1' AS route_id, 'svc1' AS service_id, 'sh1' AS shape_id, 'End' AS trip_headsign "
                + "UNION ALL SELECT 't2', 'r1', 'svc1', 'sh1', 'End' "
                + "UNION ALL SELECT 't3', 'r1', 'svc1', 'sh2', 'Mid'"
                + ") TO '" + DuckDbBridge.escapeSqlString(dir.resolve("trips.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 't1' AS trip_id, 's1' AS stop_id, 1 AS stop_sequence, '08:00:00' AS departure_time "
                + "UNION ALL SELECT 't1', 's2', 2, '08:10:00' "
                + "UNION ALL SELECT 't1', 's3', 3, '08:20:00' "
                + "UNION ALL SELECT 't2', 's1', 1, '09:00:00' "
                + "UNION ALL SELECT 't2', 's2', 2, '09:10:00' "
                + "UNION ALL SELECT 't2', 's3', 3, '09:20:00' "
                + "UNION ALL SELECT 't3', 's1', 1, '10:00:00' "
                + "UNION ALL SELECT 't3', 's2', 2, '10:10:00'"
                + ") TO '" + DuckDbBridge.escapeSqlString(dir.resolve("stop_times.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 's1' AS stop_id, '101' AS stop_code, 'Stop 1' AS stop_name, 51.21 AS stop_lat, 4.40 AS stop_lon "
                + "UNION ALL SELECT 's2', '102', 'Stop 2', 51.22, 4.41 "
                + "UNION ALL SELECT 's3', '103', 'Stop 3', 51.23, 4.42"
                + ") TO '" + DuckDbBridge.escapeSqlString(dir.resolve("stops.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 'sh1' AS shape_id, 1 AS shape_pt_sequence, 51.21 AS shape_pt_lat, 4.40 AS shape_pt_lon "
                + "UNION ALL SELECT 'sh1', 2, 51.215, 4.41 "
                + "UNION ALL SELECT 'sh1', 3, 51.22, 4.41 "
                + "UNION ALL SELECT 'sh1', 4, 51.23, 4.42"
                + ") TO '" + DuckDbBridge.escapeSqlString(dir.resolve("shapes.parquet").toString()) + "' (FORMAT PARQUET)");
            stmt.execute("COPY ("
                + "SELECT 'svc1' AS service_id, 1 AS monday, 1 AS tuesday, 1 AS wednesday, 1 AS thursday, 1 AS friday, 0 AS saturday, 0 AS sunday, '20261207' AS start_date, '20261211' AS end_date"
                + ") TO '" + DuckDbBridge.escapeSqlString(dir.resolve("calendar.parquet").toString()) + "' (FORMAT PARQUET)");
        }
    }
}
