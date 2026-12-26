// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dialog.ModalityType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingWorker;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.tools.Logging;

/**
 * Offers to load the GTFS reference layer and the GPX tracks of the line of a route, from a feed that was opened
 * before, when the route names a GTFS shape that is not loaded.
 */
public final class GtfsShapeOffer {

    /** The shapes the mapper was told about that no feed has them. */
    private static final Set<String> NOT_FOUND = new HashSet<>();

    private GtfsShapeOffer() {
    }

    /**
     * Looks for the shape of the route in the feeds that are loaded or were opened before, and offers to load its line.
     * Call it on the event dispatch thread; it returns when the layers are there or the mapper declined.
     *
     * @param route a route with {@code gtfs:shape_id}
     */
    public static void propose(Relation route) {
        String shapeId = route.get("gtfs:shape_id");
        if (shapeId == null || shapeId.isBlank() || !DuckDbBridge.isAvailable()) {
            return;
        }
        List<LatLon> stops = new ArrayList<>();
        for (RelationMember member : route.getMembers()) {
            if (PTStop.isPTStop(member) && member.getMember().isUsable() && member.getMember().getBBox().isValid()) {
                stops.add(member.getMember().getBBox().getCenter());
            }
        }
        List<GtfsRelationMatcher.Feed> loaded = GtfsReferenceLookup.loadedFeeds();
        Result<GtfsShapeFinder.Found> search = waitFor(tr("Looking for the GTFS shape {0} of this route…", shapeId),
            () -> GtfsShapeFinder.find(shapeId, stops, loaded, GtfsParquetCache.defaultCacheRoot()));
        if (search == null) {
            return;
        }
        GtfsShapeFinder.Found found = search.value();
        if (found == null) {
            if (NOT_FOUND.add(shapeId)) {
                new Notification(tr("The GTFS shape {0} of this route is in none of the feeds that were opened before. "
                    + "The GTFS browser can open another feed.", shapeId))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            }
            return;
        }
        int tracks = found.shapes();
        String wholeLine = trn("Load the line with {0} GPX track", "Load the line with {0} GPX tracks", tracks, tracks);
        Map<GpxQuestion.Load, String> options = new LinkedHashMap<>();
        options.put(GpxQuestion.Load.LINE, wholeLine);
        if (tracks > 1) {
            options.put(GpxQuestion.Load.ROUTE, tr("Only the track of this route"));
        }
        options.put(GpxQuestion.Load.NO, GpxQuestion.Load.NO.toString());
        GpxQuestion.Load answer = GpxQuestion.ask(GpxQuestion.LOAD, GpxQuestion.Load.ASK, tr("Load the GPX track of the GTFS shape?"),
            tr("This route refers to the GTFS shape {0}, but its GPX track is not loaded.", shapeId) + "\n"
                + tr("It belongs to line {0} in the feed {1}.", found.line().getDisplayLabel(), found.feed().source()) + "\n"
                + tr("Load it, so that the routing helper follows the track?"), options);
        if (answer != GpxQuestion.Load.LINE && answer != GpxQuestion.Load.ROUTE) {
            return;
        }
        long relationId = route.getId();
        Result<GtfsReferenceSnapshot> captured = waitFor(tr("Loading line {0}…", found.line().getDisplayLabel()),
            () -> found.capture(answer == GpxQuestion.Load.LINE || tracks == 1, relationId));
        if (captured != null && captured.value() != null) {
            addLayers(captured.value(), found.shapeId());
        }
    }

    /**
     * Adds the reference layer and the GPX layers, of which only the one with the shape is shown.
     *
     * @return the GPX layer with the shape
     */
    static GpxLayer addLayers(GtfsReferenceSnapshot captured, String shapeId) {
        GtfsReferenceLayer reference = GtfsReferenceCapture.addLayer(captured);
        Set<String> added = new HashSet<>();
        GtfsReferenceSnapshot.Entry own = null;
        for (GtfsReferenceSnapshot.Entry entry : captured.entries()) {
            String id = entry.variant().getShapeId();
            if (entry.shape().size() < 2 || !added.add(id)) {
                continue;
            }
            if (id.equals(shapeId)) {
                own = entry;
            } else if (reference.findGpxLayer(entry) == null) {
                reference.openGpxLayer(entry).setVisible(false);
            }
        }
        // the last one, so that it is the one that is selected
        return own == null ? null : reference.openGpxLayer(own);
    }

    /** What came out of the work, which can be null. */
    private record Result<T>(T value) {
    }

    /** Does the work in the background, with a window that says so if it takes long; null if it was cancelled or failed. */
    private static <T> Result<T> waitFor(String message, Callable<T> work) {
        JDialog dialog = new JDialog(MainApplication.getMainFrame(), tr("GTFS"), ModalityType.APPLICATION_MODAL);
        SwingWorker<T, Void> worker = new SwingWorker<>() {
            @Override
            protected T doInBackground() throws Exception {
                return work.call();
            }

            @Override
            protected void done() {
                dialog.dispose();
            }
        };
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        JButton cancel = new JButton(tr("Cancel"));
        cancel.addActionListener(e -> worker.cancel(true));
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                worker.cancel(true);
            }
        });
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        panel.add(new JLabel(message), BorderLayout.NORTH);
        panel.add(bar, BorderLayout.CENTER);
        panel.add(cancel, BorderLayout.EAST);
        dialog.add(panel);
        dialog.pack();
        dialog.setLocationRelativeTo(dialog.getOwner());
        worker.execute();
        // done() runs on this thread, so not before the window is there to be closed
        dialog.setVisible(true);
        try {
            return new Result<>(worker.get());
        } catch (CancellationException e) {
            Logging.trace(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            Logging.warn(e);
            new Notification(tr("Could not read the GTFS feed.")).setIcon(JOptionPane.WARNING_MESSAGE).show();
        }
        return null;
    }
}
