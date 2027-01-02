// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** A roundabout that is in the route as one closed way is joined to the roads that end at any of its nodes. */
@BasicPreferences
@Projection
class RoutingHelperWholeRoundaboutTest {
    private final DataSet ds = new DataSet();

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "secondary");
        ds.addPrimitive(w);
        return w;
    }

    @Test
    void noQuestionAtARoundaboutThatIsJoined() throws Exception {
        Node north = node(49.1701, 10.07);
        Node east = node(49.17, 10.0702);
        Node south = node(49.1699, 10.07);
        Node west = node(49.17, 10.0698);
        Node start = node(49.18, 10.07);
        Node middle = node(49.175, 10.07);
        Node end = node(49.16, 10.07);
        // drawn from the east: no road of the route ends there
        Way ring = way(east, north, west, south, east);
        ring.put("junction", "roundabout");
        way(east, node(49.17, 10.08));
        Relation route = RoutingHelperHarness.busRoute(ds, way(start, middle), way(middle, north), ring, way(south, end));
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.callNextWay(0);
        assertEquals(List.of(), helper.multiWayProposals);
        assertEquals(List.of(), helper.proposals);
        assertEquals(1, helper.ended, "the helper went on to the end of the route");
        assertEquals(4, helper.members.size());
    }
}
