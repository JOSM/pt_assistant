// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;

class BicycleFootRouteValidatorTestTest {

    private static Way createWay(DataSet ds, double lat) {
        Node n1 = new Node(new LatLon(lat, 4.0));
        Node n2 = new Node(new LatLon(lat + 0.001, 4.0));
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        Way w = new Way();
        w.addNode(n1);
        w.addNode(n2);
        ds.addPrimitive(w);
        return w;
    }

    private static Relation createRoute(DataSet ds, String routeType, Way... ways) {
        Relation r = new Relation();
        r.put("type", "route");
        r.put("route", routeType);
        for (Way w : ways) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);
        return r;
    }

    private static List<TestError> runValidator(Relation... relations) {
        BicycleFootRouteValidatorTest validator = new BicycleFootRouteValidatorTest();
        validator.startTest(null);
        for (Relation r : relations) {
            validator.visit(r);
        }
        validator.endTest();
        return validator.getErrors();
    }

    @Test
    void testDuplicateBicycleRoutesWithDifferentMemberOrder() {
        DataSet ds = new DataSet();
        Way w1 = createWay(ds, 50.0);
        Way w2 = createWay(ds, 50.001);

        Relation r1 = createRoute(ds, "bicycle", w1, w2);
        Relation r2 = createRoute(ds, "bicycle", w2, w1);

        List<TestError> errors = runValidator(r1, r2);
        assertEquals(1, errors.size());
        TestError error = errors.get(0);
        assertEquals(BicycleFootRouteValidatorTest.ERROR_CODE_DUPLICATE_MEMBERS, error.getCode());
        assertTrue(error.getPrimitives().contains(r1));
        assertTrue(error.getPrimitives().contains(r2));
    }

    @Test
    void testDuplicateFootAndHorseRoutesWithDifferentMemberOrder() {
        DataSet ds = new DataSet();
        Way w1 = createWay(ds, 50.0);
        Way w2 = createWay(ds, 50.001);
        Way w3 = createWay(ds, 50.002);
        Way w4 = createWay(ds, 50.003);

        Relation foot1 = createRoute(ds, "foot", w1, w2);
        Relation foot2 = createRoute(ds, "hiking", w2, w1);
        Relation horse1 = createRoute(ds, "horse", w3, w4);
        Relation horse2 = createRoute(ds, "horse", w4, w3);

        List<TestError> errors = runValidator(foot1, foot2, horse1, horse2);
        assertEquals(2, errors.size());
        assertTrue(errors.stream().allMatch(
                e -> e.getCode() == BicycleFootRouteValidatorTest.ERROR_CODE_DUPLICATE_MEMBERS));
    }

    @Test
    void testDifferentMembersOrDifferentModesNotFlagged() {
        DataSet ds = new DataSet();
        Way w1 = createWay(ds, 50.0);
        Way w2 = createWay(ds, 50.001);
        Way w3 = createWay(ds, 50.002);

        Relation bicycle = createRoute(ds, "bicycle", w1, w2);
        Relation footSameMembers = createRoute(ds, "foot", w2, w1);
        Relation bicycleDifferentMembers = createRoute(ds, "bicycle", w1, w3);
        Relation empty1 = createRoute(ds, "foot");
        Relation empty2 = createRoute(ds, "foot");

        List<TestError> errors = runValidator(bicycle, footSameMembers, bicycleDifferentMembers, empty1, empty2);
        assertTrue(errors.isEmpty());
    }

    @Test
    void testStateIsResetAcrossRuns() {
        DataSet ds = new DataSet();
        Way w1 = createWay(ds, 50.0);
        Way w2 = createWay(ds, 50.001);
        Relation r1 = createRoute(ds, "bicycle", w1, w2);
        Relation r2 = createRoute(ds, "bicycle", w2, w1);

        BicycleFootRouteValidatorTest validator = new BicycleFootRouteValidatorTest();
        validator.startTest(null);
        validator.visit(r1);
        validator.endTest();
        assertTrue(validator.getErrors().isEmpty());

        validator.startTest(null);
        validator.visit(r2);
        validator.endTest();
        assertTrue(validator.getErrors().isEmpty());
    }
}
