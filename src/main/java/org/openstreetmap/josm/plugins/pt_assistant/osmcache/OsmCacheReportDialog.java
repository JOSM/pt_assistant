// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;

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
 * Shows the views of the OSM cache that compare it with GTFS. Double-clicking a row (or "Show in JOSM") selects
 * and zooms to what the row is about, downloading it into the data layer first when it is not there.
 */
public final class OsmCacheReportDialog extends JDialog {

    private final JComboBox<String> viewCombo = new JComboBox<>(OsmCacheDb.REPORT_VIEWS.keySet().toArray(new String[0]));
    private final JLabel descriptionLabel = new JLabel(" ");
    private final JLabel statusLabel = new JLabel(OsmCacheStatus.get());
    private final DefaultTableModel model = new DefaultTableModel();
    private final Consumer<String> statusListener = statusLabel::setText;
    private final JTable table = new JTable(model);
    private List<String> columns = List.of();

    public OsmCacheReportDialog(Window owner) {
        super(owner, tr("OSM cache vs. GTFS"), ModalityType.MODELESS);
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel(tr("Report:")));
        top.add(viewCombo);
        JButton refresh = new JButton(tr("Refresh"));
        top.add(refresh);
        top.add(descriptionLabel);
        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setToolTipText(tr("Double-click a row to show it in JOSM"));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.rowAtPoint(e.getPoint()) >= 0) {
                    showSelectedRow();
                }
            }
        });
        JButton show = new JButton(tr("Show in JOSM"));
        show.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(e -> show.setEnabled(table.getSelectedRow() >= 0));
        show.addActionListener(e -> showSelectedRow());
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(statusLabel, BorderLayout.CENTER);
        bottom.add(show, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        viewCombo.addActionListener(e -> load());
        refresh.addActionListener(e -> load());
        OsmCacheStatus.addListener(statusListener);
        setPreferredSize(new Dimension(1000, 500));
        pack();
        setLocationRelativeTo(owner);
        load();
    }

    @Override
    public void dispose() {
        OsmCacheStatus.removeListener(statusListener);
        super.dispose();
    }

    private void load() {
        String view = (String) viewCombo.getSelectedItem();
        if (view == null) {
            return;
        }
        descriptionLabel.setText(OsmCacheDb.REPORT_VIEWS.get(view));
        new SwingWorker<OsmCacheDb.Table, Void>() {
            @Override
            protected OsmCacheDb.Table doInBackground() throws SQLException {
                return OsmCacheDb.query(view);
            }

            @Override
            protected void done() {
                try {
                    OsmCacheDb.Table t = get();
                    columns = t.columns();
                    model.setDataVector(
                        t.rows().stream().map(List::toArray).toArray(Object[][]::new),
                        t.columns().toArray());
                    descriptionLabel.setText(OsmCacheDb.REPORT_VIEWS.get(view) + " — "
                        + tr("{0} row(s)", t.rows().size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    descriptionLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }
    // ------------------------------------------------------------------ jump to the row in JOSM

    private void showSelectedRow() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) {
            return;
        }
        int row = table.convertRowIndexToModel(viewRow);
        List<Object> values = new ArrayList<>();
        for (int c = 0; c < model.getColumnCount(); c++) {
            values.add(model.getValueAt(row, c));
        }
        ReportJump.Target target = ReportJump.of(columns, values);
        if (target.isEmpty()) {
            statusLabel.setText(tr("This row names no object or place to show"));
        } else if (target.point() != null) {
            zoomTo(target.point());
        } else if (target.stopId() != null) {
            lookUpStop(target.feedId(), target.stopId());
        } else {
            show(target);
        }
    }

    /** Selects the target's objects and zooms to them, after downloading those the data layer lacks. */
    private void show(ReportJump.Target target) {
        OsmDataLayer layer = dataLayer();
        DataSet ds = layer.getDataSet();
        List<PrimitiveId> missing = target.load().stream().filter(id -> {
            OsmPrimitive p = ds.getPrimitiveById(id);
            return p == null || p.isIncomplete() || p instanceof Relation r && r.hasIncompleteMembers();
        }).toList();
        if (missing.isEmpty()) {
            selectAndZoom(ds, target.select());
            return;
        }
        statusLabel.setText(tr("Downloading {0} object(s)...", missing.size()));
        // the worker runs one task after the other: select once the download is done
        MainApplication.worker.submit(new DownloadPrimitivesTask(layer, missing, true));
        MainApplication.worker.submit(() -> GuiHelper.runInEDT(() -> {
            statusLabel.setText(OsmCacheStatus.get());
            selectAndZoom(ds, target.select());
        }));
    }

    private void selectAndZoom(DataSet ds, List<PrimitiveId> ids) {
        List<OsmPrimitive> found = ids.stream().map(ds::getPrimitiveById).filter(Objects::nonNull)
            .filter(p -> !p.isDeleted()).toList();
        if (found.isEmpty()) {
            statusLabel.setText(tr("Not found on the server (deleted?): {0}", ids));
            return;
        }
        MainApplication.getLayerManager().getLayers().stream()
            .filter(l -> l instanceof OsmDataLayer d && d.getDataSet() == ds).findFirst()
            .ifPresent(l -> MainApplication.getLayerManager().setActiveLayer(l));
        ds.setSelected(found);
        AutoScaleAction.zoomTo(found);
    }

    private void lookUpStop(String feedId, String stopId) {
        String sql = "SELECT lat, lon FROM gtfs_stop WHERE stop_id = '" + stopId.replace("'", "''") + "'"
            + (feedId == null ? "" : " AND feed_id = '" + feedId.replace("'", "''") + "'") + " LIMIT 1";
        new SwingWorker<OsmCacheDb.Table, Void>() {
            @Override
            protected OsmCacheDb.Table doInBackground() throws SQLException {
                return OsmCacheDb.select(sql);
            }

            @Override
            protected void done() {
                try {
                    List<String> r = get().rows().isEmpty() ? null : get().rows().get(0);
                    if (r == null || r.get(0) == null) {
                        statusLabel.setText(tr("GTFS stop {0} is not in the cache", stopId));
                    } else {
                        zoomTo(new LatLon(Double.parseDouble(r.get(0)), Double.parseDouble(r.get(1))));
                    }
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    /** Zooms to about 200 m around a place (a GTFS stop, which has no OSM object to select). */
    private static void zoomTo(LatLon point) {
        dataLayer();
        double dLat = 0.001;
        double dLon = dLat / Math.max(0.1, Math.cos(Math.toRadians(point.lat())));
        MainApplication.getMap().mapView.zoomTo(
            new Bounds(point.lat() - dLat, point.lon() - dLon, point.lat() + dLat, point.lon() + dLon));
    }

    /** @return the active data layer, or a new empty one (which also opens the map) */
    private static OsmDataLayer dataLayer() {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null) {
            layer = new OsmDataLayer(new DataSet(), OsmDataLayer.createNewName(), null);
            MainApplication.getLayerManager().addLayer(layer);
        }
        return layer;
    }
}
