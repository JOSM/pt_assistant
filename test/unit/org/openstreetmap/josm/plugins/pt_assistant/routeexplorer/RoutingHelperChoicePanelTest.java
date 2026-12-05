// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JButton;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;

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
    }
}
