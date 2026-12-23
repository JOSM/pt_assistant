// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.sql.SQLException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.AnalysisResult;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.ChangeKind;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.TripChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.JosmJump;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheProvisioner;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmRouteBboxFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.ReportJump;
import org.openstreetmap.josm.tools.Logging;

/**
 * Modeless dialog listing GTFS-vs-OSM trip/route changes ({@code Stops changed}, {@code Tags changed},
 * {@code Sub-variants changed}, {@code Disappeared}, {@code Unmapped GTFS}, {@code Ambiguous}) backed by the
 * persistent {@link OsmCacheDb}. Temporary GTFS variants are hidden by default.
 */
public final class GtfsTripChangesDialog extends JDialog {

    private static final DateTimeFormatter DATE_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private static final Color BG_STOPS = new Color(254, 243, 199);
    private static final Color BG_TAGS = new Color(220, 252, 231);
    private static final Color BG_SUBS = new Color(219, 234, 254);
    private static final Color BG_DISAPPEARED = new Color(254, 226, 226);
    private static final Color BG_UNMAPPED = new Color(255, 247, 237);
    private static final Color BG_AMBIGUOUS = new Color(243, 244, 246);

    private final String feedId;
    private final DuckDbGtfsFeed feed;
    private final GtfsOperatorProfile profile;
    private BBox activeBbox;

    private final JLabel headerInfoLabel = new JLabel();
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton downloadBtn = new JButton(tr("Download / Refresh Routes (Overpass)…"));
    private final JButton recomputeBtn = new JButton(tr("Recompute"));
    private final JButton showBtn = new JButton(tr("Show in JOSM"));
    private final JButton applyBtn = new JButton(tr("Provision & Apply Selected Tags"));

    private final JCheckBox filterStopsBox = new JCheckBox(tr("Stops changed"), true);
    private final JCheckBox filterTagsBox = new JCheckBox(tr("Tags changed"), true);
    private final JCheckBox filterSubsBox = new JCheckBox(tr("Sub-variants"), true);
    private final JCheckBox filterDisappearedBox = new JCheckBox(tr("Disappeared"), true);
    private final JCheckBox filterUnmappedBox = new JCheckBox(tr("Unmapped GTFS"), true);
    private final JCheckBox filterAmbiguousBox = new JCheckBox(tr("Ambiguous"), true);
    private final JCheckBox showTemporaryBox = new JCheckBox(tr("Show temporary variants"), false);
    private final JTextField searchField = new JTextField(16);

    private final TripChangesTableModel tableModel = new TripChangesTableModel();
    private final JTable table = new JTable(tableModel);

    private List<TripChangeRow> allRows = List.of();
    private int hiddenTemporaryCount;
    private final AtomicBoolean activeCancel = new AtomicBoolean(false);
    private final AtomicLong recomputeSeq = new AtomicLong();

    /** The OSM route values that the routes of the feed can have. */
    private final java.util.Set<String> modes;

    public GtfsTripChangesDialog(
        Window owner,
        String feedId,
        DuckDbGtfsFeed feed,
        GtfsOperatorProfile profile,
        BBox initialBbox,
        java.util.Set<String> modes
    ) {
        super(owner, tr("GTFS Trip / Route Changes — {0}", profile != null ? profile.getName() : feedId),
            ModalityType.MODELESS);
        this.feedId = feedId;
        this.feed = feed;
        this.profile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        this.activeBbox = initialBbox;
        this.modes = java.util.Set.copyOf(modes);

        setLayout(new BorderLayout(6, 6));

        JPanel northPanel = new JPanel();
        northPanel.setLayout(new BoxLayout(northPanel, BoxLayout.Y_AXIS));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        topBar.add(downloadBtn);
        topBar.add(recomputeBtn);
        topBar.add(headerInfoLabel);
        northPanel.add(topBar);

        JPanel filterBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        filterBar.setBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, new Color(220, 220, 220)));
        filterBar.add(new JLabel(tr("Filter:")));
        filterBar.add(filterStopsBox);
        filterBar.add(filterTagsBox);
        filterBar.add(filterSubsBox);
        filterBar.add(filterDisappearedBox);
        filterBar.add(filterUnmappedBox);
        filterBar.add(filterAmbiguousBox);
        filterBar.add(showTemporaryBox);
        filterBar.add(new JLabel(tr("Search:")));
        filterBar.add(searchField);
        northPanel.add(filterBar);

        add(northPanel, BorderLayout.NORTH);

        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(22);
        table.setDefaultRenderer(Object.class, new ChangeCellRenderer());
        int[] widths = {135, 65, 100, 145, 250, 95, 115, 85, 280};
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        table.setToolTipText(tr("Double-click a row to select and zoom to the route (or start stop) in JOSM"));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.rowAtPoint(e.getPoint()) >= 0) {
                    showSelectedRow();
                }
            }
        });
        table.getSelectionModel().addListSelectionListener(e -> updateButtonStates());
        add(new JScrollPane(table), BorderLayout.CENTER);

        JPanel bottomBar = new JPanel(new BorderLayout(8, 4));
        bottomBar.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));
        bottomBar.add(statusLabel, BorderLayout.CENTER);
        JPanel actionButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        showBtn.setEnabled(false);
        applyBtn.setEnabled(false);
        actionButtons.add(showBtn);
        actionButtons.add(applyBtn);
        bottomBar.add(actionButtons, BorderLayout.EAST);
        add(bottomBar, BorderLayout.SOUTH);

        downloadBtn.addActionListener(e -> requestDownloadOrSelectBbox());
        recomputeBtn.addActionListener(e -> recomputeAsync());
        showBtn.addActionListener(e -> showSelectedRow());
        applyBtn.addActionListener(e -> applySelectedRows());

        filterStopsBox.addActionListener(e -> applyFilters());
        filterTagsBox.addActionListener(e -> applyFilters());
        filterSubsBox.addActionListener(e -> applyFilters());
        filterDisappearedBox.addActionListener(e -> applyFilters());
        filterUnmappedBox.addActionListener(e -> applyFilters());
        filterAmbiguousBox.addActionListener(e -> applyFilters());
        showTemporaryBox.addActionListener(e -> applyFilters());
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyFilters();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyFilters();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyFilters();
            }
        });

        setPreferredSize(new Dimension(1260, 580));
        pack();
        setLocationRelativeTo(owner);

        SwingUtilities.invokeLater(this::initializeOnOpen);
    }

    private void initializeOnOpen() {
        if (activeBbox == null) {
            requestDownloadOrSelectBbox();
            return;
        }
        try {
            OsmCacheDb.RouteBboxFetch cached = OsmCacheDb.latestCoveringRouteBboxFetch(activeBbox, modes);
            updateHeaderInfo(cached);
            if (cached == null) {
                requestDownloadOrSelectBbox();
            } else {
                recomputeAsync();
            }
        } catch (SQLException e) {
            Logging.warn(e);
            recomputeAsync();
        }
    }

    private List<StopBboxDownloadDialog.BBoxOption> buildBboxOptions() {
        List<StopBboxDownloadDialog.BBoxOption> options = new ArrayList<>();
        if (MainApplication.isDisplayingMapView()) {
            Bounds view = MainApplication.getMap().mapView.getRealBounds();
            if (view != null && !view.isCollapsed()) {
                options.add(new StopBboxDownloadDialog.BBoxOption(
                    tr("Current JOSM map view"),
                    new BBox(view.getMinLat(), view.getMinLon(), view.getMaxLat(), view.getMaxLon())));
            }
        }
        OsmDataLayer edit = MainApplication.getLayerManager().getEditLayer();
        if (edit != null && edit.getDataSet() != null) {
            Bounds b = edit.getDataSet().getDataSourceBounds().stream()
                .reduce((a, c) -> {
                    Bounds merged = new Bounds(a);
                    merged.extend(c);
                    return merged;
                }).orElse(null);
            if (b != null && !b.isCollapsed()) {
                options.add(new StopBboxDownloadDialog.BBoxOption(
                    tr("Active edit layer bounds"),
                    new BBox(b.getMinLat(), b.getMinLon(), b.getMaxLat(), b.getMaxLon())));
            }
        }
        try {
            BBox feedBox = OsmCacheDb.feedBBox(feedId);
            if (feedBox != null) {
                options.add(new StopBboxDownloadDialog.BBoxOption(
                    tr("Full GTFS feed bbox"), feedBox));
            }
        } catch (SQLException e) {
            Logging.warn(e);
        }
        if (options.isEmpty() && activeBbox != null) {
            options.add(new StopBboxDownloadDialog.BBoxOption(tr("Current bbox"), activeBbox));
        }
        return options;
    }

    private void requestDownloadOrSelectBbox() {
        List<StopBboxDownloadDialog.BBoxOption> options = buildBboxOptions();
        if (options.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                tr("No bounding box is available. Open a map view or load a GTFS feed first."),
                tr("Trip / Route Changes"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        StopBboxDownloadDialog.Choice choice = RouteBboxDownloadDialog.showDialog(this, options, modes);
        if (choice.action() == StopBboxDownloadDialog.Action.CANCEL || choice.bbox() == null) {
            return;
        }
        if (!choice.bbox().equals(activeBbox)) {
            // the rows and a running analysis are for the old box: drop them, so they cannot be applied
            recomputeSeq.incrementAndGet();
            recomputeBtn.setEnabled(true);
            allRows = List.of();
            hiddenTemporaryCount = 0;
            applyFilters();
        }
        activeBbox = choice.bbox();
        if (choice.action() == StopBboxDownloadDialog.Action.USE_CACHE) {
            recomputeAsync();
            return;
        }
        downloadBtn.setEnabled(false);
        recomputeBtn.setEnabled(false);
        activeCancel.set(false);
        statusLabel.setText(tr("Downloading routes for bbox from Overpass…"));
        OsmCacheUpdater.submit(() -> {
            OsmRouteBboxFetcher.FetchResult res = OsmRouteBboxFetcher.downloadAndCache(
                activeBbox, activeCancel,
                msg -> SwingUtilities.invokeLater(() -> statusLabel.setText(msg)));
            SwingUtilities.invokeLater(() -> {
                downloadBtn.setEnabled(true);
                recomputeBtn.setEnabled(true);
                if (res.error() != null) {
                    statusLabel.setText(tr("Overpass download error: {0}", res.error()));
                    return;
                }
                if (!res.cancelled()) {
                    recomputeAsync();
                }
            });
        });
    }

    private void recomputeAsync() {
        if (activeBbox == null) {
            return;
        }
        final BBox bbox = activeBbox;
        final long gen = recomputeSeq.incrementAndGet();
        recomputeBtn.setEnabled(false);
        statusLabel.setText(tr("Matching cached OSM routes against GTFS variants…"));
        new SwingWorker<AnalysisResult, Void>() {
            private OsmCacheDb.RouteBboxFetch snapshot;

            @Override
            protected AnalysisResult doInBackground() throws Exception {
                if (OsmCacheDb.feedBBox(feedId) == null) {
                    OsmCacheDb.syncGtfsStops(feedId, feed, profile);
                }
                snapshot = OsmCacheDb.latestCoveringRouteBboxFetch(bbox, modes);
                return GtfsTripChangeAnalyzer.analyzeFromCache(feedId, feed, profile, bbox);
            }

            @Override
            protected void done() {
                if (gen != recomputeSeq.get()) {
                    return;
                }
                recomputeBtn.setEnabled(true);
                try {
                    AnalysisResult res = get();
                    allRows = res.rows();
                    hiddenTemporaryCount = res.temporaryVariantsHidden();
                    updateHeaderInfo(snapshot);
                    applyFilters();
                    long saved = allRows.stream().map(TripChangeRow::osmRoute)
                        .filter(o -> o != null && o.isSaved()).map(OsmCacheDb.CachedRouteRow::osmId).distinct().count();
                    String summary = trn("Scanned {0} cached OSM route.", "Scanned {0} cached OSM routes.",
                        res.osmRoutesScanned(), res.osmRoutesScanned())
                        + (saved == 0 ? "" : " " + trn("{0} of them was edited and saved in a file, but not uploaded.",
                            "{0} of them were edited and saved in files, but not uploaded.", saved, saved))
                        + " " + trn("{0} GTFS variant.", "{0} GTFS variants.",
                        res.gtfsVariantsScanned(), res.gtfsVariantsScanned());
                    if (hiddenTemporaryCount > 0 && !showTemporaryBox.isSelected()) {
                        summary += " " + trn("{0} temporary variant hidden.", "{0} temporary variants hidden.",
                            hiddenTemporaryCount, hiddenTemporaryCount);
                    }
                    statusLabel.setText(summary);
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Analysis failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    private void updateHeaderInfo(OsmCacheDb.RouteBboxFetch cached) {
        if (cached != null) {
            headerInfoLabel.setText(trn("Cache snapshot: {0} ({1} route)",
                "Cache snapshot: {0} ({1} routes)",
                cached.routeCount(), DATE_FMT.format(cached.fetchedAt()), cached.routeCount()));
        } else {
            headerInfoLabel.setText(tr("Using cached routes (no full bbox snapshot recorded)"));
        }
    }

    private void applyFilters() {
        boolean wantStops = filterStopsBox.isSelected();
        boolean wantTags = filterTagsBox.isSelected();
        boolean wantSubs = filterSubsBox.isSelected();
        boolean wantDisappeared = filterDisappearedBox.isSelected();
        boolean wantUnmapped = filterUnmappedBox.isSelected();
        boolean wantAmbiguous = filterAmbiguousBox.isSelected();
        boolean showTemp = showTemporaryBox.isSelected();
        String q = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);

        List<TripChangeRow> filtered = new ArrayList<>();
        for (TripChangeRow r : allRows) {
            if (r.temporary() && !showTemp) {
                continue;
            }
            boolean matchesType = switch (r.kind()) {
                case STOPS_CHANGED -> wantStops;
                case TAGS_CHANGED -> wantTags;
                case SUBVARIANTS_CHANGED -> wantSubs;
                case DISAPPEARED_ROUTE -> wantDisappeared;
                case UNMAPPED_VARIANT -> wantUnmapped;
                case AMBIGUOUS -> wantAmbiguous;
            };
            if (!matchesType) {
                continue;
            }
            if (!q.isEmpty() && !matchesQuery(r, q)) {
                continue;
            }
            filtered.add(r);
        }
        tableModel.setRows(filtered);
        updateButtonStates();
    }

    /**
     * Returns how the table names an OSM route: its id, and for a route that was edited and saved in a file but not
     * uploaded, that file; a new one has no id outside the file.
     */
    static String osmLabel(OsmCacheDb.CachedRouteRow route) {
        if (route == null) {
            return "";
        }
        if (!route.isSaved()) {
            return "r" + route.osmId();
        }
        String file = new java.io.File(route.savedIn()).getName();
        return route.osmId() > 0 ? tr("r{0} (not uploaded, saved in {1})", String.valueOf(route.osmId()), file)
            : tr("new (not uploaded, saved in {0})", file);
    }

    /** Returns the relation of a route saved in a file if it is in the edit layer, edited as saved; else null. */
    private static OsmPrimitive savedRelationInEditLayer(OsmCacheDb.CachedRouteRow route) {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null || route.osmId() <= 0) {
            // a new route's id belongs to its file: another new relation of this session can have it too
            return null;
        }
        OsmPrimitive p = layer.getDataSet().getPrimitiveById(route.osmId(), OsmPrimitiveType.RELATION);
        return p != null && p.isModified() && !p.isDeleted() ? p : null;
    }

    private static boolean matchesQuery(TripChangeRow r, String q) {
        return contains(r.lineRef(), q)
            || contains(r.fromTo(), q)
            || contains(r.note(), q)
            || (r.osmRoute() != null && (contains(osmLabel(r.osmRoute()), q)
                || contains(r.osmRoute().name(), q)))
            || (r.gtfsVariant() != null && contains(r.gtfsVariant().variantKey(), q));
    }

    private static boolean contains(String text, String q) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(q);
    }

    private List<TripChangeRow> getSelectedRows() {
        int[] viewRows = table.getSelectedRows();
        List<TripChangeRow> out = new ArrayList<>(viewRows.length);
        for (int vr : viewRows) {
            int mr = table.convertRowIndexToModel(vr);
            if (mr >= 0 && mr < tableModel.rows.size()) {
                out.add(tableModel.rows.get(mr));
            }
        }
        return out;
    }

    private void updateButtonStates() {
        List<TripChangeRow> sel = getSelectedRows();
        showBtn.setEnabled(!sel.isEmpty());
        applyBtn.setEnabled(sel.stream().anyMatch(TripChangeRow::hasTagEdits));
    }

    private void showSelectedRow() {
        List<TripChangeRow> sel = getSelectedRows();
        if (sel.isEmpty()) {
            return;
        }
        TripChangeRow row = sel.get(0);
        if (row.osmRoute() != null && row.osmRoute().isSaved() && savedRelationInEditLayer(row.osmRoute()) == null) {
            // showing it would download the server copy, which is not what the row is about
            statusLabel.setText(tr("This route was edited and saved in {0}, but not uploaded: open that file to see it.",
                row.osmRoute().savedIn()));
        } else if (row.osmRoute() != null) {
            JosmJump.show(
                ReportJump.of(List.of("osm_type", "osm_id"),
                    List.of("r", String.valueOf(row.osmRoute().osmId()))),
                statusLabel::setText);
        } else if (row.gtfsVariant() != null && !row.gtfsVariant().stops().isEmpty()) {
            String firstStopId = row.gtfsVariant().stops().get(0).stopId();
            JosmJump.show(
                ReportJump.of(List.of("feed_id", "stop_id"), List.of(feedId, firstStopId)),
                statusLabel::setText);
        }
    }

    private void applySelectedRows() {
        List<TripChangeRow> withEdits = getSelectedRows().stream().filter(TripChangeRow::hasTagEdits).toList();
        // a route saved in a file but not uploaded can only be updated in that file's layer, as it was saved
        List<TripChangeRow> sel = withEdits.stream()
            .filter(r -> !r.osmRoute().isSaved() || savedRelationInEditLayer(r.osmRoute()) != null).toList();
        int notOpen = withEdits.size() - sel.size();
        if (sel.isEmpty()) {
            if (notOpen > 0) {
                statusLabel.setText(trn("The route was edited and saved in a file, but not uploaded: open that file "
                    + "to update it.", "The routes were edited and saved in files, but not uploaded: open those files "
                    + "to update them.", notOpen));
            }
            return;
        }
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null) {
            DataSet ds = new DataSet();
            layer = new OsmDataLayer(ds, tr("GTFS Route Updates"), null);
            MainApplication.getLayerManager().addLayer(layer);
            MainApplication.getLayerManager().setActiveLayer(layer);
        }
        final DataSet ds = layer.getDataSet();
        Set<Long> routeIds = new LinkedHashSet<>();
        Set<Long> toProvision = new LinkedHashSet<>();
        for (TripChangeRow r : sel) {
            routeIds.add(r.osmRoute().osmId());
            if (!r.osmRoute().isSaved()) {
                // the cache only has the server copy of a saved route; the layer has it as saved
                toProvision.add(r.osmRoute().osmId());
            }
        }

        String notOpenMessage = notOpen == 0 ? "" : " " + trn("{0} route edited and saved in a file, but not uploaded, "
            + "was left alone: open its file to update it.", "{0} routes edited and saved in files, but not uploaded, "
            + "were left alone: open their files to update them.", notOpen, notOpen);
        applyBtn.setEnabled(false);
        statusLabel.setText(tr("Provisioning selected routes from cache and applying tag updates…"));
        new SwingWorker<List<OsmCacheDb.CachedObject>, Void>() {
            @Override
            protected List<OsmCacheDb.CachedObject> doInBackground() throws Exception {
                return OsmCacheDb.collectRoutesByIds(toProvision);
            }

            @Override
            protected void done() {
                try {
                    List<OsmCacheDb.CachedObject> cached = get();
                    OsmCacheProvisioner.provision(ds, cached);
                    GtfsTripTagUpdater.BuildResult res = GtfsTripTagUpdater.buildUpdateCommand(ds, sel);
                    if (res.command() != null) {
                        UndoRedoHandler.getInstance().add(res.command());
                        List<OsmPrimitive> updated = new ArrayList<>();
                        for (Long id : routeIds) {
                            OsmPrimitive p = ds.getPrimitiveById(id, OsmPrimitiveType.RELATION);
                            if (p != null) {
                                updated.add(p);
                            }
                        }
                        ds.setSelected(updated);
                        String msg = trn("Applied tag updates to {0} route relation.",
                            "Applied tag updates to {0} route relations.", res.updatedCount(), res.updatedCount());
                        statusLabel.setText(msg + skippedMessage(res) + notOpenMessage);
                    } else if (res.skippedStale() > 0 || res.skippedConflict() > 0) {
                        statusLabel.setText((skippedMessage(res) + notOpenMessage).trim());
                    } else {
                        statusLabel.setText(tr("Selected routes already match the proposed tags.") + notOpenMessage);
                    }
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Failed to apply updates: {0}", e.getMessage()));
                } finally {
                    updateButtonStates();
                }
            }
        }.execute();
    }

    /** Returns the routes that applying left alone and why, with a leading space; empty if none. */
    private static String skippedMessage(GtfsTripTagUpdater.BuildResult res) {
        StringBuilder sb = new StringBuilder();
        if (res.skippedStale() > 0) {
            sb.append(' ').append(trn("{0} route skipped because its tags changed in the layer.",
                "{0} routes skipped because their tags changed in the layer.",
                res.skippedStale(), res.skippedStale()));
        }
        if (res.skippedConflict() > 0) {
            sb.append(' ').append(trn("{0} route skipped because the selected rows propose different values for it.",
                "{0} routes skipped because the selected rows propose different values for them.",
                res.skippedConflict(), res.skippedConflict()));
        }
        return sb.toString();
    }

    @Override
    public void dispose() {
        activeCancel.set(true);
        super.dispose();
    }

    private static final class TripChangesTableModel extends AbstractTableModel {
        private List<TripChangeRow> rows = List.of();

        void setRows(List<TripChangeRow> rows) {
            this.rows = rows;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 9;
        }

        @Override
        public String getColumnName(int col) {
            return switch (col) {
                case 0 -> tr("Status");
                case 1 -> tr("Line");
                case 2 -> tr("OSM Relation");
                case 3 -> tr("GTFS Variant");
                case 4 -> tr("From → To");
                case 5 -> tr("Stops (OSM/GTFS)");
                case 6 -> tr("Stop Diff");
                case 7 -> tr("Sub-variants");
                default -> tr("Notes");
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            TripChangeRow r = rows.get(row);
            return switch (col) {
                case 0 -> formatKind(r.kind(), r.temporary());
                case 1 -> r.lineRef();
                case 2 -> osmLabel(r.osmRoute());
                case 3 -> r.gtfsVariant() != null ? r.gtfsVariant().variantKey() : "";
                case 4 -> r.fromTo();
                case 5 -> r.osmStopCount() + " / " + r.gtfsStopCount();
                case 6 -> r.stopsChanged()
                    ? String.format(Locale.ROOT, "+%d / -%d / ~%d",
                        r.addedStops(), r.removedStops(), r.reorderedStops())
                    : "";
                case 7 -> r.coveredSubVariants().isEmpty() ? "" : String.valueOf(r.coveredSubVariants().size());
                default -> r.note();
            };
        }

        private static String formatKind(ChangeKind k, boolean temporary) {
            String base = switch (k) {
                case STOPS_CHANGED -> tr("Stops changed");
                case TAGS_CHANGED -> tr("Tags changed");
                case SUBVARIANTS_CHANGED -> tr("Sub-variants");
                case DISAPPEARED_ROUTE -> tr("Disappeared");
                case UNMAPPED_VARIANT -> tr("Unmapped GTFS");
                case AMBIGUOUS -> tr("Ambiguous");
            };
            return temporary ? base + " (" + tr("temp") + ")" : base;
        }
    }

    private final class ChangeCellRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
            JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column
        ) {
            super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
            if (!isSelected) {
                int mr = tbl.convertRowIndexToModel(row);
                if (mr >= 0 && mr < tableModel.rows.size()) {
                    TripChangeRow r = tableModel.rows.get(mr);
                    setBackground(switch (r.kind()) {
                        case STOPS_CHANGED -> BG_STOPS;
                        case TAGS_CHANGED -> column == 0 ? BG_TAGS : Color.WHITE;
                        case SUBVARIANTS_CHANGED -> column == 0 ? BG_SUBS : Color.WHITE;
                        case DISAPPEARED_ROUTE -> BG_DISAPPEARED;
                        case UNMAPPED_VARIANT -> BG_UNMAPPED;
                        case AMBIGUOUS -> BG_AMBIGUOUS;
                    });
                } else {
                    setBackground(Color.WHITE);
                }
            }
            return this;
        }
    }
}
