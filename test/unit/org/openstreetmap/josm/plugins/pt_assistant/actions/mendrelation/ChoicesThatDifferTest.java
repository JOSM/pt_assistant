// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * The choices of the routing helper differ from each other, on the map and in their text.
 */
@BasicPreferences
@Projection
class ChoicesThatDifferTest {
    private final DataSet ds = new DataSet();

    private Node node(double lat, double lon) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(String name, Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "tertiary");
        w.put("name", name);
        ds.addPrimitive(w);
        return w;
    }

    /**
     * The road ahead goes on past the place where the next way of the route starts, and another road leaves from the
     * white way.
     */
    @Test
    void aRoadThatHasToBeSplitIsOfferedOnce() throws Exception {
        Node s = node(51.0, 4.0);
        Node d = node(51.0, 4.004);
        Way white = way("White", node(51.0, 3.998), s);
        way("Ahead", s, node(51.0, 4.002), d, node(51.0, 4.006));
        way("Side", s, node(51.002, 4.0));
        Way grey = way("Grey", d, node(50.998, 4.004));
        RoutingHelperHarness helper = RoutingHelperHarness.on(RoutingHelperHarness.busRoute(ds, white, grey));

        helper.callNextWay(0);

        List<List<List<Node>>> offered = (helper.multiWayProposals.isEmpty() ? helper.proposals : helper.multiWayProposals)
            .stream().map(ways -> ways.stream().map(Way::getNodes).toList()).toList();
        assertEquals(2, offered.size(), "the part of the road ahead, and the side road: " + offered);
        assertEquals(2, offered.stream().distinct().count(), offered.toString());
    }

    @Test
    void theStartOfAnotherChoiceSaysSo() {
        Node a = node(51.0, 4.0);
        Node b = node(51.0, 4.001);
        Node c = node(51.0, 4.002);
        Way first = way("Main Street", a, b);
        Way second = way("Main Street", b, c);
        assertEquals(List.of("", " \u00b7 only the start of 1"), ChoiceDifferences.notes(List.of("Main Street (+1)", "Main Street"),
            List.of(List.of(first, second), List.of(first)), List.of(List.of(a, b, c), List.of(a, b)), '1'));
    }

    @Test
    void choicesWithTheSameTextSayWhatDiffers() {
        Node a = node(51.0, 4.0);
        Node b = node(51.0, 4.001);
        Node north = node(51.001, 4.002);
        Node south = node(50.998, 4.002);
        Way main = way("Main Street", a, b);
        List<String> notes = ChoiceDifferences.notes(List.of("Main Street (+1)", "Main Street (+1)", "Other"),
            List.of(List.of(main, way("North Street", b, north)), List.of(main, way("South Street", b, south)), List.of(main)),
            List.of(List.of(a, b, north), List.of(a, b, south), List.of(b, a)), 'A');
        assertTrue(notes.get(0).startsWith(" \u00b7 via North Street, "), notes.get(0));
        assertTrue(notes.get(1).startsWith(" \u00b7 via South Street, "), notes.get(1));
        assertEquals("", notes.get(2));
    }

    @Test
    void theCloseUpIsWhereTheFirstChoicePartsFromTheOneMostLikeIt() {
        Node s = node(51.0, 4.0);
        Node far = node(51.0, 4.02);
        Node up = node(51.001, 4.021);
        Node down = node(50.999, 4.021);
        Node side = node(51.002, 4.0);
        List<List<Node>> alike = ChoiceDifferences.hardestToTellApart(
            List.of(List.of(s, far, up), List.of(s, side), List.of(s, far, down)));
        assertEquals(List.of(List.of(s, far, up), List.of(s, far, down)), alike);
        Bounds view = PublicTransportMendRelationAction.differenceView(alike);
        assertTrue(view.contains(far.getCoor()) && view.contains(up.getCoor()) && view.contains(down.getCoor()));
        assertFalse(view.contains(s.getCoor()));
        assertTrue(ChoiceDifferences.hardestToTellApart(List.of(List.of(s, far), List.of(s, side))).isEmpty());
        assertFalse(GuidedZoom.isInView(view, List.of(way("Main Street", s, far))));
        assertTrue(GuidedZoom.isInView(view, List.of(way("Up", far, up))));
    }
}
