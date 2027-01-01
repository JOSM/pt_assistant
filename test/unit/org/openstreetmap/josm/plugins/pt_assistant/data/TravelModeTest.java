// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

/** Tests {@link TravelMode}. */
class TravelModeTest {

    private static Way way(Map<String, String> tags) {
        Way way = new Way();
        way.setKeys(tags);
        return way;
    }

    /** Returns in which direction people can go by bicycle, on foot and on a horse. */
    private static List<Integer> oneway(Map<String, String> tags) {
        return Arrays.stream(TravelMode.values()).map(m -> m.oneway(way(tags))).toList();
    }

    @Test
    void theRouteTellsHowPeopleTravel() {
        Map<String, TravelMode> modes = Map.of("bicycle", TravelMode.BICYCLE, "mtb", TravelMode.BICYCLE, "hiking", TravelMode.FOOT,
            "foot", TravelMode.FOOT, "walking", TravelMode.FOOT, "horse", TravelMode.HORSE);
        Relation route = new Relation();
        modes.forEach((value, mode) -> {
            route.put("route", value);
            assertEquals(mode, TravelMode.of(route), value);
        });
        route.put("route", "bus");
        assertNull(TravelMode.of(route));
        assertNull(TravelMode.of(null));
    }

    @Test
    void onewayStreetsAreNotForPeopleWhoWalk() {
        assertEquals(List.of(1, 0, 1), oneway(Map.of("oneway", "yes")));
        assertEquals(List.of(-1, 0, -1), oneway(Map.of("oneway", "-1")));
        assertEquals(List.of(1, 0, 1), oneway(Map.of("junction", "roundabout")));
        assertEquals(List.of(0, 0, 1), oneway(Map.of("oneway", "yes", "oneway:bicycle", "no")));
        assertEquals(List.of(1, 0, 0), oneway(Map.of("oneway", "yes", "oneway:horse", "no")));
        assertEquals(List.of(0, 1, 0), oneway(Map.of("oneway:foot", "yes")));
        assertEquals(List.of(0, 0, 0), oneway(Map.of()));
    }

    @Test
    void everyoneHasOwnRoads() {
        Way steps = way(Map.of("highway", "steps"));
        assertTrue(TravelMode.FOOT.canUse(steps));
        assertFalse(TravelMode.HORSE.canUse(steps));
        Way bridleway = way(Map.of("highway", "bridleway"));
        assertTrue(TravelMode.HORSE.isPreferred(bridleway));
        assertFalse(TravelMode.FOOT.canUse(way(Map.of("highway", "motorway"))));
        assertFalse(TravelMode.FOOT.canUse(way(Map.of())));

        Way footway = way(Map.of("highway", "footway"));
        assertTrue(TravelMode.FOOT.isProposable(footway, false));
        assertFalse(TravelMode.HORSE.isProposable(footway, false));
        assertTrue(TravelMode.HORSE.isProposable(footway, true));
        footway.put("horse", "yes");
        assertTrue(TravelMode.HORSE.isProposable(footway, false));
        footway.put("foot", "no");
        assertFalse(TravelMode.FOOT.isProposable(footway, true));
    }
}
