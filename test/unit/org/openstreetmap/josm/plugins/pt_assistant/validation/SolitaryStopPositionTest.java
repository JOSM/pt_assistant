// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

class SolitaryStopPositionTest {
    @Test
    void testSolitaryStopPosition() {

        DataSet ds = TestFiles.importOsmFile(TestFiles.SOLITARY_STOP_POSITION(), "testLayer");
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();

        Node platform = null;
        Node stopPosition = null;
        for (Node n : ds.getNodes()) {
            if (n.hasTag("public_transport", "stop_position")) {
                stopPosition = n;
            }
            if (n.hasTag("public_transport", "platform")) {
                platform = n;
            }
        }

        NodeChecker checkerPlatform = new NodeChecker(platform, test);
        checkerPlatform.performPlatformPartOfWayTest();
        assertEquals(1, checkerPlatform.getErrors().size());
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_PLATFORM_PART_OF_HIGHWAY,
                checkerPlatform.getErrors().get(0).getCode());

        NodeChecker checkerStopPosition = new NodeChecker(stopPosition, test);
        checkerStopPosition.performSolitaryStopPositionTest();
        assertEquals(1, checkerStopPosition.getErrors().size());
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION,
                checkerStopPosition.getErrors().get(0).getCode());
        assertTrue(checkerStopPosition.getErrors().get(0).isFixable());

    }

    /** See #17662: the stops of a ferry got the warning, although they are part of the ferry's way. */
    @ParameterizedTest
    @CsvSource({"route, ferry, 0", "aerialway, gondola, 0", "aerialway, cable_car, 0", "aerialway, station, 1",
        "highway, footway, 1"})
    void testStopPositionOnFerryOrAerialway(String key, String value, int expected) {
        Node stop = new Node(new LatLon(50.0, 4.0));
        stop.put("public_transport", "stop_position");
        Node other = new Node(new LatLon(50.01, 4.0));
        Way way = new Way();
        way.put(key, value);
        way.setNodes(List.of(stop, other));
        DataSet ds = new DataSet();
        ds.addPrimitiveRecursive(way);

        NodeChecker checker = new NodeChecker(stop, new PTAssistantValidatorTest());
        checker.performSolitaryStopPositionTest();
        assertEquals(expected, checker.getErrors().size());
    }

    /** It is part of a way: the message must not say that it is not, and it must not be made a platform. */
    @Test
    void testStopPositionOnRoadClosedForBuses() {
        Node stop = new Node(new LatLon(50.0, 4.0));
        stop.put("public_transport", "stop_position");
        Way way = new Way();
        way.put("highway", "living_street");
        way.put("bus", "no");
        way.setNodes(List.of(stop, new Node(new LatLon(50.01, 4.0))));
        new DataSet().addPrimitiveRecursive(way);

        NodeChecker checker = new NodeChecker(stop, new PTAssistantValidatorTest());
        checker.performSolitaryStopPositionTest();
        assertEquals(1, checker.getErrors().size());
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_STOP_POSITION_CLOSED_ROAD, checker.getErrors().get(0).getCode());
        assertFalse(checker.getErrors().get(0).isFixable());
    }

    @Test
    void testMonorailStopPositionOnMonorailWayIsNotSolitary() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node stopPos = new Node(new LatLon(50.001, 4.0));
        stopPos.put("public_transport", "stop_position");
        stopPos.put("monorail", "yes");
        Node n2 = new Node(new LatLon(50.002, 4.0));

        Way monorailWay = new Way();
        monorailWay.put("railway", "monorail");
        monorailWay.setNodes(List.of(n1, stopPos, n2));

        ds.addPrimitive(n1);
        ds.addPrimitive(stopPos);
        ds.addPrimitive(n2);
        ds.addPrimitive(monorailWay);

        NodeChecker checker = new NodeChecker(stopPos, new PTAssistantValidatorTest());
        checker.performSolitaryStopPositionTest();
        assertTrue(checker.getErrors().isEmpty(),
                "stop_position on railway=monorail should not trigger solitary stop_position error");

        Relation monorailRoute = new Relation();
        monorailRoute.put("type", "route");
        monorailRoute.put("route", "monorail");
        monorailRoute.put("public_transport:version", "2");
        assertTrue(RouteUtils.isPTRoute(monorailRoute));
        assertTrue(RouteUtils.isVersionTwoPTRoute(monorailRoute));
    }

    /** The fix of a platform in a way makes a separate platform, or only changes the tag, as the mapper chooses. */
    @Test
    void testFixPlatformPartOfWay() throws Exception {
        Node platform = new Node(new LatLon(50.0, 4.0));
        platform.put("public_transport", "platform");
        platform.put("bus", "yes");
        Way road = new Way();
        road.setNodes(List.of(new Node(new LatLon(50.0, 3.99)), platform, new Node(new LatLon(50.0, 4.01))));
        road.put("highway", "residential");
        DataSet ds = new DataSet();
        ds.addPrimitiveRecursive(road);
        int code = PTAssistantValidatorTest.ERROR_CODE_PLATFORM_PART_OF_HIGHWAY;

        assertNull(NodeChecker.fix(platform, code, 2));
        assertNull(NodeChecker.fix(platform, code, JOptionPane.CLOSED_OPTION));

        Command onlyTag = NodeChecker.fix(platform, code, NodeChecker.ONLY_TAG);
        assertTrue(onlyTag.executeCommand());
        assertEquals("stop_position", platform.get("public_transport"));
        assertEquals(3, ds.getNodes().size());
        onlyTag.undoCommand();
        assertEquals("platform", platform.get("public_transport"));

        // as JOSM does it: the window thread holds the lock while another thread asks for the fix
        SwingUtilities.invokeAndWait(ds::beginUpdate);
        try {
            Command extract = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> NodeChecker.fix(platform, code, NodeChecker.EXTRACT));
            SwingUtilities.invokeAndWait(extract::executeCommand);
        } finally {
            SwingUtilities.invokeAndWait(ds::endUpdate);
        }
        assertEquals("stop_position", platform.get("public_transport"));
        assertEquals(4, ds.getNodes().size());
        Node extracted = (Node) ds.getSelected().iterator().next();
        assertEquals("platform", extracted.get("public_transport"));
        NodeChecker again = new NodeChecker(extracted, new PTAssistantValidatorTest());
        again.performPlatformPartOfWayTest();
        assertTrue(again.getErrors().isEmpty());
    }
}
