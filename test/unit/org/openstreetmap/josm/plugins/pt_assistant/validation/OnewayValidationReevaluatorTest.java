// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;

class OnewayValidationReevaluatorTest {

    @Test
    void detectsRelevantOnewayTagChangesOnly() {
        assertTrue(OnewayValidationReevaluator.hasRelevantOnewayTagChange(
                Map.of("highway", "residential", "oneway", "yes"),
                Map.of("highway", "residential", "oneway", "yes", "oneway:bus", "no")));
        assertTrue(OnewayValidationReevaluator.hasRelevantOnewayTagChange(
                Map.of("highway", "residential", "oneway", "yes"),
                Map.of("highway", "residential", "oneway", "no")));
        assertFalse(OnewayValidationReevaluator.hasRelevantOnewayTagChange(
                Map.of("highway", "residential", "name", "Old"),
                Map.of("highway", "residential", "name", "New")));
    }

    @Test
    void reevaluatesDirectionErrorsForAllAffectedPTRelations() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Node n3 = new Node(new LatLon(50.002, 4.0));
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);

        Way approach = new Way();
        approach.setNodes(List.of(n1, n2));
        approach.put("highway", "residential");
        Way wrongOneway = new Way();
        wrongOneway.setNodes(List.of(n3, n2));
        wrongOneway.put("highway", "residential");
        wrongOneway.put("oneway", "yes");
        ds.addPrimitive(approach);
        ds.addPrimitive(wrongOneway);

        Relation bus1 = new Relation();
        bus1.put("type", "route");
        bus1.put("route", "bus");
        bus1.addMember(new RelationMember("", approach));
        bus1.addMember(new RelationMember("", wrongOneway));

        Relation bus2 = new Relation();
        bus2.put("type", "route");
        bus2.put("route", "bus");
        bus2.addMember(new RelationMember("", approach));
        bus2.addMember(new RelationMember("", wrongOneway));

        Relation bicycle = new Relation();
        bicycle.put("type", "route");
        bicycle.put("route", "bicycle");
        bicycle.addMember(new RelationMember("", wrongOneway));

        ds.addPrimitive(bus1);
        ds.addPrimitive(bus2);
        ds.addPrimitive(bicycle);

        Set<Relation> affected = OnewayValidationReevaluator.findAffectedPTRelations(List.of(wrongOneway));
        assertEquals(Set.of(bus1, bus2), affected);

        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        List<TestError> errors = new ArrayList<>();
        for (Relation r : affected) {
            WayChecker checker = new WayChecker(r, test);
            checker.performDirectionTest();
            errors.addAll(checker.getErrors());
        }
        assertEquals(2, errors.size());

        TestError unrelatedError = TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE)
                .message("unrelated")
                .primitives(approach)
                .build();
        errors.add(unrelatedError);

        wrongOneway.put("oneway:bus", "no");
        assertTrue(OnewayValidationReevaluator.reevaluateDirectionErrors(errors, affected));

        assertEquals(1, errors.size());
        assertEquals(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE, errors.get(0).getCode());
    }
}
