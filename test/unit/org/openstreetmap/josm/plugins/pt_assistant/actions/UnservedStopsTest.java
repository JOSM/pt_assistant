// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.actions.UnservedStops.Answer;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests what is asked about the stops that a route cannot serve. */
@BasicPreferences
@Main
@Projection
class UnservedStopsTest {

    @Test
    void afterRemoveAllNothingIsAsked() {
        Deque<Answer> answers = new ArrayDeque<>(List.of(Answer.KEEP, Answer.REMOVE, Answer.REMOVE_ALL));
        List<String> asked = new ArrayList<>();
        UnservedStops stops = new UnservedStops(number -> {
            asked.add(number);
            return answers.remove();
        });
        List<Boolean> removed = Stream.of("5-1", "5-2", "5-3", "5-4", "5-5")
            .map(number -> stops.remove(new Node(new LatLon(50, 4)), number)).toList();
        assertEquals(List.of(false, true, true, true, true), removed);
        assertEquals(List.of("5-1", "5-2", "5-3"), asked);
    }

    @Test
    void theMapShowsTheStopThatIsAskedAboutAndNoOther() {
        DataSet ds = new DataSet();
        MainApplication.getLayerManager().addLayer(new OsmDataLayer(ds, "test", null));
        MapView map = MainApplication.getMap().mapView;
        map.setSize(800, 600);
        List<Node> nodes = List.of(new Node(new LatLon(50, 4)), new Node(new LatLon(50.3, 4.5)));
        nodes.forEach(ds::addPrimitive);
        List<String> seen = new ArrayList<>();
        UnservedStops stops = new UnservedStops(number -> {
            for (Node node : nodes) {
                boolean inTheMiddle = map.getCenter().distance(node.getEastNorth()) < 10;
                assertEquals(inTheMiddle, node.isHighlighted());
                if (inTheMiddle) {
                    seen.add(number);
                }
            }
            return Answer.KEEP;
        });
        stops.remove(nodes.get(0), "1");
        stops.remove(nodes.get(1), "2");
        assertEquals(List.of("1", "2"), seen);
        assertFalse(nodes.stream().anyMatch(Node::isHighlighted));
    }
}
