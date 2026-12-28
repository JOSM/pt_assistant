// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** Line 1 of Żyrardów, which OSM has as a line of the operator that ran it before. */
@BasicPreferences
class OtherOperatorRoutesTest {
    private static final GtfsRoute LINE_1 = new GtfsRoute("1", "1", "Spółdzielcza - Dworzec PKP", 3, "D32F2F");

    private final DataSet ds = new DataSet();
    private final Map<String, GtfsStop> stops = new LinkedHashMap<>();
    private final List<Node> platforms = new ArrayList<>();
    private final Relation route = new Relation(8199941, 1);
    private final Relation master = new Relation(8199942, 1);
    private GtfsOperatorProfile profile;
    private GtfsVariant variant;

    @BeforeEach
    void setUp() throws Exception {
        String json = "{\"id\":\"zpa\",\"name\":\"ZPA\",\"operatorTag\":\"Żyrardowskie Przewozy\",\"operatorRefKey\":\"ref:ZPA\"}";
        profile = GtfsOperatorProfile.fromJson(new java.io.ByteArrayInputStream(
            json.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Way road = new Way(500, 1);
        List<Node> roadNodes = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            double lat = 52.05 + i * 0.005;
            stops.put("s" + i, new GtfsStop("s" + i, "01", "Stop " + i, lat, 20.44, ""));
            Node platform = node(100 + i, lat, 20.44005);
            platform.put("public_transport", "platform");
            platforms.add(platform);
            Node position = node(200 + i, lat, 20.4401);
            position.put("public_transport", "stop_position");
            roadNodes.add(position);
            if (i < 5) {
                route.addMember(new RelationMember("stop", position));
                route.addMember(new RelationMember("platform", platform));
            }
        }
        road.setNodes(roadNodes);
        road.put("highway", "tertiary");
        ds.addPrimitive(road);
        route.addMember(new RelationMember("", road));
        tag(route, "type", "route", "route", "bus", "ref", "1", "operator", "PKS Grodzisk Mazowiecki",
            "operator:wikidata", "Q1", "network", "Komunikacja Miejska Żyrardów");
        ds.addPrimitive(route);
        tag(master, "type", "route_master", "route_master", "bus", "ref", "1", "operator", "PKS Grodzisk Mazowiecki",
            "operator:wikidata", "Q1");
        master.addMember(new RelationMember("", route));
        ds.addPrimitive(master);
        variant = new GtfsVariant("1", List.copyOf(stops.keySet()), 11, "1-SPO", "Spółdzielcza");
    }

    private Node node(long id, double lat, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private static void tag(Relation r, String... tags) {
        for (int i = 0; i < tags.length; i += 2) {
            r.put(tags[i], tags[i + 1]);
        }
    }

    private List<OtherOperatorRoutes.Candidate> find(Set<Relation> used) {
        return OtherOperatorRoutes.find(List.of(variant), used, stops, Map.of("1", LINE_1), ds, profile);
    }

    @Test
    void theRouteOfTheFormerOperatorIsFoundButNotMatchedUnasked() {
        var index = GtfsOsmIntegrator.indexPlatformsByRef(ds, profile);
        var keys = GtfsOsmIntegrator.resolveVariantPlatformKeys(variant, stops, index, ds, profile);
        assertEquals(6, keys.size());
        assertEquals(-1, GtfsRouteMatcher.matchRoutes(List.of(variant), List.of(keys), List.of(route),
            Map.of("1", LINE_1), profile)[0]);
        assertEquals(List.of(new OtherOperatorRoutes.Candidate(variant, route, 5, 6, 5)), find(Set.of()));
        assertEquals(List.of(), find(Set.of(route)));
    }

    @Test
    void anotherNumberOrOtherStopsOrTheOwnOperatorIsNoCandidate() {
        route.put("ref", "2");
        assertEquals(List.of(), find(Set.of()));
        route.put("ref", "1");
        route.put("gtfs:route_id", "7");
        assertEquals(List.of(), find(Set.of()), "the route of another line of a feed");
        route.remove("gtfs:route_id");
        route.put("operator", "Żyrardowskie Przewozy");
        assertEquals(List.of(), find(Set.of()), "this one is matched without asking");
        route.put("operator", "PKS Grodzisk Mazowiecki");
        route.setMembers(route.getMembers().subList(0, 4));
        assertEquals(1, find(Set.of()).size());
        route.setMembers(route.getMembers().subList(0, 2));
        assertEquals(List.of(), find(Set.of()));
    }

    @Test
    void aRouteThatIsTakenOverGetsTheOperatorAndKeepsItsWaysAndStopPositions() {
        Command command = GtfsOsmIntegrator.buildApplyLineCommand(ds, GtfsLine.groupRoutes(List.of(LINE_1), profile).get(0),
            List.of(new GtfsOsmIntegrator.VariantApplySpec(LINE_1, variant, null, route)), stops, true, profile);
        long relations = ds.getRelations().size();
        assertTrue(command.executeCommand());
        assertEquals(relations, ds.getRelations().size());
        for (Relation r : List.of(route, master)) {
            assertEquals("Żyrardowskie Przewozy", r.get("operator"));
            assertNull(r.get("operator:wikidata"), "that of the former operator");
        }
        assertEquals("Komunikacja Miejska Żyrardów", route.get("network"));
        assertEquals("1", route.get("gtfs:route_id"));
        assertEquals(6, route.getMembers().stream().filter(m -> m.getRole().startsWith("platform")).count());
        assertEquals(5, route.getMembers().stream().filter(m -> m.getRole().startsWith("stop")).count());
        assertSame(platforms.get(5), route.getMembers().get(10).getMember());
        assertEquals(1, route.getMembers().stream().filter(RelationMember::isWay).count());
        command.undoCommand();
        assertEquals("Q1", route.get("operator:wikidata"));
        assertEquals("PKS Grodzisk Mazowiecki", master.get("operator"));
    }
}
