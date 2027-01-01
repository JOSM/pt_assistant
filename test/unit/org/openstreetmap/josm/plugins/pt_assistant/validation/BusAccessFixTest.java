// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Roads of a bus route that access=no closes to buses. */
@BasicPreferences
@Projection
class BusAccessFixTest {
    private final DataSet ds = new DataSet();

    private Way road(String... tags) {
        Way way = new Way();
        Node a = new Node(new LatLon(50, 4));
        Node b = new Node(new LatLon(50, 4.001));
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        way.setNodes(List.of(a, b));
        for (int i = 0; i < tags.length; i += 2) {
            way.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(way);
        return way;
    }

    private Relation route(Way... ways) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        for (Way way : ways) {
            route.addMember(new RelationMember("", way));
        }
        ds.addPrimitive(route);
        return route;
    }

    private static boolean isClosed(Way way) {
        return WayUtils.isClosedByAccessOnly(way, List.of("bus", "psv"));
    }

    @Test
    void aShareTaxiNeedsAnotherTagThanABus() {
        Way closed = road("highway", "residential", "access", "no");
        Relation route = route(closed);
        route.put("route", "share_taxi");
        assertEquals(List.of("share_taxi", "psv"), BusAccessFix.keys(List.of(route)));
        assertEquals(List.of("psv"), BusAccessFix.keys(List.of(route, route(closed))), "what suits both");
        for (String key : BusAccessFix.keys(List.of(route))) {
            assertEquals(BusAccessFix.description(route), List.copyOf(RouteErrorReevaluator.roadTypeErrors(route)).get(0).getDescription());
            BusAccessFix.tag(List.of(closed), key, List.of(route));
            assertEquals(List.of(), List.copyOf(RouteErrorReevaluator.roadTypeErrors(route)), key);
            UndoRedoHandler.getInstance().undo();
        }
        closed.put("bus", "yes");
        assertEquals(List.of(closed), BusAccessFix.closedRoads(route), "that is for buses only");
    }

    @Test
    void onlyRoadsThatNothingElseClosesAreAskedAbout() {
        assertTrue(isClosed(road("highway", "residential", "access", "no")));
        assertFalse(isClosed(road("highway", "residential")));
        assertFalse(isClosed(road("highway", "residential", "access", "no", "bus", "yes")));
        assertFalse(isClosed(road("highway", "residential", "access", "no", "motor_vehicle", "yes")));
        assertFalse(isClosed(road("highway", "residential", "access", "no", "bus", "no")), "meant");
        assertFalse(isClosed(road("highway", "residential", "access", "no", "psv", "no")), "meant");
        assertFalse(isClosed(road("highway", "footway", "access", "no")), "no road for a bus");
    }

    @Test
    void theErrorSaysWhichTagItIsAndGoesWithTheNewTag() {
        for (String key : List.of("bus", "psv")) {
            Way closed = road("highway", "residential", "access", "no");
            Way footway = road("highway", "footway");
            Relation route = route(closed, footway);
            assertEquals(List.of(closed), BusAccessFix.closedRoads(route));
            List<TestError> errors = List.copyOf(RouteErrorReevaluator.roadTypeErrors(route));
            assertEquals(2, errors.size());
            assertEquals(errors.get(0).getMessage(), errors.get(1).getMessage());
            assertEquals(BusAccessFix.description(route), errors.get(0).getDescription());
            assertNull(errors.get(1).getDescription());

            BusAccessFix.tag(List.of(closed, footway), key, List.of(route));

            assertEquals("yes", closed.get(key));
            assertEquals("no", closed.get("access"), "the rest stays as it was mapped");
            assertFalse(footway.hasKey(key), "only roads that access=no closes");
            assertEquals(1, RouteErrorReevaluator.roadTypeErrors(route).size());
            UndoRedoHandler.getInstance().undo();
            assertFalse(closed.hasKey(key));
        }
    }
}
