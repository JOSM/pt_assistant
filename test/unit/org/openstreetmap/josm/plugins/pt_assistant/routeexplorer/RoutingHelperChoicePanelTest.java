// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JButton;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;

class RoutingHelperChoicePanelTest {

    @Test
    void testDescribeWaysUsesNameHighwayOrId() {
        Way named = new Way();
        named.put("name", "Main Street");
        assertEquals("Main Street", RoutingHelperChoicePanel.describeWays(List.of(named)));

        Way highwayOnly = new Way();
        highwayOnly.put("highway", "residential");
        assertEquals("residential", RoutingHelperChoicePanel.describeWays(List.of(highwayOnly)));
        assertEquals("residential (+1)", RoutingHelperChoicePanel.describeWays(List.of(highwayOnly, named)));
    }

    @Test
    void testPanelCreatesButtonsAndInvokesCallback() {
        AtomicBoolean clicked = new AtomicBoolean(false);
        RoutingHelperChoicePanel panel = new RoutingHelperChoicePanel(
            List.of(new ChoiceOption('1', "Main Street", Color.GREEN, () -> clicked.set(true))),
            List.of(new ChoiceOption('7', "Skip", null, () -> {}))
        );

        JButton firstButton = (JButton) panel.getComponent(1);
        assertEquals("1: Main Street", firstButton.getText());
        firstButton.doClick();
        assertTrue(clicked.get());
        assertNull(panel.logText(), "no journal, no log");
    }

    @Test
    void testPanelShowsWhatTheHelperDidWithoutTakingTheKeyboard() {
        HelperJournal.Verbosity[] level = {HelperJournal.Verbosity.BRIEF};
        HelperJournal journal = new HelperJournal().withVerbosity(() -> level[0]).withBubbles(new ArrayList<String>()::add);
        journal.changed(HelperJournal.Kind.ADDED, 1, "Added to the route: Main Street", () -> "it follows the GPX track");
        journal.changed(HelperJournal.Kind.REMOVED, 1, "Removed from the route: Side Street", HelperJournal.BY_MAPPER);
        RoutingHelperChoicePanel panel = new RoutingHelperChoicePanel(null,
            List.of(new ChoiceOption('1', "Main Street", Color.GREEN, () -> {})),
            List.of(new ChoiceOption('7', "Skip", null, () -> {})), journal);

        // what the helper did on its own, with the reason; not what the mapper chose
        assertEquals("Added to the route: Main Street — it follows the GPX track", panel.logText());
        assertEquals(1, journal.total(HelperJournal.Kind.REMOVED));
        assertTrue(panel.isLogVisible());
        assertFalse(panel.logTakesFocus(), "the choices are made with keys on the map view");
        RoutingHelperChoicePanel choices = (RoutingHelperChoicePanel) panel.getComponent(0);
        assertEquals("1: Main Street", ((JButton) choices.getComponent(1)).getText());

        level[0] = HelperJournal.Verbosity.OFF;
        RoutingHelperChoicePanel quiet = new RoutingHelperChoicePanel(null, List.of(), List.of(), journal);
        assertFalse(quiet.isLogVisible(), "switched off: only the selector is left");
    }

    @Test
    void testPanelSupportsCustomBackgroundColor() {
        RoutingHelperChoicePanel defaultPanel = new RoutingHelperChoicePanel(null, List.of(), List.of(), null);
        assertEquals(ColorPalette.ROUTING_HELPER_BACKGROUND, defaultPanel.getBackground());

        RoutingHelperChoicePanel stopWayPanel = new RoutingHelperChoicePanel(
            "Which road does the route use at the stop?",
            List.of(),
            List.of(),
            null,
            ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND
        );
        assertEquals(ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND, stopWayPanel.getBackground());

        HelperJournal journal = new HelperJournal().withVerbosity(() -> HelperJournal.Verbosity.BRIEF);
        RoutingHelperChoicePanel stopWayWithJournal = new RoutingHelperChoicePanel(
            "Which road does the route use at the stop?",
            List.of(),
            List.of(),
            journal,
            ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND
        );
        assertEquals(ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND, stopWayWithJournal.getBackground());
    }
}
