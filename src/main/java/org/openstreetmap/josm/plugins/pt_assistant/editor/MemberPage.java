// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.awt.Component;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.tools.Logging;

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

    /**
     * Adds a tab after the one with the members. It is shown at once if the mapper left it open the last time.
     *
     * @param access the editor
     * @param shown whether the mapper left the tab open, rather than the one with the members
     * @param title what is on the tab
     * @param tip its tooltip
     * @param make makes the tab; it returns null if this version of JOSM has another layout
     * @param onChange what the tab does when another one is shown, or this one
     * @return the tab; null if it could not be added
     */
    static <T extends Component> T install(IRelationEditorActionAccess access, BooleanProperty shown, String title, String tip,
            Supplier<T> make, Consumer<T> onChange) {
        try {
            MemberPage members = of(access.getMemberTable());
            T tab = members == null ? null : make.get();
            if (tab == null) {
                Logging.warn("PT Assistant: this relation editor has another layout, so there is no tab \"" + title + '"');
                return null;
            }
            JTabbedPane tabs = members.tabs();
            tabs.insertTab(title, null, tab, tip, tabs.indexOfComponent(members.page()) + 1);
            tabs.addChangeListener(e -> {
                Component chosen = tabs.getSelectedComponent();
                onChange.accept(tab);
                if (tabs.isShowing() && (chosen == tab || chosen == members.page())) {
                    shown.put(chosen == tab);
                }
            });
            if (shown.get()) {
                tabs.setSelectedComponent(tab);
            }
            return tab;
        } catch (RuntimeException e) {
            // the editor itself must go on working
            Logging.error(e);
            return null;
        }
    }
}
