// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests that a GTFS variant is not given the OSM route of another line, nor one with the mapper's changes unasked. */
class GtfsRouteMatcherLineTest {
    private static final GtfsRoute BUS_43B = new GtfsRoute("r43b", "43b", "", 3, "");

    private final DataSet ds = new DataSet();
    private final List<Node> platforms = new ArrayList<>();

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private Relation route(long id, String ref, int firstStop, int stops) {
        while (platforms.size() < firstStop + stops) {
            Node n = new Node(new LatLon(51.2 + platforms.size() * 0.01, 4.4));
            n.setOsmId(1000 + platforms.size(), 1);
            ds.addPrimitive(n);
            platforms.add(n);
        }
        Relation r = new Relation();
        r.setOsmId(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        if (ref != null) {
            r.put("ref", ref);
        }
        platforms.subList(firstStop, firstStop + stops).forEach(p -> r.addMember(new RelationMember("platform", p)));
        ds.addPrimitive(r);
        return r;
    }

    /** Matches a variant of the 43b that calls at the first {@code stops} platforms. */
    private static int match(int stops, String shapeId, Relation... routes) {
        List<PlatformKey> keys = new ArrayList<>();
        for (int i = 0; i < stops; i++) {
            keys.add(new PlatformKey(OsmPrimitiveType.NODE, 1000 + i));
        }
        GtfsVariant variant = new GtfsVariant("r43b", List.of("a", "b"), 5, shapeId, "End");
        return GtfsRouteMatcher.matchRoutes(List.of(variant), List.of(keys), List.of(routes),
            Map.of("r43b", BUS_43B), GtfsOperatorProfile.GENERIC)[0];
    }

    @Test
    void routeOfAnotherLineIsNotReused() {
        // all the stops are shared, and the 437 has no gtfs:route_id
        assertEquals(-1, match(6, "", route(1, "437", 0, 6)));
    }

    @Test
    void routeOfAnotherLineIsNotReusedForItsShape() {
        Relation r = route(1, "437", 0, 6);
        r.put("gtfs:shape_id", "shape");
        assertEquals(-1, match(6, "shape", r));
    }

    @Test
    void refOfTheRouteMasterCounts() {
        Relation r = route(1, null, 0, 6);
        assertEquals(0, match(6, "", r));
        Relation master = new Relation();
        master.put("type", "route_master");
        master.put("ref", "437");
        master.addMember(new RelationMember("", r));
        ds.addPrimitive(master);
        assertEquals(-1, match(6, "", r));
    }

    @Test
    void routeOfTheLineIsPreferredOverOneWithoutRef() {
        assertEquals(1, match(6, "", route(1, null, 0, 6), route(2, "43B", 0, 6)));
    }

    @Test
    void routeOfTheLineMayDifferInHalfOfItsStops() {
        assertEquals(0, match(6, "", route(1, "43b", 3, 6)));
    }

    @Test
    void routeWithoutLineNeedsNearlyTheSameStops() {
        assertEquals(-1, match(6, "", route(1, null, 3, 6)));
        assertEquals(0, match(6, "", route(2, null, 1, 5)));
    }

    @Test
    void operatorsOwnLineNumberDecidesBeforeRef() {
        GtfsOperatorProfile deLijn = GtfsOperatorProfile.loadAllProfiles().stream()
            .filter(p -> "ref:De_Lijn".equals(p.getOperatorRefKey())).findFirst().orElseThrow();
        assertEquals(GtfsLineIdentity.Verdict.SAME,
            GtfsLineIdentity.compare("", "3043", "43", "De Lijn", "3043", "43b", deLijn));
        assertEquals(GtfsLineIdentity.Verdict.DIFFERENT,
            GtfsLineIdentity.compare("", "3437", "43b", "De Lijn", "3043", "43b", deLijn));
        assertEquals(GtfsLineIdentity.Verdict.SAME,
            GtfsLineIdentity.compare("", "", "43b", "TEC;De Lijn", "3043", "43b", deLijn));
        assertEquals(GtfsLineIdentity.Verdict.DIFFERENT,
            GtfsLineIdentity.compare("", "", "43b", "TEC", "3043", "43b", deLijn));
    }

    @Test
    void onlyChangesOfTheMapperAreAskedAbout() {
        Relation r = route(1, "43b", 0, 3);
        r.setModified(false);
        assertFalse(GtfsUnsavedRoutes.isUnsaved(r));
        assertFalse(GtfsUnsavedRoutes.hasOtherChanges(r));

        r.put("note", "mapper");
        r.setModified(true);
        assertTrue(GtfsUnsavedRoutes.hasOtherChanges(r));

        GtfsUnsavedRoutes.remember(ds, List.of(r));
        assertTrue(GtfsUnsavedRoutes.isUnsaved(r));
        assertFalse(GtfsUnsavedRoutes.hasOtherChanges(r));

        r.removeMember(0);
        assertTrue(GtfsUnsavedRoutes.hasOtherChanges(r));
    }
}
