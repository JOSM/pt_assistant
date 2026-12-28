// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;

/** Tests on which side of the road an extracted platform is put, where vehicles drive on the right. */
class RoadsidePlaceTest {

    private final DataSet ds = new DataSet();
    private final Node west = node(50, 3.999);
    private final Node stop = node(50, 4);
    private final Node east = node(50, 4.001);

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way road(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private void route(Object... members) {
        Relation r = new Relation();
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        for (Object m : members) {
            r.addMember(m instanceof Node n ? new RelationMember("platform", n) : new RelationMember("", (Way) m));
        }
        ds.addPrimitive(r);
    }

    private void assertMetresFromStop(double expectedEast, double expectedNorth) {
        LatLon place = RoadsidePlace.of(stop);
        assertNotNull(place);
        double[] en = GeometryUtils.eastNorthMetres(stop.getCoor(), place);
        assertEquals(expectedEast, en[0], 0.05);
        assertEquals(expectedNorth, en[1], 0.05);
    }

    @BeforeEach
    void tagStop() {
        stop.put("public_transport", "platform");
        stop.put("bus", "yes");
    }

    @Test
    void besideAWayItIsOnTheRight() {
        road(west, stop, east);
        assertMetresFromStop(0, -5);
    }

    @Test
    void aOnewayAgainstTheWayTurnsItAround() {
        road(west, stop, east).put("oneway", "-1");
        assertMetresFromStop(0, 5);
    }

    @Test
    void theRouteTellsTheDirection() {
        Way before = road(east, node(50, 4.002));
        Way way = road(west, stop, east);
        Way after = road(node(50, 3.998), west);
        route(stop, before, way, after);
        assertMetresFromStop(0, 5);
    }

    @Test
    void theRouteTellsTheDirectionWhereTheRoadIsSplitAtTheStop() {
        Way first = road(stop, east);
        Way second = road(west, stop);
        Node farEast = node(50, 4.002);
        Way start = road(east, farEast);
        Way end = road(node(50, 3.998), west);
        route(stop, start, first, second, end);
        assertMetresFromStop(0, 5);
    }

    @Test
    void inABendItIsOnTheOutsideOrInsideHalfway() {
        // from the west, then to the north: the right hand side is the outside of the bend, to the south-east
        road(west, stop, node(50.001, 4));
        double half = 5 / Math.sqrt(2);
        assertMetresFromStop(half, -half);
    }

    @Test
    void atTheEndOfAWay() {
        road(west, stop);
        assertMetresFromStop(0, -5);
    }

    @Test
    void aNodeThatIsNotPartOfAWayHasNone() {
        assertNull(RoadsidePlace.of(stop));
        // also not with a road next to it
        road(node(50.0001, 3.999), node(50.0001, 4.001));
        assertNull(RoadsidePlace.of(stop));
    }
}
