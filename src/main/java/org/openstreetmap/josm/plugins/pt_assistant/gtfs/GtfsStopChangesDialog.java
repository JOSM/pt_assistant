// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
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

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.AnalysisResult;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.ChangeKind;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.JosmJump;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheProvisioner;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmStopBboxFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.ReportJump;
import org.openstreetmap.josm.plugins.pt_assistant.utils.LastColumnFill;
import org.openstreetmap.josm.tools.Logging;

/**
 * Modeless dialog listing stops with GTFS-vs-OSM changes ({@code name}, {@code name:<Op>},
 * {@code route_ref:<Op>}/{@code route_ref}, {@code ref:<Op>}/{@code ref}), redundant {@code name:<Op>} removals,
 * disappeared stops, and possible ref-change candidates, backed by the persistent {@link OsmCacheDb}.
 */
public final class GtfsStopChangesDialog extends JDialog {

    private static final DateTimeFormatter DATE_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    /** The narrowest the Notes column gets when it fills the rest of the table's width. */
    private static final int NOTES_MIN_WIDTH = 260;

    private static final Color BG_TAG = new Color(220, 252, 231);
    private static final Color BG_DISAPPEARED = new Color(254, 226, 226);
    private static final Color BG_REF_LIKELY = new Color(254, 243, 199);
    private static final Color BG_REF_POSSIBLE = new Color(255, 247, 237);
    private static final Color BG_AMBIGUOUS = new Color(243, 244, 246);

    private final String feedId;
    private final DuckDbGtfsFeed feed;
    private final GtfsOperatorProfile profile;
    private BBox activeBbox;

    private final JLabel headerInfoLabel = new JLabel();
    private final JLabel statusLabel = new JLabel(" ");
    /** The step of the running task ("Step 2 of 3: ..."), and how far that step is. */
    private final JProgressBar stepBar = new JProgressBar();
    private final JProgressBar detailBar = new JProgressBar();
    private final JPanel progressPanel = new JPanel(new GridLayout(2, 1, 0, 2));
    private final JButton downloadBtn = new JButton(tr("Download / Refresh Stops (Overpass)…"));
    private final JButton recomputeBtn = new JButton(tr("Recompute"));
    private final JButton showBtn = new JButton(tr("Show in JOSM"));
    private final JButton applyBtn = new JButton(tr("Provision & Apply Selected"));

    private final JCheckBox filterNameBox = new JCheckBox(tr("name"), true);
    private final JCheckBox filterRouteRefBox = new JCheckBox(tr("route_ref"), true);
    private final JCheckBox filterRefBox = new JCheckBox(tr("ref"), true);
    private final JCheckBox filterDisappearedBox = new JCheckBox(tr("Disappeared"), true);
    private final JCheckBox filterRefChangeBox = new JCheckBox(tr("Possible ref change"), true);
    private final JTextField searchField = new JTextField(18);

    private final StopChangesTableModel tableModel = new StopChangesTableModel();
    private final JTable table = new JTable(tableModel) {
        @Override
        public String getToolTipText(MouseEvent e) {
            // a mapper who keeps a stop the feed dropped says why in its note
            int viewRow = rowAtPoint(e.getPoint());
            if (viewRow >= 0) {
                String note = tableModel.rows.get(convertRowIndexToModel(viewRow)).osmStop().tags().get("note");
                if (note != null && !note.isBlank()) {
                    return tr("note: {0}", note.trim());
                }
            }
            return super.getToolTipText(e);
        }
    };

    private List<StopChangeRow> allRows = List.of();
    private final AtomicBoolean activeCancel = new AtomicBoolean(false);
    /** Counts analysis requests, so that only the latest one shows its result. Used on the EDT only. */
    private int analysisGeneration;
    /** The error of the last Overpass download, or null if it succeeded. Used on the EDT only. */
    private String downloadError;

    public GtfsStopChangesDialog(
        Window owner,
        String feedId,
        DuckDbGtfsFeed feed,
        GtfsOperatorProfile profile,
        BBox initialBbox
    ) {
        super(owner, tr("GTFS Stop Changes — {0}", profile != null ? profile.getName() : feedId),
            ModalityType.MODELESS);
        this.feedId = feedId;
        this.feed = feed;
        this.profile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        this.activeBbox = initialBbox;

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
        filterBar.add(new JLabel(tr("Filter changes:")));
        filterBar.add(filterNameBox);
        filterBar.add(filterRouteRefBox);
        filterBar.add(filterRefBox);
        filterBar.add(filterDisappearedBox);
        filterBar.add(filterRefChangeBox);
        filterBar.add(new JLabel(tr("Search:")));
        filterBar.add(searchField);
        northPanel.add(filterBar);

        add(northPanel, BorderLayout.NORTH);

        // by category of issue, then by name; a click on a header sorts by that column (distance, ref, ...)
        table.setRowSorter(new StopChangesSorter(tableModel, i -> tableModel.rows.get(i)));
        table.getTableHeader().setToolTipText(tr("Click a column header to sort by it"));
        table.setRowHeight(22);
        table.setDefaultRenderer(Object.class, new ChangeCellRenderer());
        // the widths a mapper settled on in the dialog; Notes, the last column, fills the rest (LastColumnFill)
        int[] widths = {127, 88, 75, 117, 136, 75, 75, 28, 29, 75, NOTES_MIN_WIDTH};
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        table.setToolTipText(tr("Double-click a row to select and zoom to the stop in JOSM"));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.rowAtPoint(e.getPoint()) >= 0) {
                    showSelectedRow();
                }
            }
        });
        table.getSelectionModel().addListSelectionListener(e -> updateButtonStates());
        JScrollPane tableScroll = new JScrollPane(table);
        LastColumnFill.install(table, tableScroll, NOTES_MIN_WIDTH);
        add(tableScroll, BorderLayout.CENTER);

        JPanel bottomBar = new JPanel(new BorderLayout(8, 4));
        bottomBar.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));
        bottomBar.add(statusLabel, BorderLayout.CENTER);
        stepBar.setStringPainted(true);
        detailBar.setStringPainted(true);
        progressPanel.add(stepBar);
        progressPanel.add(detailBar);
        progressPanel.setVisible(false);
        bottomBar.add(progressPanel, BorderLayout.NORTH);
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

        filterNameBox.addActionListener(e -> applyFilters());
        filterRouteRefBox.addActionListener(e -> applyFilters());
        filterRefBox.addActionListener(e -> applyFilters());
        filterDisappearedBox.addActionListener(e -> applyFilters());
        filterRefChangeBox.addActionListener(e -> applyFilters());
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

        setPreferredSize(new Dimension(1220, 580));
        pack();
        setLocationRelativeTo(owner);

        // On open: check whether we have a bbox and cached stops; if not, ask permission first
        SwingUtilities.invokeLater(this::initializeOnOpen);
    }

    private void initializeOnOpen() {
        if (activeBbox == null) {
            requestDownloadOrSelectBbox();
            return;
        }
        try {
            OsmCacheDb.StopBboxFetch cached = OsmCacheDb.latestCoveringStopBboxFetch(activeBbox);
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
                tr("Stop Changes"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        StopBboxDownloadDialog.Choice choice = StopBboxDownloadDialog.showDialog(this, options);
        if (choice.action() == StopBboxDownloadDialog.Action.CANCEL || choice.bbox() == null) {
            return;
        }
        activeBbox = choice.bbox();
        if (choice.action() == StopBboxDownloadDialog.Action.USE_CACHE) {
            recomputeAsync();
            return;
        }
        // User explicitly granted permission to download from Overpass
        downloadBtn.setEnabled(false);
        recomputeBtn.setEnabled(false);
        activeCancel.set(false);
        downloadError = null;
        statusLabel.setText(tr("Downloading stops for bbox from Overpass…"));
        // Overpass sends nothing until the query is done: no way to tell how far it is
        showStep(0, 0, tr("Downloading the stops from Overpass"));
        showDetail(tr("Waiting for Overpass"), 0, 0);
        OsmCacheUpdater.submit(() -> {
            OsmStopBboxFetcher.FetchResult res = OsmStopBboxFetcher.downloadAndCache(
                activeBbox, activeCancel,
                msg -> SwingUtilities.invokeLater(() -> {
                    statusLabel.setText(msg);
                    showDetail(msg, 0, 0);
                }));
            SwingUtilities.invokeLater(() -> {
                progressPanel.setVisible(false);
                downloadBtn.setEnabled(true);
                recomputeBtn.setEnabled(true);
                downloadError = res.error();
                recomputeAsync();
            });
        });
    }

    private void recomputeAsync() {
        if (activeBbox == null) {
            return;
        }
        final BBox bbox = activeBbox;
        final int generation = ++analysisGeneration;
        recomputeBtn.setEnabled(false);
        statusLabel.setText(tr("Computing GTFS stop metadata and comparing with cached OSM stops…"));
        final StepProgress progress = progressFor(generation);
        new SwingWorker<AnalysisResult, Void>() {
            private OsmCacheDb.StopBboxFetch snapshot;

            @Override
            protected AnalysisResult doInBackground() throws Exception {
                final int steps = 3;
                // Ensure GTFS stops are in OsmCacheDb
                progress.step(1, steps, tr("GTFS stops in the cache"));
                progress.detail(tr("Checking"), 0, 0);
                if (OsmCacheDb.feedBBox(feedId) == null) {
                    progress.detail(tr("Copying the stops of the GTFS feed"), 0, 0);
                    OsmCacheDb.syncGtfsStops(feedId, feed, profile);
                }
                // keyed by the profile's settings: after an edit of the profile it is computed again
                String metaKey = GtfsStopChangeAnalyzer.metaProfileKey(profile);
                // Enrich the GTFS stops that the analysis compares (the box plus a margin) missing metadata
                progress.step(2, steps, tr("GTFS stop metadata"));
                progress.detail(tr("Checking"), 0, 0);
                List<String> needingMeta = OsmCacheDb.gtfsStopIdsNeedingMetaInBbox(feedId, metaKey,
                    GtfsStopChangeAnalyzer.gtfsSearchBox(bbox));
                if (needingMeta.isEmpty()) {
                    progress.detail(tr("Up to date"), 0, 0);
                } else {
                    progress.step(2, steps, trn("GTFS stop metadata for {0} stop",
                        "GTFS stop metadata for {0} stops", needingMeta.size(), needingMeta.size()));
                    List<OsmCacheDb.GtfsStopMetaRow> meta = feed.loadStopEnrichment(needingMeta, profile, progress);
                    progress.detail(tr("Saving"), 0, 0);
                    OsmCacheDb.upsertGtfsStopMeta(feedId, metaKey, meta);
                }
                progress.step(3, steps, tr("Comparing with the cached OSM stops"));
                snapshot = OsmCacheDb.latestCoveringStopBboxFetch(bbox);
                return GtfsStopChangeAnalyzer.analyzeFromCache(feedId, profile, bbox,
                    GtfsStopChangeAnalyzer.DEFAULT_REF_CHANGE_MAX_METERS, progress);
            }

            @Override
            protected void done() {
                if (generation != analysisGeneration) {
                    // a newer request owns the table and the buttons
                    return;
                }
                progressPanel.setVisible(false);
                recomputeBtn.setEnabled(true);
                try {
                    AnalysisResult res = get();
                    allRows = res.rows();
                    updateHeaderInfo(snapshot);
                    applyFilters();
                    String summary = trn("Scanned {0} cached OSM stop against {1} GTFS stops.",
                        "Scanned {0} cached OSM stops against {1} GTFS stops.",
                        res.osmStopsScanned(), res.osmStopsScanned(), res.gtfsStopsScanned())
                        + " " + trn("{0} change flagged.", "{0} changes flagged.", allRows.size(), allRows.size());
                    statusLabel.setText(withDownloadError(summary));
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(withDownloadError(tr("Analysis failed: {0}", e.getMessage())));
                }
            }
        }.execute();
    }

    /**
     * Returns a {@link StepProgress} that shows on the two progress bars, for as long as analysis request
     * {@code generation} is the latest one.
     */
    private StepProgress progressFor(int generation) {
        return new StepProgress() {
            @Override
            public void step(int index, int count, String label) {
                SwingUtilities.invokeLater(() -> {
                    if (generation == analysisGeneration) {
                        showStep(index, count, label);
                    }
                });
            }

            @Override
            public void detail(String text, int done, int total) {
                SwingUtilities.invokeLater(() -> {
                    if (generation == analysisGeneration) {
                        showDetail(text, done, total);
                    }
                });
            }
        };
    }

    /** Shows step {@code index} of {@code count} on the upper bar; with a count of 0 or less, a moving bar. */
    private void showStep(int index, int count, String label) {
        progressPanel.setVisible(true);
        stepBar.setIndeterminate(count <= 0);
        if (count > 0) {
            stepBar.setMaximum(count);
            stepBar.setValue(index - 1);
            stepBar.setString(tr("Step {0} of {1}: {2}", index, count, label));
        } else {
            stepBar.setString(label);
        }
        showDetail(" ", 0, 0);
    }

    /** Shows the progress within the step on the lower bar; with a total of 0 or less, a moving bar. */
    private void showDetail(String text, int done, int total) {
        progressPanel.setVisible(true);
        detailBar.setIndeterminate(total <= 0);
        if (total > 0) {
            detailBar.setMaximum(total);
            detailBar.setValue(done);
            // done counts the parts finished: the part being worked on is the next one
            detailBar.setString(tr("{0} (part {1} of {2})", text, Math.min(done + 1, total), total));
        } else {
            detailBar.setString(text);
        }
    }

    /** Appends the error of the last Overpass download, if it failed, so that it stays visible. */
    private String withDownloadError(String status) {
        if (downloadError == null) {
            return status;
        }
        return status + " " + tr("The Overpass download failed ({0}): the list uses the cached stops, updated only for the tiles that were downloaded before the failure.",
            downloadError);
    }

    private void updateHeaderInfo(OsmCacheDb.StopBboxFetch cached) {
        String target = profile.getStopUpdateTarget().key();
        if (cached != null) {
            headerInfoLabel.setText(tr("Cache snapshot: {0} ({1} stops) | Target: {2}",
                DATE_FMT.format(cached.fetchedAt()), cached.stopCount(), target));
        } else {
            headerInfoLabel.setText(tr("Using cached stops (no full bbox snapshot recorded) | Target: {0}", target));
        }
    }

    private void applyFilters() {
        boolean wantName = filterNameBox.isSelected();
        boolean wantRouteRef = filterRouteRefBox.isSelected();
        boolean wantRef = filterRefBox.isSelected();
        boolean wantDisappeared = filterDisappearedBox.isSelected();
        boolean wantRefChange = filterRefChangeBox.isSelected();
        String q = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);

        List<StopChangeRow> filtered = new ArrayList<>();
        for (StopChangeRow r : allRows) {
            boolean matchesType = switch (r.kind()) {
                case TAG_CHANGE -> (wantName && (r.nameChanged() || r.removeRedundantOpName()))
                    || (wantRouteRef && r.routeRefChanged())
                    || (wantRef && r.refChanged());
                case DISAPPEARED -> wantDisappeared;
                case LIKELY_REF_CHANGE, POSSIBLE_REF_CHANGE, AMBIGUOUS_TWO_STOPS -> wantRefChange || wantRef;
            };
            if (!matchesType) {
                continue;
            }
            if (!q.isEmpty() && !matchesQuery(r, q)) {
                continue;
            }
            filtered.add(r);
        }
        tableModel.setRows(filtered, profile.getStopOperatorNameKey(), profile.getStopRouteRefKey());
        renameHeaders();
        updateButtonStates();
        if (!allRows.isEmpty()) {
            statusLabel.setText(trn("Showing {0} of {1} flagged stop", "Showing {0} of {1} flagged stops",
                allRows.size(), filtered.size(), allRows.size()));
        }
    }

    private static boolean matchesQuery(StopChangeRow r, String q) {
        return contains(r.osmName(), q)
            || contains(r.proposedName(), q)
            || contains(r.osmOpName(), q)
            || contains(r.osmRef(), q)
            || contains(r.proposedRef(), q)
            || contains(r.osmRouteRef(), q)
            || contains(r.proposedRouteRef(), q)
            || contains(r.note(), q)
            || String.valueOf(r.osmStop().osmId()).contains(q);
    }

    private static boolean contains(String text, String q) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(q);
    }

    private List<StopChangeRow> getSelectedRows() {
        int[] viewRows = table.getSelectedRows();
        List<StopChangeRow> out = new ArrayList<>(viewRows.length);
        for (int vr : viewRows) {
            int mr = table.convertRowIndexToModel(vr);
            if (mr >= 0 && mr < tableModel.rows.size()) {
                out.add(tableModel.rows.get(mr));
            }
        }
        return out;
    }

    private void updateButtonStates() {
        List<StopChangeRow> sel = getSelectedRows();
        showBtn.setEnabled(!sel.isEmpty());
        applyBtn.setEnabled(sel.stream().anyMatch(StopChangeRow::hasTagEdits));
    }

    private void showSelectedRow() {
        List<StopChangeRow> sel = getSelectedRows();
        if (sel.isEmpty()) {
            return;
        }
        StopChangeRow row = sel.get(0);
        JosmJump.show(
            ReportJump.of(List.of("osm_type", "osm_id"),
                List.of(row.osmStop().osmType(), String.valueOf(row.osmStop().osmId()))),
            statusLabel::setText);
    }

    private void applySelectedRows() {
        List<StopChangeRow> sel = getSelectedRows().stream().filter(StopChangeRow::hasTagEdits).toList();
        if (sel.isEmpty()) {
            return;
        }
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null) {
            DataSet ds = new DataSet();
            layer = new OsmDataLayer(ds, tr("GTFS Stop Updates"), null);
            MainApplication.getLayerManager().addLayer(layer);
            MainApplication.getLayerManager().setActiveLayer(layer);
        }
        final OsmDataLayer targetLayer = layer;
        final DataSet ds = targetLayer.getDataSet();

        Set<ObjRef> refsToProvision = new LinkedHashSet<>();
        for (StopChangeRow r : sel) {
            refsToProvision.add(r.osmStop().objRef());
        }

        applyBtn.setEnabled(false);
        statusLabel.setText(tr("Provisioning selected stops from cache and applying tag updates…"));
        new SwingWorker<List<OsmCacheDb.CachedObject>, Void>() {
            @Override
            protected List<OsmCacheDb.CachedObject> doInBackground() throws Exception {
                return OsmCacheDb.collectStopsByRef(refsToProvision);
            }

            @Override
            protected void done() {
                try {
                    List<OsmCacheDb.CachedObject> cached = get();
                    OsmCacheProvisioner.provision(ds, cached);
                    GtfsStopTagUpdater.UpdatePlan plan = GtfsStopTagUpdater.buildUpdate(ds, sel, profile);
                    List<String> messages = new ArrayList<>();
                    if (plan.command() != null) {
                        UndoRedoHandler.getInstance().add(plan.command());
                        // Select the updated primitives so the user can inspect/upload immediately
                        ds.setSelected(plan.command().getParticipatingPrimitives());
                        messages.add(trn("Applied tag updates to {0} stop.",
                            "Applied tag updates to {0} stops.", plan.stopsChanged(), plan.stopsChanged()));
                    }
                    if (plan.stopsOutdated() > 0) {
                        messages.add(trn(
                            "Skipped {0} stop whose tags in the layer differ from the cached copy that the list was made from; check it by hand.",
                            "Skipped {0} stops whose tags in the layer differ from the cached copy that the list was made from; check them by hand.",
                            plan.stopsOutdated(), plan.stopsOutdated()));
                    }
                    if (plan.stopsConflicting() > 0) {
                        messages.add(trn(
                            "Skipped {0} stop for which the selected rows propose different values.",
                            "Skipped {0} stops for which the selected rows propose different values.",
                            plan.stopsConflicting(), plan.stopsConflicting()));
                    }
                    if (messages.isEmpty()) {
                        messages.add(tr("Selected stops already match the proposed tags."));
                    }
                    statusLabel.setText(String.join(" ", messages));
                    // the changed stops, and the skipped ones that need a look by hand
                    List<OsmPrimitive> stops = new ArrayList<>();
                    for (ObjRef ref : refsToProvision) {
                        OsmPrimitive p = ds.getPrimitiveById(new SimplePrimitiveId(ref.id(),
                            "w".equals(ref.type()) ? OsmPrimitiveType.WAY : OsmPrimitiveType.NODE));
                        if (p != null) {
                            stops.add(p);
                        }
                    }
                    // where the GTFS feed puts these stops, as a reference next to the imagery
                    GtfsStopPositionLayer.show(sel);
                    GtfsStopFollowUp.offerLater(targetLayer, stops);
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Failed to apply updates: {0}", e.getMessage()));
                } finally {
                    updateButtonStates();
                }
            }
        }.execute();
    }

    @Override
    public void dispose() {
        activeCancel.set(true);
        super.dispose();
    }

    /** Gives the columns the headers of the model, which name the profile's keys, keeping their widths. */
    private void renameHeaders() {
        for (int i = 0; i < table.getColumnCount(); i++) {
            TableColumn column = table.getColumnModel().getColumn(i);
            column.setHeaderValue(tableModel.getColumnName(column.getModelIndex()));
        }
        table.getTableHeader().repaint();
    }

    private static final class StopChangesTableModel extends AbstractTableModel {
        private List<StopChangeRow> rows = List.of();
        private String opNameCol = "name:<Op>";
        private String routeRefCol = "route_ref";

        /**
         * Shows {@code rows}. The headers of the profile's keys are renamed by the dialog
         * ({@link GtfsStopChangesDialog#renameHeaders}), not by a structure change, which would rebuild the columns
         * and lose their widths.
         */
        void setRows(List<StopChangeRow> rows, String opNameKey, String routeRefKey) {
            this.rows = rows;
            this.opNameCol = (opNameKey == null || opNameKey.isEmpty()) ? "name:<Op>" : opNameKey;
            this.routeRefCol = (routeRefKey == null || routeRefKey.isEmpty()) ? "route_ref" : routeRefKey;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 11;
        }

        @Override
        public String getColumnName(int col) {
            return switch (col) {
                case 0 -> tr("Status");
                case 1 -> tr("Kind");
                case 2 -> tr("OSM ID");
                case 3 -> tr("Ref (OSM → GTFS)");
                case 4 -> tr("name (OSM → GTFS)");
                case 5 -> opNameCol;
                case 6 -> routeRefCol;
                case 7 -> tr("Dist (m)");
                case 8 -> tr("Dir Δ°");
                case 9 -> tr("route_ref %");
                default -> tr("Notes");
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            StopChangeRow r = rows.get(row);
            return switch (col) {
                case 0 -> formatKind(r.kind());
                case 1 -> r.osmStop().kind() + " (" + r.osmStop().osmType() + ")";
                case 2 -> r.osmStop().osmType() + r.osmStop().osmId();
                case 3 -> formatDiff(r.osmRef(), r.proposedRef(), r.refChanged());
                case 4 -> formatDiff(r.osmName(), r.proposedName(), !r.osmName().equals(r.proposedName()));
                case 5 -> r.removeRedundantOpName()
                    ? r.osmOpName() + " → [remove]"
                    : formatDiff(r.osmOpName(), r.proposedOpName(), !r.osmOpName().equals(r.proposedOpName()));
                case 6 -> formatDiff(r.osmRouteRef(), r.proposedRouteRef(), r.routeRefChanged());
                case 7 -> Double.isFinite(r.distanceMeters()) ? Math.round(r.distanceMeters()) : "";
                case 8 -> Double.isFinite(r.bearingDiffDeg()) ? Math.round(r.bearingDiffDeg()) + "°" : "";
                case 9 -> Double.isFinite(r.routeRefOverlap()) ? Math.round(r.routeRefOverlap() * 100) + "%" : "";
                default -> r.note();
            };
        }

        private static String formatKind(ChangeKind k) {
            return switch (k) {
                case TAG_CHANGE -> tr("Tag change");
                case DISAPPEARED -> tr("Disappeared");
                case LIKELY_REF_CHANGE -> tr("Likely ref change");
                case POSSIBLE_REF_CHANGE -> tr("Possible ref change");
                case AMBIGUOUS_TWO_STOPS -> tr("2 stops? (ambiguous)");
            };
        }

        private static String formatDiff(String oldVal, String newVal, boolean changed) {
            String a = oldVal == null ? "" : oldVal;
            String b = newVal == null ? "" : newVal;
            if (!changed || a.equals(b)) {
                return a;
            }
            return (a.isEmpty() ? "∅" : a) + " → " + (b.isEmpty() ? "∅" : b);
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
                    StopChangeRow r = tableModel.rows.get(mr);
                    setBackground(switch (r.kind()) {
                        case TAG_CHANGE -> column == 0 ? BG_TAG : Color.WHITE;
                        case DISAPPEARED -> BG_DISAPPEARED;
                        case LIKELY_REF_CHANGE -> BG_REF_LIKELY;
                        case POSSIBLE_REF_CHANGE -> BG_REF_POSSIBLE;
                        case AMBIGUOUS_TWO_STOPS -> BG_AMBIGUOUS;
                    });
                } else {
                    setBackground(Color.WHITE);
                }
            }
            return this;
        }
    }
}
