// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;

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
}
