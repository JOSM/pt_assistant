// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.spi.preferences.Config;

class OsmCacheDbTest {

    private static final String FEED = "feed-a";
    private static final List<String> KEYS = List.of("ref:De_Lijn", "gtfs:stop_id");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void freshCache() {
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
    }

    private static Node stop(DataSet ds, long id, int version, double lat, double lon, String... tags) {
        Node n = new Node(id, version);
        n.setCoor(new LatLon(lat, lon));
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    /** Feed with stops s1..s3 around (51.0, 4.0), plus a broken stop at (0,0) that must not count for the box. */
    private static OsmCacheDb.BBox syncFeed() throws Exception {
        return OsmCacheDb.syncGtfsStops(FEED, "SELECT * FROM (VALUES ('s1', 'One', 51.0, 4.0, 's1'), "
            + "('s2', 'Two', 51.001, 4.001, 's2'), ('s3', 'Three', 51.002, 4.002, 's3'), "
            + "('bad', 'Null island', 0.0, 0.0, 'bad')) t(stop_id, stop_name, lat, lon, stop_ref)", KEYS);
    }

    /**
     * n1 matches s1; n2 matches s2 but is ~55 m off; n3 carries s3's id but lies in Nicaragua (another agency);
     * n4 has an id the feed does not know. Route r1 (no gtfs:shape_id) serves n2, n1.
     */
    private static DataSet sampleOsm() {
        DataSet ds = new DataSet();
        Node n1 = stop(ds, 1, 3, 51.0, 4.0, "ref:De_Lijn", "s1", "name", "One");
        Node n2 = stop(ds, 2, 1, 51.0015, 4.001, "ref:De_Lijn", "s2");
        stop(ds, 3, 1, 12.1, -86.2, "ref:De_Lijn", "s3");
        stop(ds, 4, 1, 51.0005, 4.0005, "ref:De_Lijn", "gone");
        Relation r1 = new Relation(10, 2);
        r1.put("type", "route");
        r1.put("route", "bus");
        r1.put("gtfs:route_id", "R1");
        r1.addMember(new RelationMember("platform", n2));
        r1.addMember(new RelationMember("platform", n1));
        ds.addPrimitive(r1);
        return ds;
    }

    private static List<GtfsVariant> variants() {
        return List.of(new GtfsVariant("R1", List.of("s1", "s2", "s3"), 10, "shA", "Three"),
            new GtfsVariant("R1", List.of("s3"), 1, "shB", "Three"));
    }

    private static List<Map<String, String>> rows(String view) throws Exception {
        OsmCacheDb.Table t = OsmCacheDb.query(view);
        List<Map<String, String>> out = new ArrayList<>();
        for (List<String> row : t.rows()) {
            Map<String, String> m = new java.util.HashMap<>();
            for (int i = 0; i < t.columns().size(); i++) {
                m.put(t.columns().get(i), row.get(i));
            }
            out.add(m);
        }
        return out;
    }

    private static Set<String> col(List<Map<String, String>> rows, String column) {
        return rows.stream().map(r -> r.get(column)).collect(Collectors.toSet());
    }

    @Test
    void theRoutesOfAStopAreThoseOfTheOperatorThatHaveIt() throws Exception {
        DataSet ds = sampleOsm();
        Relation r1 = (Relation) ds.getPrimitiveById(10, org.openstreetmap.josm.data.osm.OsmPrimitiveType.RELATION);
        r1.put("ref", "12");
        r1.put("operator", "De Lijn");
        Relation other = new Relation(11, 1);
        other.put("type", "route");
        other.put("route", "bus");
        other.put("ref", "71");
        other.put("operator", "STIB/MIVB");
        other.addMember(new RelationMember("platform", (Node) ds.getPrimitiveById(1,
            org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE)));
        ds.addPrimitive(other);
        OsmCacheDb.ingest(ds.allPrimitives());
        OsmCacheDb.BBox box = new OsmCacheDb.BBox(50.9, 3.9, 51.1, 4.1);

        Map<OsmCacheDb.ObjRef, Set<String>> deLijn = OsmCacheDb.loadOsmStopRouteRefsInBbox(box, List.of("De Lijn"));
        assertEquals(Map.of(new OsmCacheDb.ObjRef("n", 1), Set.of("12"), new OsmCacheDb.ObjRef("n", 2), Set.of("12")),
            deLijn);
        assertEquals(Set.of("12", "71"), OsmCacheDb.loadOsmStopRouteRefsInBbox(box, List.of())
            .get(new OsmCacheDb.ObjRef("n", 1)));
        // the routes of other operators: a stop in one is not gone
        assertEquals(Map.of(new OsmCacheDb.ObjRef("n", 1),
            Set.of(new OsmCacheDb.OtherOperatorRoute("71", "71", "STIB/MIVB"))),
            OsmCacheDb.loadOsmStopOtherOperatorRoutesInBbox(box, List.of("De Lijn")));
        // without an operator there are no others
        assertTrue(OsmCacheDb.loadOsmStopOtherOperatorRoutesInBbox(box, List.of()).isEmpty());
    }

    @Test
    void feedBoxIgnoresNullIsland() throws Exception {
        OsmCacheDb.BBox box = syncFeed();
        assertNotNull(box);
        assertEquals(51.0, box.minLat(), 1e-9);
        assertEquals(4.002, box.maxLon(), 1e-9);
        assertEquals(box, OsmCacheDb.feedBBox(FEED));
        assertNull(OsmCacheDb.feedBBox("unknown"));
    }

    @Test
    void stopViewsAreScopedToTheFeedArea() throws Exception {
        syncFeed();
        OsmCacheDb.ingest(sampleOsm().allPrimitives());

        // n3 has s3's id, but is outside the feed's box: it must not count as s3
        assertEquals(Set.of("s3"), col(rows("v_gtfs_stop_not_in_osm"), "stop_id").stream()
            .filter(s -> !"bad".equals(s)).collect(Collectors.toSet()));
        assertEquals(Set.of("2"), col(rows("v_osm_stop_far"), "osm_id"));
        // only n4 (id unknown to the feed); n3 is outside the area
        assertEquals(Set.of("4"), col(rows("v_osm_stop_not_current"), "osm_id"));
        assertEquals(Set.of("s3", "bad"), OsmCacheDb.missingStopIds(FEED, List.of("s1", "s2", "s3", "bad")));
    }

    @Test
    void routeWithoutShapeIdIsComparedWithBestMatchingVariant() throws Exception {
        syncFeed();
        OsmCacheDb.syncGtfsVariants(FEED, variants());
        OsmCacheDb.ingest(sampleOsm().allPrimitives());

        List<Map<String, String>> issues = rows("v_route_stop_issues");
        assertEquals(1, issues.size());
        Map<String, String> r = issues.get(0);
        assertEquals("shA", r.get("gtfs_shape_id"));
        assertEquals("most shared stops", r.get("matched_by"));
        assertEquals("1", r.get("missing"));
        assertEquals("0", r.get("extra"));
        assertEquals("2", r.get("misordered"));
        assertEquals(Set.of("s3"), col(rows("v_route_missing_stops"), "gtfs_stop_id"));
    }

    @Test
    void routeShapeIdWinsOverOverlap() throws Exception {
        syncFeed();
        OsmCacheDb.syncGtfsVariants(FEED, variants());
        DataSet ds = sampleOsm();
        Relation r1 = (Relation) ds.getPrimitiveById(10, org.openstreetmap.josm.data.osm.OsmPrimitiveType.RELATION);
        r1.put("gtfs:shape_id", "shB");
        OsmCacheDb.ingest(ds.allPrimitives());
        Map<String, String> r = rows("v_route_stop_issues").get(0);
        assertEquals("shB", r.get("gtfs_shape_id"));
        assertEquals("gtfs:shape_id", r.get("matched_by"));
    }

    @Test
    void olderVersionDoesNotReplaceNewerOne() throws Exception {
        syncFeed();
        OsmCacheDb.ingest(sampleOsm().allPrimitives());
        DataSet old = new DataSet();
        Node n1old = stop(old, 1, 2, 51.0, 4.0, "ref:De_Lijn", "s1", "name", "Old name");
        OsmCacheDb.ingestSnapshots(List.of(OsmCacheDb.snapshot(n1old)), Instant.now(), true);

        OsmCacheDb.CachedObject n1 = OsmCacheDb.collect(FEED, List.of("s1"), List.of()).stream()
            .filter(o -> o.id() == 1).findFirst().orElseThrow();
        assertEquals(3, n1.version());
        assertTrue(n1.tagsJson().contains("\"One\""));
    }

    @Test
    void fileDataDoesNotLookFresh() throws Exception {
        syncFeed();
        DataSet ds = sampleOsm();
        List<OsmCacheDb.Snapshot> snaps = new ArrayList<>();
        for (OsmPrimitive p : ds.allPrimitives()) {
            OsmCacheDb.Snapshot s = OsmCacheDb.snapshot(p);
            if (s != null) {
                snaps.add(s);
            }
        }
        Instant monthAgo = Instant.now().minus(30, ChronoUnit.DAYS);
        OsmCacheDb.ingestSnapshots(snaps, monthAgo, false);
        List<OsmCacheDb.CachedObject> objs = OsmCacheDb.collect(FEED, List.of("s1"), List.of());
        assertTrue(objs.get(0).fetched().isBefore(java.time.LocalDate.now()));

        DataSet target = new DataSet();
        OsmCacheProvisioner.provision(target, objs);
        Node n1 = (Node) target.getPrimitiveById(1, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        assertTrue(OsmCacheDb.isCacheDateMarker(n1.get(OsmCacheDb.MARKER_KEY)));
        assertFalse(OsmCacheDb.isServerState(n1));
    }

    @Test
    void collectAndProvisionAreScopedAndFaithful() throws Exception {
        syncFeed();
        DataSet ds = sampleOsm();
        // a platform drawn as a way, with a tagged node that has never been edited (version 1)
        Node a = new Node(20, 1);
        a.setCoor(new LatLon(51.0011, 4.0011));
        a.put("entrance", "yes");
        Node b = new Node(21, 4);
        b.setCoor(new LatLon(51.0012, 4.0012));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        Way w = new Way(30, 1);
        w.setNodes(List.of(a, b));
        w.put("public_transport", "platform");
        w.put("gtfs:stop_id", "s2");
        ds.addPrimitive(w);
        OsmCacheDb.ingest(ds.allPrimitives());

        List<OsmCacheDb.CachedObject> objs = OsmCacheDb.collect(FEED, List.of("s1", "s2", "s3"), List.of("R1"));
        Set<String> ids = objs.stream().map(o -> o.type() + o.id()).collect(Collectors.toSet());
        assertTrue(ids.containsAll(Set.of("n1", "n2", "w30", "r10")), ids.toString());
        assertFalse(ids.contains("n3"), "stop of another area must not be collected");

        DataSet target = new DataSet();
        OsmCacheProvisioner.Result result = OsmCacheProvisioner.provision(target, objs);
        assertTrue(result.added() >= 6, result.toString());
        assertEquals(objs.size(), result.found());
        assertEquals(0, result.alreadyThere());
        assertEquals(0, result.stale());
        // a second load adds nothing and reports everything as already there
        OsmCacheProvisioner.Result again = OsmCacheProvisioner.provision(target, objs);
        assertEquals(0, again.added());
        assertEquals(objs.size(), again.alreadyThere());
        Node na = (Node) target.getPrimitiveById(20, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        assertEquals(1, na.getVersion());
        assertEquals("yes", na.get("entrance"));
        Node nb = (Node) target.getPrimitiveById(21, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        assertEquals(4, nb.getVersion());
        // fetched today: no marker
        assertNull(target.getPrimitiveById(1, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE)
            .get(OsmCacheDb.MARKER_KEY));
    }

    @Test
    void removedObjectsLeaveTheCache() throws Exception {
        syncFeed();
        DataSet ds = sampleOsm();
        OsmCacheDb.ingest(ds.allPrimitives());
        Node n4 = (Node) ds.getPrimitiveById(4, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        assertTrue(OsmCacheDb.cachedKeysCopy().contains(OsmCacheDb.key(n4)));
        OsmCacheDb.remove(List.of(n4));
        assertFalse(OsmCacheDb.cachedKeysCopy().contains(OsmCacheDb.key(n4)));
        assertTrue(rows("v_osm_stop_not_current").isEmpty());
    }

    /** An open file from before a stop was in use again does not take the newer stop out of the cache. */
    @Test
    void anOldCopyDoesNotRemoveANewerObject() throws Exception {
        DataSet now = new DataSet();
        Node current = stop(now, 4, 4, 51, 4);
        OsmCacheDb.ingest(now.allPrimitives());
        Node old = new Node(4, 3);
        old.setCoor(new LatLon(51, 4));
        old.put("disused:highway", "bus_stop");
        assertEquals(0, OsmCacheDb.remove(List.of(old)));
        assertTrue(OsmCacheDb.cachedKeysCopy(true).contains(OsmCacheDb.key(current)));

        Node retagged = new Node(4, 5);
        retagged.setCoor(new LatLon(51, 4));
        assertEquals(1, OsmCacheDb.remove(List.of(retagged)));
        assertFalse(OsmCacheDb.cachedKeysCopy(true).contains(OsmCacheDb.key(current)));
    }

    /** What was deleted on the server does not come back from a layer or from a server that lags. */
    @Test
    void whatIsGoneOnlyComesBackInANewerVersion() throws Exception {
        DataSet before = new DataSet();
        Node deleted = stop(before, 4, 4, 51, 4);
        OsmCacheDb.ingest(before.allPrimitives());
        assertEquals(1, OsmCacheUpdater.applyRefresh(List.of(new OsmCacheDb.ObjRef("n", 4)), new DataSet()));
        assertFalse(OsmCacheDb.needsIngest(deleted, true));
        assertEquals(0, OsmCacheDb.ingest(before.allPrimitives()).stops());
        assertFalse(OsmCacheDb.cachedKeysCopy(true).contains(OsmCacheDb.key(deleted)));

        DataSet undeleted = new DataSet();
        stop(undeleted, 4, 6, 51, 4);
        assertEquals(1, OsmCacheDb.ingest(undeleted.allPrimitives()).stops());
        assertTrue(OsmCacheDb.cachedKeysCopy(true).contains(OsmCacheDb.key(deleted)));
    }

    @Test
    void fetchAttemptsAreRememberedPerFeed() throws Exception {
        syncFeed();
        OsmCacheDb.recordFetchAttempt(FEED, "stop", List.of("s3"));
        assertEquals(Set.of("bad"), OsmCacheDb.missingStopIds(FEED, List.of("s3", "bad")));
        assertEquals(Set.of("s3"), OsmCacheDb.missingStopIds("other-feed", List.of("s3")));
    }

    @Test
    void outdatedSchemaIsRebuilt() throws Exception {
        Path file = tempDir.resolve("old.duckdb");
        try (java.sql.Connection c = org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge
                .openFileConnection(file); java.sql.Statement st = c.createStatement()) {
            st.execute("CREATE TABLE osm_stop (osm_type VARCHAR, osm_id BIGINT, strong BOOLEAN)");
        }
        OsmCacheDb.useDatabase(file);
        syncFeed();
        OsmCacheDb.ingest(sampleOsm().allPrimitives());
        assertFalse(rows("v_osm_stop_far").isEmpty());
    }

    private static void ingestAged(DataSet ds, int daysAgo) throws Exception {
        List<OsmCacheDb.Snapshot> snaps = new ArrayList<>();
        for (OsmPrimitive p : ds.allPrimitives()) {
            OsmCacheDb.Snapshot s = OsmCacheDb.snapshot(p);
            if (s != null) {
                snaps.add(s);
            }
        }
        OsmCacheDb.ingestSnapshots(snaps, Instant.now().minus(daysAgo, ChronoUnit.DAYS), false);
    }

    @Test
    void staleObjectsAreTheOldOnesInTheFeedArea() throws Exception {
        syncFeed();
        ingestAged(sampleOsm(), 30);
        Set<String> stale = OsmCacheDb.staleObjects(FEED, Instant.now().minus(7, ChronoUnit.DAYS), 100).stream()
            .map(r -> r.type() + r.id()).collect(Collectors.toSet());
        // n3 is outside the feed's area
        assertEquals(Set.of("n1", "n2", "n4", "r10"), stale);
        // recently confirmed objects are not checked (Overpass may lag behind a recent upload)
        assertTrue(OsmCacheDb.staleObjects(FEED, Instant.now().minus(60, ChronoUnit.DAYS), 100).isEmpty());
        assertEquals(2, OsmCacheDb.staleObjects(FEED, Instant.now(), 2).size());
    }

    @Test
    void anUploadIsTakenOverAtOnce() throws Exception {
        syncFeed();
        DataSet ds = sampleOsm();
        OsmCacheDb.ingest(ds.allPrimitives());
        Node renamed = (Node) ds.getPrimitiveById(1, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        Node deleted = (Node) ds.getPrimitiveById(4, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        long deletedKey = OsmCacheDb.key(deleted);
        renamed.put("name", "Een");
        renamed.setModified(true);
        deleted.setDeleted(true);
        UploadWatch.note(List.of(), List.of(renamed), List.of(deleted));

        // a change of the data set before the upload went through: nothing to take over yet
        assertFalse(UploadWatch.dataSetChanged(ds));

        // the upload: a new version for what was changed, and what was deleted leaves the data set
        renamed.setOsmId(1, 4);
        renamed.setModified(false);
        ds.removePrimitive(deleted);
        // the cache thread is busy with a long job: the upload does not wait for it
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        OsmCacheUpdater.submit(release::await);
        try {
            assertTrue(UploadWatch.dataSetChanged(ds));
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            OsmCacheUpdater.submitUpload(done::countDown);
            assertTrue(done.await(30, java.util.concurrent.TimeUnit.SECONDS));

            // stored while the cache thread is still busy
            assertFalse(OsmCacheDb.cachedKeysCopy(true).contains(deletedKey));
            OsmCacheDb.CachedObject stored = OsmCacheDb.collect(FEED, List.of("s1"), List.of(), List.of()).stream()
                .filter(o -> o.id() == 1).findFirst().orElseThrow();
            assertEquals(4, stored.version());
            assertTrue(stored.tagsJson().contains("Een"), stored.tagsJson());
        } finally {
            release.countDown();
        }
        // taken over once
        assertFalse(UploadWatch.dataSetChanged(ds));
    }

    @Test
    void refreshRemovesDeletedAndRetaggedObjects() throws Exception {
        syncFeed();
        ingestAged(sampleOsm(), 30);
        List<OsmCacheDb.ObjRef> stale = OsmCacheDb.staleObjects(FEED, Instant.now().minus(7, ChronoUnit.DAYS), 100);

        // Overpass answer: n1 unchanged, n2 retagged (no longer a stop), n4 and r10 deleted (absent)
        DataSet answer = new DataSet();
        stop(answer, 1, 3, 51.0, 4.0, "ref:De_Lijn", "s1", "name", "One");
        Node n2 = new Node(2, 2);
        n2.setCoor(new LatLon(51.0015, 4.001));
        n2.put("amenity", "bench");
        answer.addPrimitive(n2);

        assertEquals(3, OsmCacheUpdater.applyRefresh(stale, answer));
        Set<Long> cached = OsmCacheDb.cachedKeysCopy(true);
        assertTrue(cached.contains(OsmCacheDb.key(answer.getPrimitiveById(1,
            org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE))));
        assertFalse(cached.contains(OsmCacheDb.key(n2)));
        assertTrue(rows("v_route_stop_issues").isEmpty());
        // n1 was confirmed just now, so it is no longer stale
        assertTrue(OsmCacheDb.staleObjects(FEED, Instant.now().minus(7, ChronoUnit.DAYS), 100).isEmpty());
    }

    @Test
    void dateMarker() {
        assertTrue(OsmCacheDb.isCacheDateMarker("2026-12-01"));
        assertFalse(OsmCacheDb.isCacheDateMarker("route_12.gpx"));
        assertFalse(OsmCacheDb.isCacheDateMarker(null));
        // the marker must never be uploaded
        assertTrue(org.openstreetmap.josm.data.osm.AbstractPrimitive.getDiscardableKeys()
            .contains(OsmCacheDb.MARKER_KEY));
        // an fid that is not a date (e.g. from an import) does not hide a server object from the cache
        Node n = new Node(5, 1);
        n.setCoor(new LatLon(51.0, 4.0));
        n.put(OsmCacheDb.MARKER_KEY, "12345");
        assertTrue(OsmCacheDb.isServerCopy(n));
        n.put(OsmCacheDb.MARKER_KEY, "2026-01-02");
        assertFalse(OsmCacheDb.isServerCopy(n));
    }
    /** The GTFS stops near a stop, with the reference under the operator key and the OSM stops that carry it. */
    @Test
    void gtfsStopsNearTellTheReferenceAndWhoHasIt() throws Exception {
        OsmCacheDb.syncGtfsStops(FEED, "SELECT * FROM (VALUES ('gs:delijn:304181', 'A', 51.0, 4.0, '304181'), "
            + "('gs:delijn:304182', 'B', 51.0004, 4.0, '304182'), ('gs:delijn:999', 'Far', 51.01, 4.0, '999')) "
            + "t(stop_id, stop_name, lat, lon, stop_ref)", KEYS);
        DataSet ds = new DataSet();
        stop(ds, 1, 1, 51.0, 4.0, "ref:De_Lijn", "304181", "name", "Old stop");
        OsmCacheDb.ingest(ds.allPrimitives());

        List<OsmCacheDb.GtfsStopNear> near = OsmCacheDb.gtfsStopsNear(51.0001, 4.0, 100, 10);
        assertEquals(2, near.size(), "the one 1 km away is left out");
        assertEquals("304181", near.get(0).stopRef());
        assertEquals("ref:De_Lijn", near.get(0).refKey());
        assertEquals(1, near.get(0).holders().size());
        assertEquals(1L, near.get(0).holders().get(0).osmId());
        assertTrue(near.get(1).holders().isEmpty(), "304182 is not on any OSM stop: it is free");
    }

    /** Where no OSM stop has a reference of the feed, a line's routes are found by its number and the places. */
    @Test
    void routesAreFoundThroughStopsCloseByWhenNoneHasAReference() throws Exception {
        syncFeed();
        DataSet ds = new DataSet();
        Node near = stop(ds, 1, 1, 51.0001, 4.0, "name", "One");
        Node far = stop(ds, 2, 1, 51.0016, 4.001, "name", "67 m from s2");
        Relation line = new Relation(10, 1);
        line.put("type", "route");
        line.put("route", "bus");
        line.put("ref", "205");
        line.addMember(new RelationMember("platform", near));
        ds.addPrimitive(line);
        Relation away = new Relation(11, 1);
        away.put("type", "route");
        away.put("route", "bus");
        away.put("ref", "205");
        away.addMember(new RelationMember("platform", stop(ds, 3, 1, 51.02, 4.0)));
        ds.addPrimitive(away);
        Relation otherLine = new Relation(12, 1);
        otherLine.put("type", "route");
        otherLine.put("route", "bus");
        otherLine.put("ref", "20");
        otherLine.addMember(new RelationMember("platform", near));
        ds.addPrimitive(otherLine);
        OsmCacheDb.ingest(ds.allPrimitives());
        assertEquals(Set.of("n1", "r10"), collected(List.of("s1", "s2")));

        // once a stop has the reference, that decides
        far.put("gtfs:stop_id", "s1");
        far.setOsmId(2, 2);
        OsmCacheDb.ingest(ds.allPrimitives());
        assertEquals(Set.of("n2"), collected(List.of("s1", "s2")));
    }

    private static Set<String> collected(List<String> stopIds) throws Exception {
        return OsmCacheDb.collect(FEED, stopIds, List.of("L205D2"), List.of("205")).stream()
            .map(o -> o.type() + o.id()).collect(Collectors.toSet());
    }

    @Test
    void theQueryForALineOfAnUnknownOperatorAsksForItsNumber() {
        OsmCacheDb.BBox box = new OsmCacheDb.BBox(48, 16, 49, 17);
        java.util.Map<String, Set<String>> stops = java.util.Map.of("gtfs:stop_id", Set.of("1"));
        String byNumber = "][\"ref\"~\"(^|;) *(205) *(;|$)\",i](";
        String unknown = OsmCacheUpdater.buildQuery(box, stops, List.of("L205D2"), List.of("205"), false, "");
        assertTrue(unknown.contains("[\"route\"~\"^(bus|") && unknown.contains(")$\"" + byNumber), unknown);
        String known = OsmCacheUpdater.buildQuery(box, stops, List.of("L205D2"), List.of("205"), false, "ARRIVA");
        assertTrue(known.contains("[\"operator\"=\"ARRIVA\"" + byNumber), known);
        assertFalse(known.contains("[\"route\"~"), known);
    }

    /**
     * Real feeds: GTFS stop_id "gs:delijn:304181" is ref:De_Lijn=304181 in OSM, and OSM routes carry the public line
     * number in ref but no gtfs:route_id. The cache must still find both.
     */
    @Test
    void operatorRefsAndLineNumbersAreUsed() throws Exception {
        OsmCacheDb.syncGtfsStops(FEED, "SELECT * FROM (VALUES ('gs:delijn:304181', 'A', 51.0, 4.0, '304181'), "
            + "('gs:delijn:304182', 'B', 51.001, 4.001, '304182')) t(stop_id, stop_name, lat, lon, stop_ref)", KEYS);
        DataSet ds = new DataSet();
        Node a = stop(ds, 1, 1, 51.0, 4.0, "ref:De_Lijn", "304181");
        Node b = stop(ds, 2, 1, 51.001, 4.001, "ref:De_Lijn", "304182");
        Node other = stop(ds, 3, 1, 51.0005, 4.0005, "ref:De_Lijn", "999999");
        Relation line51 = new Relation(10, 1);
        line51.put("type", "route");
        line51.put("route", "bus");
        line51.put("ref", "51B");
        line51.addMember(new RelationMember("platform", a));
        line51.addMember(new RelationMember("platform", b));
        line51.addMember(new RelationMember("platform", other));
        ds.addPrimitive(line51);
        Relation line52 = new Relation(11, 1);
        line52.put("type", "route");
        line52.put("route", "bus");
        line52.put("ref", "52");
        line52.addMember(new RelationMember("platform", a));
        ds.addPrimitive(line52);
        OsmCacheDb.ingest(ds.allPrimitives());

        assertEquals(Set.of(), OsmCacheDb.missingStopIds(FEED, List.of("gs:delijn:304181", "gs:delijn:304182")));
        Set<String> ids = OsmCacheDb.collect(FEED, List.of("gs:delijn:304181", "gs:delijn:304182"),
            List.of("gr:delijn:15380"), List.of("51b")).stream().map(o -> o.type() + o.id())
            .collect(Collectors.toSet());
        // the stops, line 51b (case and number match) with its other stop, but not line 52
        assertEquals(Set.of("n1", "n2", "n3", "r10"), ids);
        assertEquals(Map.of("ref:De_Lijn", Set.of("304181"), "gtfs:stop_id", Set.of("gs:delijn:304181")),
            OsmCacheDb.stopKeyValues(FEED, KEYS, List.of("gs:delijn:304181")));
        // 999999 is not a stop of the feed
        assertEquals(Set.of("3"), col(rows("v_osm_stop_not_current"), "osm_id"));
    }

    @Test
    void routeIdsInBboxComeFromTheStoredRouteStops() throws Exception {
        syncFeed();
        assertFalse(OsmCacheDb.hasGtfsRouteStops(FEED));
        OsmCacheDb.syncGtfsRouteStops(FEED, "SELECT * FROM (VALUES ('r1', 's1'), ('r1', 's2'), ('r2', 'bad'), "
            + "('r3', 's3'), ('', 's1'), (NULL, 's2'), ('r1', 's1')) t(route_id, stop_id)");
        assertTrue(OsmCacheDb.hasGtfsRouteStops(FEED));
        assertFalse(OsmCacheDb.hasGtfsRouteStops("another-feed"));
        // r2 only calls at the broken stop at (0,0); empty and missing route ids are left out
        assertEquals(Set.of("r1", "r3"),
            OsmCacheDb.gtfsRouteIdsInBbox(FEED, new OsmCacheDb.BBox(50.9, 3.9, 51.1, 4.1)));
        assertEquals(Set.of("r1"),
            OsmCacheDb.gtfsRouteIdsInBbox(FEED, new OsmCacheDb.BBox(50.9, 3.9, 51.0015, 4.0015)));

        // syncing again replaces the pairs; a feed without trips is stored as having none
        OsmCacheDb.syncGtfsRouteStops(FEED, (String) null);
        assertTrue(OsmCacheDb.hasGtfsRouteStops(FEED));
        assertEquals(Set.of(), OsmCacheDb.gtfsRouteIdsInBbox(FEED, new OsmCacheDb.BBox(50.9, 3.9, 51.1, 4.1)));
    }

    @Test
    void tripVariantsRoundTripAndAreReplacedPerRoute() throws Exception {
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        LocalDate d2 = LocalDate.of(2026, 12, 31);
        OsmCacheDb.GtfsTripVariantRow a0 = new OsmCacheDb.GtfsTripVariantRow("r1", 0, List.of("s1", "s2", "s3"),
            12, "shape-a", "Centrum", "t1", "Mo-Fr 06:00-20:00", d1, d2, d1, d2);
        OsmCacheDb.GtfsTripVariantRow a1 = new OsmCacheDb.GtfsTripVariantRow("r1", 1, List.of("s2", "s3"),
            2, "", "", "t9", "", null, null, null, null);
        assertEquals(Set.of("r1", "r2"), OsmCacheDb.gtfsRoutesWithoutTripVariants(FEED, List.of("r1", "r2")));

        // r2 has no variants, and is stored as such
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r1", "r2"), List.of(a1, a0));
        assertEquals(Set.of(), OsmCacheDb.gtfsRoutesWithoutTripVariants(FEED, List.of("r1", "r2")));
        assertEquals(Set.of("r1"), OsmCacheDb.gtfsRoutesWithoutTripVariants("another-feed", List.of("r1")));
        assertEquals(List.of(a0, a1), OsmCacheDb.loadGtfsTripVariants(FEED, List.of("r1", "r2", "r3")));
        assertEquals(List.of(), OsmCacheDb.loadGtfsTripVariants(FEED, List.of("r2")));

        // storing r1 again replaces its variants and leaves the other routes alone
        OsmCacheDb.GtfsTripVariantRow b0 = new OsmCacheDb.GtfsTripVariantRow("r1", 0, List.of("s1"),
            1, "shape-b", "", "t2", "", d1, d1, d1, d2);
        OsmCacheDb.GtfsTripVariantRow c0 = new OsmCacheDb.GtfsTripVariantRow("r3", 0, List.of("s3", "s1"),
            4, "", "", "", "", null, null, d1, d2);
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r3"), List.of(c0));
        OsmCacheDb.replaceGtfsTripVariants(FEED, List.of("r1"), List.of(b0));
        assertEquals(List.of(b0, c0), OsmCacheDb.loadGtfsTripVariants(FEED, List.of("r1", "r2", "r3")));
    }
}
