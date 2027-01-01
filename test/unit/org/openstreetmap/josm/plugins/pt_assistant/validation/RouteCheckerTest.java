// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;

class RouteCheckerTest {
    @AfterEach
    void resetSegmentCache() {
        SegmentChecker.reset();
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void reportsEmptyNestedRelationAtEitherRouteEndpoint(int memberIndex) {
        Node firstStop = new Node(new LatLon(50, 4));
        firstStop.put("name", "First");
        firstStop.put("public_transport", "stop_position");
        Node lastStop = new Node(new LatLon(50.001, 4));
        lastStop.put("name", "Last");
        lastStop.put("public_transport", "stop_position");

        Way way = new Way();
        way.setNodes(List.of(firstStop, lastStop));
        way.put("highway", "residential");

        Relation emptyRelation = new Relation();
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("stop", firstStop));
        route.addMember(new RelationMember("stop", lastStop));
        route.addMember(new RelationMember("", way));
        route.addMember(memberIndex, new RelationMember("", emptyRelation));
        route.put("from", "First");
        route.put("to", "Last");

        DataSet data = new DataSet();
        data.addPrimitiveRecursive(route);

        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(route);

        List<TestError> errors = validator.getErrors();
        assertEquals(1, errors.size());
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_RELATION_MEMBER_ROLES, errors.get(0).getCode());
        assertEquals(List.of(emptyRelation), List.copyOf(errors.get(0).getHighlighted()));
    }

    /**
     * The check runs again after each change to a route, while the mapper waits. In a large area it took 26 s for one
     * route with an end stop that is at none of its ways (recording of 2026-12-26, 31:20).
     */
    @Test
    void theFirstAndLastStopAreCheckedQuicklyInALargeArea() {
        DataSet data = new DataSet();
        for (int i = 0; i < 60_000; i++) {
            data.addPrimitive(new Node(new LatLon(51 + i / 300 * 0.0001, 4 + i % 300 * 0.0001)));
        }
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        for (double lat : new double[] {52, 53}) {
            Node platform = new Node(new LatLon(lat, 4));
            platform.put("public_transport", "platform");
            data.addPrimitive(platform);
            route.addMember(new RelationMember("platform", platform));
        }
        Node last = new Node(new LatLon(50, 4));
        data.addPrimitive(last);
        for (int i = 1; i <= 1500; i++) {
            Node next = new Node(new LatLon(50, 4 + i * 0.0001));
            data.addPrimitive(next);
            Way way = new Way();
            way.setNodes(List.of(last, next));
            way.put("highway", "residential");
            data.addPrimitive(way);
            route.addMember(new RelationMember("", way));
            last = next;
        }
        data.addPrimitive(route);
        RouteChecker checker = new RouteChecker(route, new PTAssistantValidatorTest());
        checker.setManager(new PTRouteDataManager(route));
        checker.setAssigner(new StopToWayAssigner(data.getWays()));

        assertTimeoutPreemptively(Duration.ofSeconds(5), checker::performFirstLastWayStopTest);

        assertEquals(2, checker.getErrors().size());
    }

    /** Ticket #20568: after a split, the part at the stop can be the new way, while the other one is still a member. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anEndWayThatWasSplitStillMatchesItsStop(boolean atStart) {
        DataSet data = new DataSet();
        Node a = node(data, 4.000);
        Node b = node(data, 4.001);
        Node c = node(data, 4.002);
        Node d = node(data, 4.003);
        Way first = way(data, a, b, c);
        Way last = way(data, c, d);
        Way whole = atStart ? first : way(data, d, node(data, 4.004), node(data, 4.005));
        Node start = stop(a);
        Node end = stop(atStart ? d : whole.lastNode());
        Relation route = route(data, start, end, atStart ? List.of(first, last) : List.of(first, last, whole));
        assertEquals(List.of(), endWayErrors(route));

        // the old way keeps the part away from the stop
        Node middle = whole.getNode(1);
        Way added = atStart ? way(data, whole.firstNode(), middle) : way(data, middle, whole.lastNode());
        whole.setNodes(atStart ? List.of(middle, whole.lastNode()) : List.of(whole.firstNode(), middle));
        route.addMember(atStart ? 2 : route.getMembersCount(), new RelationMember("", added));

        assertEquals(List.of(), endWayErrors(route));
    }

    /** Ticket #20568: the first and the last way of a circular route meet at its only end stop. */
    @Test
    void aCircularRouteStartsAndEndsAtTheSameStop() {
        DataSet data = new DataSet();
        Node a = node(data, 4.000);
        Node b = node(data, 4.001);
        Node c = node(data, 4.002);
        Relation route = route(data, stop(a), a, List.of(way(data, a, b), way(data, b, c), way(data, c, a)));

        assertEquals(List.of(), endWayErrors(route));
    }

    /** Ticket #20568: the route passes its last stop, goes round a loop, and ends at that stop on another way. */
    @Test
    void theLastStopIsPassedBeforeTheRouteEndsThere() {
        DataSet data = new DataSet();
        Node a = node(data, 4.000);
        Node b = node(data, 4.001);
        Node c = node(data, 4.002);
        Way toStop = way(data, a, b);
        Way beyond = way(data, b, c);
        Way loop = way(data, c, node(data, 4.003), node(data, 4.004), c);
        Relation route = route(data, stop(a), stop(b), List.of(toStop, beyond, loop, beyond));

        assertEquals(List.of(), endWayErrors(route));
    }

    @Test
    void aRouteThatGoesOnAfterItsLastStopIsStillReported() {
        DataSet data = new DataSet();
        Node a = node(data, 4.000);
        Node b = node(data, 4.001);
        Node c = node(data, 4.002);
        Relation route = route(data, stop(a), stop(b),
            List.of(way(data, a, b), way(data, b, c), way(data, c, node(data, 4.003))));

        assertEquals(List.of("PT: The last stop of the route does not match the last way"), endWayErrors(route));
    }

    private static List<String> endWayErrors(Relation route) {
        PTRouteDataManager manager = new PTRouteDataManager(route);
        RouteChecker checker = new RouteChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performFirstLastWayStopTest();
        return checker.getErrors().stream().map(TestError::getMessage).toList();
    }

    private static Node node(DataSet data, double lon) {
        Node n = new Node(new LatLon(50, lon));
        data.addPrimitive(n);
        return n;
    }

    private static Node stop(Node n) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        return n;
    }

    private static Way way(DataSet data, Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        data.addPrimitive(w);
        return w;
    }

    private static Relation route(DataSet data, Node first, Node last, List<Way> ways) {
        Relation r = new Relation();
        r.put("type", "route");
        r.put("route", "bus");
        r.addMember(new RelationMember("stop_entry_only", first));
        r.addMember(new RelationMember("stop_exit_only", last));
        ways.forEach(w -> r.addMember(new RelationMember("", w)));
        data.addPrimitive(r);
        return r;
    }
}
