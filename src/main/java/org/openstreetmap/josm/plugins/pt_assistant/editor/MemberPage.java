// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.awt.Component;

import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

/**
 * The tab with the members in the relation editor of JOSM, next to which other tabs can be added.
 *
 * @param tabs the tabs of the editor
 * @param page the one with the members
 */
record MemberPage(JTabbedPane tabs, Component page) {

    /** Finds the tab that this is in, such as the table of the members; null if this version of JOSM has another layout. */
    static MemberPage of(Component inPage) {
        JTabbedPane tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, inPage);
        if (tabs == null) {
            return null;
        }
        Component page = inPage;
        while (page.getParent() != tabs) {
            page = page.getParent();
        }
        return new MemberPage(tabs, page);
    }

    /** Adds a tab after the one with the members. */
    void addTab(String title, Component tab, String tip) {
        tabs.insertTab(title, null, tab, tip, tabs.indexOfComponent(page) + 1);
    }
}
