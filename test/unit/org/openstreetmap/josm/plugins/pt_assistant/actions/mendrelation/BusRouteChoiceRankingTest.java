// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

class BusRouteChoiceRankingTest {
    @Test
    void ranksAConnectedRouteAheadOfACloserDeadEnd() {
        DataSet data = new DataSet();
        Node junction = node(data, 50.0000, 4.0000);
        Node nearTarget = node(data, 50.0000, 4.0019);
        Node detour = node(data, 50.0010, 4.0005);
        Node targetStart = node(data, 50.0000, 4.0020);
        Node targetEnd = node(data, 50.0000, 4.0030);
        Way deadEnd = way(data, junction, nearTarget);
        Way connected = way(data, junction, detour);
        Way connector = way(data, detour, targetStart);
        Way target = way(data, targetStart, targetEnd);

        assertEquals(List.of(connected, deadEnd), BusRouteChoiceRanking.rank(List.of(deadEnd, connected),
                Map.of(deadEnd, junction, connected, junction), Map.of(), target, way -> true,
                (from, to, via) -> true));

        assertEquals(List.of(deadEnd, connected), BusRouteChoiceRanking.rank(List.of(connected, deadEnd),
                Map.of(deadEnd, junction, connected, junction), Map.of(), target, way -> true,
                (from, to, via) -> to != connector));
    }

    private static Node node(DataSet data, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        data.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet data, Node from, Node to) {
        Way way = new Way();
        way.setNodes(List.of(from, to));
        way.put("oneway", "yes");
        data.addPrimitive(way);
        return way;
    }
}
