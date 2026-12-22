// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * The edge that "Remove" (key 9 or Q) takes out: the current way and the ways before it up to a junction. With
 * only the route's own ways loaded every node looks junction-free, and the edge used to run back to the start of
 * the route, taking almost all of it out.
 */
class RoutingHelperEdgeTest {

    @BeforeAll
    static void init() {
        Config.setPreferencesInstance(new Preferences());
        Config.setUrlsProvider(JosmUrls.getInstance());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private final Way[] ways = new Way[4];
    private Relation route;

    /** A straight route of four ways with no side roads. */
    private RoutingHelperHarness helper() throws Exception {
        Node previous = node(0);
        for (int i = 0; i < ways.length; i++) {
            Node next = node(i + 1);
            Way w = new Way(100 + i, 1);
            w.setNodes(List.of(previous, next));
            w.put("highway", "secondary");
            ds.addPrimitive(w);
            ways[i] = w;
            previous = next;
        }
        route = RoutingHelperHarness.busRoute(ds, ways);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.currentIndex = 3;
        h.currentWay = ways[3];
        return h;
    }

    private Node node(int i) {
        Node n = new Node(1000 + i, 1);
        n.setCoor(new LatLon(51.0, 4.0 + i * 0.001));
        ds.addPrimitive(n);
        return n;
    }

    @Test
    void withoutTheAreaAroundItDownloadedOnlyTheCurrentWayIsTheEdge() throws Exception {
        RoutingHelperHarness h = helper();
        assertEquals(List.of(ways[3]), h.findCurrentEdge());
    }

    @Test
    void whereTheAreaIsDownloadedTheEdgeRunsBackButKeepsTheFirstWay() throws Exception {
        RoutingHelperHarness h = helper();
        ds.addDataSource(new DataSource(new Bounds(50.99, 3.99, 51.01, 4.01), "test"));
        assertEquals(List.of(ways[3], ways[2], ways[1]), h.findCurrentEdge());
    }

    @Test
    void aSideRoadEndsTheEdge() throws Exception {
        RoutingHelperHarness h = helper();
        ds.addDataSource(new DataSource(new Bounds(50.99, 3.99, 51.01, 4.01), "test"));
        Node side = new Node(2000, 1);
        side.setCoor(new LatLon(51.001, 4.003));
        ds.addPrimitive(side);
        Way sideRoad = new Way(200, 1);
        sideRoad.setNodes(List.of(ways[2].lastNode(), side));
        sideRoad.put("highway", "residential");
        ds.addPrimitive(sideRoad);
        assertEquals(List.of(ways[3]), h.findCurrentEdge());
    }

    @Test
    void theCurrentWayIsFoundWhenTheIndexHasComeToPointAtAStop() throws Exception {
        RoutingHelperHarness h = helper();
        Node stop = node(9);
        stop.put("public_transport", "stop_position");
        h.members.add(3, new RelationMember("stop", stop));
        assertEquals(4, h.currentWayIndex());
    }

    @Test
    void aCurrentWayThatIsNoLongerAMemberHasNoIndex() throws Exception {
        RoutingHelperHarness h = helper();
        h.members.remove(3);
        assertEquals(-1, h.currentWayIndex());
    }
}
