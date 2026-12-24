// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import java.util.List;

import javax.swing.JComponent;

/** A page of a {@link WizardDialog}. It only collects what the mapper wants; nothing is changed before the end. */
public interface WizardPage {

    /**
     * Something the wizard does when the mapper finishes it.
     *
     * @param text what it does, for the summary
     * @param apply does it
     */
    record Change(String text, Runnable apply) {
    }

    /**
     * Returns the title of the page.
     *
     * @return the title
     */
    String getTitle();

    /**
     * Returns what the page shows.
     *
     * @return the component
     */
    JComponent getComponent();

    /**
     * Returns what has to change to get what the mapper chose on this page.
     *
     * @return the changes; empty if everything is so already
     */
    List<Change> getChanges();
}
