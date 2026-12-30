// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.awt.BorderLayout;
import java.awt.Component;

import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.JToolBar;
import javax.swing.SwingUtilities;

/** The row with buttons at the top of JOSM's relation editor, which is there whatever tab is open. */
public final class EditorTopRow {
    private static final String LAST = "pt_assistant.last";

    private EditorTopRow() {
    }

    /**
     * Finds the row.
     *
     * @param inTab something in a tab of the editor
     * @return the row; null if this version of JOSM has another layout
     */
    public static JToolBar of(Component inTab) {
        JTabbedPane tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, inTab);
        return tabs == null ? null : of(tabs);
    }

    static JToolBar of(JTabbedPane tabs) {
        return tabs.getParent() != null && tabs.getParent().getLayout() instanceof BorderLayout layout
            && layout.getLayoutComponent(BorderLayout.NORTH) instanceof JToolBar bar ? bar : null;
    }

    /** Adds buttons with a text behind them, which stay at the end of the row. */
    public static void addLast(JToolBar row, JComponent buttons) {
        buttons.putClientProperty(LAST, Boolean.TRUE);
        row.add(buttons);
    }

    /** Adds buttons at the end of the row, but before those of {@link #addLast}. */
    static void add(JToolBar row, JComponent buttons) {
        int at = row.getComponentCount();
        while (at > 0 && row.getComponent(at - 1) instanceof JComponent c && c.getClientProperty(LAST) != null) {
            at--;
        }
        row.add(buttons, at);
    }
}
