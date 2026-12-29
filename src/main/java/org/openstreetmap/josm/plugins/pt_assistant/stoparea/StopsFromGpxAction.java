// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.event.ActionEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopSurroundingsFetcher;
import org.openstreetmap.josm.tools.Logging;

/** Adds the stops that were recorded as waypoints on a trip, after the mapper looked at them. */
public final class StopsFromGpxAction extends JosmAction {
    private static final long serialVersionUID = 1L;

    /** How many places one request asks about. */
    private static final int PLACES_AT_ONCE = 100;

    /** Creates the action. */
    public StopsFromGpxAction() {
        super(tr("Stops from GPX recordings..."), "bus",
            tr("Add the stops that were recorded as waypoints, with OSMTracker for example"),
            null, false, "pt_assistant/stopsfromgpx", true);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        List<GpxData> recordings = recordings();
        if (recordings.isEmpty()) {
            say(tr("There are no waypoints in the GPX layers that are visible."), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        OsmDataLayer active = getLayerManager().getEditLayer();
        OsmDataLayer layer = active == null ? new OsmDataLayer(new DataSet(), OsmDataLayer.createNewName(), null) : active;
        MainApplication.worker.submit(() -> {
            List<GpxStops.Place> places = GpxStops.read(recordings);
            List<DataSet> found = new ArrayList<>();
            String problem = null;
            try {
                for (int i = 0; i < places.size(); i += PLACES_AT_ONCE) {
                    List<Node> nodes = places.subList(i, Math.min(i + PLACES_AT_ONCE, places.size())).stream()
                        .map(p -> new Node(p.at())).toList();
                    found.add(StopSurroundingsFetcher.fetch(nodes, GpxStops.MAPPED_METRES, GpxStops.MAPPED_METRES));
                }
            } catch (IOException | RuntimeException ex) {
                Logging.warn(ex);
                problem = tr("The stops that are mapped already could not be downloaded: {0}\nOnly the ones that are "
                    + "loaded are known, so please check that you do not add a stop twice.", ex.getMessage());
            }
            String failure = problem;
            GuiHelper.runInEDT(() -> review(layer, active == null, places, found, failure));
        });
    }

    /** Returns the recordings with waypoints that are selected in the list of layers, or else all the visible ones. */
    private List<GpxData> recordings() {
        List<GpxLayer> layers = getLayerManager().getLayersOfType(GpxLayer.class).stream()
            .filter(l -> l.data != null && GpxStops.hasWaypoints(l.data)).toList();
        List<GpxLayer> selected = MainApplication.getMap() == null ? List.of()
            : LayerListDialog.getInstance().getModel().getSelectedLayers().stream().filter(layers::contains)
                .map(GpxLayer.class::cast).toList();
        return (selected.isEmpty() ? layers.stream().filter(GpxLayer::isVisible).toList() : selected).stream()
            .map(l -> l.data).toList();
    }

    private static void review(OsmDataLayer layer, boolean isNew, List<GpxStops.Place> places, List<DataSet> found,
            String problem) {
        if (places.isEmpty()) {
            say(tr("None of the waypoints has a name or is a stop."), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (isNew) {
            MainApplication.getLayerManager().addLayer(layer);
        } else if (!MainApplication.getLayerManager().containsLayer(layer)) {
            return;
        }
        found.forEach(layer::mergeFrom);
        DataSet ds = layer.getDataSet();
        List<GpxStops.Mapped> mapped = new ArrayList<>();
        places.forEach(p -> mapped.add(GpxStops.mapped(ds, p)));
        List<GpxStops.Place> chosen = GpxStopsDialog.ask(MainApplication.getMainFrame(), places, mapped, problem);
        if (chosen == null || chosen.isEmpty() || !MainApplication.getLayerManager().containsLayer(layer)) {
            return;
        }
        List<OsmPrimitive> added = new ArrayList<>();
        Command command = GpxStops.command(ds, chosen, added);
        UndoRedoHandler.getInstance().add(command);
        ds.setSelected(added);
        say(trn("{0} stop was added and is selected. Please check its place on the aerial imagery.",
            "{0} stops were added and are selected. Please check their places on the aerial imagery.",
            added.size(), added.size()), JOptionPane.INFORMATION_MESSAGE);
        // only where the mapper wants them
        StopAreaCreator.create(layer, added, false);
    }

    private static void say(String text, int icon) {
        new Notification(text).setIcon(icon).setDuration(Notification.TIME_LONG).show();
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(getLayerManager().getLayersOfType(GpxLayer.class).stream()
            .anyMatch(l -> l.data != null && GpxStops.hasWaypoints(l.data)));
    }
}
