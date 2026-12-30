// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.gui.help.HelpUtil.ht;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * Creates a separate platform from a node on the road: where the mouse is, or beside the road if chosen in the menu.
 */
public class ExtractPlatformNodeAction extends JosmAction {

    /**
     * Constructs a new {@code ExtractPointAction}.
     */
    public ExtractPlatformNodeAction() {
        // CHECKSTYLE.OFF: LineLength
        super(
            tr("Extract platform node"),
            (String) null,
            tr("Makes a separate platform from a stop or platform that is part of a way"),
            Shortcut.registerShortcut("tools:extplatformnode", tr("Extract platform node"), KeyEvent.VK_G, Shortcut.ALT_CTRL),
            false,
            "pt_assistant/extractplatformnode",
            true
        );
        putValue("help", ht("/Action/ExtractPlatformNode"));
        // CHECKSTYLE.ON: LineLength
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet ds = getLayerManager().getEditDataSet();
        if (ds == null || !MainApplication.isDisplayingMapView()) {
            return;
        }
        Node stop = CreatePlatformNodeThroughReplaceAction.getSelectedStopPosition(ds).orElse(null);
        if (stop == null) {
            CreatePlatformNodeThroughReplaceAction.tellWhatToSelect();
            return;
        }
        // from the menu, the mouse was at the menu item: that says nothing about the platform
        boolean fromMenu = getValue(NAME).equals(e.getActionCommand());
        Point mouse = fromMenu ? null : MainApplication.getMap().mapView.getMousePosition();
        if (mouse != null) {
            LatLon location = MainApplication.getMap().mapView.getLatLon(mouse.x, mouse.y);
            CreatePlatformNodeThroughReplaceAction.createAndSelectPlatform(stop, new Node(location));
            return;
        }
        Command command = CreatePlatformNodeThroughReplaceAction.createPlatformBesideRoad(stop);
        if (command == null) {
            new Notification(tr("The selected stop is not part of a way. Put the mouse where the platform goes, and use the shortcut {0}.",
                getShortcut().getKeyText()))
                .setIcon(JOptionPane.WARNING_MESSAGE)
                .show();
            return;
        }
        UndoRedoHandler.getInstance().add(command);
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(getLayerManager().getEditDataSet() != null);
    }

}
