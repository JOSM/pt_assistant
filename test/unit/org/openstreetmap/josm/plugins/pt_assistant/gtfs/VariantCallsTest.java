// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Tests the platforms of a variant when the feed has one stop for both sides of the street, as the Swedish one has.
 * A road goes east, with a pole on either side at each of the four stops.
 */
class VariantCallsTest {
    private static final GtfsOperatorProfile PROFILE = GtfsOperatorProfile.GENERIC;
    private static final GtfsRoute LINE = new GtfsRoute("r448c", "448C", "", 3, "");
    private static final GtfsVariant EAST = new GtfsVariant("r448c", List.of("s0", "s1", "s2", "s3"), 5, "", "D");
    private static final GtfsVariant WEST = new GtfsVariant("r448c", List.of("s3", "s2", "s1", "s0"), 5, "", "A");
    private static final String[] NAMES = {"Alpha", "Bravo", "Charlie", "Delta"};
    /** About ten metres. */
    private static final double TEN_METRES = 0.00009;

    private final DataSet ds = new DataSet();
    private final Map<String, GtfsStop> stops = new LinkedHashMap<>();
    /** The poles south of the road, where vehicles to the east stop. */
    private final List<OsmPrimitive> south = new ArrayList<>();
    private final List<OsmPrimitive> north = new ArrayList<>();
    private long nextId = 1000;

    @BeforeAll
    static void init() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void street() {
        List<Node> road = new ArrayList<>();
        for (int i = -1; i <= NAMES.length; i++) {
            road.add(node(59.3, 18 + i * 0.01));
        }
        Way way = new Way();
        way.setOsmId(nextId++, 1);
        way.setNodes(road);
        way.put("highway", "residential");
        ds.addPrimitive(way);
        for (int i = 0; i < NAMES.length; i++) {
            south.add(pole(59.3 - TEN_METRES, 18 + i * 0.01, NAMES[i]));
            north.add(pole(59.3 + TEN_METRES, 18 + i * 0.01, NAMES[i]));
            // on one side by turns, so that the nearest pole is wrong half of the time
            stops.put("s" + i, new GtfsStop("s" + i, "", i == 0 ? "Town Alpha" : NAMES[i],
                59.3 + (i % 2 == 0 ? 1 : -1) * TEN_METRES / 2, 18 + i * 0.01, ""));
        }
    }

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        n.setOsmId(nextId++, 1);
        ds.addPrimitive(n);
        return n;
    }

    private Node pole(double lat, double lon, String name) {
        Node n = node(lat, lon);
        n.put("highway", "bus_stop");
        n.put("name", name);
        return n;
    }

    private Relation route(List<OsmPrimitive> poles, String role) {
        Relation r = new Relation();
        r.setOsmId(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", "448C");
        poles.forEach(p -> r.addMember(new RelationMember(role, p)));
        ds.addPrimitive(r);
        return r;
    }

    private List<VariantCalls.Call> calls(GtfsVariant variant) {
        return VariantCalls.of(variant, LINE, stops, GtfsOsmIntegrator.indexPlatformsByRef(ds, PROFILE), ds, PROFILE);
    }

    private List<OsmPrimitive> platforms(GtfsVariant variant) {
        return calls(variant).stream().map(VariantCalls.Call::platform).toList();
    }

    private static List<OsmPrimitive> reversed(List<OsmPrimitive> poles) {
        List<OsmPrimitive> out = new ArrayList<>(poles);
        Collections.reverse(out);
        return out;
    }

    @Test
    void eachDirectionHasThePolesOnItsOwnSide() {
        assertEquals(south, platforms(EAST));
        assertEquals(reversed(north), platforms(WEST));
    }

    @Test
    void feedWithAStopForEachSideKeepsThem() {
        stops.put("s1b", new GtfsStop("s1b", "", NAMES[1], 59.3 + TEN_METRES, 18.01, ""));
        assertTrue(calls(EAST).get(1).others().isEmpty());
        GtfsVariant other = new GtfsVariant("r448c", List.of("s0", "s1b", "s2", "s3"), 5, "", "D");
        assertSame(north.get(1), platforms(other).get(1));
    }

    @Test
    void railwayPlatformIsNoBusStop() {
        Node rail = node(59.3 - TEN_METRES / 2, 18.01);
        rail.put("railway", "platform");
        rail.put("public_transport", "platform");
        assertEquals(south, platforms(EAST));
        assertFalse(VariantCalls.servesMode(rail, "bus"));
        assertTrue(VariantCalls.servesMode(rail, "train"));
        assertFalse(VariantCalls.servesMode(south.get(0), "train"));
        rail.put("bus", "yes");
        assertTrue(VariantCalls.servesMode(rail, "bus"));
    }

    @Test
    void poleWithTheLineGoesBeforeOthers() {
        Node bay = pole(59.3 - 2 * TEN_METRES, 18.02, NAMES[2]);
        bay.put("route_ref", "418; 448C");
        south.get(2).put("route_ref", "418");
        assertSame(bay, platforms(EAST).get(2));
    }

    @Test
    void numbersOfAnotherKindDoNotRuleAPoleOut() {
        south.get(1).put("ref", "10911");
        assertSame(south.get(1), platforms(EAST).get(1));
        // the feed has such numbers too: this is the pole of another stop
        south.get(1).put("ref", "s7");
        assertSame(north.get(1), platforms(EAST).get(1));
    }

    @Test
    void routeWithTheRoleStopIsMatchedInEachDirection() {
        List<Relation> routes = List.of(route(reversed(north), "stop"), route(south, "stop"));
        var index = GtfsOsmIntegrator.indexPlatformsByRef(ds, PROFILE);
        var variants = List.of(EAST, WEST);
        int[] matches = GtfsRouteMatcher.matchCalls(variants, variants.stream()
            .map(v -> GtfsOsmIntegrator.resolveVariantCalls(v, LINE, stops, index, ds, PROFILE)).toList(),
            routes, Map.of("r448c", LINE), PROFILE);
        assertEquals(1, matches[0]);
        assertEquals(0, matches[1]);
    }

    @Test
    void matchedRouteKeepsItsPolesAndGetsPlatformRoles() {
        // the mapper knows that the bus calls on the other side at Bravo
        List<OsmPrimitive> own = List.of(south.get(0), north.get(1), south.get(2), south.get(3));
        Relation route = route(own, "stop");
        route.setMember(3, new RelationMember("stop_exit_only", south.get(3)));
        GtfsOsmIntegrator.buildApplyVariantCommand(ds, LINE, EAST, null, stops, route, true, PROFILE).executeCommand();
        assertEquals(own, route.getMembers().stream().map(RelationMember::getMember).toList());
        assertEquals(List.of("platform", "platform", "platform", "platform_exit_only"),
            route.getMembers().stream().map(RelationMember::getRole).toList());
    }

    @Test
    void stopPositionsAreNoPlatforms() {
        Node position = node(59.3, 18.0001);
        position.put("public_transport", "stop_position");
        position.put("highway", "bus_stop");
        Relation route = route(List.of(position), "stop");
        assertTrue(GtfsRouteMatcher.platformSequence(route).isEmpty());
        // a pole that is in the route as stop and as platform is one stop
        Relation twice = route(List.of(south.get(0)), "stop");
        twice.addMember(new RelationMember("platform", south.get(0)));
        assertEquals(1, GtfsRouteMatcher.platformSequence(twice).size());
    }

    @Test
    void otherSideOfTheStreetIsReadWithTheStop(@TempDir Path dir) throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("COPY (SELECT 'a1' AS stop_id, 'Alpha' AS stop_name, 59.3 AS stop_lat, 18.0 AS stop_lon, "
                + "NULL AS location_type UNION ALL SELECT 'a2', 'Alpha', 59.3002, 18.0, 0 "
                + "UNION ALL SELECT 'station', 'Alpha', 59.3001, 18.0, 1 "
                + "UNION ALL SELECT 'far', 'Alpha', 59.4, 18.0, 0 UNION ALL SELECT 'b', 'Bravo', 59.3, 18.0, 0) TO '"
                + DuckDbBridge.escapeSqlString(dir.resolve("stops.parquet").toString()) + "' (FORMAT PARQUET)");
        }
        assertEquals(Set.of("a1", "a2"), new DuckDbGtfsFeed(dir).loadStopsAndNamesakes(List.of("a1")).keySet());
    }
}
