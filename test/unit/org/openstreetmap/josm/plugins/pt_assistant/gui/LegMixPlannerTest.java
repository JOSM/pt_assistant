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

class LegMixPlannerTest {

    private static Node n(double lon) {
        return new Node(new LatLon(50, lon));
    }

    @Test
    void legsThatShareNothingKeepTheirOwnColours() {
        Node a = n(4.0);
        Node b = n(4.001);
        Node c = n(4.002);
        List<LegMixPlanner.Run> runs = LegMixPlanner.plan(List.of(
            new LegMixPlanner.Leg(List.of(a, b), false), new LegMixPlanner.Leg(List.of(b, c), false)));
        assertEquals(2, runs.size());
        assertEquals(LegMixPlanner.legColour(0), runs.get(0).colour());
        assertEquals(LegMixPlanner.legColour(1), runs.get(1).colour());
    }

    @Test
    void aStretchUsedByTwoLegsIsDrawnOnceInTheMixOfBothColours() {
        // out along a-b-c, the stop at c, and back over b-a: the way a-b is used twice, once on each leg
        Node a = n(4.0);
        Node b = n(4.001);
        Node c = n(4.002);
        List<LegMixPlanner.Run> runs = LegMixPlanner.plan(List.of(
            new LegMixPlanner.Leg(List.of(a, b, c), false), new LegMixPlanner.Leg(List.of(c, b, a), false)));
        assertEquals(1, runs.size(), "one stretch, drawn once");
        assertEquals(List.of(0, 1), runs.get(0).legs());
        assertEquals(LegMixPlanner.mix(List.of(LegMixPlanner.legColour(0), LegMixPlanner.legColour(1))),
            runs.get(0).colour());
    }

    @Test
    void onlyTheSharedPartIsMixed() {
        Node a = n(4.0);
        Node b = n(4.001);
        Node c = n(4.002);
        Node d = n(4.003);
        List<LegMixPlanner.Run> runs = LegMixPlanner.plan(List.of(
            new LegMixPlanner.Leg(List.of(a, b, c), false), new LegMixPlanner.Leg(List.of(b, c, d), false)));
        assertEquals(3, runs.size());
        assertTrue(runs.stream().anyMatch(r -> r.legs().equals(List.of(0))));
        assertTrue(runs.stream().anyMatch(r -> r.legs().equals(List.of(0, 1))));
        assertTrue(runs.stream().anyMatch(r -> r.legs().equals(List.of(1))));
    }

    @Test
    void theColoursOfNeighbouringLegsDiffer() {
        for (int i = 0; i < 30; i++) {
            Color x = LegMixPlanner.legColour(i);
            Color y = LegMixPlanner.legColour(i + 1);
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
