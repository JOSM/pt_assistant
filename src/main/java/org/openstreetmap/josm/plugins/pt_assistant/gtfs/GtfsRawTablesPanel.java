// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trc;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.ChangeEvent;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.TableColumnModelEvent;
import javax.swing.event.TableColumnModelListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableColumn;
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
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * TransitLens-style linked raw GTFS table inspector.
 * Supports browsing, searching, and sorting {@code routes}, {@code stops}, {@code trips},
 * {@code stop_times}, etc., with double-click drill-down between linked tables.
 */
public class GtfsRawTablesPanel extends JPanel {

    /** The most rows that are read from a table. */
    private static final int ROW_LIMIT = 500;
    private static final String PREF_COL_WIDTH_PREFIX = "pt_assistant.gtfs.raw_col_width.";

    private final JTabbedPane tableTabs = new JTabbedPane();
    private final JTextField searchField = new JTextField(20);
    private final JLabel filterBadge = new JLabel("");
    private final JButton clearFilterBtn = new JButton(tr("Clear Link"));
    private final JCheckBox hideNoRouteRefBox = new JCheckBox(tr("Hide stops without route_ref"), true);
    private final JCheckBox onlyDiffsBox = new JCheckBox(tr("Only differences"), false);
    private final JButton matchStopBtn = new JButton(tr("Match & Zoom Stop in OSM"));
    private final JButton nameRulesBtn = new JButton(tr("Name Rules..."));
    private final JLabel statusLabel = new JLabel(tr("Load a GTFS feed to browse raw tables."));
    private final RawTableModel tableModel = new RawTableModel();
    private final TableRowSorter<RawTableModel> rowSorter = new TableRowSorter<>(tableModel);
    private final JTable table = new JTable(tableModel);
    private final JPanel filterRowPanel = new JPanel();
    private final List<JTextField> columnFilterFields = new ArrayList<>();
    /** The columns that {@link #columnFilterFields} are for. */
    private List<String> filteredColumns = List.of();
    private Supplier<GtfsOperatorProfile> profileSupplier = () -> GtfsOperatorProfile.GENERIC;

    private Map<String, String> agencies = Map.of();
    private DuckDbGtfsFeed feed;
    private String activeFilterCol;
    private String activeFilterVal;
    private long queryGeneration;
    private boolean suppressTabEvent;
    private boolean restoringWidths;

    public GtfsRawTablesPanel() {
        super(new BorderLayout(6, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        controls.add(new JLabel(tr("Search:")));
        controls.add(searchField);
        JButton loadBtn = new JButton(trc("verb: run the query, button", "Query"));
        loadBtn.addActionListener(e -> runQueryAsync());
        searchField.addActionListener(e -> runQueryAsync());
        controls.add(loadBtn);
        clearFilterBtn.setVisible(false);
        clearFilterBtn.addActionListener(e -> {
            activeFilterCol = null;
            activeFilterVal = null;
            updateFilterBadge();
            runQueryAsync();
        });
        controls.add(filterBadge);
        controls.add(clearFilterBtn);
        hideNoRouteRefBox.setVisible(false);
        // the query leaves them out, so that the limit counts only the stops that are shown
        hideNoRouteRefBox.addActionListener(e -> runQueryAsync());
        controls.add(hideNoRouteRefBox);
        onlyDiffsBox.setVisible(false);
        onlyDiffsBox.addActionListener(e -> applyColumnFilters());
        controls.add(onlyDiffsBox);
        matchStopBtn.setVisible(false);
        matchStopBtn.addActionListener(e -> {
            if (table.getSelectedRow() >= 0) {
                matchAndZoomStop(table.convertRowIndexToModel(table.getSelectedRow()));
            }
        });
        controls.add(matchStopBtn);
        nameRulesBtn.setVisible(false);
        nameRulesBtn.addActionListener(e -> openNameRulesForSelectedStop());
        controls.add(nameRulesBtn);

        tableTabs.addChangeListener(e -> {
            if (suppressTabEvent) {
                return;
            }
            activeFilterCol = null;
            activeFilterVal = null;
            updateFilterBadge();
            runQueryAsync();
        });

        JPanel top = new JPanel(new BorderLayout(4, 4));
        top.add(tableTabs, BorderLayout.NORTH);
        top.add(controls, BorderLayout.SOUTH);

        table.setRowSorter(rowSorter);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(22);
        table.getColumnModel().addColumnModelListener(new TableColumnModelListener() {
            @Override
            public void columnAdded(TableColumnModelEvent e) {
            }

            @Override
            public void columnRemoved(TableColumnModelEvent e) {
            }

            @Override
            public void columnMoved(TableColumnModelEvent e) {
            }

            @Override
            public void columnSelectionChanged(ListSelectionEvent e) {
            }

            @Override
            public void columnMarginChanged(ChangeEvent e) {
                if (!restoringWidths) {
                    saveAndSyncColumnWidths();
                }
            }
        });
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
        setFeed(feed, Map.of());
    }

    /**
     * Shows the tables of a feed.
     *
     * @param feed the feed, or null for none
     * @param agencies the names of its agencies, by agency_id
     */
    void setFeed(DuckDbGtfsFeed feed, Map<String, String> agencies) {
        this.agencies = agencies;
        this.feed = feed;
        this.activeFilterCol = null;
        this.activeFilterVal = null;
        this.queryGeneration++;
        updateFilterBadge();
        tableModel.setResult(new RawTableResult(List.of(), List.of()));
        rebuildColumnFilters(List.of());

        suppressTabEvent = true;
        try {
            tableTabs.removeAll();
            if (feed != null) {
                for (String t : feed.listAvailableTables()) {
                    tableTabs.addTab(t, new JPanel());
                }
            }
        } finally {
            suppressTabEvent = false;
        }
        if (tableTabs.getTabCount() > 0) {
            tableTabs.setSelectedIndex(0);
            runQueryAsync();
        } else {
            statusLabel.setText(tr("Load a GTFS feed to browse raw tables."));
        }
    }

    private String selectedTableName() {
        int idx = tableTabs.getSelectedIndex();
        return idx >= 0 ? tableTabs.getTitleAt(idx) : null;
    }

    private void handleDoubleClick(int modelRow) {
        String currentTable = selectedTableName();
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
        int targetIdx = -1;
        for (int i = 0; i < tableTabs.getTabCount(); i++) {
            if (targetTable.equals(tableTabs.getTitleAt(i))) {
                targetIdx = i;
                break;
            }
        }
        if (targetIdx < 0) {
            return;
        }
        suppressTabEvent = true;
        try {
            tableTabs.setSelectedIndex(targetIdx);
        } finally {
            suppressTabEvent = false;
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
        String tbl = selectedTableName();
        if (feedSnap == null || tbl == null) {
            return;
        }
        final long myGen = ++queryGeneration;
        final String fCol = activeFilterCol;
        final String fVal = activeFilterVal;
        final String q = searchField.getText();
        final boolean onlyWithRouteRef = hideNoRouteRefBox.isSelected();
        final GtfsOperatorProfile profileSnap = profileSupplier.get();
        statusLabel.setText(tr("Querying {0}...", tbl));

        new SwingWorker<RawTableResult, Void>() {
            @Override
            protected RawTableResult doInBackground() throws Exception {
                RawTableResult res = feedSnap.queryRawTable(tbl, fCol, fVal, q, ROW_LIMIT, profileSnap, onlyWithRouteRef);
                if ("stops".equals(tbl)) {
                    return enrichStopsWithOsm(res, profileSnap);
                }
                return res;
            }

            @Override
            protected void done() {
                if (myGen != queryGeneration) {
                    return;
                }
                try {
                    RawTableResult res = get();
                    tableModel.setResult(res);
                    restoreColumnWidths(tbl, res.getColumns());
                    rebuildColumnFilters(res.getColumns());
                    boolean isStops = "stops".equals(tbl);
                    hideNoRouteRefBox.setVisible(isStops);
                    onlyDiffsBox.setVisible(isStops);
                    matchStopBtn.setVisible(isStops);
                    nameRulesBtn.setVisible(isStops);
                    applyColumnFilters();
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    /** Says how many rows can be seen: the filters hide some of those that the query returned. */
    private void showRowCount() {
        int shown = table.getRowCount();
        statusLabel.setText(trn("{0}: {1} row shown (limit {2}). Double-click routes/trips/stop_times to drill down, or stops to match in OSM.",
            "{0}: {1} rows shown (limit {2}). Double-click routes/trips/stop_times to drill down, or stops to match in OSM.", shown,
            selectedTableName(), shown, ROW_LIMIT));
    }

    /**
     * Returns the stops in the rows of the stops table by stop_id, to find their platforms together. Stations and
     * entrances are left out, as they have no platform of their own.
     */
    static Map<String, GtfsStop> stopsOf(RawTableResult res) {
        List<String> cols = res.getColumns();
        Map<String, GtfsStop> stops = new LinkedHashMap<>();
        for (List<String> row : res.getRows()) {
            UnaryOperator<String> value = column -> {
                int i = cols.indexOf(column);
                return i >= 0 && i < row.size() && row.get(i) != null ? row.get(i) : "";
            };
            String type = value.apply("location_type").trim();
            if (type.isEmpty() || "0".equals(type)) {
                stops.put(value.apply("stop_id"), new GtfsStop(value.apply("stop_id"), value.apply("stop_code"),
                    value.apply("stop_name"), parseDoubleOrNaN(value.apply("stop_lat")),
                    parseDoubleOrNaN(value.apply("stop_lon")), value.apply("zone_id")));
            }
        }
        return stops;
    }

    private RawTableResult enrichStopsWithOsm(RawTableResult res, GtfsOperatorProfile profile) {
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        DataSet ds = activeLayer != null ? activeLayer.getDataSet() : null;
        if (res.getRows().isEmpty()) {
            return res;
        }
        if (ds == null) {
            int lines = res.getColumns().indexOf("route_ref");
            return lines < 0 ? res : new RawTableResult(res.getColumns(), res.getRows().stream().map(row -> {
                List<String> shown = new ArrayList<>(row);
                shown.set(lines, RouteRefs.of("", row.get(lines), profile).value());
                return shown;
            }).toList());
        }
        List<String> cols = new ArrayList<>(res.getColumns());
        int idIdx = cols.indexOf("stop_id");
        int codeIdx = cols.indexOf("stop_code");
        int nameIdx = cols.indexOf("stop_name");
        int routeRefIdx = cols.indexOf("route_ref");
        int latIdx = cols.indexOf("stop_lat");
        int lonIdx = cols.indexOf("stop_lon");
        int zoneIdx = cols.indexOf("zone_id");

        int insertNameAt = nameIdx >= 0 ? nameIdx + 1 : cols.size();
        cols.add(insertNameAt, "osm_name");
        int insertRefAt = routeRefIdx >= 0
            ? (routeRefIdx >= insertNameAt ? routeRefIdx + 2 : routeRefIdx + 1)
            : cols.size();
        cols.add(insertRefAt, "osm_route_ref");

        Map<String, List<OsmPrimitive>> platformsByRef;
        String routeRefKey = profile.getStopRouteRefKey();

        List<List<String>> enrichedRows = new ArrayList<>(res.getRows().size());
        ds.getReadLock().lock();
        try {
            platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(ds, profile);
            Map<String, GtfsStop> stops = stopsOf(res);
            for (List<String> row : res.getRows()) {
                List<String> newRow = new ArrayList<>(row);
                String sid = idIdx >= 0 && idIdx < row.size() ? row.get(idIdx) : "";
                String scode = codeIdx >= 0 && codeIdx < row.size() ? row.get(codeIdx) : "";
                String sname = nameIdx >= 0 && nameIdx < row.size() ? row.get(nameIdx) : "";
                String szone = zoneIdx >= 0 && zoneIdx < row.size() ? row.get(zoneIdx) : "";
                double lat = latIdx >= 0 && latIdx < row.size() ? parseDoubleOrNaN(row.get(latIdx)) : Double.NaN;
                double lon = lonIdx >= 0 && lonIdx < row.size() ? parseDoubleOrNaN(row.get(lonIdx)) : Double.NaN;

                OsmPrimitive matched = GtfsOsmIntegrator.findMatchingPlatform(
                    new GtfsStop(sid, scode, sname, lat, lon, szone), platformsByRef, ds, profile, stops);
                String osmName = "";
                String osmRouteRef = "";
                if (matched != null) {
                    OsmPrimitive stop = matched;
                    String n = profile.getStopOperatorNameKeys().stream().map(stop::get)
                        .filter(v -> v != null && !v.isBlank()).findFirst().orElse(matched.get("name"));
                    osmName = n == null ? "" : n.trim();

                    String rr = matched.get(routeRefKey);
                    if (rr == null || rr.isBlank()) {
                        rr = matched.get("route_ref");
                    }
                    osmRouteRef = rr == null ? "" : rr.trim();
                }
                if (routeRefIdx >= 0 && !row.get(routeRefIdx).isEmpty()) {
                    RouteRefs.Result lines = RouteRefs.of(osmRouteRef, row.get(routeRefIdx), profile);
                    newRow.set(routeRefIdx, lines.sameLines() ? osmRouteRef : lines.value());
                }
                newRow.add(insertNameAt, osmName);
                newRow.add(insertRefAt, osmRouteRef);
                enrichedRows.add(newRow);
            }
        } finally {
            ds.getReadLock().unlock();
        }
        return new RawTableResult(cols, enrichedRows);
    }

    private void restoreColumnWidths(String tableName, List<String> columns) {
        restoringWidths = true;
        try {
            for (int c = 0; c < table.getColumnCount() && c < columns.size(); c++) {
                int w = Math.max(40, Config.getPref().getInt(PREF_COL_WIDTH_PREFIX + tableName + "." + columns.get(c), 140));
                TableColumn col = table.getColumnModel().getColumn(c);
                col.setPreferredWidth(w);
                col.setWidth(w);
            }
        } finally {
            restoringWidths = false;
        }
    }

    private void saveAndSyncColumnWidths() {
        String tbl = selectedTableName();
        for (int c = 0; c < table.getColumnCount(); c++) {
            TableColumn col = table.getColumnModel().getColumn(c);
            int w = col.getWidth();
            if (w > 0) {
                if (tbl != null) {
                    Config.getPref().putInt(PREF_COL_WIDTH_PREFIX + tbl + "." + tableModel.getColumnName(c), w);
                }
                if (c < columnFilterFields.size()) {
                    JTextField tf = columnFilterFields.get(c);
                    tf.setPreferredSize(new Dimension(w, 22));
                    tf.setMaximumSize(new Dimension(w, 22));
                    tf.setMinimumSize(new Dimension(w, 22));
                }
            }
        }
        filterRowPanel.revalidate();
        filterRowPanel.repaint();
    }

    private void rebuildColumnFilters(List<String> columns) {
        // a new query of the same table keeps what is filled in
        List<String> texts = columns.equals(filteredColumns)
            ? columnFilterFields.stream().map(JTextField::getText).toList() : List.of();
        filteredColumns = List.copyOf(columns);
        filterRowPanel.removeAll();
        columnFilterFields.clear();
        rowSorter.setRowFilter(null);
        for (int c = 0; c < columns.size(); c++) {
            int w = c < table.getColumnCount() ? table.getColumnModel().getColumn(c).getPreferredWidth() : 140;
            JTextField tf = new JTextField(c < texts.size() ? texts.get(c) : "");
            tf.setPreferredSize(new Dimension(w, 22));
            tf.setMaximumSize(new Dimension(w, 22));
            tf.setMinimumSize(new Dimension(w, 22));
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
        if ("stops".equals(selectedTableName()) && onlyDiffsBox.isSelected()) {
            int gtfsNameCol = tableModel.findColumn("stop_name");
            int gtfsRefCol = tableModel.findColumn("route_ref");
            int osmNameCol = tableModel.findColumn("osm_name");
            int osmRefCol = tableModel.findColumn("osm_route_ref");
            GtfsOperatorProfile profile = profileSupplier.get();
            if (osmNameCol >= 0 && osmRefCol >= 0) {
                filters.add(new RowFilter<>() {
                    @Override
                    public boolean include(Entry<? extends RawTableModel, ? extends Integer> entry) {
                        String osmN = strVal(entry.getValue(osmNameCol));
                        String osmR = strVal(entry.getValue(osmRefCol));
                        if (osmN.isEmpty() && osmR.isEmpty()) {
                            return false;
                        }
                        String rawN = gtfsNameCol >= 0 ? strVal(entry.getValue(gtfsNameCol)) : "";
                        String normN = profile.normalizeStopName(rawN);
                        String gtfsR = gtfsRefCol >= 0 ? strVal(entry.getValue(gtfsRefCol)) : "";
                        return (!normN.isEmpty() && !osmN.equals(normN)) || (!gtfsR.isEmpty() && !osmR.equals(gtfsR));
                    }
                });
            }
        }
        rowSorter.setRowFilter(filters.isEmpty() ? null : RowFilter.andFilter(filters));
        showRowCount();
    }

    private static String strVal(Object v) {
        return v == null ? "" : v.toString().trim();
    }

    private void openNameRulesForSelectedStop() {
        List<String> samples = new ArrayList<>();
        if (table.getSelectedRow() >= 0) {
            String raw = cellValue(table.convertRowIndexToModel(table.getSelectedRow()), "stop_name");
            if (!raw.isEmpty()) {
                samples.add(raw);
            }
        }
        GtfsOperatorProfile profile = profileSupplier.get();
        GtfsProfileEditorDialog editor = new GtfsProfileEditorDialog(
            SwingUtilities.getWindowAncestor(this), profile, samples,
            GtfsOperatorProfile.GENERIC.getId().equals(profile.getId()) ? Map.of() : agencies);
        editor.setVisible(true);
        if (editor.isSavedOrReset() && SwingUtilities.getWindowAncestor(this) instanceof GtfsBrowserDialog browser) {
            browser.reloadProfiles(editor.getSelectedProfileId());
        }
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
        OsmPrimitive matched = GtfsOsmIntegrator.findMatchingPlatform(gtfsStop, platformsByRef, ds, profile,
            stopsOf(tableModel.contents()));

        if (matched == null) {
            if (gtfsCoor != null && MainApplication.isDisplayingMapView()) {
                double d = 0.0020; // ~200 m slightly zoomed out
                MainApplication.getMap().mapView.zoomTo(new Bounds(
                    gtfsCoor.lat() - d, gtfsCoor.lon() - d, gtfsCoor.lat() + d, gtfsCoor.lon() + d));
            }
            int create = JOptionPane.showConfirmDialog(this,
                tr("No matching OSM stop found for ''{0}'' ({1}).\nCreate a new node for it here?",
                    gtfsName.isEmpty() ? stopId : gtfsName, stopId),
                tr("Stop Not Found in OSM"), JOptionPane.YES_NO_OPTION);
            if (create == JOptionPane.YES_OPTION && gtfsCoor != null) {
                Node n = GtfsOsmIntegrator.newStopNode(gtfsStop, "", profile, gtfsRouteRef);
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
        boolean nameConflict = !gtfsName.isEmpty() && !GtfsModels.singleSpaced(osmName).equals(gtfsName);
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

        RawTableResult contents() {
            return new RawTableResult(columns, rows);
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
