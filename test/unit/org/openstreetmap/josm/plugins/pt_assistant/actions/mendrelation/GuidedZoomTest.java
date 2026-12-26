// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.spi.preferences.Config;

class GuidedZoomTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    @Test
    void theMapCountsAsMovedOnceItIsZoomedOrPannedByMoreThanAPixelOrTwo() {
        EastNorth centre = new EastNorth(1000, 2000);
        assertTrue(GuidedZoom.unchanged(0.5, centre, 0.5, new EastNorth(1000.4, 2000.3)));
        assertFalse(GuidedZoom.unchanged(0.5, centre, 1.0, centre), "zoomed by the mapper");
        assertFalse(GuidedZoom.unchanged(0.5, centre, 0.5, new EastNorth(1010, 2000)), "panned by the mapper");
    }

    @Test
    void theDefaultsAreThreeStepsOfOneSecond() {
        assertTrue(PTAssistantPluginPreferences.ZOOM_ON_GREEN.get());
        org.junit.jupiter.api.Assertions.assertEquals(3, PTAssistantPluginPreferences.zoomOutSteps());
        org.junit.jupiter.api.Assertions.assertEquals(1.0, PTAssistantPluginPreferences.ZOOM_OUT_SECONDS.get());
    }

    @Test
    void moreStepsSetBeforeBecomeThree() {
        PTAssistantPluginPreferences.ZOOM_OUT_STEPS.put(5);
        try {
            org.junit.jupiter.api.Assertions.assertEquals(3, PTAssistantPluginPreferences.zoomOutSteps());
            PTAssistantPluginPreferences.ZOOM_OUT_STEPS.put(1);
            org.junit.jupiter.api.Assertions.assertEquals(1, PTAssistantPluginPreferences.zoomOutSteps());
        } finally {
            PTAssistantPluginPreferences.ZOOM_OUT_STEPS.remove();
        }
    }
}
