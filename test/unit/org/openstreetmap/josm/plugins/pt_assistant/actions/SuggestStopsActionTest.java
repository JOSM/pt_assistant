// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWaySideLookup.SideFilter;

class SuggestStopsActionTest {

    @Test
    void testSuggestStopsOrdersAlongDirectedWaysAndFiltersBySide() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0000, 4.0000));
        Node n2 = new Node(new LatLon(50.0010, 4.0000));
        Node n3 = new Node(new LatLon(50.0020, 4.0000));

        // w1 goes n1 -> n2 (forward), w2 goes n3 -> n2 (reversed relative to route!)
        Way w1 = new Way();
        w1.put("highway", "residential");
        w1.setNodes(List.of(n1, n2));

        Way w2 = new Way();
        w2.put("highway", "residential");
        w2.setNodes(List.of(n3, n2));

        // Right side of northbound route is East (lon 4.0001); left side is West (lon 3.9999)
        Node stop1Right = new Node(new LatLon(50.0004, 4.0001));
        stop1Right.put("highway", "bus_stop");
        stop1Right.put("name", "Stop 1");

        Node stop2Right = new Node(new LatLon(50.0016, 4.0001));
        stop2Right.put("highway", "bus_stop");
        stop2Right.put("name", "Stop 2");

        Node stopOppositeLeft = new Node(new LatLon(50.0016, 3.9999));
        stopOppositeLeft.put("highway", "bus_stop");
        stopOppositeLeft.put("name", "Opposite Stop");

        for (Node n : List.of(n1, n2, n3, stop1Right, stop2Right, stopOppositeLeft)) {
            ds.addPrimitive(n);
        }
        ds.addPrimitive(w1);
        ds.addPrimitive(w2);

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("", w1));
        route.addMember(new RelationMember("", w2));
        ds.addPrimitive(route);

        List<RelationMember> rightSuggestions = SuggestStopsAction.suggestStopMembers(
            route, ds, SideFilter.RIGHT, 35.0, true
        );
        assertEquals(2, rightSuggestions.size());
        assertEquals(stop1Right, rightSuggestions.get(0).getMember());
        assertEquals(stop2Right, rightSuggestions.get(1).getMember());

        List<RelationMember> bothSuggestions = SuggestStopsAction.suggestStopMembers(
            route, ds, SideFilter.BOTH, 35.0, true
        );
        assertEquals(3, bothSuggestions.size());
    }
}
