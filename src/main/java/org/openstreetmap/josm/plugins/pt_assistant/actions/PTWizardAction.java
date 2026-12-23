// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.gui.help.HelpUtil.ht;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.PTWizard;

/** Opens the wizard that sets up JOSM for mapping public transport, cycling and hiking routes. */
public final class PTWizardAction extends JosmAction {

    /** Creates the action. */
    public PTWizardAction() {
        super(tr("PT Wizard"), "clock",
            tr("Set up JOSM for mapping public transport, cycling and hiking routes"), null, false);
        putValue("help", ht("/Action/PTWizard"));
        putValue("toolbar", "help/PTWizard");
        MainApplication.getToolbar().register(this);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        PTWizard.show(MainApplication.getMainFrame());
    }
}
