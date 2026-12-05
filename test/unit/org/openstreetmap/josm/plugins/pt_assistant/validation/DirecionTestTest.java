// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;

class DirecionTestTest {
    @Test
    void testOnewayTrue() {

        DataSet ds = TestFiles.importOsmFile(TestFiles.ONEWAY_WRONG_DIRECTION(), "testLayer");

        PTAssistantValidatorTest test = new PTAssistantValidatorTest();

        List<TestError> errors = new ArrayList<>();

        for (Relation r : ds.getRelations()) {
            WayChecker wayChecker = new WayChecker(r, test);
            wayChecker.performDirectionTest();
            errors.addAll(wayChecker.getErrors());
        }

        assertEquals(2, errors.size());
        int onewayErrorCaught = 0;
        for (TestError e : errors) {
            if (e.getCode() == PTAssistantValidatorTest.ERROR_CODE_DIRECTION) {
                onewayErrorCaught++;
            }
        }

        assertEquals(2, onewayErrorCaught);

        boolean detectedErrorsAreCorrect = true;
        for (TestError e : errors) {
            if (e.getCode() == PTAssistantValidatorTest.ERROR_CODE_DIRECTION) {
                @SuppressWarnings("unchecked")
                Collection<OsmPrimitive> highlighted = (Collection<OsmPrimitive>) e.getHighlighted();
                for (OsmPrimitive highlightedPrimitive: highlighted) {
                    if (highlightedPrimitive.getId() != 225732678 && highlightedPrimitive.getId() != 24215210) {
                        detectedErrorsAreCorrect = false;
                    }
                }
            }
        }

        assertTrue(detectedErrorsAreCorrect);
    }

    @Test
    void testOnewayTrolleybusExceptionAppliesOnlyToTrolleybus() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(50.0, 4.0));
        Node n2 = new Node(new LatLon(50.001, 4.0));
        Node n3 = new Node(new LatLon(50.002, 4.0));

        // w1: n2 -> n1 (route goes n3 -> n2 -> n1, so w2 and w1 are traversed in reverse if oneway=yes!)
        Way w2 = new Way();
        w2.put("highway", "residential");
        w2.setNodes(List.of(n2, n3));

        Way w1 = new Way();
        w1.put("highway", "residential");
        w1.put("oneway", "yes");
        w1.put("oneway:trolleybus", "no");
        w1.put("trolley_wire", "yes");
        w1.setNodes(List.of(n1, n2));

        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);
        ds.addPrimitive(w2);
        ds.addPrimitive(w1);

        Relation trolleyRoute = new Relation();
        trolleyRoute.put("type", "route");
        trolleyRoute.put("route", "trolleybus");
        trolleyRoute.put("public_transport:version", "2");
        trolleyRoute.addMember(new RelationMember("", w2));
        trolleyRoute.addMember(new RelationMember("", w1));
        ds.addPrimitive(trolleyRoute);

        WayChecker trolleyChecker = new WayChecker(trolleyRoute, new PTAssistantValidatorTest());
        trolleyChecker.performDirectionTest();
        assertTrue(trolleyChecker.getErrors().isEmpty(),
                "oneway:trolleybus=no should exempt trolleybus routes from oneway error");

        Relation busRoute = new Relation();
        busRoute.put("type", "route");
        busRoute.put("route", "bus");
        busRoute.put("public_transport:version", "2");
        busRoute.addMember(new RelationMember("", w2));
        busRoute.addMember(new RelationMember("", w1));
        ds.addPrimitive(busRoute);

        WayChecker busChecker = new WayChecker(busRoute, new PTAssistantValidatorTest());
        busChecker.performDirectionTest();
        assertEquals(1, busChecker.getErrors().size(),
                "oneway:trolleybus=no should NOT exempt regular bus routes");
    }
}
