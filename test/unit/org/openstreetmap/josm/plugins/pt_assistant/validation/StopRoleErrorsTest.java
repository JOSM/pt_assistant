// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.data.validation.tests.PublicTransportRouteTest;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SortPTRouteMembersAction;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Stops beside the road with the role of a stop_position: JOSM reports each as "Stop position not part of route". */
@BasicPreferences
@Projection
class StopRoleErrorsTest {

    private final DataSet ds = new DataSet();
    private final Relation route = new Relation();

    /** A road with three stops beside it, two of them on a sidewalk, a stop on it that is only a bus_stop, and a stop_position. */
    @BeforeEach
    void route() {
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        Node onRoad = node(4.0, 50.0, "highway", "bus_stop");
        Node middle = node(4.01, 50.0, null, null);
        Node position = node(4.02, 50.0, "public_transport", "stop_position");
        member("stop_entry_only", node(4.0, 49.9999, "highway", "bus_stop"));
        member("stop", node(4.01, 49.9999, "highway", "bus_stop"));
        member("stop", onRoad);
        member("platform", position);
        member("stop_exit_only", node(4.02, 49.9999, "highway", "bus_stop"));
        Way sidewalk = new Way();
        sidewalk.setNodes(List.of(route.getMember(1).getNode(), route.getMember(4).getNode()));
        sidewalk.put("highway", "footway");
        ds.addPrimitive(sidewalk);
        for (List<Node> nodes : List.of(List.of(onRoad, middle), List.of(middle, position))) {
            Way way = new Way();
            way.setNodes(nodes);
            way.put("highway", "residential");
            ds.addPrimitive(way);
            member("", way);
        }
        ds.addPrimitive(route);
    }

    private Node node(double lon, double lat, String key, String value) {
        Node n = new Node(new LatLon(lat, lon));
        if (key != null) {
            n.put(key, value);
        }
        ds.addPrimitive(n);
        return n;
    }

    private void member(String role, OsmPrimitive p) {
        route.addMember(new RelationMember(role, p));
    }

    private List<String> roles() {
        return route.getMembers().stream().map(RelationMember::getRole).toList();
    }

    private static long reportedByJosm(Relation r) {
        PublicTransportRouteTest core = new PublicTransportRouteTest();
        core.startTest(null);
        core.visit(r);
        return core.getErrors().stream().filter(e -> e.getMessage().contains("Stop position not part of route")).count();
    }

    @Test
    void theFixCorrectsAllRolesAtOnce() {
        assertEquals(3, reportedByJosm(route));
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        List<TestError> errors = PTAssistantValidatorTest.stopRoleErrors(validator, route);
        assertEquals(1, errors.size());
        assertEquals(Set.of(0, 1, 3, 4).stream().map(i -> route.getMember(i).getMember()).collect(
            java.util.stream.Collectors.toSet()), new HashSet<>(errors.get(0).getHighlighted()));
        assertTrue(validator.isFixable(errors.get(0)));

        validator.fixError(errors.get(0)).executeCommand();
        assertEquals(List.of("platform_entry_only", "platform", "stop", "stop", "platform_exit_only", "", ""), roles());
        assertEquals(0, reportedByJosm(route));
        assertTrue(PTAssistantValidatorTest.stopRoleErrors(validator, route).isEmpty());
        assertTrue(RouteErrorReevaluator.clearResolvedErrors(new ArrayList<>(errors), List.of(route),
            RouteErrorReevaluator.RULES),
            "the error goes from the list");
    }

    @Test
    void sortingCorrectsTheRoles() {
        SortPTRouteMembersAction.sortPTRouteMembers(route);
        assertEquals(0, reportedByJosm(route));
        assertTrue(PTAssistantValidatorTest.stopRoleErrors(new PTAssistantValidatorTest(), route).isEmpty());
    }

    @Test
    void anOlderRouteIsLeftAlone() {
        route.put("public_transport:version", "1+2");
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.visit(route);
        assertTrue(validator.getErrors().isEmpty());
    }

    @Test
    void stopsWithoutARoleGetOne() {
        route.setMember(1, new RelationMember("", route.getMember(1).getMember()));
        route.setMember(3, new RelationMember("", route.getMember(3).getMember()));
        PTAssistantValidatorTest validator = new PTAssistantValidatorTest();
        validator.fixError(PTAssistantValidatorTest.stopRoleErrors(validator, route).get(0)).executeCommand();
        assertEquals(List.of("platform_entry_only", "platform", "stop", "stop", "platform_exit_only", "", ""), roles());
    }
}
