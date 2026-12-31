// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.awt.Component;

import javax.swing.JOptionPane;

public final class DialogUtils {
    private DialogUtils() {
        // Private constructor to avoid instantiation
    }

    /**
     * Show a dialog with Yes/No options
     * @param title the window title of the displayed dialog
     * @param question the question that is displayed in the dialog
     * @return {@code true}, iff the user clicked yes. In all other cases, {@code false} is returned.
     */
    public static boolean showYesNoQuestion(final Component parentComponent, final String title, final String question) {
        return JOptionPane.YES_OPTION == JOptionPane.showConfirmDialog(
            parentComponent,
            question,
            title,
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE
        );
    }
}
