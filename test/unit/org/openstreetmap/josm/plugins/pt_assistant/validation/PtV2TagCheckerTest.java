// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests the checks for the tags and roles that PTv2 asks for. */
@BasicPreferences
@Projection
class PtV2TagCheckerTest {

    private final DataSet ds = new DataSet();
    private final Relation route = new Relation();
    private final PTAssistantValidatorTest test = new PTAssistantValidatorTest();

    /** A route with three stops and two ways, as in version 2, but without the tag. */
    @BeforeEach
    void route() {
        route.put("type", "route");
        route.put("route", "bus");
        Node[] nodes = new Node[3];
        for (int i = 0; i < nodes.length; i++) {
            nodes[i] = new Node(new LatLon(50, 4 + i / 100.0));
            nodes[i].put("public_transport", "stop_position");
            nodes[i].put("name", "Stop " + "ABC".charAt(i));
            ds.addPrimitive(nodes[i]);
            route.addMember(new RelationMember("stop", nodes[i]));
        }
        for (int i = 0; i < 2; i++) {
            Way way = new Way();
            way.setNodes(List.of(nodes[i], nodes[i + 1]));
            way.put("highway", "residential");
            ds.addPrimitive(way);
            route.addMember(new RelationMember("", way));
        }
        ds.addPrimitive(route);
    }

    /** Fixes the error, and tries on the way that undo puts everything back. */
    private void fix(TestError error) {
        assertTrue(error.isFixable());
        Map<String, String> tags = route.getKeys();
        List<RelationMember> members = route.getMembers();
        Command command = error.getFix();
        command.executeCommand();
        command.undoCommand();
        assertEquals(tags, route.getKeys());
        assertEquals(members, route.getMembers());
        command.executeCommand();
    }

    @Test
    void aRouteThatLooksLikeVersionTwoGetsTheTag() {
        List<TestError> errors = PtV2TagChecker.checkVersion(test, route);
        assertEquals(List.of(Severity.WARNING), errors.stream().map(TestError::getSeverity).toList());
        fix(errors.get(0));
        assertEquals("2", route.get("public_transport:version"));
        assertEquals(List.of(), PtV2TagChecker.checkVersion(test, route));
    }

    @Test
    void anOldRouteWithoutAVersionIsOnlyInformation() {
        route.setMember(3, new RelationMember("forward", route.getMember(3).getMember()));
        List<TestError> errors = PtV2TagChecker.checkVersion(test, route);
        assertEquals(List.of(Severity.OTHER), errors.stream().map(TestError::getSeverity).toList());
        route.put("public_transport:version", "1");
        assertEquals(List.of(), PtV2TagChecker.checkVersion(test, route));
    }

    @Test
    void rolesOfWaysAreTakenAway() {
        assertEquals(List.of(), PtV2TagChecker.checkWayRoles(test, route));
        route.setMember(3, new RelationMember("forward", route.getMember(3).getMember()));
        route.setMember(4, new RelationMember("hail_and_ride", route.getMember(4).getMember()));
        List<TestError> errors = PtV2TagChecker.checkWayRoles(test, route);
        assertEquals(1, errors.size());
        fix(errors.get(0));
        assertEquals(List.of("stop", "stop", "stop", "", "hail_and_ride"),
            route.getMembers().stream().map(RelationMember::getRole).toList());
    }

    private List<String> ends() {
        return PtV2TagChecker.checkEnds(test, route).stream().map(TestError::getMessage).toList();
    }

    @Test
    void missingFromAndToAreInformation() {
        assertEquals(List.of("PT: The route does not say where it starts or ends"), ends());
        route.put("from", "A");
        assertEquals("Missing tags: to", PtV2TagChecker.checkEnds(test, route).get(0).getDescription());
        route.put("to", "C");
        assertEquals(List.of(), ends());
    }

    @Test
    void aRoundTripEndsWhereItStarts() {
        route.put("from", "A");
        route.put("to", "C");
        route.put("roundtrip", "yes");
        assertEquals(List.of("PT: The route has roundtrip=yes, but does not end where it starts"), ends());
        route.remove("roundtrip");

        route.addMember(3, new RelationMember("stop", route.getMember(0).getMember()));
        List<TestError> errors = PtV2TagChecker.checkEnds(test, route);
        assertEquals(1, errors.size());
        fix(errors.get(0));
        assertEquals("yes", route.get("roundtrip"));
        assertEquals(List.of(), ends());

        // another bay of the same stop
        Node bay = new Node(new LatLon(50.0003, 4));
        bay.put("public_transport", "stop_position");
        bay.put("name", "Stop A (6)");
        ds.addPrimitive(bay);
        route.setMember(3, new RelationMember("stop", bay));
        route.remove("roundtrip");
        assertEquals(List.of("PT: The route ends where it starts, but has no roundtrip=yes"), ends());
        route.put("roundtrip", "no");
        assertEquals(List.of(), ends(), "the mapper says so");
    }
}
