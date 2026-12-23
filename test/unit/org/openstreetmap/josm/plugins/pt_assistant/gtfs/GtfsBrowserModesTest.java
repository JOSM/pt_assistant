// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;

/** Tests which OSM routes are downloaded for the modes of a feed. */
class GtfsBrowserModesTest {

    @Test
    void theModesOfTheFeedAndThoseTheyCanBeMappedAs() {
        Set<String> modes = GtfsBrowserDialog.osmModes(List.of(new GtfsRoute("r1", "1", "", 3, "")));
        assertTrue(modes.containsAll(Set.of("bus", "trolleybus")), modes.toString());
        assertFalse(modes.contains("train"), modes.toString());
        assertEquals(Set.of("ferry"), GtfsBrowserDialog.osmModes(List.of(new GtfsRoute("r2", "2", "", 4, ""))));
    }
}
