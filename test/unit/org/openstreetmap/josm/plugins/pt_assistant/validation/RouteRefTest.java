// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;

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
        "291;7307, , , 1",
        "291;7306;7307, , 2, 1"})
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
    @CsvSource({"570;UL183, 0", "SL570;UL183, 0", "570;UL 183, 0", "570;SL183, 1", "570, 1"})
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
}
