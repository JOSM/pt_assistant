// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;

class RoadTypeTestTest {
    @Test
    void testRoadTypeErrors() {

        DataSet ds = TestFiles.importOsmFile(TestFiles.ROAD_TYPE_ERROR(), "testLayer");

        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        List<TestError> errors = new ArrayList<>();

        for (Relation r : ds.getRelations()) {
            WayChecker wayChecker = new WayChecker(r, test);
            wayChecker.performRoadTypeTest();
            errors.addAll(wayChecker.getErrors());
        }

        assertEquals(2, errors.size());

        for (TestError e : errors) {
            assertEquals(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE, e.getCode());
            Way way = (Way) e.getHighlighted().iterator().next();
            assertTrue(way.getId() == 8169083 || way.getId() == 8034569);
        }
    }

    @Test
    void testTrolleybusAllowedOnBusSuitableWaysWithoutTrolleyWire() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Way unwiredStreet = new Way();
        unwiredStreet.put("highway", "residential");
        unwiredStreet.put("trolley_wire", "no");
        unwiredStreet.setNodes(List.of(n1, n2));

        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(unwiredStreet);

        Relation trolleybusRoute = new Relation();
        trolleybusRoute.put("type", "route");
        trolleybusRoute.put("route", "trolleybus");
        trolleybusRoute.put("public_transport:version", "2");
        trolleybusRoute.addMember(new RelationMember("", unwiredStreet));
        ds.addPrimitive(trolleybusRoute);

        WayChecker checker = new WayChecker(trolleybusRoute, new PTAssistantValidatorTest());
        checker.performRoadTypeTest();
        assertTrue(checker.getErrors().isEmpty(),
                "trolleybus route should be allowed on bus-suitable road without trolley_wire=yes");
    }

    @Test
    void testBusRouteOverAccessNoWithMotorVehicleYesIsNotReported() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Way road = new Way();
        road.put("highway", "tertiary");
        road.put("access", "no");
        road.put("motor_vehicle", "yes");
        road.setNodes(List.of(n1, n2));
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(road);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("", road));
        ds.addPrimitive(route);

        WayChecker checker = new WayChecker(route, new PTAssistantValidatorTest());
        checker.performRoadTypeTest();
        assertTrue(checker.getErrors().isEmpty());

        road.put("bus", "no");
        checker = new WayChecker(route, new PTAssistantValidatorTest());
        checker.performRoadTypeTest();
        assertEquals(1, checker.getErrors().size());
    }

    @Test
    void testCoachRouteIsCheckedLikeABusRoute() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Way footway = new Way();
        footway.put("highway", "footway");
        footway.setNodes(List.of(n1, n2));
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(footway);

        Relation coachRoute = new Relation();
        coachRoute.put("type", "route");
        coachRoute.put("route", "coach");
        coachRoute.put("public_transport:version", "2");
        coachRoute.addMember(new RelationMember("", footway));
        ds.addPrimitive(coachRoute);

        WayChecker checker = new WayChecker(coachRoute, new PTAssistantValidatorTest());
        checker.performRoadTypeTest();
        assertEquals(1, checker.getErrors().size(), "a coach route on a footway");
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE, checker.getErrors().get(0).getCode());
    }

    private static List<Integer> codes(String mode, String... tags) {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Way way = new Way();
        for (int i = 0; i < tags.length; i += 2) {
            way.put(tags[i], tags[i + 1]);
        }
        way.setNodes(List.of(n1, n2));
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", mode);
        route.addMember(new RelationMember("", way));
        ds.addPrimitiveRecursive(route);
        WayChecker checker = new WayChecker(route, new PTAssistantValidatorTest());
        checker.performRoadTypeTest();
        return checker.getErrors().stream().map(TestError::getCode).toList();
    }

    @Test
    void testTramsAndTrainsNeedATrack() {
        List<Integer> wrong = List.of(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE);
        assertEquals(List.of(), codes("tram", "railway", "light_rail"));
        assertEquals(List.of(), codes("tram", "highway", "residential", "railway", "tram"));
        assertEquals(wrong, codes("tram", "highway", "residential"));
        assertEquals(List.of(), codes("train", "railway", "narrow_gauge"));
        assertEquals(List.of(), codes("train", "route", "ferry"));
        assertEquals(wrong, codes("train", "railway", "disused"));
        assertEquals(wrong, codes("train", "railway", "tram"));
        assertEquals(wrong, codes("monorail", "railway", "rail"));
    }

    @Test
    void testTheTagOfTheVehicleItselfCountsFirst() {
        List<Integer> wrong = List.of(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE);
        assertEquals(List.of(), codes("coach", "highway", "residential", "coach", "yes", "bus", "no"));
        assertEquals(wrong, codes("coach", "highway", "residential", "bus", "no"));
        assertEquals(wrong, codes("bus", "highway", "residential", "coach", "yes", "bus", "no"));
        assertEquals(wrong, codes("trolleybus", "highway", "residential", "trolleybus", "no", "bus", "yes"));
        assertEquals(List.of(), codes("trolleybus", "highway", "residential", "trolleybus", "yes", "psv", "no"));
        assertEquals(List.of(), codes("share_taxi", "highway", "service", "access", "no", "psv", "yes"));
    }

    @Test
    void testOnlyARoadThatIsBeingBuiltIsUnderConstruction() {
        List<Integer> building = List.of(PTAssistantValidatorTest.ERROR_CODE_CONSTRUCTION);
        assertEquals(building, codes("bus", "highway", "construction", "construction", "primary"));
        assertEquals(building, codes("tram", "railway", "construction", "construction", "tram"));
        assertEquals(List.of(), codes("bus", "highway", "primary", "construction", "minor"));
    }
}
