// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.ScheduleCategory;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsScheduleHeatmapPanel.ScheduleCardData;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopAligner.AlignedGroup;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * Interactive GTFS Browser dialog powered by DuckDB ({@code duckdb-geoparquet} plugin).
 * Lets mappers browse routes, inspect variants &amp; {@code opening_hours}, load GTFS shapes
 * as JOSM GPX layers, and create/update OSM PTv2 route relations in the active edit layer.
 */
public class GtfsBrowserDialog extends JFrame {

    private static final String PREF_LAST_DIR = "pt_assistant.gtfs.last_dir";

    private final JTextField dirField = new JTextField(36);
    private final JTextField filterField = new JTextField(18);
    private final DefaultListModel<GtfsLine> lineListModel = new DefaultListModel<>();
    private final JList<GtfsLine> lineList = new JList<>(lineListModel);
    private final JCheckBox dropShorterBox = new JCheckBox(tr("Drop shorter sub-variants"), true);
    private final JCheckBox excludeUncommonBox = new JCheckBox(tr("Exclude uncommon / event routes"), false);
    private final JCheckBox createMissingStopsBox = new JCheckBox(tr("Create placeholder nodes for missing stops"), true);
    private List<GtfsOperatorProfile> availableProfiles = GtfsOperatorProfile.loadAllProfiles();
    private final JComboBox<GtfsOperatorProfile> profileCombo =
        new JComboBox<>(availableProfiles.toArray(new GtfsOperatorProfile[0]));
    private final JLabel statusLabel = new JLabel(tr("Select a GTFS Parquet folder, CSV folder, or .zip archive to begin."));

    private final VariantTableModel tableModel = new VariantTableModel();
    private final JTable variantTable = new JTable(tableModel);
    private final GtfsStopDiffPanel stopDiffPanel = new GtfsStopDiffPanel();
    private final GtfsScheduleHeatmapPanel scheduleHeatmapPanel = new GtfsScheduleHeatmapPanel();

    private DuckDbGtfsFeed currentFeed;
    private List<GtfsRoute> allRoutes = List.of();
    private List<GtfsLine> allLines = List.of();
    private Map<String, GtfsRoute> routeById = Map.of();
    private List<VariantRow> currentRows = List.of();
    private Map<String, GtfsStop> currentStops = Map.of();

    public GtfsBrowserDialog() {
        super(tr("GTFS Browser (DuckDB)"));
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(8, 8));

        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int w = Math.max(1200, (int) (screen.width * 0.92));
        int h = Math.max(750, (int) (screen.height * 0.90));
        setPreferredSize(new Dimension(w, h));

        add(buildTopPanel(), BorderLayout.NORTH);
        add(buildCenterPanel(), BorderLayout.CENTER);
        add(buildBottomPanel(), BorderLayout.SOUTH);

        String lastDir = Config.getPref().get(PREF_LAST_DIR, "");
        if (!lastDir.isBlank()) {
            dirField.setText(lastDir);
        }

        pack();
        setLocationRelativeTo(MainApplication.getMainFrame());
    }

    private JPanel buildTopPanel() {
        JPanel top = new JPanel(new BorderLayout(6, 6));
        top.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));

        JPanel dirRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        dirRow.add(new JLabel(tr("GTFS folder / .zip:")));
        dirRow.add(dirField);
        JButton browseBtn = new JButton(tr("Browse..."));
        browseBtn.addActionListener(e -> chooseDirectory());
        JButton loadBtn = new JButton(tr("Load Feed"));
        loadBtn.addActionListener(e -> loadFeedAsync());
        dirRow.add(browseBtn);
        dirRow.add(loadBtn);

        JPanel optsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        optsRow.add(new JLabel(tr("Operator profile:")));
        optsRow.add(profileCombo);
        JButton editProfileBtn = new JButton(tr("Edit Profile..."));
        editProfileBtn.addActionListener(e -> openProfileEditor());
        optsRow.add(editProfileBtn);
        optsRow.add(dropShorterBox);
        optsRow.add(excludeUncommonBox);
        optsRow.add(createMissingStopsBox);
        profileCombo.addActionListener(e -> {
            rebuildLines();
            applyTableFilter();
        });
        dropShorterBox.addActionListener(e -> loadSelectedRoutesAsync());
        excludeUncommonBox.addActionListener(e -> applyTableFilter());

        top.add(dirRow, BorderLayout.NORTH);
        top.add(optsRow, BorderLayout.SOUTH);
        return top;
    }

    private JSplitPane buildCenterPanel() {
        JPanel left = new JPanel(new BorderLayout(4, 4));
        left.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));

        JPanel filterPanel = new JPanel(new BorderLayout(4, 0));
        filterPanel.add(new JLabel(tr("Filter:")), BorderLayout.WEST);
        filterPanel.add(filterField, BorderLayout.CENTER);
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                refreshRouteList();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                refreshRouteList();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                refreshRouteList();
            }
        });
        left.add(filterPanel, BorderLayout.NORTH);

        lineList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        JButton inspectBtn = new JButton(tr("Inspect Selected Line(s)"));
        inspectBtn.addActionListener(e -> loadSelectedRoutesAsync());
        left.add(new JScrollPane(lineList), BorderLayout.CENTER);
        left.add(inspectBtn, BorderLayout.SOUTH);

        JPanel variantsTab = new JPanel(new BorderLayout(4, 4));
        variantTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        variantTable.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
        variantTable.setRowHeight(24);
        variantsTab.add(new JScrollPane(variantTable), BorderLayout.CENTER);

        JTabbedPane rightTabs = new JTabbedPane();
        rightTabs.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 8));
        rightTabs.addTab(tr("Variants"), variantsTab);
        rightTabs.addTab(tr("Stop Sequences (Diff)"), stopDiffPanel);
        rightTabs.addTab(tr("Schedules (7x24 Heatmap)"), scheduleHeatmapPanel);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, rightTabs);
        split.setDividerLocation(340);
        return split;
    }

    private JPanel buildBottomPanel() {
        JPanel bottom = new JPanel(new BorderLayout(6, 6));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton loadGpxBtn = new JButton(tr("Load Selected GPX Track(s)"));
        loadGpxBtn.addActionListener(e -> loadSelectedGpxAsync());

        JButton selectOsmBtn = new JButton(tr("Select Matched OSM Relation"));
        selectOsmBtn.addActionListener(e -> selectMatchedOsmRelations());

        JButton applyBtn = new JButton(tr("Create / Update OSM Line (route_master + routes)"));
        applyBtn.addActionListener(e -> applySelectedVariantsToOsm());

        JButton closeBtn = new JButton(tr("Close"));
        closeBtn.addActionListener(e -> dispose());

        buttons.add(loadGpxBtn);
        buttons.add(selectOsmBtn);
        buttons.add(applyBtn);
        buttons.add(closeBtn);

        bottom.add(statusLabel, BorderLayout.WEST);
        bottom.add(buttons, BorderLayout.EAST);
        return bottom;
    }

    private GtfsOperatorProfile selectedProfile() {
        GtfsOperatorProfile p = (GtfsOperatorProfile) profileCombo.getSelectedItem();
        return p != null ? p : GtfsOperatorProfile.GENERIC;
    }

    private void openProfileEditor() {
        List<String> samples = currentStops.values().stream()
            .map(GtfsStop::getStopName)
            .filter(s -> !s.isBlank())
            .distinct()
            .sorted()
            .collect(Collectors.toList());
        GtfsProfileEditorDialog editor = new GtfsProfileEditorDialog(this, selectedProfile(), samples);
        editor.setVisible(true);
        if (editor.isSavedOrReset()) {
            availableProfiles = GtfsOperatorProfile.loadAllProfiles();
            profileCombo.removeAllItems();
            GtfsOperatorProfile toSelect = null;
            for (GtfsOperatorProfile p : availableProfiles) {
                profileCombo.addItem(p);
                if (p.getId().equals(editor.getSelectedProfileId())) {
                    toSelect = p;
                }
            }
            if (toSelect != null) {
                profileCombo.setSelectedItem(toSelect);
            }
            applyTableFilter();
            statusLabel.setText(tr("Reloaded operator profile ''{0}''.", selectedProfile().getName()));
        }
    }

    private void chooseDirectory() {
        JFileChooser chooser = new JFileChooser(dirField.getText().isBlank() ? null : new File(dirField.getText()));
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        chooser.setFileFilter(new FileNameExtensionFilter(tr("GTFS ZIP archives or folders"), "zip"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            dirField.setText(chooser.getSelectedFile().getAbsolutePath());
            loadFeedAsync();
        }
    }

    private void loadFeedAsync() {
        String text = dirField.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        Path source = Path.of(text);
        Config.getPref().put(PREF_LAST_DIR, source.toAbsolutePath().toString());
        statusLabel.setText(tr("Loading GTFS feed from {0} (converting CSV/ZIP to Parquet cache if needed)...",
            source.getFileName()));

        new SwingWorker<List<GtfsRoute>, Void>() {
            @Override
            protected List<GtfsRoute> doInBackground() throws Exception {
                DuckDbGtfsFeed feed = DuckDbGtfsFeed.open(source);
                List<GtfsRoute> routes = feed.loadRoutes();
                currentFeed = feed;
                return routes;
            }

            @Override
            protected void done() {
                try {
                    allRoutes = get();
                    Map<String, GtfsRoute> map = new HashMap<>();
                    for (GtfsRoute r : allRoutes) {
                        map.put(r.getRouteId(), r);
                    }
                    routeById = map;
                    GtfsOperatorProfile detected = GtfsOperatorProfile.autoDetect(availableProfiles, allRoutes);
                    profileCombo.setSelectedItem(detected);
                    rebuildLines();
                    statusLabel.setText(tr("Loaded {0} lines ({1} GTFS routes, profile: {2}). Select line(s) and click Inspect.",
                        allLines.size(), allRoutes.size(), detected.getName()));
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Failed to load GTFS feed."));
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Could not load GTFS feed:\n{0}", e.getMessage()),
                        tr("GTFS Load Error"), JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void rebuildLines() {
        allLines = GtfsLine.groupRoutes(allRoutes, selectedProfile());
        refreshRouteList();
    }

    private void refreshRouteList() {
        String q = filterField.getText().trim().toLowerCase(Locale.ROOT);
        lineListModel.clear();
        for (GtfsLine line : allLines) {
            if (q.isEmpty() || line.getDisplayLabel().toLowerCase(Locale.ROOT).contains(q)) {
                lineListModel.addElement(line);
            }
        }
    }

    private void loadSelectedRoutesAsync() {
        List<GtfsLine> selected = lineList.getSelectedValuesList();
        if (currentFeed == null || selected.isEmpty()) {
            return;
        }
        List<String> routeIds = selected.stream()
            .flatMap(l -> l.getRouteIds().stream())
            .distinct()
            .collect(Collectors.toList());
        boolean dropShorter = dropShorterBox.isSelected();
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        DataSet activeDs = activeLayer != null ? activeLayer.getDataSet() : null;

        statusLabel.setText(tr("Analyzing stop patterns and schedules for {0} route(s)...", routeIds.size()));

        new SwingWorker<LoadedRouteData, Void>() {
            @Override
            protected LoadedRouteData doInBackground() throws Exception {
                List<GtfsVariant> variants = currentFeed.loadStopPatterns(routeIds, dropShorter, 1);
                Set<String> neededStops = new HashSet<>();
                for (GtfsVariant v : variants) {
                    neededStops.addAll(v.getStopIds());
                }
                Map<String, GtfsStop> stops = currentFeed.loadStops(neededStops);
                List<GtfsVariantSchedule> schedules = currentFeed.loadSchedules(routeIds, variants);

                List<Relation> osmRelations = GtfsOsmIntegrator.findCandidateRouteRelations(activeDs);
                Map<String, List<OsmPrimitive>> platformsByRef =
                    GtfsOsmIntegrator.indexPlatformsByRef(activeDs, selectedProfile());
                List<List<PlatformKey>> variantPlatforms = new ArrayList<>(variants.size());
                for (GtfsVariant v : variants) {
                    variantPlatforms.add(GtfsOsmIntegrator.resolveVariantPlatformKeys(v, stops, platformsByRef, activeDs));
                }
                int[] matches = GtfsRouteMatcher.matchRoutes(variants, variantPlatforms, osmRelations);

                List<VariantRow> rows = new ArrayList<>(variants.size());
                for (int i = 0; i < variants.size(); i++) {
                    GtfsVariant v = variants.get(i);
                    GtfsVariantSchedule sched = i < schedules.size() ? schedules.get(i) : null;
                    Relation matchedRel = matches[i] >= 0 ? osmRelations.get(matches[i]) : null;
                    rows.add(new VariantRow(i + 1, routeById.get(v.getRouteId()), v, sched, matchedRel));
                }
                return new LoadedRouteData(rows, stops);
            }

            @Override
            protected void done() {
                try {
                    LoadedRouteData data = get();
                    currentRows = data.rows;
                    currentStops = data.stops;
                    applyTableFilter();
                    long matchedCount = currentRows.stream().filter(r -> r.matchedRelation != null).count();
                    statusLabel.setText(tr("Found {0} variant(s) ({1} matched to active OSM layer).",
                        currentRows.size(), matchedCount));
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Failed to analyze routes."));
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Error analyzing GTFS routes:\n{0}", e.getMessage()),
                        tr("GTFS Analysis Error"), JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void applyTableFilter() {
        boolean excludeUncommon = excludeUncommonBox.isSelected();
        GtfsOperatorProfile profile = selectedProfile();
        List<VariantRow> visible = currentRows.stream()
            .filter(r -> !excludeUncommon || r.schedule == null || r.schedule.getCategory() != ScheduleCategory.UNCOMMON)
            .collect(Collectors.toList());
        tableModel.setRows(visible, currentStops, profile);
        autoSizeVariantTableColumns();

        // Update 7x24 Schedule Heatmap tab.
        List<ScheduleCardData> cards = new ArrayList<>(visible.size());
        for (VariantRow r : visible) {
            cards.add(new ScheduleCardData(r.number, tableModel.formatFromTo(r), r.schedule));
        }
        scheduleHeatmapPanel.setSchedules(cards);

        // Update Side-by-Side Stop Sequence Diff tab.
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        DataSet activeDs = activeLayer != null ? activeLayer.getDataSet() : null;
        Map<String, List<OsmPrimitive>> platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(activeDs, profile);
        List<GtfsVariant> visVariants = visible.stream().map(r -> r.variant).collect(Collectors.toList());
        List<Relation> visMatches = visible.stream().map(r -> r.matchedRelation).collect(Collectors.toList());
        List<AlignedGroup> groups = GtfsStopAligner.buildDirectionGroups(
            visVariants, routeById, currentStops, visMatches, platformsByRef, activeDs, profile);
        stopDiffPanel.setGroups(groups);
    }

    private void autoSizeVariantTableColumns() {
        int colCount = variantTable.getColumnCount();
        if (colCount == 0) {
            return;
        }
        // Narrow numeric/short columns: #, Stops, Trips, Dates, Interval, Duration, Distance (km).
        Set<Integer> narrowCols = Set.of(0, 2, 3, 4, 5, 6, 7);
        TableCellRenderer headerRenderer = variantTable.getTableHeader().getDefaultRenderer();
        for (int c = 0; c < colCount; c++) {
            TableColumn col = variantTable.getColumnModel().getColumn(c);
            Component hc = headerRenderer.getTableCellRendererComponent(
                variantTable, col.getHeaderValue(), false, false, -1, c);
            int width = hc.getPreferredSize().width + 16;

            int rowLimit = Math.min(variantTable.getRowCount(), 100);
            for (int r = 0; r < rowLimit; r++) {
                TableCellRenderer cr = variantTable.getCellRenderer(r, c);
                Component cc = variantTable.prepareRenderer(cr, r, c);
                width = Math.max(width, cc.getPreferredSize().width + 16);
            }

            if (narrowCols.contains(c)) {
                int clamped = Math.min(Math.max(width, 40), 75);
                col.setMinWidth(36);
                col.setPreferredWidth(clamped);
                col.setMaxWidth(85);
            } else {
                col.setMinWidth(100);
                col.setPreferredWidth(Math.min(Math.max(width, 140), 480));
                col.setMaxWidth(Integer.MAX_VALUE);
            }
        }
    }

    private List<VariantRow> getSelectedVariantRows() {
        int[] indices = variantTable.getSelectedRows();
        List<VariantRow> result = new ArrayList<>();
        for (int idx : indices) {
            result.add(tableModel.getRow(idx));
        }
        return result;
    }

    private void loadSelectedGpxAsync() {
        List<VariantRow> selected = getSelectedVariantRows();
        if (currentFeed == null || selected.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            return;
        }
        Set<String> shapeIds = selected.stream()
            .map(r -> r.variant.getShapeId())
            .filter(s -> !s.isEmpty())
            .collect(Collectors.toSet());
        if (shapeIds.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Selected variant(s) do not have a GTFS shape_id."));
            return;
        }
        statusLabel.setText(tr("Loading {0} GTFS shape(s) as GPX layer(s)...", shapeIds.size()));

        new SwingWorker<List<GpxLayer>, Void>() {
            @Override
            protected List<GpxLayer> doInBackground() throws Exception {
                Map<String, List<GtfsShapePoint>> shapes = currentFeed.loadShapes(shapeIds);
                List<GpxLayer> layers = new ArrayList<>();
                for (VariantRow r : selected) {
                    List<GtfsShapePoint> pts = shapes.get(r.variant.getShapeId());
                    if (pts == null || pts.size() < 2) {
                        continue;
                    }
                    String cmt = r.schedule != null && !r.schedule.getOpeningHours().isEmpty()
                        ? "opening_hours: " + r.schedule.getOpeningHours() : "";
                    layers.add(GtfsGpxBuilder.buildGpxLayer(r.route, r.variant, pts, currentStops, cmt));
                }
                return layers;
            }

            @Override
            protected void done() {
                try {
                    List<GpxLayer> layers = get();
                    for (GpxLayer layer : layers) {
                        MainApplication.getLayerManager().addLayer(layer);
                    }
                    statusLabel.setText(tr("Added {0} GPX layer(s) to JOSM.", layers.size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Could not load GTFS shapes:\n{0}", e.getMessage()),
                        tr("GPX Load Error"), JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void selectMatchedOsmRelations() {
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        if (activeLayer == null) {
            JOptionPane.showMessageDialog(this, tr("No active OSM edit layer."));
            return;
        }
        List<Relation> toSelect = getSelectedVariantRows().stream()
            .map(r -> r.matchedRelation)
            .filter(r -> r != null)
            .collect(Collectors.toList());
        if (toSelect.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("None of the selected variants have a matched OSM relation."));
            return;
        }
        activeLayer.getDataSet().setSelected(toSelect);
    }

    private void applySelectedVariantsToOsm() {
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        if (activeLayer == null) {
            JOptionPane.showMessageDialog(this, tr("Please open or create an OSM data layer first."));
            return;
        }
        List<VariantRow> selected = getSelectedVariantRows();
        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            return;
        }
        DataSet ds = activeLayer.getDataSet();
        boolean createMissing = createMissingStopsBox.isSelected();
        GtfsOperatorProfile profile = selectedProfile();

        Map<String, GtfsLine> lineByRouteId = new HashMap<>();
        for (GtfsLine line : allLines) {
            for (String rid : line.getRouteIds()) {
                lineByRouteId.put(rid, line);
            }
        }
        Map<GtfsLine, List<GtfsOsmIntegrator.VariantApplySpec>> specsByLine = new LinkedHashMap<>();
        for (VariantRow row : selected) {
            GtfsLine line = lineByRouteId.get(row.route.getRouteId());
            if (line == null) {
                line = GtfsLine.groupRoutes(List.of(row.route), profile).get(0);
            }
            specsByLine.computeIfAbsent(line, k -> new ArrayList<>())
                .add(new GtfsOsmIntegrator.VariantApplySpec(row.route, row.variant, row.schedule, row.matchedRelation));
        }

        List<String> colourChanges = new ArrayList<>();
        for (Map.Entry<GtfsLine, List<GtfsOsmIntegrator.VariantApplySpec>> entry : specsByLine.entrySet()) {
            GtfsOsmIntegrator.LineApplyResult res = GtfsOsmIntegrator.buildApplyLine(
                ds, entry.getKey(), entry.getValue(), currentStops, createMissing, profile);
            UndoRedoHandler.getInstance().add(res.getCommand());
            colourChanges.addAll(res.getColourChangeNotes());
        }
        if (!colourChanges.isEmpty()) {
            new Notification(tr("GTFS colour overrode existing OSM colour:\n{0}", String.join("\n", colourChanges)))
                .setIcon(JOptionPane.WARNING_MESSAGE)
                .show();
        }
        statusLabel.setText(tr("Applied {0} line(s) / {1} route variant(s) to active OSM layer (undoable).",
            specsByLine.size(), selected.size()));
        loadSelectedRoutesAsync();
    }

    private static final class LoadedRouteData {
        final List<VariantRow> rows;
        final Map<String, GtfsStop> stops;

        LoadedRouteData(List<VariantRow> rows, Map<String, GtfsStop> stops) {
            this.rows = rows;
            this.stops = stops;
        }
    }

    private static final class VariantRow {
        final int number;
        final GtfsRoute route;
        final GtfsVariant variant;
        final GtfsVariantSchedule schedule;
        final Relation matchedRelation;

        VariantRow(int number, GtfsRoute route, GtfsVariant variant, GtfsVariantSchedule schedule, Relation matchedRelation) {
            this.number = number;
            this.route = route;
            this.variant = variant;
            this.schedule = schedule;
            this.matchedRelation = matchedRelation;
        }
    }

    private static final class VariantTableModel extends AbstractTableModel {
        private static final String[] COLS = {
            "#", "From -> To", "Stops", "Trips", "Dates", "Interval", "Duration", "Dist (km)",
            "opening_hours", "Notes", "Matched OSM"
        };
        private List<VariantRow> rows = Collections.emptyList();
        private Map<String, GtfsStop> stops = Collections.emptyMap();
        private GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC;

        void setRows(List<VariantRow> rows, Map<String, GtfsStop> stops, GtfsOperatorProfile profile) {
            this.rows = rows;
            this.stops = stops;
            this.profile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
            fireTableDataChanged();
        }

        VariantRow getRow(int idx) {
            return rows.get(idx);
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLS[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            VariantRow r = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> r.number;
                case 1 -> formatFromTo(r);
                case 2 -> r.variant.getStopIds().size();
                case 3 -> r.variant.getTripCount();
                case 4 -> r.schedule != null ? r.schedule.getActiveDates() : 0;
                case 5 -> r.schedule != null ? r.schedule.getInterval() : "";
                case 6 -> r.schedule != null ? r.schedule.getDuration() : "";
                case 7 -> r.schedule != null ? r.schedule.getFormattedDistanceKm() : "";
                case 8 -> r.schedule != null ? r.schedule.getOpeningHours() : "";
                case 9 -> r.schedule != null ? String.join("; ", r.schedule.getNotes()) : "";
                case 10 -> formatMatch(r.matchedRelation);
                default -> "";
            };
        }

        private String formatFromTo(VariantRow r) {
            List<String> ids = r.variant.getStopIds();
            if (ids.isEmpty()) {
                return r.variant.getHeadsign();
            }
            GtfsStop first = stops.get(ids.get(0));
            GtfsStop last = stops.get(ids.get(ids.size() - 1));
            String from = first != null ? profile.normalizeStopName(first.getStopName()) : ids.get(0);
            String to = last != null ? profile.normalizeStopName(last.getStopName()) : ids.get(ids.size() - 1);
            return from + " -> " + to;
        }

        private String formatMatch(Relation rel) {
            if (rel == null) {
                return tr("new");
            }
            String name = rel.get("name");
            return rel.getUniqueId() + (name != null ? " (" + name + ")" : "");
        }
    }
}
