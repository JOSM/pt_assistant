// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Color;
import java.awt.Container;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JButton;
import javax.swing.UIManager;
import javax.swing.JLabel;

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

    /** JOSM ticket 25196: in a dark look and feel the text is light, and could not be read on the orange. */
    @Test
    void testThePanelIsDarkInADarkLookAndFeel() {
        Object before = UIManager.get("Panel.background");
        try {
            UIManager.put("Panel.background", new Color(0x3C3F41));
            for (Color usual : List.of(ColorPalette.ROUTING_HELPER_BACKGROUND, ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND)) {
                Color dark = new RoutingHelperChoicePanel(null, List.of(), List.of(), null, usual).getBackground();
                assertTrue(dark.getRed() + dark.getGreen() + dark.getBlue() < 3 * 80, dark.toString());
            }
        } finally {
            UIManager.put("Panel.background", before);
        }
    }

    @Test
    void testTheEscapeButtonIsAlwaysAtTheRight() {
        ChoiceOption escape = new ChoiceOption('\u238B', "Close", null, () -> { });
        List<ChoiceOption> many = new ArrayList<>();
        for (char key = '1'; key <= '6'; key++) {
            many.add(new ChoiceOption(key, "A road with a long name", Color.GREEN, () -> { }));
        }
        for (String info : new String[] {null, "Which way?"}) {
            for (List<ChoiceOption> choices : List.of(List.<ChoiceOption>of(), many.subList(0, 1), many)) {
                RoutingHelperChoicePanel panel = new RoutingHelperChoicePanel(info, choices, List.of(escape));
                panel.setSize(700, 400);
                panel.doLayout();
                Container row = info == null ? panel : (Container) panel.getComponent(1);
                row.setSize(700, 400);
                row.doLayout();
                int last = row.getComponentCount() - 1;
                Rectangle close = row.getComponent(last).getBounds();
                assertEquals(700 - 6, close.x + close.width);
                assertEquals(4, close.y, "in the first row");
                for (int i = 0; i < last; i++) {
                    Rectangle other = row.getComponent(i).getBounds();
                    assertTrue(other.x + other.width < close.x, "nothing else at the right");
                    assertTrue(other.y + other.height <= row.getPreferredSize().height, "all rows fit");
                }
                assertEquals(choices.size() > 1, row.getPreferredSize().height > 2 * close.height, "more than one row");
            }
        }
    }

    @Test
    void testPanelWithoutChoicesSaysThatItIsDownloading() {
        HelperJournal journal = new HelperJournal().withVerbosity(() -> HelperJournal.Verbosity.BRIEF)
            .withBubbles(new ArrayList<String>()::add);
        journal.downloading(true);
        ChoiceOption close = new ChoiceOption('\u238B', "Close", null, () -> { });
        RoutingHelperChoicePanel waiting = new RoutingHelperChoicePanel(null, List.of(), List.of(close), journal);
        assertTrue(waiting.saysDownloading());
        Container row = (Container) waiting.getComponent(0);
        assertEquals("Downloading...", ((JLabel) row.getComponent(1)).getText(), "where the first choice will be");
        assertFalse(new RoutingHelperChoicePanel(null, List.of(new ChoiceOption('1', "Main Street", null, () -> { })),
            List.of(close), journal).saysDownloading(), "there is something to choose");

        journal.downloading(false);
        assertFalse(new RoutingHelperChoicePanel(null, List.of(), List.of(close), journal).saysDownloading());
        journal.downloading(true);
        journal.finish("stopped");
        assertFalse(journal.isDownloading(), "the run ended");
        journal.downloading(true);
        assertFalse(journal.isDownloading(), "the run ended");
    }
}
