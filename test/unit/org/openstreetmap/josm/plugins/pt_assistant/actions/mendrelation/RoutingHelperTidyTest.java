// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal.Kind;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * Larger downloads, the button that removes ways listed twice, and the progress of the route.
 */
@BasicPreferences
@Projection
class RoutingHelperTidyTest {
    private final DataSet ds = new DataSet();

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", "tertiary");
        way.put("name", name);
        ds.addPrimitive(way);
        return way;
    }

    private RelationMember stop(double lat, double lon) {
        Node n = node(lat, lon);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        return new RelationMember("platform", n);
    }

    @Test
    void smallAreasAlongAStreetAreDownloadedAsOne() {
        // a box of 20 m about every 100 m along 900 m, and one far away
        List<Bounds> pieces = new ArrayList<>();
        for (int k = 0; k < 9; k++) {
            double lon = 4.0 + k * 0.0015;
            pieces.add(new Bounds(50.0 - 0.0001, lon - 0.00015, 50.0 + 0.0001, lon + 0.00015));
        }
        pieces.add(new Bounds(50.2, 4.5, 50.2002, 4.5003));

        List<Bounds> joined = PublicTransportMendRelationAction.joinAreas(pieces);

        assertEquals(2, joined.size(), joined.toString());
        assertTrue(joined.get(0).getMinLon() < 4.0 && joined.get(0).getMaxLon() > 4.012, joined.toString());
    }

    @Test
    void joinedAreasStayWithinTheSizeLimit() {
        List<Bounds> pieces = new ArrayList<>();
        for (int k = 0; k < 60; k++) {
            double lon = 4.0 + k * 0.0015;
            pieces.add(new Bounds(50.0 - 0.0001, lon - 0.00015, 50.0 + 0.0001, lon + 0.00015));
        }

        List<Bounds> joined = PublicTransportMendRelationAction.joinAreas(pieces);

        assertTrue(joined.size() >= 4 && joined.size() <= 10, String.valueOf(joined.size()));
        double limit = PublicTransportMendRelationAction.MAX_AREA_METRES / 111_320.0 / Math.cos(Math.toRadians(50.0));
        for (Bounds area : joined) {
            assertTrue(area.getMaxLon() - area.getMinLon() <= limit + 1e-9, area.toString());
        }
        for (Bounds piece : pieces) {
            assertTrue(joined.stream().anyMatch(area -> area.contains(piece.getCenter())), piece.toString());
        }
    }

    @Test
    void theLaterOccurrencesOfAWayAreRemoved() throws Exception {
        Node a = node(50.0, 4.0);
        Node b = node(50.0, 4.001);
        Node c = node(50.0, 4.002);
        Node d = node(50.0, 4.003);
        Way ab = way("AB", a, b);
        Way bc = way("BC", b, c);
        Way cd = way("CD", c, d);
        Relation route = RoutingHelperHarness.busRoute(ds, ab, bc, ab, cd, bc);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        assertEquals(List.of(2, 4), PublicTransportMendRelationAction.duplicateWayMembers(h.members));
        h.currentIndex = 3;

        h.removeDuplicateWays();

        assertEquals(List.of(ab, bc, cd), StopLegConnector.routeWays(h.members));
        assertTrue(PublicTransportMendRelationAction.duplicateWayMembers(h.members).isEmpty());
        assertEquals(2, h.journal().total(Kind.REMOVED));
        assertFalse(h.journal().text().contains("listed a way a second time"),
            "the mapper pressed the button: it is counted, not told");
    }

    @Test
    void withoutATrackTheProgressIsTheShareOfStretchesBetweenStopsThatAreConnected() throws Exception {
        Node a = node(50.0, 4.0);
        Node b = node(50.0, 4.002);
        Node c = node(50.0, 4.004);
        Node d = node(50.0, 4.006);
        Node e = node(50.0, 4.008);
        Node f = node(50.0, 4.010);
        Way ab = way("AB", a, b);
        Way bc = way("BC", b, c);
        Way cd = way("CD", c, d);
        Way ef = way("EF", e, f);
        // three stops: at AB, at CD and at EF; the route joins the first two, not the last
        Relation route = RoutingHelperHarness.busRoute(ds, ab, bc, cd, ef);
        route.addMember(0, stop(50.00005, 4.001));
        route.addMember(1, stop(50.00005, 4.005));
        route.addMember(2, stop(50.00005, 4.009));
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertEquals("1 of 2 stretches between stops connected (50%)", h.progressText());
    }

    /** Key 6 stood for both the oneway exception and removing the duplicates, and only did the first. */
    @Test
    void removingDuplicatesHasAKeyOfItsOwn() {
        assertEquals('6', PublicTransportMendRelationAction.duplicatesKey(true, List.of('1', '2', '4', '7', '8', '9')));
        assertEquals('U', PublicTransportMendRelationAction.duplicatesKey(true, List.of('1', '2', '3', '4', '6', '7', '8', '9')));
        assertEquals('U', PublicTransportMendRelationAction.duplicatesKey(false, List.of('A', 'C', 'S', 'V', 'Q')));
    }
}
