// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.GridBagLayout;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.downloadtasks.DownloadTaskList;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.progress.swing.PleaseWaitProgressMonitor;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TodoBridge;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.Logging;

/**
 * After the stop changes were applied, offers to put the stops on the TODO list (if the TODO list plugin is there)
 * and to download the OSM data around each of them, so that their surroundings can be checked before uploading.
 */
public final class GtfsStopFollowUp {

    /** How far around each stop the OSM data is downloaded, in metres. */
    static final double AREA_METERS = 100.0;
    private static final double METERS_PER_DEGREE = 111_320.0;

    private GtfsStopFollowUp() {
        // utility class
    }

    /**
     * Once the current event is handled, asks what to do with the stops.
     *
     * @param layer the layer that the stops are in
     * @param stops the stops that were loaded for the stop changes
     */
    public static void offerLater(OsmDataLayer layer, Collection<? extends OsmPrimitive> stops) {
        List<OsmPrimitive> list = List.copyOf(stops);
        if (layer != null && !list.isEmpty()) {
            SwingUtilities.invokeLater(() -> offer(layer, list));
        }
    }

    private static void offer(OsmDataLayer layer, List<OsmPrimitive> stops) {
        List<OsmPrimitive> live = stops.stream()
            .filter(p -> p.getDataSet() == layer.data && !p.isDeleted() && !p.isIncomplete()).toList();
        if (live.isEmpty() || !MainApplication.getLayerManager().containsLayer(layer)) {
            return;
        }
        JPanel panel = new JPanel(new GridBagLayout());
        panel.add(new JLabel(trn("{0} stop was loaded for the stop changes.", "{0} stops were loaded for the stop changes.",
            live.size(), live.size())), GBC.eol().insets(0, 0, 0, 8));
        JCheckBox todo = new JCheckBox(trn("Add it to the TODO list", "Add them to the TODO list", live.size()), true);
        if (TodoBridge.isAvailable()) {
            panel.add(todo, GBC.eol());
        }
        JCheckBox download = new JCheckBox(trn(
            "Download the OSM data within {0} m of it", "Download the OSM data within {0} m of each of them",
            live.size(), Math.round(AREA_METERS)), true);
        panel.add(download, GBC.eol());
        int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), panel, tr("Stop changes"),
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }
        if (todo.isSelected() && TodoBridge.isAvailable() && !TodoBridge.add(layer, live)) {
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                tr("The stops could not be added to the TODO list. Select them and click \"Add\" in the TODO list."),
                tr("TODO list"), JOptionPane.WARNING_MESSAGE);
        }
        if (download.isSelected()) {
            download(layer, live);
        }
    }

    private static void download(OsmDataLayer layer, List<OsmPrimitive> stops) {
        if (MainApplication.getLayerManager().getEditLayer() != layer) {
            // the download goes into the active data layer
            MainApplication.getLayerManager().setActiveLayer(layer);
        }
        List<Rectangle2D> boxes = new ArrayList<>();
        for (OsmPrimitive p : stops) {
            boxes.add(boxAround(p.getBBox(), AREA_METERS));
        }
        List<Area> areas = mergeOverlapping(boxes).stream().map(Area::new).toList();
        PleaseWaitProgressMonitor monitor = new PleaseWaitProgressMonitor(tr("Download the OSM data around the stops"));
        Future<?> future = new DownloadTaskList().download(false, areas, true, false, monitor);
        closeWhenDone(future, monitor);
    }

    /**
     * Closes {@code monitor}'s dialog once {@code future} is done. JOSM closes the dialogs of the progress monitors it
     * makes itself, not one handed to {@link DownloadTaskList}: without this, the dialog stays open after the download.
     * The wait goes to JOSM's worker, after the task that finishes the download.
     */
    static void closeWhenDone(Future<?> future, PleaseWaitProgressMonitor monitor) {
        MainApplication.worker.submit(() -> {
            try {
                future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Logging.error(e);
            } catch (ExecutionException | CancellationException e) {
                Logging.error(e);
            } finally {
                monitor.close();
            }
        });
    }

    /** Returns {@code box} grown by {@code meters} on every side, as a rectangle in degrees (x = lon, y = lat). */
    static Rectangle2D boxAround(BBox box, double meters) {
        double dLat = meters / METERS_PER_DEGREE;
        double midLat = (box.getTopLeftLat() + box.getBottomRightLat()) / 2;
        double dLon = meters / (METERS_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(midLat))));
        double minLon = box.getTopLeftLon() - dLon;
        double minLat = box.getBottomRightLat() - dLat;
        return new Rectangle2D.Double(minLon, minLat,
            box.getBottomRightLon() + dLon - minLon, box.getTopLeftLat() + dLat - minLat);
    }

    /**
     * Replaces two boxes that overlap by the box around both, as long as that box is no larger than the two together,
     * so that stops close to each other are downloaded in one request but a row of stops along a street does not grow
     * into one large area.
     */
    static List<Rectangle2D> mergeOverlapping(List<Rectangle2D> boxes) {
        List<Rectangle2D> out = new ArrayList<>();
        for (Rectangle2D b : boxes) {
            Rectangle2D current = (Rectangle2D) b.clone();
            boolean merged = true;
            while (merged) {
                merged = false;
                for (int i = 0; i < out.size(); i++) {
                    Rectangle2D union = current.createUnion(out.get(i));
                    if (out.get(i).intersects(current) && area(union) <= area(current) + area(out.get(i))) {
                        out.remove(i);
                        current = union;
                        merged = true;
                        break;
                    }
                }
            }
            out.add(current);
        }
        return out;
    }

    private static double area(Rectangle2D r) {
        return r.getWidth() * r.getHeight();
    }
}
