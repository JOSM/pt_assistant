// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.spi.preferences.Config;

class TurnByTurnTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    /** Option 0 switches turn by turn on, and it stays on through whatever the helper does until it is chosen again. */
    @Test
    void optionZeroStaysUntilItIsChosenAgain() throws Exception {
        DataSet ds = new DataSet();
        Relation r = new Relation(1, 1);
        r.put("type", "route");
        r.put("route", "bus");
        ds.addPrimitive(r);
        RoutingHelperHarness h = RoutingHelperHarness.on(r);
        assertFalse(h.turnByTurn);
        h.toggleTurnByTurn();
        assertTrue(h.turnByTurn);
        h.shorterRoutes = false; // what the old per-choice resets did: they no longer end the mode
        assertTrue(h.turnByTurn);
        h.toggleTurnByTurn();
        assertFalse(h.turnByTurn);
    }
}
