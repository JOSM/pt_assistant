// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Set;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;
import org.openstreetmap.josm.testutils.mockers.WindowMocker;

@BasicPreferences
@Main
@Projection
class SegmentCheckerTest {
    /** Other tests leave correct segments behind, and they are counted here. */
    @BeforeEach
    void forgetSegments() {
        SegmentChecker.reset();
    }

    @Test
    void reportsStopPositionFarFromEveryRouteWayAsNotServed() throws Exception {
        DataSet data = new DataSet();
        Node routeStart = new Node(new LatLon(50.0, -30.0));
        Node routeEnd = new Node(new LatLon(50.0, -30.01));
        Way routeWay = new Way();
        routeWay.put("highway", "residential");
        routeWay.setNodes(List.of(routeStart, routeEnd));
        Node stopPosition = new Node(new LatLon(51.0, -31.0));
        stopPosition.put("public_transport", "stop_position");
        stopPosition.put("bus", "yes");
        stopPosition.put("name", "Unserved stop");
        data.addPrimitive(routeStart);
        data.addPrimitive(routeEnd);
        data.addPrimitive(stopPosition);
        data.addPrimitive(routeWay);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("stop", stopPosition));
        route.addMember(new RelationMember("", routeWay));
        data.addPrimitive(route);

        PTRouteDataManager manager = new PTRouteDataManager(route);
        StopToWayAssigner assigner = new StopToWayAssigner(manager.getPTWays());
        SegmentChecker checker = new SegmentChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        checker.setAssigner(assigner);
        checker.performStopNotServedTest();

        assertEquals(1, checker.getErrors().size());
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED, checker.getErrors().get(0).getCode());
        // "Fix" opens the relation editor with the stop selected
        assertTrue(new PTAssistantValidatorTest().isFixable(checker.getErrors().get(0)));
        assertEquals(Set.of(0), SegmentChecker.memberRows(route, checker.getErrors().get(0).getHighlighted()));

        OsmDataLayer layer = new OsmDataLayer(data, "test", null);
        MainApplication.getLayerManager().addLayer(layer);
        new WindowMocker(); // the relation editor is a window, and there is no screen
        // the map is not on a screen, so the layer needs something else to draw on
        PTAssistantLayerManager.PTLM.getLayer().paint(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB).createGraphics(),
            MainApplication.getMap().mapView, null);
        RelationDialogManager editors = RelationDialogManager.getRelationDialogManager();
        try {
            assertNull(checker.getErrors().get(0).getFix(), "the route is not changed");
            for (int i = 0; i < 50 && data.getSelected().isEmpty(); i++) {
                Thread.sleep(100);
                SwingUtilities.invokeAndWait(() -> { });
            }
            assertEquals(Set.of(stopPosition), Set.copyOf(data.getSelected()));
            assertNotNull(editors.getEditorForRelation(layer, route));
        } finally {
            // the window is not a real one, so it cannot be closed with its layer
            RelationEditor editor = editors.getEditorForRelation(layer, route);
            if (editor != null) {
                editors.windowClosed(new WindowEvent(editor, WindowEvent.WINDOW_CLOSED));
            }
        }
    }

    @Test
    void replacesOnlyTheMatchingTraversalOfARepeatedWay() {
        RelationMember repeated = new RelationMember("", new Way());
        RelationMember healthy = new RelationMember("forward", new Way());
        RelationMember broken = new RelationMember("", new Way());
        RelationMember repaired = new RelationMember("", new Way());
        RelationMember trailing = new RelationMember("", new Way());
        Relation route = new Relation();
        route.setMembers(List.of(repeated, healthy, repeated, broken, trailing));

        assertEquals(List.of(repeated, healthy, repeated, repaired, trailing),
                SegmentChecker.getModifiedRelationMembers(route,
                        List.of(new PTWay(repeated), new PTWay(broken)),
                        List.of(new PTWay(repeated), new PTWay(repaired))).orElseThrow());
        assertEquals(List.of(repeated, healthy, repeated, broken, trailing), route.getMembers());
    }

    @Test
    void refusesToReplaceMissingOrAmbiguousSegments() {
        RelationMember repeated = new RelationMember("", new Way());
        RelationMember next = new RelationMember("", new Way());
        Relation route = new Relation();
        route.setMembers(List.of(repeated, next, repeated, next));
        List<PTWay> original = List.of(new PTWay(repeated), new PTWay(next));
        List<PTWay> fix = List.of(new PTWay(repeated));

        assertTrue(SegmentChecker.getModifiedRelationMembers(route, original, fix).isEmpty());
        route.setMembers(List.of(repeated));
        assertTrue(SegmentChecker.getModifiedRelationMembers(route, original, fix).isEmpty());
    }

    @Test
    void testBasics() {
        DataSet ds = TestFiles.importOsmFile(TestFiles.SEGMENT_TEST(), "testLayer");
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();

        Relation route = null;

        for (Relation r: ds.getRelations()) {
            if (RouteUtils.isVersionTwoPTRoute(r)) {
                route = r;
                break;
            }
        }

        SegmentChecker segmentChecker = new SegmentChecker(route, test);
        PTRouteDataManager manager = new PTRouteDataManager(route);
        segmentChecker.setManager(manager);
        segmentChecker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        segmentChecker.performStopByStopTest();
        //since 33425 storing correct segments only of continuous routes
        test.storeCorrectRouteSegments(route,
                segmentChecker.getManager(), segmentChecker.getAssigner());
        assertEquals(27, SegmentChecker.getCorrectSegmentCount());
        assertEquals(0, segmentChecker.getErrors().size());
    }

    @Test
    void closedPlatformAreaBetweenRoundaboutsIsServed() {
        DataSet ds = new DataSet();
        Node r1 = new Node(new LatLon(50.9628, 6.8400));
        Node r2 = new Node(new LatLon(50.9629, 6.8401));
        Node stopPos = new Node(new LatLon(50.9629395, 6.8406876));
        stopPos.put("public_transport", "stop_position");
        stopPos.put("bus", "yes");
        stopPos.put("name", "Rosmarinweg");
        Node r3 = new Node(new LatLon(50.9630, 6.8410));
        Node r4 = new Node(new LatLon(50.9631, 6.8411));

        Way roundabout1 = new Way();
        roundabout1.put("highway", "residential");
        roundabout1.put("junction", "roundabout");
        roundabout1.addNode(r1);
        roundabout1.addNode(r2);
        roundabout1.addNode(r1);

        Way servingWay = new Way();
        servingWay.put("highway", "residential");
        servingWay.put("oneway", "yes");
        servingWay.put("name", "Unter Linden");
        servingWay.addNode(r2);
        servingWay.addNode(stopPos);
        servingWay.addNode(r3);

        Way roundabout2 = new Way();
        roundabout2.put("highway", "residential");
        roundabout2.put("junction", "roundabout");
        roundabout2.addNode(r3);
        roundabout2.addNode(r4);
        roundabout2.addNode(r3);

        Node p1 = new Node(new LatLon(50.96287, 6.84062));
        Node p2 = new Node(new LatLon(50.96291, 6.84062));
        Node p3 = new Node(new LatLon(50.96291, 6.84069));
        Node p4 = new Node(new LatLon(50.96287, 6.84069));
        Way platformArea = new Way();
        platformArea.put("area", "yes");
        platformArea.put("highway", "platform");
        platformArea.put("public_transport", "platform");
        platformArea.put("bus", "yes");
        platformArea.put("name", "Rosmarinweg");
        platformArea.setNodes(List.of(p1, p2, p3, p4, p1));

        for (Node n : List.of(r1, r2, stopPos, r3, r4, p1, p2, p3, p4)) {
            ds.addPrimitive(n);
        }
        for (Way w : List.of(roundabout1, servingWay, roundabout2, platformArea)) {
            ds.addPrimitive(w);
        }

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("stop", stopPos));
        route.addMember(new RelationMember("platform", platformArea));
        route.addMember(new RelationMember("", roundabout1));
        route.addMember(new RelationMember("", servingWay));
        route.addMember(new RelationMember("", roundabout2));
        ds.addPrimitive(route);

        PTRouteDataManager manager = new PTRouteDataManager(route);
        StopToWayAssigner assigner = new StopToWayAssigner(manager.getPTWays());
        assertEquals(1, manager.getPTStops().size());
        PTStop stop = manager.getPTStops().get(0);
        assertEquals(servingWay, assigner.get(stop));

        SegmentChecker segmentChecker = new SegmentChecker(route, new PTAssistantValidatorTest());
        segmentChecker.setManager(manager);
        segmentChecker.setAssigner(assigner);
        segmentChecker.performStopNotServedTest();
        assertTrue(segmentChecker.getErrors().isEmpty());
    }

    /** A stop was served by a way up to 445 m away. */
    @Test
    void aStopFarFromTheRouteIsNotServed() {
        DataSet data = new DataSet();
        Node start = new Node(new LatLon(50.0, 4.0));
        Node end = new Node(new LatLon(50.0, 4.01));
        Way road = new Way();
        road.put("highway", "residential");
        road.setNodes(List.of(start, end));
        Node near = new Node(new LatLon(50.0005, 4.005));
        Node far = new Node(new LatLon(50.0016, 4.0001));
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        // without a platform, the place of the stop_position counts
        Node besideRoad = new Node(new LatLon(50.00005, 4.007));
        for (Node stop : List.of(near, far, besideRoad)) {
            String kind = stop == besideRoad ? "stop_position" : "platform";
            stop.put("public_transport", kind);
            stop.put("name", stop == near ? "Near" : stop == far ? "Far" : "Beside");
            route.addMember(new RelationMember(stop == besideRoad ? "stop" : kind, stop));
        }
        route.addMember(new RelationMember("", road));
        data.addPrimitiveRecursive(route);
        PTRouteDataManager manager = new PTRouteDataManager(route);
        SegmentChecker checker = new SegmentChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performStopNotServedTest();
        assertEquals(1, checker.getErrors().size());
        assertEquals(Set.of(far), Set.copyOf(checker.getErrors().get(0).getHighlighted()));
    }
}
