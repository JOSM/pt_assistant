// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbGtfsFeed.RawTableResult;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.tools.Logging;

/**
 * TransitLens-style linked raw GTFS table inspector.
 * Supports browsing, searching, and sorting {@code routes}, {@code stops}, {@code trips},
 * {@code stop_times}, etc., with double-click drill-down between linked tables.
 */
public class GtfsRawTablesPanel extends JPanel {

    private final JComboBox<String> tableCombo = new JComboBox<>();
    private final JTextField searchField = new JTextField(20);
    private final JLabel filterBadge = new JLabel("");
    private final JButton clearFilterBtn = new JButton(tr("Clear Link"));
    private final JCheckBox hideNoRouteRefBox = new JCheckBox(tr("Hide stops without route_ref"), true);
    private final JButton matchStopBtn = new JButton(tr("Match & Zoom Stop in OSM"));
    private final JButton nameRulesBtn = new JButton(tr("Name Rules..."));
    private final JLabel statusLabel = new JLabel(tr("Load a GTFS feed to browse raw tables."));
    private final RawTableModel tableModel = new RawTableModel();
    private final TableRowSorter<RawTableModel> rowSorter = new TableRowSorter<>(tableModel);
    private final JTable table = new JTable(tableModel);
    private final JPanel filterRowPanel = new JPanel();
    private final List<JTextField> columnFilterFields = new ArrayList<>();
    private Supplier<GtfsOperatorProfile> profileSupplier = () -> GtfsOperatorProfile.GENERIC;

    private DuckDbGtfsFeed feed;
    private String activeFilterCol;
    private String activeFilterVal;
    private long queryGeneration;
    private boolean suppressComboEvent;

    public GtfsRawTablesPanel() {
        super(new BorderLayout(6, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.add(new JLabel(tr("Table:")));
        top.add(tableCombo);
        top.add(new JLabel(tr("Search:")));
        top.add(searchField);
        JButton loadBtn = new JButton(tr("Query"));
        loadBtn.addActionListener(e -> runQueryAsync());
        searchField.addActionListener(e -> runQueryAsync());
        top.add(loadBtn);
        clearFilterBtn.setVisible(false);
        clearFilterBtn.addActionListener(e -> {
            activeFilterCol = null;
            activeFilterVal = null;
            updateFilterBadge();
            runQueryAsync();
        });
        top.add(filterBadge);
        top.add(clearFilterBtn);
        hideNoRouteRefBox.setVisible(false);
        hideNoRouteRefBox.addActionListener(e -> applyColumnFilters());
        top.add(hideNoRouteRefBox);
        matchStopBtn.setVisible(false);
        matchStopBtn.addActionListener(e -> {
            if (table.getSelectedRow() >= 0) {
                matchAndZoomStop(table.convertRowIndexToModel(table.getSelectedRow()));
            }
        });
        top.add(matchStopBtn);
        nameRulesBtn.setVisible(false);
        nameRulesBtn.addActionListener(e -> openNameRulesForSelectedStop());
        top.add(nameRulesBtn);

        tableCombo.addActionListener(e -> {
            if (suppressComboEvent) {
                return;
            }
            activeFilterCol = null;
            activeFilterVal = null;
            updateFilterBadge();
            runQueryAsync();
        });

        table.setRowSorter(rowSorter);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(22);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    handleDoubleClick(table.convertRowIndexToModel(table.getSelectedRow()));
                }
            }
        });

        filterRowPanel.setLayout(new BoxLayout(filterRowPanel, BoxLayout.X_AXIS));
        JPanel headerWrapper = new JPanel(new BorderLayout());
        headerWrapper.add(table.getTableHeader(), BorderLayout.NORTH);
        headerWrapper.add(filterRowPanel, BorderLayout.SOUTH);

        JScrollPane scroll = new JScrollPane(table);
        scroll.setColumnHeaderView(headerWrapper);

        add(top, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);
    }

    public void setProfileSupplier(Supplier<GtfsOperatorProfile> profileSupplier) {
        this.profileSupplier = profileSupplier != null ? profileSupplier : () -> GtfsOperatorProfile.GENERIC;
    }

    public void setFeed(DuckDbGtfsFeed feed) {
        this.feed = feed;
        this.activeFilterCol = null;
        this.activeFilterVal = null;
        this.queryGeneration++;
        updateFilterBadge();
        tableModel.setResult(new RawTableResult(List.of(), List.of()));

        suppressComboEvent = true;
        try {
            tableCombo.removeAllItems();
            if (feed != null) {
                for (String t : feed.listAvailableTables()) {
                    tableCombo.addItem(t);
                }
            }
        } finally {
            suppressComboEvent = false;
        }
        if (tableCombo.getItemCount() > 0) {
            tableCombo.setSelectedIndex(0);
            runQueryAsync();
        } else {
            statusLabel.setText(tr("Load a GTFS feed to browse raw tables."));
        }
    }

    private void handleDoubleClick(int modelRow) {
        String currentTable = (String) tableCombo.getSelectedItem();
        if (currentTable == null) {
            return;
        }
        if ("stops".equals(currentTable)) {
            matchAndZoomStop(modelRow);
            return;
        }
        String targetTable = null;
        String targetCol = null;
        if ("routes".equals(currentTable)) {
            targetTable = "trips";
            targetCol = "route_id";
        } else if ("trips".equals(currentTable)) {
            targetTable = "stop_times";
            targetCol = "trip_id";
        } else if ("stop_times".equals(currentTable)) {
            targetTable = "stops";
            targetCol = "stop_id";
        }
        if (targetTable == null) {
            return;
        }
        int colIdx = tableModel.findColumn(targetCol);
        if (colIdx < 0) {
            return;
        }
        String val = String.valueOf(tableModel.getValueAt(modelRow, colIdx)).trim();
        if (val.isEmpty()) {
            return;
        }
        jumpTo(targetTable, targetCol, val);
    }

    private void jumpTo(String targetTable, String filterCol, String filterVal) {
        suppressComboEvent = true;
        try {
            tableCombo.setSelectedItem(targetTable);
        } finally {
            suppressComboEvent = false;
        }
        if (!targetTable.equals(tableCombo.getSelectedItem())) {
            return;
        }
        this.activeFilterCol = filterCol;
        this.activeFilterVal = filterVal;
        updateFilterBadge();
        runQueryAsync();
    }

    private void updateFilterBadge() {
        if (activeFilterCol != null && activeFilterVal != null) {
            filterBadge.setText("[" + activeFilterCol + " = " + activeFilterVal + "]");
            clearFilterBtn.setVisible(true);
        } else {
            filterBadge.setText("");
            clearFilterBtn.setVisible(false);
        }
    }

    private void runQueryAsync() {
        DuckDbGtfsFeed feedSnap = this.feed;
        String tbl = (String) tableCombo.getSelectedItem();
        if (feedSnap == null || tbl == null) {
            return;
        }
        final long myGen = ++queryGeneration;
        final String fCol = activeFilterCol;
        final String fVal = activeFilterVal;
        final String q = searchField.getText();
        statusLabel.setText(tr("Querying {0}...", tbl));

        new SwingWorker<RawTableResult, Void>() {
            @Override
            protected RawTableResult doInBackground() throws Exception {
                return feedSnap.queryRawTable(tbl, fCol, fVal, q, 500, profileSupplier.get());
            }

            @Override
            protected void done() {
                if (myGen != queryGeneration) {
                    return;
                }
                try {
                    RawTableResult res = get();
                    tableModel.setResult(res);
                    for (int c = 0; c < table.getColumnCount(); c++) {
                        table.getColumnModel().getColumn(c).setPreferredWidth(140);
                    }
                    rebuildColumnFilters(res.getColumns());
                    boolean isStops = "stops".equals(tbl);
                    hideNoRouteRefBox.setVisible(isStops);
                    matchStopBtn.setVisible(isStops);
                    nameRulesBtn.setVisible(isStops);
                    applyColumnFilters();
                    statusLabel.setText(tr("{0}: {1} row(s) shown (limit 500). Double-click routes/trips/stop_times to drill down, or stops to match in OSM.",
                        tbl, res.getRows().size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    private void rebuildColumnFilters(List<String> columns) {
        filterRowPanel.removeAll();
        columnFilterFields.clear();
        rowSorter.setRowFilter(null);
        for (int c = 0; c < columns.size(); c++) {
            JTextField tf = new JTextField();
            tf.setPreferredSize(new Dimension(140, 22));
            tf.setMaximumSize(new Dimension(140, 22));
            tf.setMinimumSize(new Dimension(140, 22));
            tf.setToolTipText(tr("Filter {0}", columns.get(c)));
            tf.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    applyColumnFilters();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    applyColumnFilters();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    applyColumnFilters();
                }
            });
            columnFilterFields.add(tf);
            filterRowPanel.add(tf);
        }
        filterRowPanel.revalidate();
        filterRowPanel.repaint();
    }

    private void applyColumnFilters() {
        List<RowFilter<RawTableModel, Integer>> filters = new ArrayList<>();
        for (int c = 0; c < columnFilterFields.size(); c++) {
            String text = columnFilterFields.get(c).getText().trim().toLowerCase(Locale.ROOT);
            if (!text.isEmpty()) {
                final int colIdx = c;
                filters.add(new RowFilter<>() {
                    @Override
                    public boolean include(Entry<? extends RawTableModel, ? extends Integer> entry) {
                        Object val = entry.getValue(colIdx);
                        return val != null && val.toString().toLowerCase(Locale.ROOT).contains(text);
                    }
                });
            }
        }
        if ("stops".equals(tableCombo.getSelectedItem()) && hideNoRouteRefBox.isSelected()) {
            int rrCol = tableModel.findColumn("route_ref");
            if (rrCol >= 0) {
                filters.add(new RowFilter<>() {
                    @Override
                    public boolean include(Entry<? extends RawTableModel, ? extends Integer> entry) {
                        Object val = entry.getValue(rrCol);
                        return val != null && !val.toString().trim().isEmpty();
                    }
                });
            }
        }
        rowSorter.setRowFilter(filters.isEmpty() ? null : RowFilter.andFilter(filters));
    }

    private void openNameRulesForSelectedStop() {
        List<String> samples = new ArrayList<>();
        if (table.getSelectedRow() >= 0) {
            String raw = cellValue(table.convertRowIndexToModel(table.getSelectedRow()), "stop_name");
            if (!raw.isEmpty()) {
                samples.add(raw);
            }
        }
        GtfsProfileEditorDialog editor = new GtfsProfileEditorDialog(
            SwingUtilities.getWindowAncestor(this), profileSupplier.get(), samples);
        editor.setVisible(true);
    }

    private void matchAndZoomStop(int modelRow) {
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        if (activeLayer == null) {
            JOptionPane.showMessageDialog(this, tr("Please open or create an OSM data layer first."));
            return;
        }
        DataSet ds = activeLayer.getDataSet();
        GtfsOperatorProfile profile = profileSupplier.get();

        String stopId = cellValue(modelRow, "stop_id");
        String stopCode = cellValue(modelRow, "stop_code");
        String rawName = cellValue(modelRow, "stop_name");
        String zoneId = cellValue(modelRow, "zone_id");
        String gtfsRouteRef = cellValue(modelRow, "route_ref");
        double lat = parseDoubleOrNaN(cellValue(modelRow, "stop_lat"));
        double lon = parseDoubleOrNaN(cellValue(modelRow, "stop_lon"));

        GtfsStop gtfsStop = new GtfsStop(stopId, stopCode, rawName, lat, lon, zoneId);
        String gtfsName = profile.normalizeStopName(gtfsStop);
        LatLon gtfsCoor = gtfsStop.hasValidCoords() ? new LatLon(lat, lon) : null;

        Map<String, List<OsmPrimitive>> platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(ds, profile);
        OsmPrimitive matched = GtfsOsmIntegrator.findMatchingPlatform(gtfsStop, platformsByRef, ds);

        if (matched == null) {
            if (gtfsCoor != null && MainApplication.isDisplayingMapView()) {
                double d = 0.0020; // ~200 m slightly zoomed out
                MainApplication.getMap().mapView.zoomTo(new Bounds(
                    gtfsCoor.lat() - d, gtfsCoor.lon() - d, gtfsCoor.lat() + d, gtfsCoor.lon() + d));
            }
            int create = JOptionPane.showConfirmDialog(this,
                tr("No matching OSM stop found for ''{0}'' ({1}).\nCreate a new public_transport=platform node here?",
                    gtfsName.isEmpty() ? stopId : gtfsName, stopId),
                tr("Stop Not Found in OSM"), JOptionPane.YES_NO_OPTION);
            if (create == JOptionPane.YES_OPTION && gtfsCoor != null) {
                Node n = new Node(gtfsCoor);
                n.put("public_transport", "platform");
                for (Map.Entry<String, String> tag : profile.getStopDefaultTags().entrySet()) {
                    if (!tag.getKey().isBlank() && !tag.getValue().isBlank()) {
                        n.put(tag.getKey(), tag.getValue());
                    }
                }
                if (!profile.getOperatorTag().isEmpty() && (n.get("operator") == null || n.get("operator").isBlank())) {
                    n.put("operator", profile.getOperatorTag());
                }
                if (!gtfsName.isEmpty()) {
                    n.put("name", gtfsName);
                }
                if (!gtfsStop.getEffectiveRef().isEmpty()) {
                    if (!profile.getOperatorRefKey().isEmpty()) {
                        n.put(profile.getOperatorRefKey(), gtfsStop.getEffectiveRef());
                    } else {
                        n.put("ref", gtfsStop.getEffectiveRef());
                    }
                }
                if (!gtfsRouteRef.isEmpty()) {
                    n.put(profile.getStopRouteRefKey(), gtfsRouteRef);
                }
                n.put("gtfs:stop_id", stopId);
                UndoRedoHandler.getInstance().add(new AddCommand(ds, n));
                ds.setSelected(n);
            }
            return;
        }

        ds.setSelected(matched);
        LatLon osmCoor = matched instanceof Node n ? n.getCoor() : matched.getBBox().getCenter();
        if (osmCoor != null && osmCoor.isValid() && MainApplication.isDisplayingMapView()) {
            double d = 0.0005; // ~50 m zoomed in
            MainApplication.getMap().mapView.zoomTo(new Bounds(
                osmCoor.lat() - d, osmCoor.lon() - d, osmCoor.lat() + d, osmCoor.lon() + d));
        }

        double distMeters = (gtfsCoor != null && osmCoor != null && osmCoor.isValid())
            ? gtfsCoor.greatCircleDistance(osmCoor) : 0.0;
        double maxDist = profile.getStopMatchDistanceMeters();
        String osmName = matched.get("name") == null ? "" : matched.get("name").trim();
        String routeRefKey = profile.getStopRouteRefKey();
        String osmRouteRef = matched.get(routeRefKey) != null ? matched.get(routeRefKey).trim()
            : (matched.get("route_ref") == null ? "" : matched.get("route_ref").trim());

        boolean posConflict = distMeters > maxDist;
        boolean nameConflict = !gtfsName.isEmpty() && !osmName.equals(gtfsName);
        boolean refConflict = !gtfsRouteRef.isEmpty() && !osmRouteRef.equals(gtfsRouteRef);

        if (posConflict || nameConflict || refConflict) {
            GtfsStopConflictDialog dlg = new GtfsStopConflictDialog(
                SwingUtilities.getWindowAncestor(this),
                stopId, matched, distMeters, maxDist, gtfsCoor,
                osmName, gtfsName, osmRouteRef, gtfsRouteRef, profile
            );
            dlg.setVisible(true);
            Command cmd = dlg.buildCommand(matched, gtfsCoor, gtfsName, gtfsRouteRef);
            if (cmd != null) {
                UndoRedoHandler.getInstance().add(cmd);
            }
        }
    }

    private String cellValue(int modelRow, String colName) {
        int idx = tableModel.findColumn(colName);
        if (idx < 0) {
            return "";
        }
        Object v = tableModel.getValueAt(modelRow, idx);
        return v == null ? "" : v.toString().trim();
    }

    private static double parseDoubleOrNaN(String s) {
        if (s == null || s.isEmpty()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    private static final class RawTableModel extends AbstractTableModel {
        private List<String> columns = Collections.emptyList();
        private List<List<String>> rows = Collections.emptyList();

        void setResult(RawTableResult res) {
            this.columns = res != null ? res.getColumns() : List.of();
            this.rows = res != null ? res.getRows() : List.of();
            fireTableStructureChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return columns.get(column);
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            List<String> row = rows.get(rowIndex);
            return columnIndex < row.size() ? row.get(columnIndex) : "";
        }
    }
}
