// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** At a bus station the route leaves on one side of the platform, and comes back on the other side. */
@BasicPreferences
@Projection
class StopAtLoopTest {
    private final DataSet ds = new DataSet();

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "service");
        ds.addPrimitive(w);
        return w;
    }

    private Node stop(double lat, double lon, String kind) {
        Node n = node(lat, lon);
        n.put("public_transport", kind);
        n.put("bus", "yes");
        return n;
    }

    /** The platform is nearer to the way back: it is still the first stop, and not one after a whole lap. */
    @Test
    void stopPositionAndPlatformAreOneStop() {
        Node stop = stop(49.1000, 10.0000, "stop_position");
        Node east = node(49.1000, 10.0050);
        Node far = node(49.1050, 10.0050);
        Node west = node(49.1002, 9.9990);
        Way out = way(stop, east);
        Way road = way(east, far);
        Way back = way(far, node(49.1002, 10.0050), west);
        Node platform = stop(49.10015, 10.0002, "platform");
        Node next = stop(49.1030, 10.0051, "platform");

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.setMembers(List.of(new RelationMember("stop", stop), new RelationMember("platform", platform),
            new RelationMember("platform", next), new RelationMember("", out), new RelationMember("", road),
            new RelationMember("", back)));
        ds.addPrimitive(route);

        assertEquals(List.of(out, road),
            StopLegConnector.anchors(route, null).stream().map(StopLegConnector.Anchor::way).toList());
    }
}
