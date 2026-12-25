// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

@BasicPreferences
class StopOrderCheckerTest {

    private final DataSet ds = new DataSet();
    private final List<Node> platforms = new ArrayList<>();
    private final Relation route = new Relation();

    StopOrderCheckerTest() {
        Way w = new Way();
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Node n = new Node(new LatLon(51, 4 + i * 0.01));
            ds.addPrimitive(n);
            nodes.add(n);
            Node p = new Node(new LatLon(50.9999, 4.001 + i * 0.009));
            p.put("public_transport", "platform");
            p.put("highway", "bus_stop");
            p.put("name", "Stop " + i);
            ds.addPrimitive(p);
            platforms.add(p);
        }
        w.setNodes(nodes);
        w.put("highway", "primary");
        ds.addPrimitive(w);
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        for (int i : new int[] {0, 2, 1, 3}) {
            route.addMember(new RelationMember("platform", platforms.get(i)));
        }
        route.addMember(new RelationMember("", w));
        ds.addPrimitive(route);
    }

    private static List<TestError> stopOrderErrors(PTAssistantValidatorTest test) {
        return test.getErrors().stream()
            .filter(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_ORDER).toList();
    }

    @Test
    void theValidatorReportsTheOrderAndTheFixSortsTheStops() {
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        test.visit(route);
        List<TestError> errors = stopOrderErrors(test);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).isFixable());
        assertEquals(1, errors.get(0).getHighlighted().size());

        List<RelationMember> before = route.getMembers();
        Command fix = errors.get(0).getFix();
        assertNotNull(fix);
        fix.executeCommand();
        assertEquals(platforms, route.getMembers().subList(0, 4).stream().map(RelationMember::getMember).toList());
        assertTrue(RouteErrorReevaluator.stopOrderErrors(route).isEmpty());
        fix.undoCommand();
        assertEquals(before, route.getMembers());
        assertFalse(RouteErrorReevaluator.stopOrderErrors(route).isEmpty());
    }

    @Test
    void theDifferenceTellsWhatAFixDid() {
        RelationMember a = new RelationMember("platform", platforms.get(0));
        RelationMember b = new RelationMember("platform", platforms.get(1));
        RelationMember c = new RelationMember("platform", platforms.get(2));
        RelationMember d = new RelationMember("platform", platforms.get(3));
        FixDisplay.Difference moved = FixDisplay.Difference.between(List.of(a, c, b, d), List.of(a, b, c, d));
        assertEquals(1, moved.moved());
        assertEquals(0, moved.added() + moved.removed() + moved.roles());
        assertEquals(1, moved.rows().size());

        FixDisplay.Difference other = FixDisplay.Difference.between(List.of(a, b, c),
            List.of(a, new RelationMember("stop", b.getMember()), d));
        assertEquals(List.of(1, 1, 0, 1), List.of(other.added(), other.removed(), other.moved(), other.roles()));
        assertEquals(Set.of(1, 2), other.rows());
        assertEquals(Set.of(b.getMember(), c.getMember(), d.getMember()), other.primitives());

        assertTrue(FixDisplay.Difference.between(List.of(a, b), List.of(a, b)).primitives().isEmpty());
    }
}
