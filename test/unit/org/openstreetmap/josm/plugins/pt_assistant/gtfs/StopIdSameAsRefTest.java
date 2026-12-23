// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests that a stop does not get or keep a gtfs:stop_id that only repeats its reference. */
class StopIdSameAsRefTest {
    private static GtfsOperatorProfile deLijn;

    @BeforeAll
    static void init() {
        Config.setPreferencesInstance(new Preferences());
        deLijn = GtfsOperatorProfile.loadAllProfiles().stream()
            .filter(p -> "ref:De_Lijn".equals(p.getOperatorRefKey())).findFirst().orElseThrow();
    }

    private static Map<String, String> complete(Map<String, String> tags, Map<String, String> edits) {
        Map<String, String> completed = new HashMap<>(edits);
        deLijn.completeStopEdit(tags, completed);
        return completed;
    }

    private static Map<String, String> with(Map<String, String> edits, String removed) {
        Map<String, String> all = new HashMap<>(edits);
        all.put(removed, null);
        return all;
    }

    @Test
    void newStopGetsOnlyTheReference() {
        for (GtfsOperatorProfile profile : new GtfsOperatorProfile[] {deLijn, GtfsOperatorProfile.GENERIC}) {
            String key = profile == deLijn ? "ref:De_Lijn" : "ref";
            Node same = GtfsOsmIntegrator.newStopNode(new GtfsStop("304181", "304181", "Stop", 51, 4), "bus", profile, "");
            assertEquals("304181", same.get(key));
            assertNull(same.get("gtfs:stop_id"));
            Node other = GtfsOsmIntegrator.newStopNode(new GtfsStop("gs:304181", "304181", "Stop", 51, 4), "bus", profile, "");
            assertEquals("304181", other.get(key));
            assertEquals("gs:304181", other.get("gtfs:stop_id"));
        }
    }

    @Test
    void changedStopLosesTheRepeatedId() {
        Map<String, String> edits = Map.of("name", "New");
        assertEquals(with(edits, "gtfs:stop_id"), complete(Map.of("ref:De_Lijn", "1", "gtfs:stop_id", "1"), edits));
        assertEquals(with(edits, "gtfs:stop_id"), complete(Map.of("ref", "1", "gtfs:stop_id", "1"), edits));
        assertEquals(edits, complete(Map.of("ref:De_Lijn", "1", "gtfs:stop_id", "2"), edits));
        assertEquals(edits, complete(Map.of("local_ref", "1", "gtfs:stop_id", "1"), edits));
    }

    @Test
    void theNewValuesAreCompared() {
        Map<String, String> tags = Map.of("ref:De_Lijn", "1", "gtfs:stop_id", "1");
        assertEquals(with(Map.of("ref:De_Lijn", "2"), "gtfs:stop_id"),
            complete(tags, Map.of("ref:De_Lijn", "2", "gtfs:stop_id", "2")));
        assertEquals(Map.of("ref:De_Lijn", "2"), complete(Map.of("ref:De_Lijn", "1"),
            Map.of("ref:De_Lijn", "2", "gtfs:stop_id", "2")));
    }

    @Test
    void stopWithoutOtherChangesIsLeftAlone() {
        assertTrue(complete(Map.of("ref", "1", "gtfs:stop_id", "1"), Map.of()).isEmpty());
        assertFalse(GtfsOperatorProfile.isStopIdRedundant(Map.of("ref", "1")));
    }
}
