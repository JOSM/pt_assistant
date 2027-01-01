// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.validation.TestError;

/** Compares the route_ref of a stop with the routes it is a member of. */
class RouteRefTest {

    /** See #19413: a stop of two PTv1 routes got the warning, although its route_ref lists both. */
    @ParameterizedTest
    @CsvSource({
        "291;7306, , , 0",
        "291;7306, 2, 2, 0",
        "291;7306, , 2, 0",
        "291; 7306, , , 0",
        "291, , , 1",
        "291;7307, , , 2",
        "291;7306;7307, , 2, 1",
        "'291, 7306', , , 0",
        "291/7306, , , 0",
        "291 (school);7306, , , 0"})
    void countsTheRoutesOfBothVersions(String routeRef, String firstVersion, String secondVersion, int expected) {
        Node stop = new Node(new LatLon(50, 4));
        stop.put("public_transport", "platform");
        stop.put("route_ref", routeRef);
        DataSet data = new DataSet(stop);
        data.addPrimitive(route(stop, "291", firstVersion));
        data.addPrimitive(route(stop, "7306", secondVersion));

        NodeChecker checker = new NodeChecker(stop, new PTAssistantValidatorTest());
        checker.performRouteRefMatchingTest(stop);

        assertEquals(expected, checker.getErrors().size());
    }

    @ParameterizedTest
    @CsvSource({"570;UL183, 0", "SL570;UL183, 0", "570;UL 183, 0", "570;SL183, 2", "570, 1"})
    void aLineCanHaveTheNetworkOfItsRouteBeforeIt(String routeRef, int expected) {
        Node stop = new Node(new LatLon(59.6, 17.7));
        stop.put("highway", "bus_stop");
        stop.put("route_ref", routeRef);
        DataSet data = new DataSet(stop);
        Relation sl = route(stop, "570", "2");
        sl.put("network", "SL");
        Relation ul = route(stop, "183", "2");
        ul.put("network", "UL");
        data.addPrimitive(sl);
        data.addPrimitive(ul);
        NodeChecker checker = new NodeChecker(stop, new PTAssistantValidatorTest());
        checker.performRouteRefMatchingTest(stop);
        assertEquals(expected, checker.getErrors().size());
    }

    private static Relation route(Node stop, String ref, String version) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("ref", ref);
        route.put("public_transport:version", version);
        route.addMember(new RelationMember("platform", stop));
        return route;
    }

    @ParameterizedTest
    @CsvSource(delimiter = '#', value = {
        "570# These lines stop here, but are not in route_ref=570: 183",
        "183;570;9# These lines are in route_ref=183;570;9, but no route of them has this stop: 9",
        "570;9# These lines stop here, but are not in route_ref=570;9: 183"
            + " + These lines are in route_ref=570;9, but no route of them has this stop: 9"})
    void theWarningSaysWhichLines(String routeRef, String expected) {
        Node stop = new Node(new LatLon(50, 4));
        stop.put("route_ref", routeRef);
        DataSet data = new DataSet(stop);
        data.addPrimitive(route(stop, "570", "2"));
        data.addPrimitive(route(stop, "183", "2"));
        NodeChecker checker = new NodeChecker(stop, new PTAssistantValidatorTest());
        checker.performRouteRefMatchingTest(stop);
        assertEquals(expected, checker.getErrors().stream().map(TestError::getDescription).collect(Collectors.joining(" + ")));

        // the text follows a change of the tag
        List<TestError> shown = new ArrayList<>(checker.getErrors());
        stop.put("route_ref", "8;183;570");
        stop.put("public_transport", "platform");
        RouteErrorReevaluator.clearResolvedNodeErrors(shown, RouteErrorReevaluator::nodeErrors);
        assertEquals(List.of("These lines are in route_ref=8;183;570, but no route of them has this stop: 8"),
            shown.stream().map(TestError::getDescription).toList());
    }
}
