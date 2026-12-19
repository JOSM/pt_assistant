// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;

/** Where a stop has a platform node and a platform way, the node is the one that goes in the route. */
class PlatformNodePreferredTest {
    private final DataSet ds = new DataSet();
    private long id = 1;

    private Node node(double lon, double lat) {
        Node n = new Node(id++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way platformWay(String ref) {
        Way w = new Way(id++, 1);
        // the way's centre is on the stop itself: nearer than the node
        w.setNodes(List.of(node(4.4999, 51.2), node(4.5001, 51.2)));
        w.put("public_transport", "platform");
        w.put("highway", "platform");
        if (ref != null) {
            w.put("ref", ref);
        }
        ds.addPrimitive(w);
        return w;
    }

    private Node platformNode(String ref) {
        Node n = node(4.5003, 51.2);
        n.put("public_transport", "platform");
        n.put("highway", "bus_stop");
        if (ref != null) {
            n.put("ref", ref);
        }
        return n;
    }

    @Test
    void theNodeWinsOverANearerWayWithTheSameReference() {
        Way way = platformWay("77");
        Node node = platformNode("77");
        GtfsStop stop = new GtfsStop("s77", "77", "Stop", 51.2, 4.5);
        Map<String, List<OsmPrimitive>> idx = GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC);
        assertSame(node, GtfsOsmIntegrator.findMatchingPlatform(stop, idx, ds));
        assertSame(way, idx.get("77").stream().filter(Way.class::isInstance).findFirst().orElseThrow());
    }

    @Test
    void theNodeWinsOverANearerWayWithoutAReference() {
        platformWay(null);
        Node node = platformNode(null);
        GtfsStop stop = new GtfsStop("s78", "78", "Stop", 51.2, 4.5);
        Map<String, List<OsmPrimitive>> idx = GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC);
        assertSame(node, GtfsOsmIntegrator.findMatchingPlatform(stop, idx, ds));
    }

    @Test
    void aWayIsStillTakenWhenThereIsNoNode() {
        Way way = platformWay("79");
        GtfsStop stop = new GtfsStop("s79", "79", "Stop", 51.2, 4.5);
        Map<String, List<OsmPrimitive>> idx = GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC);
        assertSame(way, GtfsOsmIntegrator.findMatchingPlatform(stop, idx, ds));
    }

    @Test
    void aNodeOfAnotherStopDoesNotOverrideTheWayAtTheStop() {
        Way way = platformWay(null);
        platformNode("999"); // near, but it is the platform of stop 999
        GtfsStop stop = new GtfsStop("s80", "80", "Stop", 51.2, 4.5);
        Map<String, List<OsmPrimitive>> idx = GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC);
        assertSame(way, GtfsOsmIntegrator.findMatchingPlatform(stop, idx, ds));
    }
}
