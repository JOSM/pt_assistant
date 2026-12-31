// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.openstreetmap.josm.data.validation.Severity;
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

    /** The one way that would close the gap is a tram track: a bus route does not get it, a tram route does. */
    @Test
    void aTramTrackDoesNotCloseTheGapOfABusRoute() {
        for (String mode : List.of("bus", "tram")) {
            Node[] n = new Node[6];
            for (int k = 0; k < n.length; k++) {
                n[k] = node(4.0 + 0.002 * k, 52.0);
            }
            Way w0 = way(n[0], n[1]);
            Way w1 = way(n[1], n[2]);
            Way track = way(n[2], n[3]);
            Way w2 = way(n[3], n[4]);
            Way w3 = way(n[4], n[5]);
            for (Way w : List.of(track, w0, w1, w2, w3)) {
                if (w == track || "tram".equals(mode)) {
                    w.remove("highway");
                    w.put("railway", "tram");
                }
            }
            Relation r = new Relation(id++, 1);
            r.put("type", "route");
            r.put("route", mode);
            r.put("public_transport:version", "2");
            for (Way w : List.of(w0, w1, w2, w3)) {
                r.addMember(new RelationMember("", w));
            }
            ds.addPrimitive(r);

            PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
            validator.visit(r);
            boolean offered = validator.getErrors().stream()
                .anyMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX);
            assertEquals("tram".equals(mode), offered, mode + " route");
        }
    }

    private Relation route(Way... ways) {
        Relation r = new Relation(id++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        for (Way w : ways) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);
        return r;
    }

    /** Two sections of a route, and the road between them is missing: neither is a stub. */
    @Test
    void aSectionNextToAMissingRoadIsNoStub() {
        Way a = way(node(4.000, 51.0), node(4.002, 51.0));
        Way b = way(node(4.010, 51.0), node(4.012, 51.0));
        Relation r = route(a, b);
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(r);
        assertTrue(validator.getErrors().stream().noneMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_STUB_GAP));

        Way c = way(b.lastNode(), node(4.014, 51.0));
        Relation r3 = route(a, b, c);
        PTAssistantValidatorTest second = new PTAssistantValidatorTest();
        second.visit(r3);
        assertTrue(second.getErrors().stream().noneMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_STUB_GAP),
            "the first section is no stub either");
    }

    /** The stub was found, then the way after it was edited to join it: the fix must not delete it. */
    @Test
    void theFixChecksAgainThatTheWayIsStillAStub() {
        Node n1 = node(4.002, 51.0);
        Way a = way(node(4.000, 51.0), n1);
        Way stub = way(n1, node(4.002, 51.001));
        Way b = way(n1, node(4.004, 51.0));
        Relation r = route(a, stub, b);
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(r);
        TestError error = validator.getErrors().stream()
            .filter(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_STUB_GAP).findFirst().orElseThrow();
        // way b moves away from the road and is joined to the end of the stub instead
        b.setNodes(List.of(stub.lastNode(), node(4.004, 51.001)));
        assertEquals(null, RouteChecker.fixStubError(error));
    }

    /** The way before the gap is in the route twice, and the gap is after the second time. */
    @Test
    void theMissingWayGoesInTheGapAndNotAfterTheSameWayElsewhere() {
        Node n1 = node(4.002, 51.0);
        Node n2 = node(4.004, 51.0);
        Node n3 = node(4.006, 51.0);
        Way a = way(node(4.000, 51.0), n1);
        Way b = way(n1, n2);
        Way back = way(n2, node(4.003, 51.001));
        back.addNode(n1);
        Way missing = way(n2, n3);
        Way d = way(n3, node(4.008, 51.0));
        Relation r = route(a, b, back, b, d);
        TestError error = TestError.builder(new PTAssistantValidatorTest(), Severity.WARNING,
            PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX).message("gap").primitives(r, b, missing, d).build();

        RouteChecker.fixTrivialError(error).executeCommand();
        assertEquals(List.of(a, b, back, b, missing, d), r.getMembers().stream().map(RelationMember::getMember).toList());
        assertNull(RouteChecker.fixTrivialError(error), "the gap is closed already");
    }
}
