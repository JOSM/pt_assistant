// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.spi.preferences.Config;

/** Stops in a row that a trusted route goes over are connected with its ways as one piece. */
class LearnedRunsTest {

    private final DataSet ds = new DataSet();
    private long nextNode = 1;

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @AfterEach
    void forget() {
        LearnedHops.learn(Map.of(100L, List.of(), 101L, List.of()));
    }

    private Node node(double lon, double lat) {
        Node n = new Node(nextNode++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stop(Node n, String name) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Way way(long id, Node... nodes) {
        Way w = new Way(id, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(long id, List<RelationMember> members) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        members.forEach(r::addMember);
        ds.addPrimitive(r);
        return r;
    }

    private Node[] stops = new Node[4];
    private Way[] roads = new Way[4];
    private Way grey;

    /** Four ways in a row, a stop in the middle of each; a trusted route 100 goes over all of them. */
    private Relation trusted() {
        double lon = 4.0;
        List<RelationMember> members = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Node a = i == 0 ? node(lon, 51.0) : roads[i - 1].lastNode();
            Node mid = stop(node(lon + 0.001, 51.0), "Stop " + (i + 1));
            Node b = node(lon + 0.002, 51.0);
            roads[i] = way(10 + i, a, mid, b);
            stops[i] = mid;
            lon += 0.002;
            members.add(new RelationMember("stop", mid));
        }
        for (Way w : roads) {
            members.add(new RelationMember("", w));
        }
        return route(100, members);
    }

    @Test
    void stopsInARowAreOneRunOfTheRouteThatGoesOverThem() {
        Relation r100 = trusted();
        LearnedHops.learn(Map.of(100L, LearnedHops.hopsOf(r100, 1.0)));
        List<String> keys = java.util.Arrays.stream(stops).map(LearnedHops::key).toList();

        List<LearnedHops.Run> runs = LearnedHops.runs(keys, 0, null);
        assertFalse(runs.isEmpty());
        assertEquals(4, runs.get(0).stops(), "all four stops in a row, not three single legs");
        assertEquals(List.of(10L, 11L, 12L, 13L), runs.get(0).wayIds(), "a way two legs share is listed once");
        assertEquals(3, LearnedHops.runs(keys, 1, null).get(0).stops(),
            "starting at the second stop there are three stops left");
        assertTrue(LearnedHops.runs(keys, 0, r100).isEmpty(), "what the route taught itself is no help");
    }

    @Test
    void theRunReplacesTheGreyWaysBetweenItsStops() {
        Relation r100 = trusted();
        LearnedHops.learn(Map.of(100L, LearnedHops.hopsOf(r100, 1.0)));

        // the edited route: the same stops, the first and last way, and a grey way that goes round instead
        Node far = node(4.003, 51.001);
        grey = way(20, roads[0].lastNode(), far, roads[3].firstNode());
        List<RelationMember> members = new ArrayList<>();
        for (Node s : stops) {
            members.add(new RelationMember("stop", s));
        }
        members.add(new RelationMember("", roads[0]));
        members.add(new RelationMember("", grey));
        members.add(new RelationMember("", roads[3]));
        Relation r101 = route(101, members);

        StopLegConnector.Plan plan = StopLegConnector.plan(r101, null);
        assertEquals(3, plan.legs().size());
        assertTrue(plan.legs().stream().allMatch(StopLegConnector.LegPlan::inRun), "one run over all the legs");
        assertEquals(List.of(roads[0], roads[1], roads[2], roads[3]), plan.chain(),
            "the ways of the run, each once, in order");
        assertEquals(List.of(grey), plan.removed(), "the grey way is replaced");
        assertEquals(List.of(roads[1], roads[2]), plan.added());
    }

    @Test
    void withoutARunTheRouteIsConnectedAsBefore() {
        Relation r100 = trusted();
        // nothing learned
        LearnedHops.learn(Map.of(100L, List.of()));
        Node far = node(4.003, 51.001);
        grey = way(20, roads[0].lastNode(), far, roads[3].firstNode());
        List<RelationMember> members = new ArrayList<>();
        members.add(new RelationMember("stop", stops[0]));
        members.add(new RelationMember("stop", stops[3]));
        members.add(new RelationMember("", roads[0]));
        members.add(new RelationMember("", grey));
        members.add(new RelationMember("", roads[3]));
        Relation r101 = route(101, members);
        StopLegConnector.Plan plan = StopLegConnector.plan(r101, null);
        assertTrue(plan.legs().stream().noneMatch(StopLegConnector.LegPlan::inRun));
        assertTrue(plan.legs().get(0).existing(), "the route's own joined ways stay");
        assertEquals(r100.getUniqueId(), 100L);
    }
}
