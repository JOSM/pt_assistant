// License: GPL. For details, see LICENSE file.

package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * Creates a separate platform node near the selected stop.
 *
 * @author Biswesh
 */
public class CreatePlatformShortcutAction extends JosmAction {

    /**
     * Creates a new PlatformAction
     */
    public CreatePlatformShortcutAction() {
        // CHECKSTYLE.OFF: LineLength
        super(
            tr("Shortcut action to Transfer details of stop to platform node"),
            null,
            tr("Shortcut action to Transfer details of stop to platform node"),
            Shortcut.registerShortcut("tools:createplatformshortcut",
                tr("Public Transport: {0}", tr("Shortcut action to Transfer details of stop to platform node")), KeyEvent.VK_G, Shortcut.CTRL),
            false
        );
        MainApplication.registerActionShortcut(
            this,
            Shortcut.registerShortcut("tools:createplatformshortcut",
                tr("Public Transport: {0}", tr("Shortcut action to Transfer details of stop to platform node")), KeyEvent.VK_G, Shortcut.CTRL)
        );
        // CHECKSTYLE.ON: LineLength
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        CreatePlatformNodeThroughReplaceAction.getSelectedStopPosition(getLayerManager().getEditDataSet())
                .ifPresentOrElse(stop -> modify(new Node(computePastePosition(e)), stop),
                    CreatePlatformNodeThroughReplaceAction::tellWhatToSelect);
    }

    protected EastNorth computePastePosition(ActionEvent e) {
        return CreatePlatformNodeThroughReplaceAction.computePastePosition(e, getValue(NAME));
    }

    public void modify(Node newNode, Node stopPositionNode) {
        CreatePlatformNodeThroughReplaceAction.createAndSelectPlatform(stopPositionNode, newNode);
    }
}
