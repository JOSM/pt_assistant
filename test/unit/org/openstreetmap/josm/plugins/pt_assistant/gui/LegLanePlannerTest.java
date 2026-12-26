// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;

class LegLanePlannerTest {

    private static Node n(double lon) {
        return new Node(new LatLon(50, lon));
    }

    private static List<List<Integer>> lanes(List<List<Node>> legs) {
        return LegLanePlanner.plan(legs.stream().map(l -> new LegLanePlanner.Leg(l, false)).toList()).stream()
            .map(LegLanePlanner.Lanes::lanes).toList();
    }

    @Test
    void aRoadThatIsUsedAgainInTheSameDirectionGetsTheNextLane() {
        Node a = n(4.0);
        Node b = n(4.001);
        Node c = n(4.002);
        Node d = n(4.003);
        assertEquals(List.of(List.of(0), List.of(0)), lanes(List.of(List.of(a, b), List.of(b, c))));
        // out and back: each direction has its own side of the road
        assertEquals(List.of(List.of(0, 0), List.of(0, 0)), lanes(List.of(List.of(a, b, c), List.of(c, b, a))));
        assertEquals(List.of(List.of(0, 0), List.of(1, 0)), lanes(List.of(List.of(a, b, c), List.of(b, c, d))),
            "only the shared part");
        // also within one leg, and a third time
        assertEquals(List.of(List.of(0, 0, 0, 1), List.of(2)), lanes(List.of(List.of(a, b, c, a, b), List.of(a, b))));
    }

    @Test
    void aWayThatGoesOnInTheNextLegIsUsedOnce() {
        assertEquals(List.of(List.of(0, 0), List.of(0, 0, 1)),
            LegLanePlanner.planWays(List.of(List.of("a>", "b>"), List.of("b>", "a<", "a>"))));
    }

    @Test
    void theColoursOfNeighbouringLegsDiffer() {
        for (int i = 0; i < 30; i++) {
            Color x = LegLanePlanner.legColour(i);
            Color y = LegLanePlanner.legColour(i + 1);
            assertFalse(x.equals(y));
        }
    }

    @Test
    void theViewsAreInTheOrderTheMenuShows() {
        assertEquals(List.of(PTViewMode.DEFAULT, PTViewMode.NETWORK_LEVELS, PTViewMode.LEGS, PTViewMode.SPIDER_BUNDLES),
            List.of(PTViewMode.values()));
        assertEquals(PTViewMode.DEFAULT, PTViewMode.fromKey("rainbow_stops"));
    }
}
