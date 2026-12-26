// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link WaysAtStops} with a road of five ways and a stop at the first, the third and the last one. */
class WaysAtStopsTest {

    private final DataSet ds = new DataSet();
    private final List<Way> ways = new ArrayList<>();
    private Node a;
    private Node b;
    private Node c;
    private Relation route;

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void road() {
        Node previous = node(4, 51);
        for (int i = 1; i <= 5; i++) {
            Node next = node(4 + i * 0.004, 51);
            ways.add(way(previous, next));
            previous = next;
        }
        a = platform(4.002, "A");
        b = platform(4.010, "B");
        c = platform(4.018, "C");
        route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        ds.addPrimitive(route);
    }

    private Node node(double lon, double lat) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", "primary");
        ds.addPrimitive(way);
        return way;
    }

    private Node platform(double lon, String name) {
        Node n = node(lon, 50.99993);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("name", name);
        return n;
    }

    private static List<RelationMember> members(OsmPrimitive... all) {
        List<RelationMember> list = new ArrayList<>();
        for (OsmPrimitive p : all) {
            list.add(new RelationMember(p instanceof Way ? "" : "platform", p));
        }
        return list;
    }

    private WaysAtStops.Result find(List<RelationMember> members, Integer... selected) {
        return WaysAtStops.find(route, members, new StopsBesideWays(route, members).stopsWithoutWay(Set.of(selected)), null);
    }

    @Test
    void waysGoWhereTheirStopIsInTheRoute() {
        // the relation in the data has no members: it is about those in the editor
        List<RelationMember> now = members(a, b, c, ways.get(2));
        assertEquals(List.of(List.of(0), List.of(2)), new StopsBesideWays(route, now).stopsWithoutWay(Set.of()));
        WaysAtStops.Result found = find(now);
        assertEquals(members(a, b, c, ways.get(0), ways.get(2), ways.get(4)), found.members());
        assertEquals(List.of(ways.get(0), ways.get(4)), found.added());
        assertEquals(0, found.guesses());
        assertEquals(0, found.without());
        assertEquals(List.of(), new StopsBesideWays(route, found.members()).stopsWithoutWay(Set.of()));
        assertEquals(0, route.getMembersCount());
    }

    @Test
    void aRouteWithoutWaysGetsThemInTheOrderOfTheStops() {
        assertEquals(members(c, b, a, ways.get(4), ways.get(2), ways.get(0)), find(members(c, b, a)).members());
    }

    @Test
    void onlyTheSelectedStopsGetAWayIfThereAreAny() {
        List<RelationMember> now = members(a, b, c, ways.get(2));
        assertEquals(List.of(ways.get(4)), find(now, 2).added());
        // the selected stop has a way already, so it is about all others
        assertEquals(List.of(ways.get(0), ways.get(4)), find(now, 1).added());
    }

    @Test
    void aStopWithoutAWayNearItAndAGuessAreCounted() {
        Node far = node(4.01, 51.01);
        far.put("highway", "bus_stop");
        far.put("public_transport", "platform");
        // another road that is about as near to C
        way(node(4.016, 50.99986), node(4.020, 50.99986));
        WaysAtStops.Result found = find(members(a, b, c, far, ways.get(0), ways.get(1), ways.get(2)));
        assertEquals(1, found.without());
        assertEquals(1, found.guesses());
        assertEquals(1, found.added().size());
    }

    @Test
    void onlyWhatIsNotDownloadedIsAskedFor() {
        List<RelationMember> now = members(a, b, c, ways.get(2));
        List<List<Integer>> without = new StopsBesideWays(route, now).stopsWithoutWay(Set.of());
        assertEquals(List.of(a.getCoor(), c.getCoor()), WaysAtStops.toDownload(route, now, without));
        ds.addDataSource(new DataSource(new Bounds(50.99, 3.99, 51.01, 4.01), "test"));
        assertEquals(List.of(c.getCoor()), WaysAtStops.toDownload(route, now, without));
        // another route that calls at C tells which way it is
        Relation other = new Relation();
        other.setKeys(route.getKeys());
        other.setMembers(members(c, ways.get(4)));
        ds.addPrimitive(other);
        assertEquals(List.of(), WaysAtStops.toDownload(route, now, without));
        assertFalse(without.isEmpty());
    }
}
