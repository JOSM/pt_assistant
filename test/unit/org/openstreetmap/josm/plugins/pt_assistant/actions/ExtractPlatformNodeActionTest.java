// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

class ExtractPlatformNodeActionTest {
    private static final LatLon PLATFORM_LOCATION = new LatLon(50.001, 4);

    @Test
    void replacesOnlyPlatformMembershipsAndPreservesRoleSuffixes() {
        Fixture fixture = new Fixture(false);
        Node platform = new Node(PLATFORM_LOCATION);
        fixture.dataSet.addPrimitive(platform);

        List<Command> commands = CreatePlatformNodeThroughReplaceAction.getReplaceGeometryCommand(fixture.stop, platform);
        Command command = new SequenceCommand("Extract platform memberships", commands);
        assertTrue(command.executeCommand());
        fixture.assertExtractedMemberships(platform);

        command.undoCommand();
        fixture.assertOriginalMemberships();
    }

    @Test
    void reusesAnExistingPlatformMembershipForTheSameStopAndRole() {
        Fixture fixture = new Fixture(true);
        RelationMember entryPlatform = new RelationMember("platform_entry_only", fixture.stop);
        fixture.busRoute.addMember(1, entryPlatform);
        Node platform = new Node(PLATFORM_LOCATION);
        fixture.dataSet.addPrimitive(platform);

        List<Command> commands = CreatePlatformNodeThroughReplaceAction.getReplaceGeometryCommand(fixture.stop, platform);
        Command command = new SequenceCommand("Extract platform memberships", commands);
        assertTrue(command.executeCommand());
        fixture.assertExtractedMemberships(platform);

        command.undoCommand();
        assertEquals(entryPlatform, fixture.busRoute.getMember(1));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void keepsOriginalNodeOnRoadAndUndoesExtractionInOneCommand(boolean endpoint) {
        Fixture fixture = new Fixture(endpoint);
        List<Node> originalRoadNodes = fixture.road.getNodes();
        LatLon originalLocation = fixture.stop.getCoor();
        int originalNodeCount = fixture.dataSet.getNodes().size();

        Command command = CreatePlatformNodeThroughReplaceAction.createPlatformCommand(
                fixture.stop, new Node(PLATFORM_LOCATION));
        assertEquals(originalNodeCount, fixture.dataSet.getNodes().size());
        fixture.assertOriginalMemberships();
        assertTrue(command.executeCommand());
        Node platform = fixture.busRoute.getMember(1).getNode();

        assertNotSame(fixture.stop, platform);
        assertEquals(PLATFORM_LOCATION, platform.getCoor());
        assertTrue(platform.hasTag("public_transport", "platform"));
        assertTrue(platform.hasTag("highway", "bus_stop"));
        assertTrue(platform.hasTag("name", "Central"));
        assertFalse(platform.hasKey("traffic_signals"));
        assertEquals(originalNodeCount + 1, fixture.dataSet.getNodes().size());
        assertEquals(originalRoadNodes, fixture.road.getNodes());
        assertEquals(originalLocation, fixture.stop.getCoor());
        assertTrue(fixture.stop.hasTag("public_transport", "stop_position"));
        assertTrue(fixture.stop.hasTag("traffic_signals", "signal"));
        assertFalse(fixture.stop.hasTag("highway", "bus_stop"));
        fixture.assertExtractedMemberships(platform);

        command.undoCommand();
        assertEquals(originalNodeCount, fixture.dataSet.getNodes().size());
        assertEquals(originalRoadNodes, fixture.road.getNodes());
        assertEquals(originalLocation, fixture.stop.getCoor());
        assertTrue(fixture.stop.hasTag("highway", "bus_stop"));
        assertTrue(fixture.stop.hasTag("traffic_signals", "signal"));
        fixture.assertOriginalMemberships();
    }

    @Test
    void extractsTramPlatformWithoutMovingTrafficSignalTag() {
        DataSet dataSet = new DataSet();
        Node stop = new Node(new LatLon(50, 4));
        stop.put("railway", "tram_stop");
        stop.put("highway", "traffic_signals");
        dataSet.addPrimitive(stop);

        Command command = CreatePlatformNodeThroughReplaceAction.createPlatformCommand(stop, new Node(PLATFORM_LOCATION));
        assertTrue(command.executeCommand());
        Node platform = dataSet.getNodes().stream().filter(node -> node != stop).findFirst().orElseThrow();

        assertTrue(platform.hasTag("public_transport", "platform"));
        assertTrue(platform.hasTag("railway", "tram_stop"));
        assertFalse(platform.hasKey("highway"));
        assertTrue(stop.hasTag("public_transport", "stop_position"));
        assertTrue(stop.hasTag("highway", "traffic_signals"));
        assertFalse(stop.hasKey("railway"));

        command.undoCommand();
        assertEquals(1, dataSet.getNodes().size());
        assertTrue(stop.hasTag("railway", "tram_stop"));
        assertTrue(stop.hasTag("highway", "traffic_signals"));
        assertFalse(stop.hasKey("public_transport"));
    }

    private static final class Fixture {
        final DataSet dataSet = new DataSet();
        final Node stop = new Node(new LatLon(50, 4));
        final Way road = new Way();
        final Relation busRoute = new Relation();
        final Relation stopArea = new Relation();
        final Relation restriction = new Relation();
        final Relation unrelatedRoute = new Relation();
        final List<RelationMember> routeMembers;
        final List<RelationMember> stopAreaMembers;
        final List<RelationMember> restrictionMembers;
        final List<RelationMember> unrelatedMembers;

        Fixture(boolean endpoint) {
            stop.put("public_transport", "stop_position");
            stop.put("highway", "bus_stop");
            stop.put("name", "Central");
            stop.put("traffic_signals", "signal");
            Node before = new Node(new LatLon(50, 3.999));
            Node after = new Node(new LatLon(50, 4.001));
            road.setNodes(endpoint ? List.of(stop, after) : List.of(before, stop, after));
            dataSet.addPrimitiveRecursive(road);

            busRoute.put("type", "route");
            busRoute.put("route", "bus");
            busRoute.put("public_transport:version", "2");
            routeMembers = List.of(new RelationMember("stop_entry_only", stop),
                    new RelationMember("platform_exit_only", stop), new RelationMember("", road));
            busRoute.setMembers(routeMembers);
            dataSet.addPrimitive(busRoute);

            stopArea.put("type", "public_transport");
            stopArea.put("public_transport", "stop_area");
            stopAreaMembers = List.of(new RelationMember("stop", stop));
            stopArea.setMembers(stopAreaMembers);
            dataSet.addPrimitive(stopArea);

            restriction.put("type", "restriction");
            restrictionMembers = List.of(new RelationMember("via", stop));
            restriction.setMembers(restrictionMembers);
            dataSet.addPrimitive(restriction);

            unrelatedRoute.put("type", "route");
            unrelatedRoute.put("route", "bicycle");
            unrelatedMembers = List.of(new RelationMember("platform", stop));
            unrelatedRoute.setMembers(unrelatedMembers);
            dataSet.addPrimitive(unrelatedRoute);
        }

        void assertExtractedMemberships(Node platform) {
            assertEquals(restrictionMembers, restriction.getMembers());
            assertEquals(unrelatedMembers, unrelatedRoute.getMembers());
            assertEquals(List.of(new RelationMember("stop_entry_only", stop),
                    new RelationMember("platform_entry_only", platform),
                    new RelationMember("platform_exit_only", platform), new RelationMember("", road)), busRoute.getMembers());
            assertEquals(List.of(new RelationMember("stop", stop), new RelationMember("platform", platform)), stopArea.getMembers());
        }

        void assertOriginalMemberships() {
            assertEquals(routeMembers, busRoute.getMembers());
            assertEquals(stopAreaMembers, stopArea.getMembers());
            assertEquals(restrictionMembers, restriction.getMembers());
            assertEquals(unrelatedMembers, unrelatedRoute.getMembers());
        }
    }
}
