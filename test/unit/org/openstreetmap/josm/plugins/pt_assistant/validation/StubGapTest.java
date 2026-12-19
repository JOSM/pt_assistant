// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;

/** A way that leaves the route and goes nowhere makes a gap; removing it joins the ways around it. */
class StubGapTest {
    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private final DataSet ds = new DataSet();
    private long id = 1;

    private Node node(double lon, double lat) {
        Node n = new Node(id++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node a, Node b) {
        Way w = new Way(id++, 1);
        w.setNodes(List.of(a, b));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    @Test
    void aStubBetweenTwoWaysIsOfferedForRemoval() {
        Node n0 = node(4.000, 51.0);
        Node n1 = node(4.002, 51.0);
        Node n2 = node(4.004, 51.0);
        Way a = way(n0, n1);
        Way stub = way(n1, node(4.002, 51.001)); // leaves the road at n1 and ends
        Way b = way(n1, n2);
        Relation r = new Relation(id++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        for (Way w : List.of(a, stub, b)) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);

        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(r);
        TestError error = validator.getErrors().stream()
            .filter(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_STUB_GAP).findFirst().orElse(null);
        assertNotNull(error, "codes: " + validator.getErrors().stream().map(TestError::getCode).toList());
        assertTrue(validator.isFixable(error));

        Command fix = RouteChecker.fixStubError(error);
        assertNotNull(fix);
        fix.executeCommand();
        assertEquals(List.of(a, b), r.getMembers().stream().map(RelationMember::getMember).toList());
    }
}
