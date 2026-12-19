// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.downloadtasks.DownloadOsmTask;
import org.openstreetmap.josm.actions.downloadtasks.DownloadParams;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.io.OverpassDownloadReader;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

/**
 * OSM API and Overpass download execution, bounding-box merging, and error reporting for the routing helper.
 */
final class MendRelationDownloader {

    private MendRelationDownloader() {
    }

    /**
     * Joins the areas that overlap or lie within {@code joinGapMetres} of each other, as long as the result stays
     * within {@code maxAreaMetres}: a few larger downloads instead of many very small ones that overlap.
     */
    static List<Bounds> joinAreas(List<Bounds> pieces, double joinGapMetres, double maxAreaMetres) {
        List<double[]> boxes = new ArrayList<>();
        for (Bounds b : pieces) {
            boxes.add(new double[] {b.getMinLat(), b.getMinLon(), b.getMaxLat(), b.getMaxLon()});
        }
        boolean joined = true;
        while (joined) {
            joined = false;
            for (int i = 0; i < boxes.size(); i++) {
                double[] a = boxes.get(i);
                double midLat = (a[0] + a[2]) / 2.0;
                double gapLat = GeometryUtils.latDeltaDegrees(joinGapMetres);
                double gapLon = GeometryUtils.lonDeltaDegrees(joinGapMetres, midLat);
                double maxLatSpan = GeometryUtils.latDeltaDegrees(maxAreaMetres);
                double maxLonSpan = GeometryUtils.lonDeltaDegrees(maxAreaMetres, midLat);
                for (int j = boxes.size() - 1; j > i; j--) {
                    double[] b = boxes.get(j);
                    if (b[1] > a[3] + gapLon || b[3] < a[1] - gapLon || b[0] > a[2] + gapLat || b[2] < a[0] - gapLat) {
                        continue; // apart
                    }
                    double minLat = Math.min(a[0], b[0]);
                    double minLon = Math.min(a[1], b[1]);
                    double maxLat = Math.max(a[2], b[2]);
                    double maxLon = Math.max(a[3], b[3]);
                    boolean inside = minLat == a[0] && minLon == a[1] && maxLat == a[2] && maxLon == a[3];
                    if (inside || (maxLat - minLat <= maxLatSpan && maxLon - minLon <= maxLonSpan)) {
                        a[0] = minLat;
                        a[1] = minLon;
                        a[2] = maxLat;
                        a[3] = maxLon;
                        boxes.remove(j);
                        joined = true;
                    }
                }
            }
        }
        List<Bounds> out = new ArrayList<>();
        for (double[] e : boxes) {
            out.add(new Bounds(e[0], e[1], e[2], e[3]));
        }
        return out;
    }

    /** Returns a square of about {@code 2 * metres} around each node, for a download from the OSM API. */
    static List<Bounds> boxesAround(List<Node> nodes, double metres) {
        List<Bounds> boxes = new ArrayList<>();
        double dLat = GeometryUtils.latDeltaDegrees(metres);
        for (Node n : nodes) {
            if (n == null || !n.isLatLonKnown()) {
                continue;
            }
            double dLon = GeometryUtils.lonDeltaDegrees(metres, n.lat());
            boxes.add(new Bounds(n.lat() - dLat, n.lon() - dLon, n.lat() + dLat, n.lon() + dLon));
        }
        return boxes;
    }

    static void downloadBounds(
        List<Bounds> pieces,
        String label,
        boolean join,
        double joinGapMetres,
        double maxAreaMetres,
        DownloadParams params,
        BooleanSupplier aborted,
        Runnable activateRouteLayer,
        Runnable next
    ) {
        new Notification(tr("Download started: {0}", label)).setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_SHORT).show();
        activateRouteLayer.run();
        // a plain thread waits for the downloads: the JOSM worker runs them and must not be blocked
        Thread waiter = new Thread(() -> {
            List<String> errors = new ArrayList<>();
            List<Bounds> areas = join ? joinAreas(pieces, joinGapMetres, maxAreaMetres) : pieces;
            for (Bounds piece : areas) {
                if (aborted.getAsBoolean()) {
                    return;
                }
                DownloadOsmTask task = new DownloadOsmTask();
                task.setZoomAfterDownload(false); // no jumping to each downloaded area
                try {
                    task.download(params, piece, null).get();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException exception) {
                    Logging.error(exception);
                    errors.add(String.valueOf(exception.getCause()));
                }
                errors.addAll(errorsOf(task));
            }
            SwingUtilities.invokeLater(() -> {
                if (!aborted.getAsBoolean()) {
                    reportDownload(label, errors);
                    next.run();
                }
            });
        }, "pt_assistant-download");
        waiter.setDaemon(true);
        waiter.start();
    }

    static void overpassDownload(
        Bounds area,
        String query,
        String label,
        DownloadParams params,
        BooleanSupplier aborted,
        Runnable activateRouteLayer,
        Consumer<List<String>> done
    ) {
        activateRouteLayer.run();
        new Notification(tr("Download started: {0}", label)).setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_SHORT).show();
        DownloadOsmTask task = new DownloadOsmTask();
        task.setZoomAfterDownload(false); // no jumping to each downloaded area
        Future<?> future = task.download(new OverpassDownloadReader(area, OverpassServer.url(), query),
            params, area, null);
        MainApplication.worker.submit(() -> {
            List<String> errors = new ArrayList<>();
            try {
                future.get();
            } catch (InterruptedException e1) {
                Thread.currentThread().interrupt();
                Logging.error(e1);
                return;
            } catch (ExecutionException e1) {
                Logging.error(e1);
                errors.add(String.valueOf(e1.getCause()));
            }
            errors.addAll(errorsOf(task));
            SwingUtilities.invokeLater(() -> {
                if (!aborted.getAsBoolean()) {
                    done.accept(errors);
                }
            });
        });
    }

    /**
     * JOSM keeps the errors of a download task on the task: the download action shows them, a task started like
     * this does not, so the helper has to.
     */
    static List<String> errorsOf(DownloadOsmTask task) {
        List<String> out = new ArrayList<>();
        for (Object error : task.getErrorObjects()) {
            out.add(OverpassStatus.shortMessage(error instanceof Throwable t && t.getMessage() != null ? t.getMessage()
                : String.valueOf(error)));
        }
        return out;
    }

    static void reportDownload(String label, List<String> errors) {
        if (errors.isEmpty()) {
            new Notification(tr("Download finished: {0}", label)).setIcon(JOptionPane.INFORMATION_MESSAGE)
                .setDuration(Notification.TIME_SHORT).show();
        } else {
            new Notification(tr("<html>Download failed: {0}<br>{1}</html>", label,
                    Utils.escapeReservedCharactersHTML(errors.get(0))))
                .setIcon(JOptionPane.WARNING_MESSAGE).setDuration(Notification.TIME_LONG).show();
        }
    }
}
