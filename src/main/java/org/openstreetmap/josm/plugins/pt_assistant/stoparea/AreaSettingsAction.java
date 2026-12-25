// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.gui.MainApplication;

/** Sets how to map in the part of the world that is shown, whether there is a GTFS feed for it or not. */
public final class AreaSettingsAction extends JosmAction {
    private static final long serialVersionUID = 1L;

    /** Creates the action. */
    public AreaSettingsAction() {
        super(tr("Settings for this area..."), "preference",
            tr("Choose how stops and routes are mapped in the area on the map, with or without a GTFS feed"),
            null, false, "pt_assistant/areasettings", true);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        if (MainApplication.isDisplayingMapView()) {
            AreaSettingsDialog.ask(null);
        }
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(MainApplication.isDisplayingMapView());
    }
}
