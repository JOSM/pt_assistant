// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;

class StopNotServedReevaluatorTest {

    private static TestError notServed(PTAssistantValidatorTest test, Relation route, OsmPrimitive... stop) {
        return TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED)
                .message("PT: Stop not served")
                .primitives(route)
                .highlight(List.of(stop))
                .build();
    }

    @Test
    void removesOnlyTheErrorsOfStopsThatAreServedNow() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        Relation route = new Relation();
        Relation otherRoute = new Relation();
        Node served = new Node(new LatLon(50.0, 4.0));
        Node stillUnserved = new Node(new LatLon(50.001, 4.0));
        Node ofOtherRoute = new Node(new LatLon(50.002, 4.0));

        TestError servedError = notServed(test, route, served);
        TestError unservedError = notServed(test, route, stillUnserved);
        TestError otherRouteError = notServed(test, otherRoute, ofOtherRoute);
        TestError otherKind = TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE)
                .message("unrelated").primitives(route).highlight(List.of(served)).build();
        List<TestError> errors = new ArrayList<>(List.of(servedError, unservedError, otherRouteError, otherKind));

        boolean removed = StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route),
                r -> Set.of(Set.of(stillUnserved)));

        assertTrue(removed);
        assertEquals(List.of(unservedError, otherRouteError, otherKind), errors);
    }

    @Test
    void keepsEverythingWhenTheRouteCannotBeCheckedNow() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        Relation route = new Relation();
        TestError error = notServed(test, route, new Node(new LatLon(50.0, 4.0)));
        List<TestError> errors = new ArrayList<>(List.of(error));

        assertFalse(StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route), r -> null));

        assertEquals(1, errors.size());
        assertSame(error, errors.get(0));
    }

    @Test
    void anErrorWithoutStopPrimitivesIsMatchedByTheRelationItHighlights() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        Relation route = new Relation();
        // JOSM highlights the relation itself when an error names nothing else
        TestError error = TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED)
                .message("PT: Stop not served").primitives(route).build();
        List<TestError> errors = new ArrayList<>(List.of(error));

        assertFalse(StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route),
                r -> Set.of(Set.of(route))));
        assertEquals(1, errors.size());

        assertTrue(StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route), r -> Set.of()));
        assertTrue(errors.isEmpty());
    }

    @Test
    void theErrorGoesWhenTheStopIsServedAndNotBefore() {
        DataSet data = new DataSet();
        Node routeStart = new Node(new LatLon(50.0, 4.0));
        Node routeEnd = new Node(new LatLon(50.0, 4.01));
        Node stopPosition = new Node(new LatLon(50.0, 4.005));
        stopPosition.put("public_transport", "stop_position");
        stopPosition.put("bus", "yes");
        stopPosition.put("name", "A stop");
        Way routeWay = new Way();
        routeWay.put("highway", "residential");
        routeWay.setNodes(List.of(routeStart, routeEnd));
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

        // the stop lies next to the way, but is not a node of it: not served
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        PTRouteDataManager manager = new PTRouteDataManager(route);
        SegmentChecker checker = new SegmentChecker(route, test);
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performStopNotServedTest();
        assertEquals(1, checker.getErrors().size());
        List<TestError> errors = new ArrayList<>(checker.getErrors());

        assertFalse(StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route),
                StopNotServedReevaluator::unservedStops));
        assertEquals(1, errors.size());

        // the mapper puts the stop on the way: the error goes, without validating again
        routeWay.setNodes(List.of(routeStart, stopPosition, routeEnd));
        assertTrue(StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route),
                StopNotServedReevaluator::unservedStops));
        assertTrue(errors.isEmpty());
    }

    @Test
    void doesNotAskForRoutesWithoutAnError() {
        Relation route = new Relation();
        List<TestError> errors = new ArrayList<>();

        assertFalse(StopNotServedReevaluator.clearServedStopErrors(errors, List.of(route), r -> {
            throw new AssertionError("the route has no such error, so it need not be checked");
        }));
    }
}
