// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsOperatorProfileStopMembersTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static GtfsOperatorProfile roundTrip(GtfsOperatorProfile profile) throws Exception {
        return GtfsOperatorProfile.fromJson(
            new ByteArrayInputStream(profile.toJsonString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void routesListPlatformsOnlyUnlessTheProfileSaysElse() throws Exception {
        assertEquals(GtfsOperatorProfile.StopMembers.PLATFORMS, GtfsOperatorProfile.GENERIC.getStopMembers());
        GtfsOperatorProfile old = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            "{\"id\":\"x\",\"name\":\"X\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(GtfsOperatorProfile.StopMembers.PLATFORMS, old.getStopMembers());
        for (GtfsOperatorProfile.StopMembers style : GtfsOperatorProfile.StopMembers.values()) {
            GtfsOperatorProfile set = GtfsOperatorProfile.GENERIC.withStopMembers(style);
            assertEquals(style, set.getStopMembers());
            assertEquals(style, roundTrip(set).getStopMembers());
            // the other settings go with it
            assertEquals(style, set.withLeftHandTraffic(true).getStopMembers());
            assertEquals(style, set.withStopRefKeys(List.of("ref")).getStopMembers());
        }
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

    @Test
    void aNewRouteGetsTheStopsTheProfileAsksFor() {
        Node a = node(4.000, 51.0);
        Node b = node(4.001, 51.0);
        Node c = node(4.002, 51.0);
        Way road = new Way(id++, 1);
        road.setNodes(List.of(a, b, c));
        road.put("highway", "residential");
        ds.addPrimitive(road);
        // a platform with a stop_position on the road next to it, and a platform without one
        Node position = node(4.0005, 51.0, "public_transport", "stop_position", "bus", "yes");
        road.setNodes(List.of(a, position, b, c));
        Node platform1 = node(4.0005, 51.00015, "public_transport", "platform", "bus", "yes", "highway", "bus_stop");
        Node platform2 = node(4.0015, 51.00015, "public_transport", "platform", "bus", "yes", "highway", "bus_stop");
        List<RelationMember> platforms = List.of(new RelationMember("platform", platform1),
            new RelationMember("platform", platform2));

        assertEquals(platforms, GtfsOsmIntegrator.withStopStyle(platforms,
            GtfsOperatorProfile.GENERIC.withStopMembers(GtfsOperatorProfile.StopMembers.PLATFORMS)));

        List<RelationMember> both = GtfsOsmIntegrator.withStopStyle(platforms,
            GtfsOperatorProfile.GENERIC.withStopMembers(GtfsOperatorProfile.StopMembers.BOTH));
        assertEquals(List.of("stop", "platform", "platform"), both.stream().map(RelationMember::getRole).toList());
        assertEquals(List.of(position, platform1, platform2), both.stream().map(RelationMember::getMember).toList());

        // a stop without a stop_position keeps its platform
        List<RelationMember> positions = GtfsOsmIntegrator.withStopStyle(platforms,
            GtfsOperatorProfile.GENERIC.withStopMembers(GtfsOperatorProfile.StopMembers.STOP_POSITIONS));
        assertEquals(List.of("stop", "platform"), positions.stream().map(RelationMember::getRole).toList());
        assertEquals(List.of(position, platform2), positions.stream().map(RelationMember::getMember).toList());
    }
}
