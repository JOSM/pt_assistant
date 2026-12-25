// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.util.Collection;
import java.util.List;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;

/** Makes the stop_area relations for the selected stops, or for the stops of the selected routes. */
public final class CreateStopAreasAction extends JosmAction {
    private static final long serialVersionUID = 1L;

    /** Creates the action. */
    public CreateStopAreasAction() {
        super(tr("Create stop areas"), "presets/transport/platform",
            tr("Make the stop area relations that you want for the selected stops, or the stops of the selected routes"),
            null, false, "pt_assistant/createstopareas", true);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        OsmDataLayer layer = getLayerManager().getEditLayer();
        if (layer == null) {
            return;
        }
        List<OsmPrimitive> stops = StopAreaCreator.stopsOf(layer.getDataSet().getSelected());
        if (stops.isEmpty()) {
            return;
        }
        // where the mapper was not asked yet, that comes first
        if (StopAreaCreator.byStyle(stops).isEmpty()
                && !AreaSettingsDialog.ask(GeometryUtils.primitiveCenter(stops.get(0)))) {
            return;
        }
        StopAreaCreator.create(layer, stops, true);
    }

    @Override
    protected void updateEnabledState() {
        updateEnabledStateOnCurrentSelection();
    }

    @Override
    protected void updateEnabledState(Collection<? extends OsmPrimitive> selection) {
        setEnabled(selection != null && !StopAreaCreator.stopsOf(selection).isEmpty());
    }
}
