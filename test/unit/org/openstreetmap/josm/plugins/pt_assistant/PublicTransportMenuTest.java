// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.util.HashSet;
import java.util.Set;

import javax.swing.Action;
import javax.swing.JMenu;
import javax.swing.JMenuItem;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;

/** JOSM reports menu actions without a toolbar name on the console, and they cannot be put in the toolbar (#25190). */
@BasicPreferences
@Main
class PublicTransportMenuTest {

    @Test
    void everyActionHasItsOwnToolbarName() {
        JMenu menu = new JMenu();
        PTAssistantPlugin.addToMenu(menu);
        Set<String> names = new HashSet<>();
        for (Component item : menu.getMenuComponents()) {
            Action action = item instanceof JMenuItem ? ((JMenuItem) item).getAction() : null;
            if (action != null) {
                String type = action.getClass().getName();
                String name = assertInstanceOf(String.class, action.getValue("toolbar"), type);
                assertFalse(name.isEmpty(), type);
                assertTrue(names.add(name), type + " has the name of another action: " + name);
            }
        }
        assertFalse(names.isEmpty());
    }
}
