// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;

class RouteErrorReevaluatorTest {

    private static TestError notServed(PTAssistantValidatorTest test, Relation route, OsmPrimitive... stop) {
        return TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED)
                .message("PT: Stop not served")
                .primitives(route)
                .highlight(List.of(stop))
                .build();
    }

    /** Clears with the rule of the stops, whose check is the given one. */
    private static boolean clearStops(List<TestError> errors, Relation route,
            Function<Relation, Collection<TestError>> check) {
        return RouteErrorReevaluator.clearResolvedErrors(errors, List.of(route), List.of(
            new RouteErrorReevaluator.Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED),
                error -> new HashSet<Object>(error.getHighlighted()), check)));
    }

    /** A route of three ways in a row whose members are in the wrong order: sorting fixes its gap. */
    private static Relation unsortedRoute(DataSet data) {
        Node[] nodes = new Node[4];
        for (int k = 0; k < nodes.length; k++) {
            nodes[k] = new Node(new LatLon(50.0, 4.0 + 0.01 * k));
            data.addPrimitive(nodes[k]);
        }
        Way[] ways = new Way[3];
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        for (int k = 0; k < ways.length; k++) {
            ways[k] = new Way();
            ways[k].put("highway", "residential");
            ways[k].setNodes(List.of(nodes[k], nodes[k + 1]));
            data.addPrimitive(ways[k]);
        }
        route.addMember(new RelationMember("", ways[0]));
        route.addMember(new RelationMember("", ways[2]));
        route.addMember(new RelationMember("", ways[1]));
        data.addPrimitive(route);
        return route;
    }

    @Test
    void aGapErrorGoesWhenTheMembersAreInOrder() {
        DataSet data = new DataSet();
        Relation route = unsortedRoute(data);
        Collection<TestError> gap = RouteErrorReevaluator.sortingErrors(route);
        assertEquals(1, gap.size(), "the route has a gap that sorting fixes");
        List<TestError> errors = new ArrayList<>(gap);

        assertFalse(clearGaps(errors, route));
        assertEquals(1, errors.size());

        // the mapper puts the last two members in order
        List<RelationMember> members = new ArrayList<>(route.getMembers());
        members.add(members.remove(1));
        route.setMembers(members);
        assertTrue(clearGaps(errors, route));
        assertTrue(errors.isEmpty());
    }

    /** Clears with the rule of one group of errors. */
    private static boolean clearWith(List<TestError> errors, Relation route, Set<Integer> codes,
            Function<TestError, Object> key, Function<Relation, Collection<TestError>> check) {
        return RouteErrorReevaluator.clearResolvedErrors(errors, List.of(route),
            List.of(new RouteErrorReevaluator.Rule(codes, key, check)));
    }

    @Test
    void aDirectionErrorGoesWhenTheWayIsNotOnewayAnyMore() {
        DataSet data = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Node n3 = new Node(new LatLon(50.002, 4.0));
        Way w2 = new Way();
        w2.put("highway", "residential");
        w2.setNodes(List.of(n2, n3));
        Way w1 = new Way();
        w1.put("highway", "residential");
        w1.put("oneway", "yes");
        w1.setNodes(List.of(n1, n2));
        for (Node n : List.of(n1, n2, n3)) {
            data.addPrimitive(n);
        }
        data.addPrimitive(w2);
        data.addPrimitive(w1);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("", w2));
        route.addMember(new RelationMember("", w1));
        data.addPrimitive(route);

        List<TestError> errors = new ArrayList<>(RouteErrorReevaluator.directionErrors(route));
        assertEquals(1, errors.size(), "w1 is passed against its direction");
        Set<Integer> codes = Set.of(PTAssistantValidatorTest.ERROR_CODE_DIRECTION);
        Function<TestError, Object> key = error -> new HashSet<Object>(error.getHighlighted());

        assertFalse(clearWith(errors, route, codes, key, RouteErrorReevaluator::directionErrors));
        assertEquals(1, errors.size());

        w1.remove("oneway");
        assertTrue(clearWith(errors, route, codes, key, RouteErrorReevaluator::directionErrors));
        assertTrue(errors.isEmpty());
    }

    @Test
    void aSplitWayErrorGoesWhenTheWayEndsAtTheStop() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node stopPosition = new Node(new LatLon(50.0, 4.01));
        stopPosition.put("public_transport", "stop_position");
        stopPosition.put("bus", "yes");
        stopPosition.put("name", "A stop");
        Node c = new Node(new LatLon(50.0, 4.02));
        Way way = new Way();
        way.put("highway", "residential");
        way.setNodes(List.of(a, stopPosition, c));
        for (Node n : List.of(a, stopPosition, c)) {
            data.addPrimitive(n);
        }
        data.addPrimitive(way);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("stop", stopPosition));
        route.addMember(new RelationMember("", way));
        data.addPrimitive(route);

        assertEquals(List.of(), RouteErrorReevaluator.endStopErrors(route), "the check is left out unless asked for");
        PTAssistantPluginPreferences.CHECK_START_END.put(false);
        List<TestError> errors = new ArrayList<>(RouteErrorReevaluator.endStopErrors(route));
        assertTrue(errors.stream().anyMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_SPLIT_WAY),
            "the stop is an inner node of the only way");
        Set<Integer> codes = Set.of(PTAssistantValidatorTest.ERROR_CODE_END_STOP,
            PTAssistantValidatorTest.ERROR_CODE_SPLIT_WAY, PTAssistantValidatorTest.ERROR_CODE_END_STOP_WAY);
        Function<TestError, Object> key = error -> List.of(error.getCode(), new HashSet<Object>(error.getHighlighted()));

        assertFalse(clearWith(errors, route, codes, key, RouteErrorReevaluator::endStopErrors));

        // the way is split at the stop
        way.setNodes(List.of(a, stopPosition));
        assertTrue(clearWith(errors, route, codes, key, RouteErrorReevaluator::endStopErrors));
        assertTrue(errors.stream().noneMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_SPLIT_WAY));
    }

    @Test
    void aFromErrorGoesWhenTheTagMatchesTheStop() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node stopPosition = new Node(new LatLon(50.0, 4.01));
        stopPosition.put("public_transport", "stop_position");
        stopPosition.put("bus", "yes");
        stopPosition.put("name", "Central");
        Way way = new Way();
        way.put("highway", "residential");
        way.setNodes(List.of(a, stopPosition));
        data.addPrimitive(a);
        data.addPrimitive(stopPosition);
        data.addPrimitive(way);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.put("from", "Elsewhere");
        route.addMember(new RelationMember("stop", stopPosition));
        route.addMember(new RelationMember("", way));
        data.addPrimitive(route);

        List<TestError> errors = new ArrayList<>(RouteErrorReevaluator.fromToErrors(route));
        assertTrue(errors.stream().anyMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG),
            "the first stop is not called Elsewhere");

        route.put("from", "Central");
        assertTrue(RouteErrorReevaluator.clearResolvedErrors(errors, List.of(route), List.of(
            new RouteErrorReevaluator.Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG),
                error -> List.of(error.getCode(), new HashSet<Object>(error.getPrimitives()), error.getMessage()),
                RouteErrorReevaluator::fromToErrors))));
        assertTrue(errors.stream().noneMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG));
    }

    @Test
    void aStopAreaErrorGoesWhenItHasAStopPosition() {
        PTProperties.STOP_AREA_TESTS.put(true);
        try {
            stopAreaTest();
        } finally {
            PTProperties.STOP_AREA_TESTS.put(false);
        }
    }

    private static void stopAreaTest() {
        DataSet data = new DataSet();
        Node platform = new Node(new LatLon(50.0, 4.0));
        platform.put("public_transport", "platform");
        Node stopPosition = new Node(new LatLon(50.0, 4.001));
        stopPosition.put("public_transport", "stop_position");
        stopPosition.put("bus", "yes");
        data.addPrimitive(platform);
        data.addPrimitive(stopPosition);
        Relation area = new Relation();
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.addMember(new RelationMember("platform", platform));
        data.addPrimitive(area);

        List<TestError> errors = new ArrayList<>(RouteErrorReevaluator.stopAreaErrors(area));
        assertEquals(1, errors.size(), "no stop position");
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_STOP_AREA_NO_STOPS, errors.get(0).getCode());

        area.addMember(new RelationMember("stop", stopPosition));
        assertTrue(RouteErrorReevaluator.clearResolvedErrors(errors, List.of(area), List.of(
            new RouteErrorReevaluator.Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_AREA_NO_STOPS,
                    PTAssistantValidatorTest.ERROR_CODE_STOP_AREA_NO_PLATFORM),
                TestError::getCode, RouteErrorReevaluator::stopAreaErrors))));
        assertTrue(errors.isEmpty());
    }

    @Test
    void aRoadTypeErrorGoesWhenTheRoadIsOneABusCanUse() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node b = new Node(new LatLon(50.0, 4.01));
        Way way = new Way();
        way.put("highway", "footway");
        way.setNodes(List.of(a, b));
        data.addPrimitive(a);
        data.addPrimitive(b);
        data.addPrimitive(way);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("", way));
        data.addPrimitive(route);

        List<TestError> errors = new ArrayList<>(RouteErrorReevaluator.roadTypeErrors(route));
        assertEquals(1, errors.size(), "a bus does not drive on a footway");
        assertEquals(Set.of(route), RouteErrorReevaluator.relationsOf(way));

        way.put("highway", "residential");
        assertTrue(RouteErrorReevaluator.clearResolvedErrors(errors, List.of(route), List.of(
            new RouteErrorReevaluator.Rule(
                Set.of(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE, PTAssistantValidatorTest.ERROR_CODE_CONSTRUCTION),
                error -> List.of(error.getCode(), new HashSet<Object>(error.getHighlighted())),
                RouteErrorReevaluator::roadTypeErrors))));
        assertTrue(errors.isEmpty());
    }

    @Test
    void theTagsOfAStopAreAffectTheRouteAndTheStopAreaItIsIn() {
        DataSet data = new DataSet();
        Node stop = new Node(new LatLon(50.0, 4.0));
        data.addPrimitive(stop);
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("stop", stop));
        data.addPrimitive(route);
        Relation area = new Relation();
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.addMember(new RelationMember("stop", stop));
        data.addPrimitive(area);

        assertEquals(Set.of(route, area), RouteErrorReevaluator.relationsOf(stop));
    }

    @Test
    void aSolitaryStopPositionErrorGoesWhenItIsPartOfAWay() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node stopPosition = new Node(new LatLon(50.0, 4.001));
        stopPosition.put("public_transport", "stop_position");
        stopPosition.put("bus", "yes");
        data.addPrimitive(a);
        data.addPrimitive(stopPosition);

        List<TestError> errors = new ArrayList<>(RouteErrorReevaluator.nodeErrors(stopPosition));
        assertEquals(1, errors.size(), "no way has the stop position");
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION, errors.get(0).getCode());
        assertFalse(RouteErrorReevaluator.clearResolvedNodeErrors(errors, RouteErrorReevaluator::nodeErrors));

        Way way = new Way();
        way.put("highway", "residential");
        way.setNodes(List.of(a, stopPosition));
        data.addPrimitive(way);
        assertTrue(RouteErrorReevaluator.clearResolvedNodeErrors(errors, RouteErrorReevaluator::nodeErrors));
        assertTrue(errors.isEmpty());
    }

    @Test
    void theNodeErrorsOfANodeThatCannotBeCheckedStay() {
        Node node = new Node(new LatLon(50.0, 4.0));
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        TestError error = TestError.builder(test, Severity.WARNING,
            PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION).message("x").primitives(node).build();
        List<TestError> errors = new ArrayList<>(List.of(error));

        assertFalse(RouteErrorReevaluator.clearResolvedNodeErrors(errors, n -> null));
        assertEquals(1, errors.size());
    }

    @Test
    void theStopByStopCheckFindsWhatTheValidatorFinds() throws Exception {
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        DataSet data;
        try (InputStream in = new FileInputStream("test/data/duesseldorf_roundabout.osm")) {
            data = OsmReader.parseDataSet(in, null);
        }
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.startTest(null);
        data.getRelations().forEach(validator::visit);
        validator.endTest();
        List<TestError> real = new ArrayList<>();
        for (TestError error : validator.getErrors()) {
            if (error.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP) {
                real.add(error);
            }
        }
        assertFalse(real.isEmpty(), "the data has a wrong stretch between two stops");

        Set<Set<?>> mine = new HashSet<>();
        for (Relation route : data.getRelations()) {
            Collection<TestError> found = RouteErrorReevaluator.stopByStopErrors(route);
            if (found != null) {
                found.forEach(error -> mine.add(new HashSet<Object>(error.getHighlighted())));
            }
        }
        Set<Set<?>> theirs = new HashSet<>();
        real.forEach(error -> theirs.add(new HashSet<Object>(error.getHighlighted())));
        assertEquals(theirs, mine);

        // nothing goes while the stretch is still wrong, everything when the check finds none
        List<TestError> errors = new ArrayList<>(real);
        Function<TestError, Object> key = error -> new HashSet<Object>(error.getHighlighted());
        Set<Integer> codes = Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP);
        for (Relation route : data.getRelations()) {
            clearWith(errors, route, codes, key, RouteErrorReevaluator::stopByStopErrors);
        }
        assertEquals(real.size(), errors.size());
        for (Relation route : data.getRelations()) {
            clearWith(errors, route, codes, key, r -> List.of());
        }
        assertTrue(errors.isEmpty());
    }

    private static boolean clearGaps(List<TestError> errors, Relation route) {
        return RouteErrorReevaluator.clearResolvedErrors(errors, List.of(route), List.of(
            new RouteErrorReevaluator.Rule(
                Set.of(PTAssistantValidatorTest.ERROR_CODE_SORTING, PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING,
                    PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX, PTAssistantValidatorTest.ERROR_CODE_STUB_GAP),
                error -> List.of(error.getCode(), new HashSet<Object>(error.getPrimitives())),
                RouteErrorReevaluator::sortingErrors)));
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

        boolean removed = clearStops(errors, route,
                r -> List.of(notServed(test, route, stillUnserved)));

        assertTrue(removed);
        assertEquals(List.of(unservedError, otherRouteError, otherKind), errors);
    }

    @Test
    void keepsEverythingWhenTheRouteCannotBeCheckedNow() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        Relation route = new Relation();
        TestError error = notServed(test, route, new Node(new LatLon(50.0, 4.0)));
        List<TestError> errors = new ArrayList<>(List.of(error));

        assertFalse(clearStops(errors, route, r -> null));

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

        assertFalse(clearStops(errors, route, r -> List.of(notServed(test, route, route))));
        assertEquals(1, errors.size());

        assertTrue(clearStops(errors, route, r -> List.of()));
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

        assertFalse(clearStops(errors, route, RouteErrorReevaluator::unservedStops));
        assertEquals(1, errors.size());

        // the mapper puts the stop on the way: the error goes, without validating again
        routeWay.setNodes(List.of(routeStart, stopPosition, routeEnd));
        assertTrue(clearStops(errors, route, RouteErrorReevaluator::unservedStops));
        assertTrue(errors.isEmpty());
    }

    @Test
    void doesNotAskForRoutesWithoutAnError() {
        Relation route = new Relation();
        List<TestError> errors = new ArrayList<>();

        assertFalse(clearStops(errors, route, r -> {
            throw new AssertionError("the route has no such error, so it need not be checked");
        }));
    }
}
