// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.gui.help.HelpUtil.ht;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.Collection;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.ExtendedDialog;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.tools.Shortcut;

/** Shows the form for the selected stop, and writes what the mapper changes in it. */
public final class CustomizeStopAction extends JosmAction {
    private static final long serialVersionUID = 1L;

    /** Creates the action. */
    public CustomizeStopAction() {
        super(tr("Customize stop"), "bus",
            tr("Fill in a form for the selected stop: its name, the vehicles that stop there, a shelter, a bench and more"),
            Shortcut.registerShortcut("tools:customizestop", tr("Public Transport: {0}", tr("Customize stop")),
                KeyEvent.VK_U, Shortcut.DIRECT), true);
        putValue("help", ht("/Action/CustomizeStopAction"));
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        OsmDataLayer layer = getLayerManager().getEditLayer();
        if (layer == null || !isEnabled()) {
            return;
        }
        StopForm form = StopForm.of(layer.getDataSet().getSelected());
        if (form == null) {
            new Notification(tr("Select one stop: its platform, its stop position or both.")).show();
            return;
        }
        StopFormPanel panel = new StopFormPanel(form);
        ExtendedDialog dialog = new ExtendedDialog(MainApplication.getMainFrame(), tr("Customize stop"), tr("Save"), tr("Cancel"));
        dialog.setButtonIcons("ok", "cancel").setContent(panel).setDefaultButton(1).setCancelButton(2);
        if (dialog.showDialog().getValue() != 1) {
            return;
        }
        StopForm.Values values = panel.values();
        if (panel.wantsArea()) {
            StopAreaCreator.createWith(layer, form, values);
            return;
        }
        Command command = form.command(values);
        if (command == null) {
            new Notification(tr("Nothing was changed.")).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
        } else {
            UndoRedoHandler.getInstance().add(command);
        }
    }

    @Override
    protected void updateEnabledState() {
        updateEnabledStateOnCurrentSelection();
    }

    @Override
    protected void updateEnabledState(Collection<? extends OsmPrimitive> selection) {
        setEnabled(StopForm.isPossible(selection));
    }
}
