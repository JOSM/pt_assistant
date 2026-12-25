// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.spi.preferences.Config;

class EndStopRolesTest {

    private final DataSet ds = new DataSet();
    private long id = 1;

    @BeforeEach
    void turnOn() {
        Config.setPreferencesInstance(new Preferences());
        PTProperties.END_STOP_ROLES.put(true);
    }

    @AfterEach
    void turnOff() {
        PTProperties.END_STOP_ROLES.put(false);
    }

    private Node node(double lon, double lat, String kind, String name) {
        Node n = new Node(id++, 1);
        n.setCoor(new LatLon(lat, lon));
        n.put("public_transport", kind);
        n.put("bus", "yes");
        n.put("name", name);
        ds.addPrimitive(n);
        return n;
    }

    private RelationMember platform(double lon, String name) {
        return new RelationMember("platform", node(lon, 51.0001, "platform", name));
    }

    private RelationMember position(double lon, String name) {
        return new RelationMember("stop", node(lon, 51.0, "stop_position", name));
    }

    private RelationMember road() {
        Way w = new Way(id++, 1);
        w.setNodes(List.of(node(4, 51, "none", "x"), node(5, 51, "none", "y")));
        w.put("highway", "primary");
        ds.addPrimitive(w);
        return new RelationMember("", w);
    }

    private Relation route(RelationMember... members) {
        Relation r = new Relation(id++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        r.setMembers(List.of(members));
        ds.addPrimitive(r);
        return r;
    }

    private static List<String> roles(List<RelationMember> members) {
        return members.stream().map(RelationMember::getRole).toList();
    }

    @Test
    void theFirstAndLastStopGetTheirRolesAndTheOthersKeepTheirs() {
        assertEquals(List.of("platform_entry_only", "platform", "platform_exit_only", ""), roles(EndStopRoles.assign(
            List.of(platform(4.0, "A"), platform(4.01, "B"), platform(4.02, "C"), road()))));
    }

    @Test
    void aStopPositionAndItsPlatformAreOneStop() {
        assertEquals(List.of("stop_entry_only", "platform_entry_only", "stop", "platform", "stop_exit_only",
            "platform_exit_only"), roles(EndStopRoles.assign(List.of(position(4.0, "A"), platform(4.0, "A"),
            position(4.01, "B"), platform(4.01, "B"), position(4.02, "C"), platform(4.02, "C")))));
        // all the stop_positions, then all the platforms
        assertEquals(List.of("stop_entry_only", "stop", "stop_exit_only", "platform_entry_only", "platform",
            "platform_exit_only"), roles(EndStopRoles.assign(List.of(position(4.0, "A"), position(4.01, "B"),
            position(4.02, "C"), platform(4.0, "A"), platform(4.01, "B"), platform(4.02, "C")))));
        // the first stop has no stop_position in the route: that of the second one is no part of it
        assertEquals(List.of("platform_entry_only", "stop", "platform", "platform_exit_only"),
            roles(EndStopRoles.assign(List.of(platform(4.0, "A"), position(4.01, "B"), platform(4.01, "B"),
                platform(4.02, "C")))));
    }

    @Test
    void oneStopIsLeftAloneAndALoopHasBothRolesOnTheSameStop() {
        assertEquals(List.of("stop", "platform"),
            roles(EndStopRoles.assign(List.of(position(4.0, "A"), platform(4.0, "A")))));
        RelationMember a = platform(4.0, "A");
        assertEquals(List.of("platform_entry_only", "platform", "platform_exit_only"),
            roles(EndStopRoles.assign(List.of(a, platform(4.01, "B"), a))));
    }

    @Test
    void aStopThatIsNoLongerTheLastGetsItsPlainRoleBack() {
        RelationMember a = platform(4.0, "A");
        RelationMember b = platform(4.01, "B");
        RelationMember c = platform(4.02, "C");
        RelationMember onlyOff = new RelationMember("platform_exit_only", b.getMember());
        RelationMember wasLast = new RelationMember("platform_exit_only", c.getMember());
        Relation r = route(a, onlyOff, wasLast);
        // B is no end of the route: that one can only get off there comes from elsewhere
        assertEquals(List.of("platform_entry_only", "platform_exit_only", "platform", "platform_exit_only"),
            roles(EndStopRoles.afterChange(r, List.of(a, onlyOff, wasLast, platform(4.03, "D")))));
    }

    @Test
    void nothingHappensWithoutAnotherChangeOrWithTheOptionOff() {
        RelationMember a = platform(4.0, "A");
        RelationMember b = platform(4.01, "B");
        Relation r = route(a, b);
        List<RelationMember> same = List.of(a, b);
        assertSame(same, EndStopRoles.afterChange(r, same));

        List<RelationMember> longer = List.of(a, b, platform(4.02, "C"));
        assertEquals(List.of("platform_entry_only", "platform", "platform_exit_only"),
            roles(EndStopRoles.afterChange(r, longer)));
        PTProperties.END_STOP_ROLES.put(false);
        assertSame(longer, EndStopRoles.afterChange(r, longer));
    }
}
