// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.spi.preferences.Config;

class StopRolesTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private final DataSet ds = new DataSet();
    private long id = 1;

    private Node node(double lon, double lat, String... tags) {
        Node n = new Node(id++, 1);
        n.setCoor(new LatLon(lat, lon));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private Node platform(double lon) {
        return node(lon, 51.00015, "public_transport", "platform", "bus", "yes", "highway", "bus_stop");
    }

    private Node position(double lon) {
        return node(lon, 51.0, "public_transport", "stop_position", "bus", "yes");
    }

    /** A node that is not downloaded: no tags, no position. */
    private Node missing() {
        Node n = new Node(id++);
        ds.addPrimitive(n);
        return n;
    }

    private static RelationMember m(String role, Node n) {
        return new RelationMember(role, n);
    }

    @Test
    void aMemberThatIsNotDownloadedIsAStopByItsRole() {
        Node n = missing();
        assertEquals(StopRoles.Kind.STOP_POSITION, StopRoles.kindOf(m("stop_entry_only", n)));
        assertEquals(StopRoles.Kind.PLATFORM, StopRoles.kindOf(m("platform", n)));
        assertNull(StopRoles.kindOf(m("", n)));
        assertEquals(StopRoles.Kind.PLATFORM, StopRoles.kindOf(m("", platform(4.0))));
    }

    @Test
    void aPlatformAndTheStopPositionNextToItAreOneStop() {
        // platform only, stop_position + platform, platform + stop_position, stop_position only
        List<RelationMember> members = List.of(
            m("platform", platform(4.000)),
            m("stop", position(4.001)), m("platform", platform(4.001)),
            m("platform", platform(4.002)), m("stop", position(4.002)),
            m("stop", position(4.003)));
        assertArrayEquals(new int[] {1, 2, 2, 3, 3, 4}, StopRoles.numbers(members));
    }

    @Test
    void stopsThatAreFarApartAreNotPairedJustForBeingNext() {
        // a platform and the stop_position of the next stop, 300 m on
        List<RelationMember> members = List.of(m("platform", platform(4.000)), m("stop", position(4.004)));
        assertArrayEquals(new int[] {1, 2}, StopRoles.numbers(members));
    }

    @Test
    void membersThatAreNotDownloadedAreNumberedByTheirRoles() {
        // nothing of the route is downloaded: only the roles are known, so a platform and a stop_position next to
        // each other (either way round) are one stop, taken in order
        List<RelationMember> members = List.of(
            m("platform", missing()), m("stop", missing()),
            m("platform", missing()),
            m("platform", missing()), m("stop", missing()),
            m("stop", missing()), m("platform", missing()));
        assertArrayEquals(new int[] {1, 1, 2, 3, 3, 4, 4}, StopRoles.numbers(members));
    }

    @Test
    void theModelNumbersTheVisitsOfARouteThatIsNotCompletelyDownloaded() {
        Node a = node(4.000, 51.0);
        Node b = node(4.002, 51.0);
        Way road = new Way(id++, 1);
        road.setNodes(List.of(a, b));
        road.put("highway", "residential");
        ds.addPrimitive(road);
        Node p1 = platform(4.0003);
        Node s1 = position(4.0003);
        Node p3 = platform(4.0018);
        Relation r = new Relation(id++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        List<RelationMember> ms = new ArrayList<>();
        ms.add(m("stop", s1));
        ms.add(m("platform", p1));
        // two stops that are not downloaded, one with its stop_position, one with a platform only
        ms.add(m("stop", missing()));
        ms.add(m("platform", missing()));
        ms.add(m("platform", missing()));
        ms.add(m("platform", p3));
        ms.add(new RelationMember("", road));
        r.setMembers(ms);
        ds.addPrimitive(r);

        List<org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit> visits =
            PtNetwork.build(ds.getRelations()).trip(r).visits();
        // four stops: the first pair, the second pair, the platform alone, and the last platform
        assertEquals(4, visits.size());
        assertEquals(p3, visits.get(3).stop().platform());
        assertEquals(p1, visits.get(0).stop().platform());
        assertEquals(s1, visits.get(0).stop().stopPosition());
    }
}
