// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.gui.help.HelpUtil.ht;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.Collection;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * Creates a separate platform from an existing stop.
 */
public class ExtractPlatformNodeAction extends JosmAction {

    /**
     * Constructs a new {@code ExtractPointAction}.
     */
    public ExtractPlatformNodeAction() {
        // CHECKSTYLE.OFF: LineLength
        super(
            tr("Extract platform node"),
            null,
            tr("Extracts platform node from a node"),
            Shortcut.registerShortcut("tools:extplatformnode", tr("Extract platform node"), KeyEvent.VK_G, Shortcut.ALT_CTRL),
            false
        );
        putValue("help", ht("/Action/ExtractPlatformNode"));
        MainApplication.registerActionShortcut(
            this,
            Shortcut.registerShortcut("tools:extplatformnode", tr("ExtractPlatformNodeAction"), KeyEvent.VK_G, Shortcut.ALT_CTRL)
        );
        // CHECKSTYLE.ON: LineLength
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet ds = getLayerManager().getEditDataSet();
        if (ds == null || !MainApplication.isDisplayingMapView()) {
            return;
        }
        Collection<OsmPrimitive> selection = ds.getSelected();
        if (selection.size() != 1 || !(selection.iterator().next() instanceof Node)) {
            new Notification(tr("This action requires single node to be selected."))
                .setIcon(JOptionPane.WARNING_MESSAGE)
                .show();
            return;
        }
        final Node nd = (Node) selection.iterator().next();

        if (!StopUtils.isHighwayOrRailwayStopPosition(nd)) {
            new Notification(tr("The selected node is not a stop position for public transport!"))
                .setIcon(JOptionPane.WARNING_MESSAGE)
                .show();
            return;
        }

        Point p = MainApplication.getMap().mapView.getMousePosition();
        if (p != null) {
            LatLon location = MainApplication.getMap().mapView.getLatLon(p.x, p.y);
            CreatePlatformNodeThroughReplaceAction.createAndSelectPlatform(nd, new Node(location));
        }
    }

}
