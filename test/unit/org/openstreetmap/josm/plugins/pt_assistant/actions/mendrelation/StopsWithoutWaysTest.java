// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.spi.preferences.Config;

/** When the routing helper ticks "Around Stops" by itself. */
class StopsWithoutWaysTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51.0 + lat, 4.0 + lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(List<RelationMember> stops, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        List<RelationMember> members = new ArrayList<>(stops);
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    @Test
    void stopsOnAndBesideTheRouteNeedNoDownload() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Way ab = way(a, b);
        Node platform = node(0.0005, 0.0001); // ~11 m from ab
        Relation r = route(List.of(new RelationMember("stop", a), new RelationMember("platform", platform)), ab);
        assertFalse(PublicTransportMendRelationAction.hasStopsWithoutWays(r));
    }

    @Test
    void aPlatformFarFromEveryRouteWayNeedsTheDownload() {
        Way ab = way(node(0, 0), node(0.001, 0));
        Node platform = node(0.005, 0.0001); // ~280 m beyond b
        Relation r = route(List.of(new RelationMember("platform", platform)), ab);
        assertTrue(PublicTransportMendRelationAction.hasStopsWithoutWays(r));
    }

    @Test
    void aStopPositionOnAWayThatIsNotInTheRouteNeedsTheDownload() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Node c = node(0.002, 0);
        Way ab = way(a, b);
        way(b, c);
        Relation r = route(List.of(new RelationMember("stop", c)), ab);
        assertTrue(PublicTransportMendRelationAction.hasStopsWithoutWays(r));
    }

    /** Only the stops without a way are proposed for the download, each once. */
    @Test
    void theStopsWithoutWaysAreListed() {
        Node a = node(0, 0);
        Node b = node(0.001, 0);
        Way ab = way(a, b);
        Node near = node(0.0005, 0.0001);
        Node far = node(0.005, 0.0001);
        Relation r = route(List.of(new RelationMember("stop", a), new RelationMember("platform", near),
            new RelationMember("platform", far), new RelationMember("platform", far)), ab);
        assertEquals(List.of(far), PublicTransportMendRelationAction.stopsWithoutWays(r));
    }

    @Test
    void aRouteWithoutWaysNeedsTheDownload() {
        Relation r = route(List.of(new RelationMember("platform", node(0, 0))));
        assertTrue(PublicTransportMendRelationAction.hasStopsWithoutWays(r));
    }
}
