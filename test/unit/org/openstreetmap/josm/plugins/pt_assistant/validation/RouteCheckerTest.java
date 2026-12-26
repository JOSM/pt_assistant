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
}
