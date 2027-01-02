// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * A street with a side for each direction ends at a main road. The route had the wrong side and the piece of the main
 * road between the two sides. Once the right side is chosen, that piece is of no use.
 */
@BasicPreferences
@Projection
class RoutingHelperSideTripTest {
    private DataSet ds;
    private Node westCorner;
    private Way street;
    private Way rightSide;
    private Way between;
    private Way road;
    private Way on;

    @BeforeEach
    void corner() {
        ds = new DataSet();
        Node start = node(49.1370, 10.0670);
        Node split = node(49.1380, 10.0680);
        westCorner = node(49.1390, 10.0685);
        Node eastCorner = node(49.1389, 10.0688);
        Node bridge = node(49.1380, 10.0710);
        street = way(start, split);
        rightSide = way(split, eastCorner);
        rightSide.put("oneway", "yes");
        between = way(westCorner, eastCorner);
        road = way(eastCorner, bridge);
        on = way(bridge, node(49.1370, 10.0730));
    }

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

    /** Returns the ways of the route after the right side of the street was chosen. */
    private List<Way> choose(Relation route) throws Exception {
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.currentIndex = helper.members.size() - 4;
        helper.callNextWay(helper.currentIndex);
        assertEquals(List.of(List.of(rightSide)), helper.multiWayProposals);
        helper.getNextWayAfterSelection(List.of(rightSide));
        assertEquals(1, helper.ended);
        return StopLegConnector.routeWays(helper.members);
    }

    @Test
    void thePieceBetweenTheTwoSidesGoesToo() throws Exception {
        assertEquals(List.of(street, rightSide, road, on), choose(RoutingHelperHarness.busRoute(ds, street, between, road, on)));
    }

    @Test
    void aPieceWithAStopStays() throws Exception {
        Relation route = RoutingHelperHarness.busRoute(ds, street, between, road, on);
        Node stop = node(49.13905, 10.0685);
        stop.put("highway", "bus_stop");
        stop.put("public_transport", "platform");
        route.addMember(0, new RelationMember("platform", stop));
        assertEquals(List.of(street, rightSide, between, road, on), choose(route));
    }
}
