// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.actions.mapmode.MapMode;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * Regression tests for JOSM ticket #22829: switching away from a map mode that was never properly
 * entered (because it was disabled) used to throw an {@link IllegalArgumentException}, since
 * {@code exitMode()} removed listeners that {@code enterMode()} had never registered.
 */
@Main
@Projection
class MapModeLifecycleTest {
    private OsmDataLayer layer;

    @BeforeEach
    void setUp() {
        layer = new OsmDataLayer(new DataSet(), OsmDataLayer.createNewName(), null);
        MainApplication.getLayerManager().addLayer(layer);
    }

    @AfterEach
    void tearDown() {
        if (layer != null && MainApplication.getLayerManager().containsLayer(layer)) {
            MainApplication.getLayerManager().removeLayer(layer);
        }
    }

    @Test
    void doubleSplitActionCanBeEnteredAndExitedWhileDisabled() {
        assertEnterExitWhileDisabled(new DoubleSplitAction());
    }

    @Test
    void addStopPositionActionCanBeEnteredAndExitedWhileDisabled() {
        assertEnterExitWhileDisabled(new AddStopPositionAction());
    }

    private static void assertEnterExitWhileDisabled(MapMode mode) {
        mode.setEnabled(false);
        assertDoesNotThrow(mode::enterMode);
        assertDoesNotThrow(mode::exitMode);
    }
}
