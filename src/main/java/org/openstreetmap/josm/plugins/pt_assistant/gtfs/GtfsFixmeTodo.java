// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.Collection;
import java.util.List;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PluginInstaller;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TodoBridge;

/**
 * After stops were added from GTFS with a fixme to check their position, asks whether to put them on the TODO list,
 * and offers to install the TODO list plugin if it is not there.
 */
public final class GtfsFixmeTodo {

    /** The fixme put on a stop added at the position the GTFS data gives. */
    public static final String FIXME_POSITION = "Position from GTFS; verify in OpenStreetMap";

    private GtfsFixmeTodo() {
        // utility class
    }

    /** Returns the stops among {@code primitives} that were added from GTFS and still have that fixme. */
    public static List<OsmPrimitive> stopsToCheck(Collection<? extends OsmPrimitive> primitives) {
        return primitives.stream()
            .filter(p -> p.isNew() && !p.isDeleted() && FIXME_POSITION.equals(p.get("fixme")))
            .map(OsmPrimitive.class::cast).distinct().toList();
    }

    /**
     * Once the current event is handled, asks whether to add the stops among {@code primitives} that were added from
     * GTFS with that fixme to the TODO list. Does nothing if there are none.
     */
    public static void offerLater(OsmDataLayer layer, Collection<? extends OsmPrimitive> primitives) {
        List<OsmPrimitive> stops = stopsToCheck(primitives);
        if (layer != null && !stops.isEmpty()) {
            SwingUtilities.invokeLater(() -> offer(layer, stops));
        }
    }

    private static void offer(OsmDataLayer layer, List<OsmPrimitive> added) {
        // the edit may have been undone in the meantime
        List<OsmPrimitive> stops = stopsToCheck(added).stream().filter(p -> p.getDataSet() == layer.data).toList();
        if (stops.isEmpty() || !MainApplication.getLayerManager().containsLayer(layer)) {
            return;
        }
        String question = trn(
            "{0} stop was added from GTFS with fixme=\"{1}\".\nAdd it to the TODO list, to check its position?",
            "{0} stops were added from GTFS with fixme=\"{1}\".\nAdd them to the TODO list, to check their positions?",
            stops.size(), stops.size(), FIXME_POSITION);
        if (TodoBridge.isAvailable()) {
            int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), question, tr("TODO list"),
                JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (answer == JOptionPane.YES_OPTION) {
                add(layer, stops);
            }
            return;
        }
        PluginInstaller.offer(TodoBridge.PLUGIN_NAME, question + "\n\n"
                + tr("This needs the ''{0}'' plugin (TODO list), which is not installed or not enabled.\n"
                    + "Install and enable it now?", TodoBridge.PLUGIN_NAME),
            TodoBridge::isAvailable, () -> add(layer, stops));
    }

    private static void add(OsmDataLayer layer, List<OsmPrimitive> stops) {
        if (!TodoBridge.add(layer, stops)) {
            layer.data.setSelected(stops);
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                tr("The stops could not be added to the TODO list. They are selected: click \"Add\" in the TODO list."),
                tr("TODO list"), JOptionPane.WARNING_MESSAGE);
        }
    }
}
