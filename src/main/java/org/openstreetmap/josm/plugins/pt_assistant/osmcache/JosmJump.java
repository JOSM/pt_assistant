// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import javax.swing.SwingWorker;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.io.DownloadPrimitivesTask;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.tools.Logging;

/**
 * Shows a {@link ReportJump.Target} in JOSM: selects and zooms to its objects, after downloading those the data layer
 * lacks (relations with their members), or zooms to a place. Call on the EDT.
 */
public final class JosmJump {

    private JosmJump() {
        // static only
    }

    /**
     * Shows the object or place of a report row in JOSM.
     *
     * @param status receives progress and problems as text
     */
    public static void show(ReportJump.Target target, Consumer<String> status) {
        if (target.isEmpty()) {
            status.accept(tr("This row names no object or place to show"));
        } else if (target.point() != null) {
            zoomTo(target.point());
        } else if (target.stopId() != null) {
            lookUpStop(target.feedId(), target.stopId(), status);
        } else {
            showObjects(target, status);
        }
    }

    private static void showObjects(ReportJump.Target target, Consumer<String> status) {
        OsmDataLayer layer = dataLayer();
        DataSet ds = layer.getDataSet();
        List<PrimitiveId> missing = target.load().stream().filter(id -> {
            OsmPrimitive p = ds.getPrimitiveById(id);
            return p == null || p.isIncomplete() || (p instanceof Relation r && r.hasIncompleteMembers());
        }).toList();
        if (missing.isEmpty()) {
            selectAndZoom(ds, target.select(), status);
            return;
        }
        status.accept(trn("Downloading {0} object...", "Downloading {0} objects...", missing.size(), missing.size()));
        // the worker runs one task after the other: select once the download is done
        MainApplication.worker.submit(new DownloadPrimitivesTask(layer, missing, true));
        MainApplication.worker.submit(() -> GuiHelper.runInEDT(() -> {
            status.accept(OsmCacheStatus.get());
            selectAndZoom(ds, target.select(), status);
        }));
    }

    private static void selectAndZoom(DataSet ds, List<PrimitiveId> ids, Consumer<String> status) {
        List<OsmPrimitive> found = ids.stream().map(ds::getPrimitiveById).filter(Objects::nonNull)
            .filter(p -> !p.isDeleted()).toList();
        if (found.isEmpty()) {
            status.accept(tr("Not found on the server (deleted?): {0}", ids));
            return;
        }
        MainApplication.getLayerManager().getLayers().stream()
            .filter(l -> l instanceof OsmDataLayer d && d.getDataSet() == ds).findFirst()
            .ifPresent(l -> MainApplication.getLayerManager().setActiveLayer(l));
        ds.setSelected(found);
        AutoScaleAction.zoomTo(found);
    }

    private static void lookUpStop(String feedId, String stopId, Consumer<String> status) {
        new SwingWorker<OsmCacheDb.Table, Void>() {
            @Override
            protected OsmCacheDb.Table doInBackground() throws SQLException {
                return feedId == null
                    ? OsmCacheDb.select("SELECT lat, lon FROM gtfs_stop WHERE stop_id = ? LIMIT 1", stopId)
                    : OsmCacheDb.select("SELECT lat, lon FROM gtfs_stop WHERE stop_id = ? AND feed_id = ? LIMIT 1",
                        stopId, feedId);
            }

            @Override
            protected void done() {
                try {
                    List<List<String>> rows = get().rows();
                    if (rows.isEmpty() || rows.get(0).get(0).isEmpty()) {
                        status.accept(tr("GTFS stop {0} is not in the cache", stopId));
                    } else {
                        zoomTo(new LatLon(Double.parseDouble(rows.get(0).get(0)),
                            Double.parseDouble(rows.get(0).get(1))));
                    }
                } catch (Exception e) {
                    Logging.warn(e);
                    status.accept(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    /** Zooms to about 200 m around a place (a GTFS stop, which has no OSM object to select). */
    static void zoomTo(LatLon point) {
        dataLayer();
        double dLat = 0.001;
        double dLon = dLat / Math.max(0.1, Math.cos(Math.toRadians(point.lat())));
        MainApplication.getMap().mapView.zoomTo(
            new Bounds(point.lat() - dLat, point.lon() - dLon, point.lat() + dLat, point.lon() + dLon));
    }

    /** Returns the active data layer, or a new empty one (which also opens the map). */
    static OsmDataLayer dataLayer() {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null) {
            layer = new OsmDataLayer(new DataSet(), OsmDataLayer.createNewName(), null);
            MainApplication.getLayerManager().addLayer(layer);
        }
        return layer;
    }
}
