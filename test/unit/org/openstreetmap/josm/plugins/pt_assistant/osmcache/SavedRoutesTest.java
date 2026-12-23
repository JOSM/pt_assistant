// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Routes that were edited and saved to a file, but not uploaded, are kept in the cache and stand in for their server
 * copies until the server moves on.
 */
class SavedRoutesTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static final OsmCacheDb.BBox AREA = new OsmCacheDb.BBox(50.9, 3.9, 51.1, 4.1);

    private static OsmCacheDb.CachedRouteRow route(long id, int version, String ref) {
        return new OsmCacheDb.CachedRouteRow(id, version, "Bus " + ref, ref, "bus", null, null, null, null, null,
            null, Map.of("type", "route", "route", "bus", "ref", ref), Instant.EPOCH, null, Map.of(),
            List.of(new OsmCacheDb.CachedRouteStopMember(1, "n", 5, "platform", "Kerk", 51.0, 4.0, Map.of())));
    }

    private Path file(String name) throws Exception {
        return Files.writeString(tempDir.resolve(name), "<osm/>");
    }

    @Test
    void onlyTheNewAndModifiedRoutesAreTakenWithTheirStopsAsTheyAreNow() {
        DataSet ds = new DataSet();
        Node platform = new Node(new LatLon(51.0, 4.0));
        platform.put("public_transport", "platform");
        platform.put("name", "Kerk");
        Node position = new Node(new LatLon(51.0, 4.0001));
        ds.addPrimitive(platform);
        ds.addPrimitive(position);
        Relation created = new Relation();
        created.put("type", "route");
        created.put("route", "bus");
        created.put("ref", "1");
        created.setMembers(List.of(new RelationMember("stop", position), new RelationMember("platform", platform)));
        ds.addPrimitive(created);
        Relation untouched = new Relation(100, 3);
        untouched.put("type", "route");
        untouched.put("route", "bus");
        ds.addPrimitive(untouched);
        Relation edited = new Relation(101, 4);
        edited.put("type", "route");
        edited.put("route", "bus");
        ds.addPrimitive(edited);
        edited.put("ref", "2");
        edited.setModified(true);

        List<OsmCacheDb.CachedRouteRow> rows = SavedRoutes.editedRoutes(ds);
        assertEquals(2, rows.size());
        OsmCacheDb.CachedRouteRow newOne = rows.stream().filter(r -> r.osmId() < 0).findFirst().orElseThrow();
        assertEquals(0, newOne.version());
        assertEquals("1", newOne.ref());
        // a route with platforms counts only those as its stops
        assertEquals(1, newOne.stopMembers().size());
        assertEquals("Kerk", newOne.stopMembers().get(0).name());
        assertEquals(1, newOne.stopMembers().get(0).seq());
        OsmCacheDb.CachedRouteRow modified = rows.stream().filter(r -> r.osmId() == 101).findFirst().orElseThrow();
        assertEquals(4, modified.version());
        assertEquals("2", modified.ref());
    }

    @Test
    void aSavedRouteStandsInForItsServerCopyUntilTheServerMovesOn() throws Exception {
        String file = file("work.osm").toString();
        OsmCacheDb.CachedRouteRow saved = route(10, 3, "10 edited");
        List<SavedRoutes.Saved> keep = List.of(new SavedRoutes.Saved(file, Instant.now(), saved));

        List<OsmCacheDb.CachedRouteRow> same = SavedRoutes.overlay(List.of(route(10, 3, "10")), keep, AREA);
        assertEquals(1, same.size());
        assertTrue(same.get(0).isSaved());
        assertEquals("10 edited", same.get(0).ref());
        assertEquals(file, same.get(0).savedIn());

        // uploaded since, or changed by someone else: the server copy counts again
        List<OsmCacheDb.CachedRouteRow> newer = SavedRoutes.overlay(List.of(route(10, 4, "10")), keep, AREA);
        assertFalse(newer.get(0).isSaved());
        assertEquals("10", newer.get(0).ref());
    }

    @Test
    void newRoutesOfTwoFilesKeepTheirOwnIds() throws Exception {
        String a = file("a.osm").toString();
        String b = file("b.osm").toString();
        List<OsmCacheDb.CachedRouteRow> out = SavedRoutes.overlay(List.of(route(10, 1, "10")), List.of(
            new SavedRoutes.Saved(a, Instant.now(), route(-1, 0, "1")),
            new SavedRoutes.Saved(b, Instant.now(), route(-1, 0, "2"))), AREA);
        assertEquals(3, out.size());
        assertEquals(3, out.stream().map(OsmCacheDb.CachedRouteRow::osmId).distinct().count());
        assertNotEquals(out.get(1).savedIn(), out.get(2).savedIn());
    }

    @Test
    void theRoutesOfAFileThatIsGoneOrElsewhereAreLeftOut() throws Exception {
        String gone = tempDir.resolve("gone.osm").toString();
        String here = file("here.osm").toString();
        OsmCacheDb.CachedRouteRow far = new OsmCacheDb.CachedRouteRow(-2, 0, null, "far", "bus", null, null, null,
            null, null, null, Map.of(), Instant.EPOCH, null, Map.of(),
            List.of(new OsmCacheDb.CachedRouteStopMember(1, "n", 6, "platform", null, 40.0, 4.0, Map.of())));
        List<OsmCacheDb.CachedRouteRow> out = SavedRoutes.overlay(List.of(), List.of(
            new SavedRoutes.Saved(gone, Instant.now(), route(-1, 0, "1")),
            new SavedRoutes.Saved(here, Instant.now(), far)), AREA);
        assertTrue(out.isEmpty());
    }

    @Test
    void storesReplacesPerFileAndLoads() throws Exception {
        assumeTrue(DuckDbBridge.isAvailable());
        OsmCacheDb.useDatabase(tempDir.resolve("osm_cache.duckdb"));
        try {
            Instant at = Instant.parse("2026-12-22T10:00:00Z");
            OsmCacheDb.storeSavedRoutes("/work/a.osm", at, List.of(route(10, 3, "10"), route(-1, 0, "1")));
            OsmCacheDb.storeSavedRoutes("/work/b.osm", at, List.of(route(11, 2, "11")));

            List<SavedRoutes.Saved> loaded = OsmCacheDb.loadSavedRoutes();
            assertEquals(3, loaded.size());
            OsmCacheDb.CachedRouteRow ten = loaded.stream().map(SavedRoutes.Saved::row)
                .filter(r -> r.osmId() == 10).findFirst().orElseThrow();
            assertEquals(3, ten.version());
            assertEquals("10", ten.ref());
            assertEquals("/work/a.osm", ten.savedIn());
            assertEquals(route(10, 3, "10").stopMembers(), ten.stopMembers());
            assertNull(ten.routeMasterId());

            // saving a file again replaces what was kept for it, and only that
            OsmCacheDb.storeSavedRoutes("/work/a.osm", at, List.of());
            assertEquals(List.of(11L), OsmCacheDb.loadSavedRoutes().stream().map(s -> s.row().osmId()).toList());
        } finally {
            OsmCacheDb.useDatabase(null);
        }
    }
}
