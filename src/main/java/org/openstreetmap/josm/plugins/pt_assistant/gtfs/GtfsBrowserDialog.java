// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trc;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.gpx.GpxConstants;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.editor.MemberLoader;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.ScheduleCategory;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsScheduleHeatmapPanel.ScheduleCardData;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsServiceTimelinePanel.TimelineRowData;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopAligner.AlignedGroup;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheGtfsSync;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheProvisioner;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheReportDialog;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheSeeder;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheStatus;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmStopBboxFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.StopAreaCreator;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

/**
 * Interactive GTFS Browser dialog powered by DuckDB ({@code duckdb-geoparquet} plugin).
 * Lets mappers browse routes, inspect variants &amp; {@code opening_hours}, load GTFS shapes
 * as JOSM GPX layers, and create/update OSM PTv2 route relations in the active edit layer.
 */
public class GtfsBrowserDialog extends JFrame {

    static final String PREF_LAST_DIR = "pt_assistant.gtfs.last_dir";
    /** The feeds, by id and by file, for which the download of their area was proposed. */
    private static final String PREF_AREA_OFFERED = "pt_assistant.gtfs.area_download_offered";
    /** The feeds, by id, by file and by agencies, for which the setup was proposed. */
    private static final String PREF_SETUP_OFFERED = "pt_assistant.gtfs.feed_setup_offered";
    /** How long to wait for the OSM stops before the setup starts without them. */
    private static final int SURVEY_SECONDS = 60;
    private static final String PREF_LAST_FILTER = "pt_assistant.gtfs.last_filter";

    private final JTextField dirField = new JTextField(36);
    private final JTextField filterField = new JTextField(18);
    private final DefaultMutableTreeNode lineTreeRoot = new DefaultMutableTreeNode("Lines");
    private final DefaultTreeModel lineTreeModel = new DefaultTreeModel(lineTreeRoot);
    private final JTree lineTree = new JTree(lineTreeModel);
    private final JCheckBox dropShorterBox = new JCheckBox(tr("Drop shorter sub-variants"), true);
    private final JCheckBox excludeUncommonBox = new JCheckBox(tr("Exclude uncommon / event routes"), true);
    private final JCheckBox hideTemporaryBox = new JCheckBox(tr("Hide temporary variants"), true);
    private final JCheckBox createMissingStopsBox = new JCheckBox(tr("Create placeholder nodes for missing stops"), true);
    private List<GtfsOperatorProfile> availableProfiles = GtfsOperatorProfile.loadAllProfiles();
    private final JComboBox<GtfsOperatorProfile> profileCombo =
        new JComboBox<>(availableProfiles.toArray(new GtfsOperatorProfile[0]));
    private final JLabel statusLabel = new JLabel(tr("Select a GTFS Parquet folder, CSV folder, or .zip archive to begin."));

    private final JButton loadApplyBtn = new JButton(tr("Load / Apply Selected…"));
    private final JButton setupBtn = new JButton(tr("Set up feed..."));
    private final JButton stopChangesBtn = new JButton(tr("Stop changes…"));
    private final JButton tripChangesBtn = new JButton(tr("Trip changes…"));
    private final VariantTableModel tableModel = new VariantTableModel();
    private final JTable variantTable = new JTable(tableModel);
    private final GtfsStopDiffPanel stopDiffPanel = new GtfsStopDiffPanel();
    private final GtfsScheduleHeatmapPanel scheduleHeatmapPanel = new GtfsScheduleHeatmapPanel();
    private final GtfsServiceTimelinePanel serviceTimelinePanel = new GtfsServiceTimelinePanel();
    private final GtfsRawTablesPanel rawTablesPanel = new GtfsRawTablesPanel();

    private DuckDbGtfsFeed currentFeed;
    private List<GtfsRoute> allRoutes = List.of();
    private List<GtfsLine> allLines = List.of();
    private Map<String, GtfsRoute> routeById = Map.of();
    private List<VariantRow> currentRows = List.of();
    private Map<String, GtfsStop> currentStops = Map.of();
    /** How much the stops of the feed are used, by stop_id. */
    private Map<String, GtfsVia.Use> currentStationUse = Map.of();
    /** The via stops of the variants in the list that have some. */
    private Map<GtfsVariant, List<String>> currentVia = Map.of();
    /** When each of the shorter variants that were dropped from the list runs, as for opening_hours. */
    private Map<GtfsVariant, String> currentShorterHours = Map.of();
    private DataSet inspectedDataSet;
    /** The relations this window selected last, which is not a choice of the mapper. */
    private Set<Relation> selectedHere = Set.of();
    private long feedGeneration;
    private long inspectionGeneration;
    private String currentFeedId;
    private List<String> currentAgencies = List.of();
    /** The names of the agencies of the current feed, by agency_id. */
    private Map<String, String> currentAgencyNames = Map.of();
    /** The agencies that call at each stop of the current feed, by stop_id; empty if it has only one. */
    private Map<String, Set<String>> currentStopAgencies = Map.of();
    /** The chosen profile with the agencies of the stops, and what it was made from. */
    private GtfsOperatorProfile profileInUse;
    private GtfsOperatorProfile profileInUseOf;
    private Map<String, Set<String>> profileInUseStops;
    private Path currentFeedSource;
    private boolean suppressProfileEvent;

    public GtfsBrowserDialog() {
        super(tr("GTFS Browser (DuckDB)"));
        org.openstreetmap.josm.plugins.pt_assistant.utils.LetterIcons.apply(this, "GTFS",
            org.openstreetmap.josm.plugins.pt_assistant.utils.LetterIcons.GTFS);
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

        if (!lastDir.isBlank() && (java.nio.file.Files.exists(Path.of(lastDir))
                || GtfsRecentFeeds.find(GtfsParquetCache.defaultCacheRoot(), Path.of(lastDir)) != null)) {
            javax.swing.SwingUtilities.invokeLater(this::loadFeedAsync);
        }
    }

    private JPanel buildTopPanel() {
        JPanel top = new JPanel(new BorderLayout(6, 6));
        top.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));

        // in a narrow window the field gets smaller, so that all buttons stay visible
        JPanel dirRow = new JPanel(new BorderLayout(6, 0));
        dirRow.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        dirRow.add(new JLabel(tr("GTFS folder / .zip:")), BorderLayout.WEST);
        dirRow.add(dirField, BorderLayout.CENTER);
        JPanel feedButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        dirRow.add(feedButtons, BorderLayout.EAST);
        JButton browseBtn = new JButton(tr("Browse..."));
        browseBtn.addActionListener(e -> chooseDirectory());
        JButton recentBtn = new JButton(tr("Recent feeds") + " \u25be");
        recentBtn.setToolTipText(tr("Switch to a feed that was opened before"));
        recentBtn.addActionListener(e -> recentFeedsMenu().show(recentBtn, 0, recentBtn.getHeight()));
        JButton loadBtn = new JButton(tr("Load Feed"));
        loadBtn.addActionListener(e -> loadFeedAsync());
        feedButtons.add(browseBtn);
        feedButtons.add(recentBtn);
        JButton findBtn = new JButton(FeedFinderDialog.title() + "…");
        findBtn.setToolTipText(tr("Lists the GTFS feeds for the area on the map, with where to download them, their licence "
            + "and whether they have shapes"));
        findBtn.addActionListener(e -> {
            FeedFinderDialog finder = new FeedFinderDialog(this);
            finder.setVisible(true);
            finder.load();
        });
        feedButtons.add(findBtn);
        feedButtons.add(loadBtn);
        stopChangesBtn.setToolTipText(tr("Stops of the loaded feed whose name, route_ref or ref differ in OSM, stops "
            + "that are gone from the feed and possible ref changes, for the map view or the whole feed"));
        stopChangesBtn.addActionListener(e -> openStopChangesDialog());
        feedButtons.add(stopChangesBtn);
        tripChangesBtn.setToolTipText(tr("Route relations whose stops, tags, or sub-variants differ from the loaded "
            + "GTFS feed, disappeared routes, and unmapped GTFS variants, for the map view or the whole feed"));
        tripChangesBtn.addActionListener(e -> openTripChangesDialog());
        feedButtons.add(tripChangesBtn);
        JButton abbreviationsBtn = new JButton(GtfsNameScanDialog.TITLE);
        abbreviationsBtn.setToolTipText(tr("Looks for abbreviations in the names of all stops of the loaded feed, and in "
            + "those of the stops in OSM, and proposes what they stand for from the names of the streets there"));
        abbreviationsBtn.addActionListener(e -> openNameScan());
        feedButtons.add(abbreviationsBtn);

        JPanel optsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        optsRow.add(new JLabel(tr("Operator profile:")));
        optsRow.add(profileCombo);
        JButton editProfileBtn = new JButton(tr("Edit Profile..."));
        editProfileBtn.addActionListener(e -> openProfileEditor());
        optsRow.add(editProfileBtn);
        setupBtn.setToolTipText(tr("Set up step by step who runs the lines of this feed, what the reference of a stop is "
            + "and in which tag it goes"));
        setupBtn.addActionListener(e -> setUpFeed());
        optsRow.add(setupBtn);
        optsRow.add(dropShorterBox);
        optsRow.add(excludeUncommonBox);
        optsRow.add(hideTemporaryBox);
        optsRow.add(createMissingStopsBox);
        profileCombo.addActionListener(e -> {
            if (suppressProfileEvent) {
                return;
            }
            GtfsFeedProfiles.remember(currentAgencies, selectedProfile().getId());
            rebuildLines();
            rematchCurrentRowsWithActiveProfile();
            applyTableFilter();
        });
        dropShorterBox.addActionListener(e -> loadSelectedRoutesAsync());
        for (JCheckBox box : List.of(excludeUncommonBox, hideTemporaryBox)) {
            box.addActionListener(e -> {
                applyTableFilter();
                if (!currentRows.isEmpty()) {
                    showVariantCount();
                }
            });
        }
        hideTemporaryBox.setToolTipText(tr("Hide variants that run for a short time only, as a deviation for roadworks "
            + "or an event does. How short is set in the GTFS operator profile."));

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
        filterField.setText(Config.getPref().get(PREF_LAST_FILTER, ""));
        // remember the search once typing pauses, so it is there the next time the browser opens
        javax.swing.Timer saveFilter = new javax.swing.Timer(700,
            e -> Config.getPref().put(PREF_LAST_FILTER, filterField.getText().trim()));
        saveFilter.setRepeats(false);
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            private void onFilterChanged() {
                saveFilter.restart();
                refreshRouteList();
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                onFilterChanged();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                onFilterChanged();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                onFilterChanged();
            }
        });
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                saveFilter.stop();
                Config.getPref().put(PREF_LAST_FILTER, filterField.getText().trim());
            }
        });
        left.add(filterPanel, BorderLayout.NORTH);

        lineTree.setRootVisible(false);
        lineTree.setShowsRootHandles(true);
        lineTree.getSelectionModel().setSelectionMode(TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION);
        JButton inspectBtn = new JButton(tr("Inspect Selected Lines"));
        inspectBtn.addActionListener(e -> loadSelectedRoutesAsync(true));
        // double-clicking a line does the same as "Inspect Selected Line(s)"; folders keep expanding/collapsing
        lineTree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() != 2 || !SwingUtilities.isLeftMouseButton(e)) {
                    return;
                }
                TreePath path = lineTree.getPathForLocation(e.getX(), e.getY());
                if (path != null && path.getLastPathComponent() instanceof DefaultMutableTreeNode node
                        && node.getUserObject() instanceof GtfsLine) {
                    lineTree.setSelectionPath(path);
                    loadSelectedRoutesAsync(true);
                }
            }
        });
        left.add(new JScrollPane(lineTree), BorderLayout.CENTER);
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
        rightTabs.addTab(tr("Service Timeline"), serviceTimelinePanel);
        rawTablesPanel.setProfileSupplier(this::selectedProfile);
        rightTabs.addTab(tr("Raw GTFS Tables"), rawTablesPanel);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, rightTabs);
        split.setDividerLocation(340);
        return split;
    }

    private JPanel buildBottomPanel() {
        JPanel bottom = new JPanel(new BorderLayout(6, 6));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        loadApplyBtn.setToolTipText(tr("Choose which layers and actions to run for the selected variants "
            + "(OSM data, GPX tracks, GTFS reference, create / update OSM routes, select matched relations)"));
        loadApplyBtn.addActionListener(e -> runSelectedActions(loadApplyBtn));

        JButton cacheBtn = new JButton(tr("OSM cache report…"));
        cacheBtn.setToolTipText(tr("Stops and routes that are out of date or differ from the GTFS data"));
        cacheBtn.addActionListener(e -> new OsmCacheReportDialog(this).setVisible(true));

        updateCacheBtn.addActionListener(e -> {
            if (OsmCacheSeeder.isRunning()) {
                OsmCacheSeeder.stop();
            } else {
                offerAreaDownload(true);
            }
        });
        showCacheStatus(OsmCacheStatus.get());

        JButton ptnaBtn = new JButton("PTNA \u25be");
        ptnaBtn.setToolTipText(tr("Pages of PTNA, a website that checks the public transport in OSM"));
        ptnaBtn.addActionListener(e -> ptnaMenu().show(ptnaBtn, 0, ptnaBtn.getHeight()));

        JButton closeBtn = new JButton(tr("Close"));
        closeBtn.addActionListener(e -> dispose());

        buttons.add(loadApplyBtn);
        buttons.add(updateCacheBtn);
        buttons.add(cacheBtn);
        buttons.add(ptnaBtn);
        buttons.add(closeBtn);

        // the cache reports on its own line, so that it does not overwrite the browser's messages
        OsmCacheStatus.addListener(cacheStatusListener);
        JPanel labels = new JPanel(new GridLayout(2, 1));
        labels.add(statusLabel);
        labels.add(cacheStatusLabel);
        bottom.add(labels, BorderLayout.WEST);
        bottom.add(buttons, BorderLayout.EAST);
        return bottom;
    }

    /**
     * Opens the list of stops whose tags differ from the loaded GTFS feed, for the map view or the whole feed. It does
     * not depend on the selected lines. The feed's stops are copied to the OSM cache first if they are not there yet.
     */
    private void openNameScan() {
        if (currentFeed == null || currentFeedSource == null) {
            JOptionPane.showMessageDialog(this, tr("Please load a GTFS feed first."));
            return;
        }
        new GtfsNameScanDialog(this, currentFeed, selectedProfile(), currentFeedSource.getFileName().toString(),
            currentAgencies, allRoutes.stream().map(GtfsRoute::getRouteId).toList()).setVisible(true);
    }

    private void openStopChangesDialog() {
        if (currentFeed == null || currentFeedId == null) {
            JOptionPane.showMessageDialog(this,
                tr("Load a GTFS feed first before checking stop changes."),
                tr("Stop Changes"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        final String feedId = currentFeedId;
        final DuckDbGtfsFeed feed = currentFeed;
        final GtfsOperatorProfile profile = selectedProfile();
        stopChangesBtn.setEnabled(false);
        new SwingWorker<OsmCacheDb.BBox, Void>() {
            @Override
            protected OsmCacheDb.BBox doInBackground() throws Exception {
                return OsmCacheDb.ensureGtfsStops(feedId, feed, profile);
            }

            @Override
            protected void done() {
                stopChangesBtn.setEnabled(true);
                OsmCacheDb.BBox feedBox = null;
                try {
                    feedBox = get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Logging.warn(e);
                }
                OsmCacheDb.BBox initialBox = feedBox;
                if (MainApplication.isDisplayingMapView()) {
                    Bounds view = MainApplication.getMap().mapView.getRealBounds();
                    if (view != null && !view.isCollapsed()) {
                        initialBox = new OsmCacheDb.BBox(
                            view.getMinLat(), view.getMinLon(), view.getMaxLat(), view.getMaxLon());
                    }
                }
                new GtfsStopChangesDialog(GtfsBrowserDialog.this, feedId, feed, profile, initialBox)
                    .setVisible(true);
            }
        }.execute();
    }

    /**
     * Opens the list of route relations / GTFS variants that differ for the map view or the whole feed.
     */
    private void openTripChangesDialog() {
        if (currentFeed == null || currentFeedId == null) {
            JOptionPane.showMessageDialog(this,
                tr("Load a GTFS feed first before checking trip changes."),
                tr("Trip / Route Changes"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        final String feedId = currentFeedId;
        final DuckDbGtfsFeed feed = currentFeed;
        final GtfsOperatorProfile profile = selectedProfile();
        tripChangesBtn.setEnabled(false);
        new SwingWorker<OsmCacheDb.BBox, Void>() {
            @Override
            protected OsmCacheDb.BBox doInBackground() throws Exception {
                return OsmCacheDb.ensureGtfsStops(feedId, feed, profile);
            }

            @Override
            protected void done() {
                tripChangesBtn.setEnabled(true);
                OsmCacheDb.BBox feedBox = null;
                try {
                    feedBox = get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Logging.warn(e);
                }
                OsmCacheDb.BBox initialBox = feedBox;
                if (MainApplication.isDisplayingMapView()) {
                    Bounds view = MainApplication.getMap().mapView.getRealBounds();
                    if (view != null && !view.isCollapsed()) {
                        initialBox = new OsmCacheDb.BBox(
                            view.getMinLat(), view.getMinLon(), view.getMaxLat(), view.getMaxLon());
                    }
                }
                new GtfsTripChangesDialog(GtfsBrowserDialog.this, feedId, feed, profile, initialBox, osmModes(allRoutes))
                    .setVisible(true);
            }
        }.execute();
    }

    /** Copies the inspected GTFS data to the OSM cache and fills the cache's gaps from Overpass. */
    private static void syncOsmCache(String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile,
        List<VariantRow> rows) {
        if (!DuckDbBridge.isAvailable() || feedId == null) {
            return;
        }
        List<GtfsVariant> variants = rows.stream().map(r -> r.variant).collect(Collectors.toList());
        OsmCacheGtfsSync.syncAsync(feedId, feed, profile, variants, lineRefs(rows));
    }

    /** Returns the public line numbers (route_short_name) of the rows' routes. */
    private static Set<String> lineRefs(List<VariantRow> rows) {
        return rows.stream().map(r -> r.route == null ? "" : r.route.getShortName())
            .filter(s -> s != null && !s.isBlank()).collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    /**
     * Puts the OSM stops, routes, route masters and stop areas of the variants into the edit layer, creating a layer
     * if there is none. Runs after the cache work that is already under way, fetches what the cache lacks from
     * Overpass (limited to the feed's area), adds what is not in the layer yet as one undoable command, and matches
     * the variants against the layer again.
     *
     * @param fresh also re-fetch the cached objects from the server, so that the layer gets current data to edit
     */
    private void loadOsmData(List<VariantRow> selected, boolean fresh, Continuation k) {
        final String feedId = currentFeedId;
        final DuckDbGtfsFeed feed = currentFeed;
        if (feedId == null || feed == null) {
            JOptionPane.showMessageDialog(this, tr("Open a GTFS feed first."));
            giveUp(k);
            return;
        }
        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            giveUp(k);
            return;
        }
        if (!DuckDbBridge.isAvailable()) {
            JOptionPane.showMessageDialog(this, tr("Getting OSM data needs DuckDB. Please install and enable the "
                + "''duckdb-geoparquet'' JOSM plugin, or download the OSM data yourself."));
            giveUp(k);
            return;
        }
        final GtfsOperatorProfile profile = selectedProfile();
        final List<GtfsVariant> variants = selected.stream().map(r -> r.variant).collect(Collectors.toList());
        final Set<Integer> selectedNumbers = selected.stream().map(r -> r.number).collect(Collectors.toSet());
        final Set<String> lineRefs = lineRefs(selected);
        Set<String> stopIds = new HashSet<>();
        Set<String> routeIds = new HashSet<>();
        for (GtfsVariant v : variants) {
            stopIds.addAll(v.getAllStopIds());
            routeIds.add(v.getRouteId());
        }
        cacheStatusLabel.setText(trn("OSM cache: getting the OSM data of {0} variant (cache, Overpass or OSM API)…",
            "OSM cache: getting the OSM data of {0} variants (cache, Overpass or OSM API)…", variants.size(),
            variants.size()));
        // the layer first, as with any download: what is downloaded is shown as it arrives
        OsmDataLayer target = MainApplication.getLayerManager().getEditLayer();
        final boolean newLayer = target == null;
        if (newLayer) {
            target = new OsmDataLayer(new DataSet(), tr("GTFS: OSM data"), null);
            MainApplication.getLayerManager().addLayer(target);
            MainApplication.getLayerManager().setActiveLayer(target);
        }
        final OsmDataLayer layer = target;
        final java.util.concurrent.atomic.AtomicInteger fromServer = new java.util.concurrent.atomic.AtomicInteger();
        // after the cache work already queued (e.g. the fetch started when the routes were inspected)
        OsmCacheUpdater.submit(() -> {
            List<OsmCacheDb.CachedObject> cached;
            OsmCacheUpdater.streamDownloadsTo(part -> {
                fromServer.addAndGet(part.allPrimitives().size());
                GuiHelper.runInEDT(() -> {
                    if (MainApplication.getLayerManager().containsLayer(layer)) {
                        layer.mergeFrom(part);
                    }
                });
            });
            try {
                OsmCacheGtfsSync.sync(feedId, feed, profile, variants, lineRefs, fresh);
                cached = OsmCacheDb.collect(feedId, stopIds, routeIds, lineRefs);
            } catch (Exception e) {
                Logging.warn(e);
                GuiHelper.runInEDT(() -> {
                    // a layer this made that got nothing goes again: nothing changed
                    if (newLayer && MainApplication.getLayerManager().containsLayer(layer)
                        && layer.getDataSet().allPrimitives().isEmpty()) {
                        MainApplication.getLayerManager().removeLayer(layer);
                    }
                    String msg = tr("Could not get the OSM data: {0}", e.getMessage());
                    cacheStatusLabel.setText(msg);
                    JOptionPane.showMessageDialog(this, msg + "\n" + (k != null
                        ? tr("Stopped, so that no routes are created from GTFS alone where OSM already has them. "
                            + "Try again later, or download the OSM data yourself and try again.")
                        : tr("Try again later, or download the OSM data yourself.")),
                        tr("OSM data not available"), JOptionPane.WARNING_MESSAGE);
                    giveUp(k);
                });
                return;
            } finally {
                OsmCacheUpdater.streamDownloadsTo(null);
            }
            GuiHelper.runInEDT(() -> {
                // the downloads were merged as they came (queued before this); the cache fills in the rest
                OsmDataLayer into = layer;
                if (!MainApplication.getLayerManager().containsLayer(into)) {
                    // closed meanwhile
                    into = MainApplication.getLayerManager().getEditLayer();
                    if (into == null) {
                        into = new OsmDataLayer(new DataSet(), tr("GTFS: OSM data"), null);
                        MainApplication.getLayerManager().addLayer(into);
                        MainApplication.getLayerManager().setActiveLayer(into);
                    }
                }
                final DataSet ds = into.getDataSet();
                final String layerName = into.getName();
                final int downloadedNow = fromServer.get();
                OsmCacheProvisioner.Result r = OsmCacheProvisioner.provision(ds, cached);
                rematchCurrentRowsWithActiveProfile();
                applyTableFilter();
                reselectRows(selectedNumbers);
                SwingUtilities.invokeLater(this::proposeStopKey);
                String msg;
                if (r.found() == 0 && downloadedNow == 0) {
                    msg = trn("OSM has no stops or routes yet for the selected variant (the download worked). "
                        + "They will be created from the GTFS data.",
                        "OSM has no stops or routes yet for the selected variants (the download worked). "
                        + "They will be created from the GTFS data.", selected.size());
                } else {
                    msg = trn("Put {0} OSM object downloaded now into layer ''{1}'', and {2} more from the cache.",
                        "Put {0} OSM objects downloaded now into layer ''{1}'', and {2} more from the cache.",
                        downloadedNow, downloadedNow, layerName, r.added());
                    if (r.stale() > 0) {
                        msg += " " + trn("{0} object could not be confirmed today and carries fid=<date>.",
                            "{0} objects could not be confirmed today and carry fid=<date>.", r.stale(), r.stale());
                    }
                    if (r.added() > 0) {
                        msg += " " + tr("Ctrl+Z takes the ones from the cache out again.");
                    }
                }
                cacheStatusLabel.setText(msg);
                new Notification(msg).setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_LONG)
                    .show();
                proceed(k);
            });
        });
    }

    /** Selects the table rows with these variant numbers again (after the rows were re-matched). */
    private void reselectRows(Set<Integer> numbers) {
        variantTable.clearSelection();
        for (int i = 0; i < tableModel.getRowCount(); i++) {
            if (numbers.contains(tableModel.getRow(i).number)) {
                int view = variantTable.convertRowIndexToView(i);
                if (view >= 0) {
                    variantTable.addRowSelectionInterval(view, view);
                }
            }
        }
    }

    private final JLabel cacheStatusLabel = new JLabel(" ");
    private final java.util.function.Consumer<String> cacheStatusListener = this::showCacheStatus;
    private final JButton updateCacheBtn = new JButton();

    private void showCacheStatus(String message) {
        cacheStatusLabel.setText(message);
        boolean running = OsmCacheSeeder.isRunning();
        updateCacheBtn.setText(running ? tr("Stop cache update") : tr("Update OSM cache…"));
        updateCacheBtn.setToolTipText(running ? tr("Stop downloading. What has arrived stays in the cache.")
            : tr("Download the public transport in the area of this feed again, for its modes of transport"));
    }

    /**
     * Asks whether to download the public transport in the area of the feed into the OSM cache, and starts it.
     *
     * @param requested true if the user asked for it; false to propose it only if the feed is opened for the first
     *     time and its area was not downloaded yet
     */
    private void offerAreaDownload(boolean requested) {
        if (currentFeed == null || currentFeedId == null) {
            if (requested) {
                JOptionPane.showMessageDialog(this, tr("Please load a GTFS feed first."));
            }
            return;
        }
        if (!DuckDbBridge.isAvailable()) {
            return;
        }
        final long generation = feedGeneration;
        final String feedId = currentFeedId;
        final DuckDbGtfsFeed feed = currentFeed;
        final GtfsOperatorProfile profile = selectedProfile();
        final String source = currentFeedSource.toString();
        if (!requested && (OsmCacheSeeder.isRunning()
                || Config.getPref().getList(PREF_AREA_OFFERED).stream().anyMatch(s -> s.equals(feedId) || s.equals(source)))) {
            return;
        }
        final Set<String> modes = osmModes(allRoutes);
        final Map<String, String> agencies = currentAgencyNames;
        final Map<String, Set<String>> stopAgencies = currentStopAgencies;
        final Bounds view = MainApplication.isDisplayingMapView()
            ? MainApplication.getMap().mapView.getRealBounds() : null;
        OsmCacheUpdater.submit(() -> {
            OsmCacheDb.BBox stops = OsmCacheDb.feedBBox(feedId);
            if (stops == null) {
                stops = OsmCacheDb.syncGtfsStops(feedId, feed, profile);
            }
            final OsmCacheDb.BBox area = stops == null ? null : OsmCacheSeeder.area(stops);
            final java.time.Instant last = area == null ? null : OsmCacheDb.latestAreaFetch(area, modes);
            final List<GtfsAreaChoice.Operator> operators = area == null || (!requested && last != null) ? List.of()
                : areaOperators(feed, stopAgencies, agencies, view);
            SwingUtilities.invokeLater(() -> {
                if (generation != feedGeneration || !isShowing() || (!requested && last != null)) {
                    return;
                }
                if (area != null) {
                    askAreaDownload(feedId, source, area, modes, last, operators);
                } else if (requested) {
                    JOptionPane.showMessageDialog(this, tr("The GTFS feed has no stops with coordinates."));
                }
            });
        });
    }

    /** Returns the operators to choose from, with when their area was last downloaded; none if there is only one. */
    private static List<GtfsAreaChoice.Operator> areaOperators(DuckDbGtfsFeed feed, Map<String, Set<String>> stopAgencies,
            Map<String, String> agencies, Bounds view) throws SQLException {
        if (stopAgencies.isEmpty()) {
            return List.of();
        }
        List<GtfsAreaChoice.Operator> operators = GtfsAreaChoice.operators(feed.loadAllStops().values(), stopAgencies,
            agencies, view == null ? null : new OsmCacheDb.BBox(view.getMinLat(), view.getMinLon(), view.getMaxLat(),
                view.getMaxLon()));
        if (operators.size() < 2) {
            return List.of();
        }
        List<GtfsRoute> routes = feed.loadRoutes();
        List<GtfsAreaChoice.Operator> out = new ArrayList<>();
        for (GtfsAreaChoice.Operator o : operators) {
            out.add(o.withLast(OsmCacheDb.latestAreaFetch(o.area(), osmModes(routes.stream()
                .filter(r -> o.agencyIds().contains(r.getAgencyId())).toList()))));
        }
        return out;
    }

    /**
     * Says what the download of the area of a feed does.
     *
     * @param area the area; null if the user chooses it by operator
     */
    private static List<String> areaDownloadText(OsmCacheDb.BBox area, Set<String> modes, java.time.Instant last) {
        List<String> lines = new ArrayList<>();
        lines.add(tr("The stops, stop areas and routes are then at hand for all lines, and need not be fetched per line."));
        if (area == null) {
            lines.add(tr("Area: around the stops of the operators you choose. It has the stops and routes of others too."));
        } else {
            lines.add(tr("Area: the stops of the feed and {0} m around them, about {1} km²",
                Math.round(OsmCacheSeeder.MARGIN_METRES), Math.round(OsmStopBboxFetcher.estimateAreaKm2(area))));
            lines.add(tr("All stops, and the routes of: {0}", String.join(", ", modes)));
        }
        lines.add(tr("The ways of a route are downloaded when you work on it."));
        lines.add(tr("One request to {0} for an area. If that is too much for the server, the area is divided.",
            OverpassServer.name()));
        if (last != null) {
            lines.add(tr("Last complete download: {0}", java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(java.time.ZoneId.systemDefault()).format(last)));
        }
        lines.add(tr("It runs in the background and can take some minutes for a large area. You can go on working, and stop it at any time."));
        lines.add(tr("''Update OSM cache…'' at the bottom of this window does the same later."));
        return lines;
    }

    private static void rememberOffered(String pref, String... feedKeys) {
        Set<String> offered = new java.util.LinkedHashSet<>(Config.getPref().getList(pref));
        offered.addAll(List.of(feedKeys));
        Config.getPref().putList(pref, new ArrayList<>(offered));
    }

    /**
     * Proposes to set up the feed, once, if it has no profile of its own.
     *
     * @return whether it was proposed
     */
    private boolean offerSetup() {
        String agencies = String.join("; ", currentAgencies);
        List<String> offered = Config.getPref().getList(PREF_SETUP_OFFERED);
        if (!isGeneric(selectedProfile()) || !DuckDbBridge.isAvailable() || offered.contains(currentFeedId)
                || offered.contains(currentFeedSource.toString()) || (!agencies.isEmpty() && offered.contains(agencies))) {
            return false;
        }
        String yes = tr("Set up feed...");
        int choice = JOptionPane.showOptionDialog(this, new Object[] {
            tr("This feed has no settings of its own yet. Set it up now?"),
            tr("It takes a few steps: who runs the lines, what the reference of a stop is, and in which tag it goes."),
            tr("The OSM stops in the area are looked at first. If the cache has none, those of a small area are downloaded."),
            tr("''Set up feed...'' at the top of this window does the same later.")},
            tr("Set up the GTFS feed"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
            new Object[] {yes, tr("Not now")}, yes);
        rememberOffered(PREF_SETUP_OFFERED, currentFeedId, currentFeedSource.toString());
        if (!agencies.isEmpty()) {
            rememberOffered(PREF_SETUP_OFFERED, agencies);
        }
        if (choice == 0) {
            setUpFeed();
        }
        return choice == 0;
    }

    /** Looks at the feed and the OSM stops in its area, then opens the wizard. */
    private void setUpFeed() {
        if (currentFeed == null || currentFeedId == null) {
            JOptionPane.showMessageDialog(this, tr("Please load a GTFS feed first."));
            return;
        }
        final long generation = feedGeneration;
        final DuckDbGtfsFeed feed = currentFeed;
        final String feedId = currentFeedId;
        final GtfsOperatorProfile profile = selectedProfile();
        final Set<String> modes = osmModes(allRoutes);
        setupBtn.setEnabled(false);
        statusLabel.setText(tr("Looking at the stops of the feed and those in OSM..."));
        java.util.concurrent.CompletableFuture<GtfsFeedSurvey> survey = new java.util.concurrent.CompletableFuture<>();
        OsmCacheUpdater.submit(() -> {
            try {
                survey.complete(GtfsFeedSurvey.make(feedId, feed, profile, modes));
            } catch (SQLException | RuntimeException e) {
                survey.completeExceptionally(e);
            }
        });
        new SwingWorker<GtfsFeedSurvey, Void>() {
            @Override
            protected GtfsFeedSurvey doInBackground() throws Exception {
                try {
                    return survey.get(SURVEY_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
                    // the feed alone tells enough to start with
                    Logging.warn(e);
                    return GtfsFeedSurvey.of(List.copyOf(feed.loadAllStops().values()), List.of(), Map.of(), profile,
                        null, null);
                }
            }

            @Override
            protected void done() {
                setupBtn.setEnabled(true);
                if (generation != feedGeneration || !isShowing()) {
                    return;
                }
                statusLabel.setText(" ");
                try {
                    openSetup(get(), modes);
                } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
                    Logging.warn(e);
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Could not load GTFS feed:\n{0}", e.getMessage()), tr("GTFS Load Error"),
                        JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void openSetup(GtfsFeedSurvey survey, Set<String> modes) {
        GtfsOperatorProfile profile = selectedProfile();
        boolean create = isGeneric(profile);
        Map<String, String> agencies = currentAgencyNames;
        if (agencies.isEmpty() && currentAgencies.size() == 1) {
            // a feed with one agency need not give it an id
            agencies = Map.of("", currentAgencies.get(0));
        }
        GtfsFeedSetup setup = new GtfsFeedSetup(create ? draftForFeed(profile) : profile, create, agencies, survey);
        setup.suggestFeedCode(ChosenFeeds.find(currentFeedSource));
        String overview = String.join("\n", currentFeedSource.getFileName().toString(),
            trn("{0} line", "{0} lines", allLines.size(), allLines.size()) + ", "
                + trn("{0} stop", "{0} stops", survey.stops().size(), survey.stops().size()),
            tr("Agencies: {0}", currentAgencies.stream().limit(10).collect(Collectors.joining(", "))
                + (currentAgencies.size() > 10 ? ", …" : "")));
        String feedId = currentFeedId;
        String source = currentFeedSource.toString();
        OsmCacheDb.BBox area = survey.area();
        boolean canDownload = area != null && !OsmCacheSeeder.isRunning();
        boolean byOperator = !currentStopAgencies.isEmpty();
        GtfsFeedWizard.show(this, setup, overview,
            canDownload ? areaDownloadText(byOperator ? null : area, modes, survey.lastDownload()) : List.of(),
            () -> {
                if (byOperator) {
                    offerAreaDownload(true);
                } else {
                    OsmCacheSeeder.start(feedId, List.of(area), modes);
                }
            }, updated -> {
                if (canDownload) {
                    rememberOffered(PREF_AREA_OFFERED, feedId, source);
                }
                saveSetup(updated);
            });
    }

    private void saveSetup(GtfsOperatorProfile updated) {
        if (updated == null) {
            return;
        }
        try {
            GtfsOperatorProfile.saveToUserDirectory(updated);
            reloadProfiles(updated.getId());
            statusLabel.setText(tr("Saved the profile ''{0}''.", updated.getName()));
        } catch (java.io.IOException e) {
            Logging.warn(e);
            JOptionPane.showMessageDialog(this, tr("Could not save the profile:\n{0}", e.getMessage()),
                tr("Profile Save Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    private void askAreaDownload(String feedId, String source, OsmCacheDb.BBox area, Set<String> modes,
            java.time.Instant last, List<GtfsAreaChoice.Operator> operators) {
        GtfsAreaChoice choice = operators.isEmpty() ? null : new GtfsAreaChoice(operators, area);
        List<Object> lines = new ArrayList<>();
        lines.add(choice != null
            ? tr("For which operators do you want to download the public transport into the OSM cache?")
            : last == null
            ? tr("Download the public transport in the area of this feed into the OSM cache?")
            : tr("Download the public transport in the area of this feed again, to bring the OSM cache up to date?"));
        lines.add(" ");
        if (choice != null) {
            lines.add(choice.panel());
        }
        lines.addAll(areaDownloadText(choice == null ? area : null, modes, last));
        String download = tr("Download");
        int answer = JOptionPane.showOptionDialog(this, lines.toArray(), tr("Fill the OSM cache"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
            new Object[] {download, tr("Not now")}, download);
        // whatever the answer, this feed is not proposed again
        rememberOffered(PREF_AREA_OFFERED, feedId, source);
        if (answer != 0) {
            return;
        }
        if (choice == null) {
            OsmCacheSeeder.start(feedId, List.of(area), modes);
        } else if (!choice.areas().isEmpty()) {
            Set<String> ids = choice.agencyIds();
            Set<String> some = choice.chosen().size() == operators.size() ? modes : osmModes(allRoutes.stream()
                .filter(r -> ids.contains(r.getAgencyId())).toList());
            OsmCacheSeeder.start(feedId, choice.areas(), some);
        }
    }

    /** Returns the OSM route values that routes of a feed can have: a GTFS bus can be a trolleybus in OSM. */
    static Set<String> osmModes(Collection<GtfsRoute> routes) {
        Set<String> modes = new java.util.TreeSet<>();
        for (GtfsRoute route : routes) {
            String mode = route.getOsmRouteType();
            modes.add(mode);
            for (String other : List.of("bus", "trolleybus", "coach", "share_taxi", "tram", "light_rail", "subway",
                    "train", "monorail")) {
                if (GtfsTripChangeAnalyzer.compatibleModes(other, mode)) {
                    modes.add(other);
                }
            }
        }
        return modes;
    }

    @Override
    public void dispose() {
        OsmCacheStatus.removeListener(cacheStatusListener);
        super.dispose();
    }

    private GtfsOperatorProfile selectedProfile() {
        GtfsOperatorProfile p = (GtfsOperatorProfile) profileCombo.getSelectedItem();
        GtfsOperatorProfile chosen = p != null ? p : GtfsOperatorProfile.GENERIC;
        if (chosen != profileInUseOf || currentStopAgencies != profileInUseStops) {
            profileInUseOf = chosen;
            profileInUseStops = currentStopAgencies;
            profileInUse = chosen.withStopAgencies(currentStopAgencies);
        }
        return profileInUse;
    }

    private void openProfileEditor() {
        GtfsOperatorProfile profile = selectedProfile();
        if (!isGeneric(profile) || currentAgencyNames.size() < 2) {
            openProfileEditor(profile);
            return;
        }
        // the ids of agencies are only unique within a feed, so they do not belong in the profile for all feeds
        String create = tr("Create a profile for this feed...");
        String edit = tr("Edit ''{0}''...", profile.getName());
        Object[] options = {create, edit, tr("Cancel")};
        int choice = JOptionPane.showOptionDialog(this, "<html>" + trn(
            "This feed has {0} agency. In a profile of its own it can have its own operator and reference key.",
            "This feed has {0} agencies. In a profile of its own each can have its own operator and reference key.",
            currentAgencyNames.size(), currentAgencyNames.size())
            + "<br>" + tr("''{0}'' is used for every feed without a profile of its own.",
                Utils.escapeReservedCharactersHTML(profile.getName())) + "</html>",
            tr("Edit Profile..."), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, create);
        if (choice == 0) {
            openProfileEditor(draftForFeed(profile));
        } else if (choice == 1) {
            openProfileEditor(profile);
        }
    }

    private static boolean isGeneric(GtfsOperatorProfile profile) {
        return GtfsOperatorProfile.GENERIC.getId().equals(profile.getId());
    }

    /** Returns a copy of a profile as the start of one for the current feed only. */
    private GtfsOperatorProfile draftForFeed(GtfsOperatorProfile profile) {
        String fileName = currentFeedSource == null ? currentFeedId : currentFeedSource.getFileName().toString();
        String feedName = currentAgencies.isEmpty() || currentAgencies.size() > 3 ? fileName
            : String.join(", ", currentAgencies);
        String prefix = GtfsOperatorProfile.commonRouteIdPrefix(
            allRoutes.stream().map(GtfsRoute::getRouteId).collect(Collectors.toList()));
        return profile.asProfileFor(newProfileId(feedName,
            availableProfiles.stream().map(GtfsOperatorProfile::getId).collect(Collectors.toSet())), feedName, prefix);
    }

    /** Returns an id for a profile with this name that no other profile has. */
    static String newProfileId(String name, Set<String> taken) {
        String plain = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
            .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        String id = plain.isEmpty() ? "feed" : plain;
        String free = id;
        for (int i = 2; taken.contains(free); i++) {
            free = id + "-" + i;
        }
        return free;
    }

    /** Opens the profile editor on {@code profile}, which may be a draft that is not saved yet. */
    private void openProfileEditor(GtfsOperatorProfile profile) {
        List<String> samples = currentStops.values().stream()
            .map(GtfsStop::getStopName)
            .filter(s -> !s.isBlank())
            .distinct()
            .sorted()
            .collect(Collectors.toList());
        GtfsProfileEditorDialog editor = new GtfsProfileEditorDialog(this, profile, samples,
            isGeneric(profile) ? Map.of() : currentAgencyNames);
        editor.setVisible(true);
        if (editor.isSavedOrReset()) {
            reloadProfiles(editor.getSelectedProfileId());
        }
    }

    /**
     * Uses a profile that was changed outside this window.
     *
     * @param oldId the profile that was used for the feed
     * @param newId the profile that was saved
     * @param agencies the agencies of the feed it is for
     */
    void profileSaved(String oldId, String newId, List<String> agencies) {
        String current = selectedProfile().getId();
        boolean sameFeed = currentFeed != null && currentAgencies.equals(agencies) && current.equals(oldId);
        reloadProfiles(sameFeed ? newId : current);
    }

    /** Reads the profiles again after one was saved, selects the one with {@code id} and matches again with it. */
    void reloadProfiles(String id) {
        availableProfiles = GtfsOperatorProfile.loadAllProfiles();
        suppressProfileEvent = true;
        try {
            profileCombo.removeAllItems();
            GtfsOperatorProfile toSelect = null;
            for (GtfsOperatorProfile p : availableProfiles) {
                profileCombo.addItem(p);
                if (p.getId().equals(id)) {
                    toSelect = p;
                }
            }
            if (toSelect != null) {
                profileCombo.setSelectedItem(toSelect);
            }
        } finally {
            suppressProfileEvent = false;
        }
        if (currentFeed != null) {
            GtfsFeedProfiles.remember(currentAgencies, selectedProfile().getId());
        }
        rebuildLines();
        rematchCurrentRowsWithActiveProfile();
        applyTableFilter();
        statusLabel.setText(tr("Reloaded operator profile ''{0}''.", selectedProfile().getName()));
    }

    /** Feed, profile and tag for which the mapper was asked already in this session. */
    private final Set<String> stopKeyProposals = new HashSet<>();

    /**
     * Looks under which tag the platforms in the edit layer carry the stops of the inspected lines. If that is a tag
     * the profile does not look at, proposes to add it to the profile, or to make a profile for this feed.
     */
    private void proposeStopKey() {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null || currentStops.isEmpty() || currentFeedId == null || !isShowing()) {
            return;
        }
        GtfsOperatorProfile profile = selectedProfile();
        GtfsStopKeyDetector.Finding found = GtfsStopKeyDetector.propose(layer.getDataSet(), currentStops.values(), profile);
        if (found == null) {
            proposeStopRefRule(layer.getDataSet(), profile);
            return;
        }
        if (!stopKeyProposals.add(currentFeedId + "|" + profile.getId() + "|" + found.key())) {
            return;
        }
        List<String> keys = new ArrayList<>();
        keys.add(found.key());
        keys.addAll(profile.getConfiguredStopRefKeys());
        boolean generic = GtfsOperatorProfile.GENERIC.getId().equals(profile.getId());
        String message = "<html>" + trn(
            "{0} stop in the OSM data carries a stop of this feed in the tag <b>{1}</b>",
            "{0} stops in the OSM data carry a stop of this feed in the tag <b>{1}</b>",
            found.matches(), found.matches(), Utils.escapeReservedCharactersHTML(found.key()))
            + " " + tr("({0} as stop_id, {1} as stop_code).", found.byStopId(), found.byCode())
            + "<br>" + tr("The profile ''{0}'' does not look at that tag. It looks at: {1}.",
                Utils.escapeReservedCharactersHTML(profile.getName()),
                Utils.escapeReservedCharactersHTML(String.join(", ", profile.getStopRefKeys())))
            + "<br>" + tr("Without it the stops are matched by distance only, which goes wrong where stops are close together.")
            + (generic ? "<br><br>" + tr("''{0}'' is used for every feed without a profile of its own.",
                Utils.escapeReservedCharactersHTML(profile.getName())) : "") + "</html>";
        offerProfileChange(message, tr("Tag of the GTFS stops"), tr("Add the tag to ''{0}''", profile.getName()),
            profile, p -> p.withStopRefKeys(keys),
            tr("Added the tag ''{0}'' to the profile ''{1}''.", found.key(), profile.getName()));
    }

    /**
     * Looks whether a tag of the platforms in the edit layer holds a part of the stop_id of the inspected stops, or
     * the stop_id with something around it. If so, proposes a rule for the profile that turns the one into the other.
     */
    private void proposeStopRefRule(DataSet data, GtfsOperatorProfile profile) {
        GtfsStopRefRuleDetector.Finding found = GtfsStopRefRuleDetector.propose(data, currentStops.values(), profile);
        if (found == null
                || !stopKeyProposals.add(currentFeedId + "|" + profile.getId() + "|" + found.key() + "|" + found.rule())) {
            return;
        }
        List<String> keys = new ArrayList<>(profile.getConfiguredStopRefKeys());
        if (!keys.contains(found.key())) {
            keys.add(0, found.key());
        }
        boolean generic = GtfsOperatorProfile.GENERIC.getId().equals(profile.getId());
        String message = "<html>" + trn(
            "The tag <b>{1}</b> of {0} stop in the OSM data and the stop_id of this feed contain one another, but are not the same.",
            "The tag <b>{1}</b> of {0} stops in the OSM data and the stop_id of this feed contain one another, but are not the same.",
            found.matches(), found.matches(), Utils.escapeReservedCharactersHTML(found.key()))
            + "<br>" + tr("For example: stop_id <b>{0}</b>, {1} <b>{2}</b>.",
                Utils.escapeReservedCharactersHTML(found.stopId()), Utils.escapeReservedCharactersHTML(found.key()),
                Utils.escapeReservedCharactersHTML(found.ref()))
            + "<br><br>" + tr("A rule in the operator profile can turn the stop_id into that value:")
            + "<br>" + tr("stop_id like <b>{0}</b> becomes <b>{1}</b>",
                Utils.escapeReservedCharactersHTML(found.rule().getPattern()),
                Utils.escapeReservedCharactersHTML(found.rule().getReplacement()))
            + "<br>" + tr("It fits {0} of the {1} platforms that have the tag and are close to a stop of the feed.",
                found.matches(), found.platforms())
            + "<br>" + tr("The stops are then matched by it, and new stops get their reference from it.")
            + (generic ? "<br><br>" + tr("''{0}'' is used for every feed without a profile of its own.",
                Utils.escapeReservedCharactersHTML(profile.getName())) : "") + "</html>";
        offerProfileChange(message, tr("Reference of the GTFS stops"), tr("Add the rule to ''{0}''", profile.getName()),
            profile, p -> p.withStopRefKeys(keys).withStopRefRule(found.rule()),
            tr("Added a rule for the stop references to the profile ''{0}''.", profile.getName()));
    }

    /**
     * Asks whether to change the profile, and does it: at once, in the editor, or in a new profile for this feed.
     *
     * @param message what was found
     * @param title the title of the question
     * @param add the label of the button that changes the profile at once
     * @param profile the profile in use
     * @param change makes the changed profile
     * @param done the status text after changing it at once
     */
    private void offerProfileChange(String message, String title, String add, GtfsOperatorProfile profile,
            java.util.function.UnaryOperator<GtfsOperatorProfile> change, String done) {
        boolean generic = GtfsOperatorProfile.GENERIC.getId().equals(profile.getId());
        String create = tr("Create a profile for this feed...");
        String edit = tr("Edit the profile...");
        String later = tr("Not now");
        Object[] options = generic ? new Object[] {create, add, later} : new Object[] {add, edit, later};
        int choice = JOptionPane.showOptionDialog(this, message, title,
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice < 0 || options[choice] == later) {
            return;
        }
        if (options[choice] == add) {
            try {
                GtfsOperatorProfile updated = change.apply(profile);
                GtfsOperatorProfile.saveToUserDirectory(updated);
                reloadProfiles(updated.getId());
                statusLabel.setText(done);
            } catch (java.io.IOException e) {
                Logging.warn(e);
                JOptionPane.showMessageDialog(this, tr("Could not save the profile:\n{0}", e.getMessage()),
                    tr("Profile Save Error"), JOptionPane.ERROR_MESSAGE);
            }
        } else if (options[choice] == create) {
            openProfileEditor(change.apply(draftForFeed(profile)));
        } else {
            openProfileEditor(change.apply(profile));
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

    /** Returns the menu of the feeds that were opened before; choosing one loads it. */
    private JPopupMenu recentFeedsMenu() {
        JPopupMenu menu = new JPopupMenu();
        List<GtfsRecentFeeds.Entry> feeds = GtfsRecentFeeds.list(GtfsParquetCache.defaultCacheRoot());
        for (GtfsRecentFeeds.Entry feed : feeds) {
            JCheckBoxMenuItem item = new JCheckBoxMenuItem();
            item.putClientProperty("html.disable", true);
            item.setText(feed.label());
            item.setSelected(currentFeed != null && feed.source().equals(currentFeedSource));
            item.setEnabled(feed.existing() != null);
            item.setToolTipText(feed.existing() == null ? tr("Not found: {0}", feed.source()) : feed.source().toString());
            item.addActionListener(e -> {
                dirField.setText(feed.source().toString());
                loadFeedAsync();
            });
            menu.add(item);
        }
        if (feeds.isEmpty()) {
            JMenuItem none = new JMenuItem(tr("No feed was opened yet"));
            none.setEnabled(false);
            menu.add(none);
        }
        return menu;
    }

    /** Returns the menu with the pages of PTNA about feeds, this feed and the selected line. */
    private JPopupMenu ptnaMenu() {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem feeds = new JMenuItem(tr("Find a feed, with its address and licence"));
        feeds.setToolTipText(tr("PTNA lists many feeds, by country. Read what it says about the licence of a feed before you "
            + "use it for OSM."));
        feeds.addActionListener(e -> PtnaLinks.open(PtnaLinks.FEEDS));
        menu.add(feeds);
        String code = selectedProfile().getFeedTags().feedCode();
        boolean known = GtfsFeedTags.isCode(code);
        JMenuItem feed = new JMenuItem(known ? tr("The feed {0}", code) : tr("The feed that is open"));
        feed.addActionListener(e -> PtnaLinks.open(PtnaLinks.feed(code)));
        menu.add(feed);
        PtnaRoute route = selectedPtnaRoute();
        JMenuItem compare = new JMenuItem(route == null || route.relationId() > 0
            ? tr("Compare the selected line with OSM") : tr("The trips of the selected line"));
        if (route != null) {
            compare.addActionListener(e -> PtnaLinks.open(PtnaLinks.route(code, route.routeId(), route.relationId())));
        }
        menu.add(compare);
        feed.setEnabled(known);
        compare.setEnabled(known && route != null);
        if (!known) {
            String hint = tr("First fill in the code that PTNA has for this feed, under ''{0}''", setupBtn.getText());
            feed.setToolTipText(hint);
            compare.setToolTipText(hint);
        } else if (route == null) {
            compare.setToolTipText(tr("Select a line or a variant first"));
        }
        return menu;
    }

    /**
     * A GTFS route to show on PTNA.
     *
     * @param routeId its route_id
     * @param relationId the uploaded route_master, else route, to compare it with; 0 if there is none
     */
    private record PtnaRoute(String routeId, long relationId) {
    }

    private PtnaRoute selectedPtnaRoute() {
        List<VariantRow> rows = getSelectedVariantRows();
        if (!rows.isEmpty()) {
            Relation route = rows.get(0).matchedRelation;
            Relation master = route == null || route.getDataSet() == null ? null : LineColors.routeMaster(route);
            return new PtnaRoute(rows.get(0).variant.getRouteId(),
                Math.max(0, master != null && !master.isNew() ? master.getId() : route == null ? 0 : route.getId()));
        }
        List<GtfsLine> lines = getSelectedLines();
        if (lines.isEmpty() || lines.get(0).getRouteIds().isEmpty()) {
            return null;
        }
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        Relation master = layer == null ? null
            : GtfsOsmIntegrator.selectRouteMaster(layer.getDataSet(), lines.get(0), Set.of(), selectedProfile());
        return new PtnaRoute(lines.get(0).getRouteIds().get(0), master == null ? 0 : master.getId());
    }

    private void clearInspectedState() {
        currentRows = List.of();
        currentStops = Map.of();
        currentShorterHours = Map.of();
        inspectedDataSet = null;
        tableModel.setRows(List.of(), Map.of(), selectedProfile(), Map.of());
        stopDiffPanel.setGroups(List.of());
        scheduleHeatmapPanel.setSchedules(List.of());
        serviceTimelinePanel.setTimelines(List.of());
    }

    private void rematchCurrentRowsWithActiveProfile() {
        if (currentRows.isEmpty()) {
            return;
        }
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        DataSet activeDs = activeLayer != null ? activeLayer.getDataSet() : null;
        GtfsOperatorProfile profile = selectedProfile();
        List<Relation> osmRelations = GtfsOsmIntegrator.findCandidateRouteRelations(activeDs);
        Map<String, List<OsmPrimitive>> platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(activeDs, profile);
        List<GtfsVariant> variants = currentRows.stream().map(r -> GtfsOsmIntegrator.atBayOfRoute(r.variant,
            osmRelations, currentStops, platformsByRef, activeDs, profile)).collect(Collectors.toList());
        Map<String, GtfsRoute> routes = new HashMap<>();
        for (VariantRow r : currentRows) {
            if (r.route != null) {
                routes.put(r.variant.getRouteId(), r.route);
            }
        }
        List<List<Set<PlatformKey>>> variantPlatforms = new ArrayList<>(variants.size());
        for (GtfsVariant v : variants) {
            variantPlatforms.add(GtfsOsmIntegrator.resolveVariantCalls(v, routes.get(v.getRouteId()), currentStops,
                platformsByRef, activeDs, profile));
        }
        int[] matches = GtfsRouteMatcher.matchCalls(variants, variantPlatforms, osmRelations, routes, profile);
        List<VariantRow> rematched = new ArrayList<>(currentRows.size());
        for (int i = 0; i < currentRows.size(); i++) {
            VariantRow old = currentRows.get(i);
            Relation matchedRel = matches[i] >= 0 ? osmRelations.get(matches[i]) : null;
            rematched.add(new VariantRow(old.number, old.route, GtfsOsmIntegrator.atBayOfRoute(variants.get(i),
                asList(matchedRel), currentStops, platformsByRef, activeDs, profile), old.schedule, matchedRel));
        }
        currentRows = rematched;
        inspectedDataSet = activeDs;
    }

    private void loadFeedAsync() {
        String text = dirField.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        Path source = Path.of(text);
        Path cacheRoot = GtfsParquetCache.defaultCacheRoot();
        GtfsRecentFeeds.Entry known = GtfsRecentFeeds.find(cacheRoot, source);
        // a feed whose archive is gone is opened from the copy of its data
        final Path toOpen = known == null || known.existing() == null ? source : known.existing();
        if (currentFeedSource != null && !currentFeedSource.equals(source.toAbsolutePath().normalize())) {
            // every feed has its own lines to look for
            GtfsRecentFeeds.rememberFilter(cacheRoot, currentFeedSource, filterField.getText().trim());
            filterField.setText(known == null ? "" : known.filter());
        }
        currentFeedSource = source.toAbsolutePath().normalize();
        Config.getPref().put(PREF_LAST_DIR, source.toAbsolutePath().toString());
        final long myFeedGen = ++feedGeneration;
        inspectionGeneration++;
        currentFeed = null;
        allRoutes = List.of();
        allLines = List.of();
        routeById = Map.of();
        lineTreeRoot.removeAllChildren();
        lineTreeModel.reload();
        clearInspectedState();
        statusLabel.setText(tr("Loading GTFS feed from {0} (converting CSV/ZIP to Parquet cache if needed)...",
            source.getFileName()));

        new SwingWorker<LoadedFeedData, Void>() {
            @Override
            protected LoadedFeedData doInBackground() throws Exception {
                DuckDbGtfsFeed feed = DuckDbGtfsFeed.open(toOpen);
                List<GtfsRoute> routes = feed.loadRoutes();
                String feedId = GtfsParquetCache.referenceFeedId(source, feed.getDirectory());
                Map<String, String> agencyNames = feed.loadAgencies();
                return new LoadedFeedData(feed, routes, feedId, feed.loadAgencyNames(), agencyNames,
                    agencyNames.size() > 1 ? feed.loadStopAgencies() : Map.of());
            }

            @Override
            protected void done() {
                if (myFeedGen != feedGeneration) {
                    return;
                }
                try {
                    LoadedFeedData loaded = get();
                    currentFeed = loaded.feed;
                    currentFeedId = loaded.feedId;
                    currentAgencies = loaded.agencies;
                    currentAgencyNames = loaded.agencyNames;
                    currentStopAgencies = loaded.stopAgencies;
                    GtfsRecentFeeds.opened(cacheRoot, source, loaded.feed.getDirectory(), loaded.agencies);
                    allRoutes = loaded.routes;
                    Map<String, GtfsRoute> map = new HashMap<>();
                    for (GtfsRoute r : allRoutes) {
                        map.put(r.getRouteId(), r);
                    }
                    routeById = map;
                    GtfsOperatorProfile detected = GtfsOperatorProfile.forFeed(availableProfiles,
                        currentAgencies, allRoutes);
                    suppressProfileEvent = true;
                    try {
                        profileCombo.setSelectedItem(detected);
                    } finally {
                        suppressProfileEvent = false;
                    }
                    rebuildLines();
                    rawTablesPanel.setFeed(currentFeed, currentAgencyNames);
                    statusLabel.setText(trn("Loaded {0} line ({1} GTFS routes, profile: {2}). Select line and click Inspect.",
                        "Loaded {0} lines ({1} GTFS routes, profile: {2}). Select lines and click Inspect.",
                        allLines.size(), allLines.size(), allRoutes.size(), detected.getName())
                        + (currentFeed.hasTable("shapes") ? "" : " " + noShapes()));
                    if (!offerSetup()) {
                        offerAreaDownload(false);
                    }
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
        GtfsOperatorProfile profile = selectedProfile();
        allLines = GtfsLine.groupRoutes(allRoutes, profile);
        if (currentFeed != null) {
            GtfsReferenceLookup.publishFeed(currentFeed, currentFeedId, currentFeedSource.getFileName().toString(),
                currentFeedSource, profile, allLines);
        }
        refreshRouteList();
    }

    private void refreshRouteList() {
        String q = filterField.getText().trim().toLowerCase(Locale.ROOT);
        GtfsOperatorProfile profile = selectedProfile();
        lineTreeRoot.removeAllChildren();

        Map<String, DefaultMutableTreeNode> folderNodes = new LinkedHashMap<>();
        for (GtfsLine line : allLines) {
            if (!q.isEmpty() && !line.getDisplayLabel().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            String netCode = line.getNetwork();
            String folderLabel = netCode.isEmpty() ? trc("group of networks that are not listed separately", "Other") : profile.resolveNetworkDisplayName(netCode);
            DefaultMutableTreeNode folder = folderNodes.computeIfAbsent(folderLabel, label -> new DefaultMutableTreeNode(label));
            folder.add(new DefaultMutableTreeNode(line));
        }
        for (DefaultMutableTreeNode folder : folderNodes.values()) {
            lineTreeRoot.add(folder);
        }
        lineTreeModel.reload();
        if (!q.isEmpty() || folderNodes.size() <= 1) {
            for (int i = 0; i < lineTree.getRowCount(); i++) {
                lineTree.expandRow(i);
            }
        }
    }

    private List<GtfsLine> getSelectedLines() {
        TreePath[] paths = lineTree.getSelectionPaths();
        if (paths == null || paths.length == 0) {
            return List.of();
        }
        List<GtfsLine> selected = new ArrayList<>();
        for (TreePath path : paths) {
            Object comp = path.getLastPathComponent();
            if (comp instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof GtfsLine line) {
                selected.add(line);
            }
        }
        return selected;
    }

    private void loadSelectedRoutesAsync() {
        loadSelectedRoutesAsync(false);
    }

    /**
     * Loads the routes of the selected lines into the variants table.
     *
     * @param selectMatched whether to select the matched OSM route relations of all those routes afterwards
     */
    private void loadSelectedRoutesAsync(boolean selectMatched) {
        List<GtfsLine> selected = getSelectedLines();
        if (currentFeed == null || selected.isEmpty()) {
            return;
        }
        final long myFeedGen = feedGeneration;
        final long myInspectGen = ++inspectionGeneration;
        final DuckDbGtfsFeed feedSnapshot = currentFeed;
        final String feedIdSnapshot = currentFeedId;
        final Map<String, GtfsRoute> routeByIdSnapshot = new HashMap<>(routeById);
        final GtfsOperatorProfile profileSnapshot = selectedProfile();
        List<String> routeIds = selected.stream()
            .flatMap(l -> l.getRouteIds().stream())
            .distinct()
            .collect(Collectors.toList());
        boolean dropShorter = dropShorterBox.isSelected();
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        DataSet activeDs = activeLayer != null ? activeLayer.getDataSet() : null;

        statusLabel.setText(trn("Analyzing stop patterns and schedules for {0} route...",
            "Analyzing stop patterns and schedules for {0} routes...",
            routeIds.size(), routeIds.size()));

        new SwingWorker<LoadedRouteData, Void>() {
            @Override
            protected LoadedRouteData doInBackground() throws Exception {
                List<GtfsVariant> variants = new ArrayList<>(feedSnapshot.loadRouteVariants(routeIds, dropShorter));
                Set<String> neededStops = new HashSet<>();
                for (GtfsVariant v : variants) {
                    neededStops.addAll(v.getAllStopIds());
                }
                Map<String, GtfsStop> stops = feedSnapshot.loadStopsAndNamesakes(neededStops);
                List<GtfsVariantSchedule> schedules = feedSnapshot.loadSchedules(routeIds, variants);
                // the shorter variants that were dropped: when they run goes in a tag of the route that stands for them
                List<GtfsVariant> shorter = variants.stream().flatMap(v -> v.getSubVariants().stream())
                    .collect(Collectors.toList());
                List<GtfsVariantSchedule> shorterSchedules = feedSnapshot.loadSchedules(routeIds, shorter);
                IdentityHashMap<GtfsVariant, String> shorterHours = new IdentityHashMap<>();
                for (int i = 0; i < shorter.size(); i++) {
                    GtfsVariantSchedule s = i < shorterSchedules.size() ? shorterSchedules.get(i) : null;
                    shorterHours.put(shorter.get(i), s == null ? "" : s.getOpeningHours());
                }

                List<Relation> osmRelations = GtfsOsmIntegrator.findCandidateRouteRelations(activeDs);
                Map<String, List<OsmPrimitive>> platformsByRef =
                    GtfsOsmIntegrator.indexPlatformsByRef(activeDs, profileSnapshot);
                List<List<Set<PlatformKey>>> variantPlatforms = new ArrayList<>(variants.size());
                variants.replaceAll(v -> GtfsOsmIntegrator.atBayOfRoute(v, osmRelations, stops, platformsByRef, activeDs,
                    profileSnapshot));
                for (GtfsVariant v : variants) {
                    variantPlatforms.add(GtfsOsmIntegrator.resolveVariantCalls(v, routeByIdSnapshot.get(v.getRouteId()),
                        stops, platformsByRef, activeDs, profileSnapshot));
                }
                int[] matches = GtfsRouteMatcher.matchCalls(variants, variantPlatforms, osmRelations,
                    routeByIdSnapshot, profileSnapshot);

                List<VariantRow> rows = new ArrayList<>(variants.size());
                for (int i = 0; i < variants.size(); i++) {
                    GtfsVariant v = variants.get(i);
                    GtfsVariantSchedule sched = i < schedules.size() ? schedules.get(i) : null;
                    Relation matchedRel = matches[i] >= 0 ? osmRelations.get(matches[i]) : null;
                    rows.add(new VariantRow(i + 1, routeByIdSnapshot.get(v.getRouteId()),
                        GtfsOsmIntegrator.atBayOfRoute(v, asList(matchedRel), stops, platformsByRef, activeDs, profileSnapshot),
                        sched, matchedRel));
                }
                return new LoadedRouteData(rows, stops, activeDs, shorterHours, feedSnapshot.loadStationUse());
            }

            @Override
            protected void done() {
                if (myFeedGen != feedGeneration || myInspectGen != inspectionGeneration) {
                    return;
                }
                try {
                    LoadedRouteData data = get();
                    currentRows = data.rows;
                    currentStops = data.stops;
                    currentShorterHours = data.shorterHours;
                    currentStationUse = data.stationUse;
                    syncOsmCache(feedIdSnapshot, feedSnapshot, profileSnapshot, data.rows);
                    inspectedDataSet = data.dataSet;
                    applyTableFilter();
                    SwingUtilities.invokeLater(GtfsBrowserDialog.this::proposeStopKey);
                    showVariantCount();
                    if (selectMatched) {
                        variantTable.selectAll();
                        int count = selectMatchedRelations(tableModel.rows, false);
                        if (count > 0) {
                            statusLabel.setText(statusLabel.getText() + " "
                            + trn("Selected {0} OSM route relation.", "Selected {0} OSM route relations.", count, count));
                        }
                    }
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Failed to analyze routes."));
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Error analyzing GTFS routes:\n{0}", e.getMessage()),
                        tr("GTFS Analysis Error"), JOptionPane.ERROR_MESSAGE);
                } finally {
                    loadApplyBtn.setEnabled(true);
                }
            }
        }.execute();
    }

    private Map<String, GtfsLine> lineByRouteId() {
        Map<String, GtfsLine> lineByRouteId = new HashMap<>();
        for (GtfsLine line : allLines) {
            for (String rid : line.getRouteIds()) {
                lineByRouteId.put(rid, line);
            }
        }
        return lineByRouteId;
    }

    /** Finds the stops that tell the variants with the same termini apart, whether they are shown or not. */
    private static Map<GtfsVariant, List<String>> findVia(List<VariantRow> rows, Map<String, GtfsLine> lines,
        Map<String, GtfsStop> stops, GtfsOperatorProfile profile, Map<String, GtfsVia.Use> use) {
        int temporaryMaxDays = profile.getScheduleOptions().temporaryMaxDays();
        List<List<String>> via = GtfsVia.find(rows.stream().map(r -> {
            GtfsLine line = lines.get(r.variant.getRouteId());
            return GtfsVia.trail(line == null ? r.variant.getRouteId() : line.getRouteIds().get(0), r.variant, stops, profile,
                use, r.schedule != null && r.schedule.isShortLived(temporaryMaxDays));
        }).toList());
        IdentityHashMap<GtfsVariant, List<String>> result = new IdentityHashMap<>();
        for (int i = 0; i < via.size(); i++) {
            if (!via.get(i).isEmpty()) {
                result.put(rows.get(i).variant, via.get(i));
            }
        }
        return result;
    }

    private static boolean isUncommon(GtfsVariantSchedule schedule) {
        return schedule != null && schedule.getCategory() == ScheduleCategory.UNCOMMON;
    }

    private static boolean isTemporary(GtfsVariantSchedule schedule, int maxDays) {
        return schedule != null && schedule.isShortLived(maxDays);
    }

    /** Says how many variants the selected lines have, and how many of them the boxes above the table hide. */
    private void showVariantCount() {
        long matchedCount = currentRows.stream().filter(r -> r.matchedRelation != null).count();
        String found = trn("Found {0} variant ({1} matched to active OSM layer).",
            "Found {0} variants ({1} matched to active OSM layer).", currentRows.size(), currentRows.size(), matchedCount);
        String hidden = hiddenNote(currentRows.stream().map(r -> r.schedule).toList(), excludeUncommonBox, hideTemporaryBox,
            selectedProfile().getScheduleOptions().temporaryMaxDays());
        statusLabel.setText(hidden.isEmpty() ? found : found + " " + hidden);
    }

    /**
     * Says how many variants are hidden, and which boxes to untick to see them.
     *
     * @param schedules the schedules of all variants; null for a variant without one, which is always shown
     * @param uncommonBox the box that hides the uncommon variants
     * @param temporaryBox the box that hides the temporary ones
     * @param maxDays the longest lifespan in days of a temporary variant
     * @return the sentence, empty if nothing is hidden
     */
    static String hiddenNote(List<GtfsVariantSchedule> schedules, JCheckBox uncommonBox, JCheckBox temporaryBox, int maxDays) {
        List<GtfsVariantSchedule> uncommon = uncommonBox.isSelected()
            ? schedules.stream().filter(GtfsBrowserDialog::isUncommon).toList() : List.of();
        List<GtfsVariantSchedule> temporary = temporaryBox.isSelected()
            ? schedules.stream().filter(s -> isTemporary(s, maxDays)).toList() : List.of();
        long hidden = Stream.concat(uncommon.stream(), temporary.stream()).distinct().count();
        if (hidden == 0) {
            return "";
        }
        List<String> boxes = new ArrayList<>();
        if (!uncommon.isEmpty()) {
            boxes.add(uncommonBox.getText());
        }
        if (!temporary.isEmpty()) {
            boxes.add(temporaryBox.getText());
        }
        return trn("{0} variant is hidden. To see it, untick: {1}.", "{0} variants are hidden. To see them, untick: {1}.",
            hidden, hidden, String.join(", ", boxes));
    }

    private void applyTableFilter() {
        currentVia = findVia(currentRows, lineByRouteId(), currentStops, selectedProfile(), currentStationUse);
        boolean excludeUncommon = excludeUncommonBox.isSelected();
        boolean hideTemporary = hideTemporaryBox.isSelected();
        GtfsOperatorProfile profile = selectedProfile();
        int temporaryMaxDays = profile.getScheduleOptions().temporaryMaxDays();
        // filling the table again clears its selection: the trips that were selected stay selected
        List<VariantRow> wereSelected = getSelectedVariantRows();
        boolean allWereSelected = !wereSelected.isEmpty() && wereSelected.size() == tableModel.getRowCount();
        Set<String> selectedKeys = wereSelected.stream().map(GtfsBrowserDialog::variantKey).collect(Collectors.toSet());
        List<VariantRow> visible = currentRows.stream()
            .filter(r -> !(excludeUncommon && isUncommon(r.schedule)))
            .filter(r -> !(hideTemporary && isTemporary(r.schedule, temporaryMaxDays)))
            .collect(Collectors.toList());
        tableModel.setRows(visible, currentStops, profile, currentVia);
        for (int i = 0; i < visible.size(); i++) {
            if (allWereSelected || selectedKeys.contains(variantKey(visible.get(i)))) {
                int viewRow = variantTable.convertRowIndexToView(i);
                if (viewRow >= 0) {
                    variantTable.addRowSelectionInterval(viewRow, viewRow);
                }
            }
        }
        autoSizeVariantTableColumns();

        // Update 7x24 Schedule Heatmap tab & 24h Service Timeline tab.
        List<ScheduleCardData> cards = new ArrayList<>(visible.size());
        List<TimelineRowData> timelineRows = new ArrayList<>(visible.size());
        for (VariantRow r : visible) {
            String ft = tableModel.formatFromTo(r);
            cards.add(new ScheduleCardData(r.number, ft, r.schedule));
            timelineRows.add(new TimelineRowData(r.number, ft, r.schedule));
        }
        scheduleHeatmapPanel.setSchedules(cards);
        serviceTimelinePanel.setTimelines(timelineRows);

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

    /** Returns what tells a trip pattern from the others, also after the list was loaded again. */
    private static List<Relation> asList(Relation relation) {
        return relation == null ? List.of() : List.of(relation);
    }

    /** Returns what identifies the variant of a row, whichever of its terminus bays is used. */
    private static String variantKey(VariantRow row) {
        return row.variant.getRouteId() + '\u001f' + String.join("\u001f",
            row.variant.bayVariantsOrSelf().get(0).getStopIds());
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
            result.add(tableModel.getRow(variantTable.convertRowIndexToModel(idx)));
        }
        return result;
    }

    /** What a step of {@link #runSelectedActions} does when it is done, or when it cannot go on. */
    private record Continuation(Runnable next, Runnable abort) {
    }

    private static void proceed(Continuation k) {
        if (k != null) {
            k.next().run();
        }
    }

    private static void giveUp(Continuation k) {
        if (k != null) {
            k.abort().run();
        }
    }

    private void createReferenceLayers(JButton button, List<VariantRow> selected, Continuation k) {
        if (currentFeed == null || selected.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            giveUp(k);
            return;
        }
        Map<String, GtfsLine> linesByRoute = new HashMap<>();
        for (GtfsLine line : allLines) {
            for (String routeId : line.getRouteIds()) {
                linesByRoute.put(routeId, line);
            }
        }
        OsmDataLayer editLayer = MainApplication.getLayerManager().getEditLayer();
        boolean bindMatches = editLayer != null && editLayer.getDataSet() == inspectedDataSet;
        Map<GtfsLine, List<GtfsReferenceCapture.Selection>> selections = new LinkedHashMap<>();
        for (VariantRow row : selected) {
            GtfsLine line = linesByRoute.get(row.variant.getRouteId());
            if (line != null && row.route != null) {
                long relationId = bindMatches && row.matchedRelation != null && row.matchedRelation.isUsable()
                    ? row.matchedRelation.getId() : 0;
                selections.computeIfAbsent(line, ignored -> new ArrayList<>())
                    .add(new GtfsReferenceCapture.Selection(row.route, row.variant, row.schedule, relationId));
            }
        }
        if (selections.isEmpty()) {
            proceed(k);
            return;
        }

        DuckDbGtfsFeed feed = currentFeed;
        String feedId = currentFeedId;
        String feedSource = currentFeedSource.getFileName().toString();
        GtfsOperatorProfile profile = selectedProfile();
        long generation = feedGeneration;
        if (button != null) {
            button.setEnabled(false);
        }
        statusLabel.setText(tr("Capturing selected GTFS variants…"));
        new SwingWorker<List<GtfsReferenceSnapshot>, Void>() {
            @Override
            protected List<GtfsReferenceSnapshot> doInBackground() throws Exception {
                List<GtfsReferenceSnapshot> captured = new ArrayList<>();
                for (Map.Entry<GtfsLine, List<GtfsReferenceCapture.Selection>> line : selections.entrySet()) {
                    captured.add(GtfsReferenceCapture.capture(feed, feedId, feedSource, profile, line.getKey(),
                        line.getValue()));
                }
                return captured;
            }

            @Override
            protected void done() {
                if (button != null) {
                    button.setEnabled(true);
                }
                if (!isDisplayable() || generation != feedGeneration || profile != selectedProfile()) {
                    giveUp(k);
                    return;
                }
                try {
                    List<GtfsReferenceSnapshot> captured = get();
                    captured.forEach(GtfsReferenceCapture::addLayer);
                    statusLabel.setText(trn("The GTFS layer of {0} line is ready.",
                        "The GTFS layers of {0} lines are ready.",
                        captured.size(), captured.size()));
                    proceed(k);
                } catch (Exception e) {
                    giveUp(k);
                    Logging.warn(e);
                    statusLabel.setText(tr("Could not create the GTFS layers."));
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Could not create the GTFS layers:\n{0}", e.getMessage()),
                        tr("GTFS layers"), JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void loadGpxAsync(List<VariantRow> selected, Continuation k) {
        if (currentFeed == null || selected.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            giveUp(k);
            return;
        }
        final DuckDbGtfsFeed feedSnapshot = currentFeed;
        final String feedId = currentFeedId;
        final GtfsOperatorProfile profile = selectedProfile();
        final Map<String, GtfsStop> stopsSnapshot = new HashMap<>(currentStops);
        final long myFeedGen = feedGeneration;
        statusLabel.setText(trn("Loading the GTFS shape of {0} variant as GPX layer...",
            "Loading the GTFS shapes of {0} variants as GPX layers...", selected.size(), selected.size()));

        new SwingWorker<LoadedShapes, Void>() {
            @Override
            protected LoadedShapes doInBackground() throws Exception {
                return loadShapes(feedSnapshot, selected, stopsSnapshot);
            }

            @Override
            protected void done() {
                if (myFeedGen != feedGeneration) {
                    giveUp(k);
                    return;
                }
                try {
                    LoadedShapes loaded = get();
                    List<GpxLayer> layers = new ArrayList<>();
                    loaded.linked.forEach((row, points) ->
                        layers.add(GtfsReferenceLayer.buildGpxLayer(feedId, profile, row.route, row.variant, points,
                            stopsSnapshot, gpxComment(row))));
                    chooseShapes(loaded.matched, stopsSnapshot).forEach((row, shape) -> {
                        GpxLayer layer = GtfsReferenceLayer.buildGpxLayer(feedId, profile, row.route, row.variant,
                            shape.points(), stopsSnapshot, gpxComment(row));
                        String name = tr("{0} (shape {1}, matched by its course)", layer.getName(), shape.shapeId());
                        layer.setName(name);
                        layer.data.getTracks().forEach(track -> track.put(GpxConstants.GPX_NAME, name));
                        layers.add(layer);
                    });
                    OsmDataLayer editLayer = MainApplication.getLayerManager().getEditLayer();
                    for (GpxLayer layer : layers) {
                        MainApplication.getLayerManager().addLayer(layer);
                    }
                    if (editLayer != null) {
                        // adding a layer activates it; the next steps work on the OSM data
                        MainApplication.getLayerManager().setActiveLayer(editLayer);
                    }
                    statusLabel.setText(trn("Added {0} GPX layer to JOSM.",
                        "Added {0} GPX layers to JOSM.",
                        layers.size(), layers.size()));
                    if (!loaded.without.isEmpty()) {
                        String why = String.join("\n", loaded.without);
                        if (k == null && layers.isEmpty()) {
                            JOptionPane.showMessageDialog(GtfsBrowserDialog.this, why);
                        } else {
                            new Notification(why).setIcon(JOptionPane.INFORMATION_MESSAGE)
                                .setDuration(Notification.TIME_LONG).show();
                        }
                    }
                    proceed(k);
                } catch (Exception e) {
                    giveUp(k);
                    Logging.warn(e);
                    JOptionPane.showMessageDialog(GtfsBrowserDialog.this,
                        tr("Could not load GTFS shapes:\n{0}", e.getMessage()),
                        tr("GPX Load Error"), JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private static String gpxComment(VariantRow row) {
        return row.schedule != null && !row.schedule.getOpeningHours().isEmpty()
            ? "opening_hours: " + row.schedule.getOpeningHours() : "";
    }

    /**
     * The shapes of the selected variants.
     *
     * @param linked the shapes that the feed gives for the variants
     * @param matched for a feed that does not say which shape a trip has: the shapes that fit
     * @param without why the other variants have no shape to show, for the user
     */
    private record LoadedShapes(Map<VariantRow, List<GtfsShapePoint>> linked,
        Map<VariantRow, List<GtfsShapes.Candidate>> matched, List<String> without) {
    }

    private static String noShapes() {
        return tr("This feed has no shapes (no shapes.txt), so there is no GPX track for any of its lines.");
    }

    private static LoadedShapes loadShapes(DuckDbGtfsFeed feed, List<VariantRow> rows, Map<String, GtfsStop> stops)
        throws java.sql.SQLException {
        Map<VariantRow, List<GtfsShapePoint>> linked = new LinkedHashMap<>();
        Map<VariantRow, List<GtfsShapes.Candidate>> matched = new LinkedHashMap<>();
        List<String> without = new ArrayList<>();
        if (!feed.hasTable("shapes")) {
            return new LoadedShapes(linked, matched, List.of(noShapes()));
        }
        if (!feed.linksShapes()) {
            Map<GtfsVariant, List<GtfsShapes.Candidate>> found = feed.findShapes(
                rows.stream().map(r -> r.variant).toList(), stops);
            for (VariantRow row : rows) {
                List<GtfsShapes.Candidate> shapes = found.getOrDefault(row.variant, List.of());
                if (!shapes.isEmpty()) {
                    matched.put(row, shapes);
                }
            }
            int none = rows.size() - matched.size();
            if (none > 0) {
                without.add(tr("This feed does not say which shape belongs to which trip.") + "\n"
                    + trn("For {0} selected variant it has no shape that follows the road.",
                        "For {0} selected variants it has no shape that follows the road.", none, none));
            }
            return new LoadedShapes(linked, matched, without);
        }
        Set<String> ids = rows.stream().map(r -> r.variant.getShapeId()).filter(id -> !id.isEmpty())
            .collect(Collectors.toSet());
        Map<String, List<GtfsShapePoint>> shapes = feed.loadShapes(ids);
        ids.removeAll(shapes.keySet());
        Set<String> straight = feed.shapesThatOnlyConnectStops(ids);
        int straightCount = 0;
        int none = 0;
        for (VariantRow row : rows) {
            List<GtfsShapePoint> points = shapes.get(row.variant.getShapeId());
            if (points != null && points.size() >= 2) {
                linked.put(row, points);
            } else if (straight.contains(row.variant.getShapeId())) {
                straightCount++;
            } else {
                none++;
            }
        }
        if (straightCount > 0) {
            without.add(trn("The shape of {0} selected variant only has straight lines between the stops: not loaded.",
                "The shapes of {0} selected variants only have straight lines between the stops: not loaded.",
                straightCount, straightCount));
        }
        if (none > 0) {
            without.add(trn("{0} selected variant does not have a GTFS shape.",
                "{0} selected variants do not have a GTFS shape.", none, none));
        }
        return new LoadedShapes(linked, matched, without);
    }

    /** Returns the shape to load per variant; asks where several fit. */
    private Map<VariantRow, GtfsShapes.Candidate> chooseShapes(Map<VariantRow, List<GtfsShapes.Candidate>> matched,
        Map<String, GtfsStop> stops) {
        Map<VariantRow, GtfsShapes.Candidate> chosen = new LinkedHashMap<>();
        Map<VariantRow, JComboBox<String>> boxes = new LinkedHashMap<>();
        JPanel panel = new JPanel(new GridLayout(0, 1, 0, 4));
        panel.add(new JLabel(tr("The feed does not say which shape belongs to which trip, and several fit:")));
        matched.forEach((row, shapes) -> {
            if (shapes.size() == 1) {
                chosen.put(row, shapes.get(0));
                return;
            }
            JComboBox<String> box = new JComboBox<>();
            for (GtfsShapes.Candidate shape : shapes) {
                box.addItem(tr("shape {0}: {1} km, at most {2} m from a stop", shape.shapeId(),
                    String.format("%.1f", GtfsScheduleAnalyzer.shapeDistanceKm(shape.points())),
                    Math.round(shape.stopDistance())));
            }
            box.addItem(tr("do not load a shape"));
            JLabel label = new JLabel(row.number + ". " + GtfsGpxBuilder.buildLayerName(row.route, row.variant, stops));
            label.putClientProperty("html.disable", true);
            label.setLabelFor(box);
            panel.add(label);
            panel.add(box);
            boxes.put(row, box);
        });
        if (!boxes.isEmpty()) {
            JPanel top = new JPanel(new BorderLayout());
            top.add(panel, BorderLayout.NORTH);
            JScrollPane scroll = new JScrollPane(top);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            Dimension size = scroll.getPreferredSize();
            scroll.setPreferredSize(new Dimension(size.width + 24, Math.min(size.height + 8, 400)));
            boolean load = JOptionPane.showConfirmDialog(this, scroll, tr("Choose the GTFS shape"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.OK_OPTION;
            boxes.forEach((row, box) -> {
                List<GtfsShapes.Candidate> shapes = matched.get(row);
                if (load && box.getSelectedIndex() >= 0 && box.getSelectedIndex() < shapes.size()) {
                    chosen.put(row, shapes.get(box.getSelectedIndex()));
                }
            });
        }
        return chosen;
    }

    /**
     * Selects the OSM relations matched to {@code rows} in the active OSM layer. The current match of a row
     * is used, so rows from before an apply find the relations that apply created.
     *
     * @param interactive whether to complain with a dialog when there is nothing to select
     * @return the number of relations selected
     */
    private int selectMatchedRelations(List<VariantRow> rows, boolean interactive) {
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        if (activeLayer == null) {
            if (interactive) {
                JOptionPane.showMessageDialog(this, tr("No active OSM edit layer."));
            }
            return 0;
        }
        DataSet activeDs = activeLayer.getDataSet();
        Set<String> variants = rows.stream().map(GtfsBrowserDialog::variantKey).collect(Collectors.toSet());
        List<Relation> toSelect = currentRows.stream()
            .filter(r -> variants.contains(variantKey(r)))
            .map(r -> r.matchedRelation)
            .filter(r -> r != null && r.getDataSet() == activeDs && !r.isDeleted())
            .distinct()
            .collect(Collectors.toList());
        if (toSelect.isEmpty()) {
            if (interactive) {
                JOptionPane.showMessageDialog(this, tr("None of the selected variants have a matched OSM relation."));
            }
            return 0;
        }
        activeDs.setSelected(toSelect);
        selectedHere = Set.copyOf(toSelect);
        return toSelect.size();
    }

    /** Loads the GPX, creates the references, creates / updates the OSM routes and selects them. */
    private void runSelectedActions(JButton button) {
        List<VariantRow> selected = getSelectedVariantRows();
        if (currentFeed == null || selected.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            return;
        }
        GtfsLoadChoicesDialog.LoadChoices choices = GtfsLoadChoicesDialog.showDialog(this);
        if (choices == null || !choices.anySelected()) {
            return;
        }
        // before the OSM data is loaded: that takes a while, and the mapper may go on working meanwhile
        List<PrimitiveId> pointedOut = choices.applyOsm() ? relationsSelectedByMapper() : List.of();
        button.setEnabled(false);
        Runnable finished = () -> button.setEnabled(true);
        Set<Integer> numbers = selected.stream().map(r -> r.number).collect(Collectors.toSet());

        java.util.function.Consumer<List<VariantRow>> withRows = rows -> {
            if (rows == null) {
                finished.run();
                return;
            }
            Continuation applyAndSelect = new Continuation(() -> {
                try {
                    List<VariantRow> done = choices.applyOsm() ? applyVariantsToOsm(rows) : rows;
                    boolean ok = !done.isEmpty();
                    if (ok && choices.selectOsm()) {
                        int count = selectMatchedRelations(done, false);
                        statusLabel.setText(trn("Done for {0} variant.", "Done for {0} variants.",
                            done.size(), done.size())
                            + " " + trn("{0} relation selected.", "{0} relations selected.", count, count));
                    } else if (ok) {
                        statusLabel.setText(trn("Done for {0} variant.", "Done for {0} variants.",
                            done.size(), done.size()));
                    }
                } finally {
                    finished.run();
                }
            }, finished);

            Continuation afterGpx = choices.createReference()
                ? new Continuation(() -> createReferenceLayers(null, rows, applyAndSelect), finished)
                : applyAndSelect;

            Runnable afterMembers = choices.loadGpx()
                ? () -> loadGpxAsync(rows, afterGpx)
                : () -> proceed(afterGpx);

            if (choices.loadOsm() || choices.applyOsm()) {
                List<Relation> matched = rows.stream().map(r -> r.matchedRelation)
                    .filter(r -> r != null && r.getDataSet() != null && !r.isDeleted())
                    .distinct().collect(Collectors.toList());
                int downloading = MemberLoader.download(matched,
                    afterMembers);
                if (downloading > 0) {
                    statusLabel.setText(trn("Downloading the members of {0} route…",
                        "Downloading the members of {0} routes…", downloading, downloading));
                }
            } else {
                afterMembers.run();
            }
        };

        Continuation afterData = new Continuation(() -> {
            List<VariantRow> found = currentRows.stream().filter(r -> numbers.contains(r.number))
                .collect(Collectors.toList());
            if (choices.applyOsm()) {
                withExistingRoutes(found, pointedOut, withRows);
            } else {
                withRows.accept(found);
            }
        }, finished);

        if (choices.loadOsm()) {
            if (DuckDbBridge.isAvailable()) {
                loadOsmData(selected, true, afterData);
            } else if (MainApplication.getLayerManager().getEditLayer() != null) {
                proceed(afterData);
            } else {
                JOptionPane.showMessageDialog(this, tr("Please open or create an OSM data layer first, or install the "
                    + "''duckdb-geoparquet'' plugin so that the OSM data can be fetched automatically."));
                finished.run();
            }
        } else {
            proceed(afterData);
        }
    }

    /**
     * Returns the relations the mapper selected, on the map or else in the list of relations. Those that this window
     * selected itself do not count.
     */
    private List<PrimitiveId> relationsSelectedByMapper() {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null) {
            return List.of();
        }
        DataSet ds = layer.getDataSet();
        Collection<Relation> selected = ds.getSelectedRelations();
        if (!selected.isEmpty() && !selectedHere.equals(Set.copyOf(selected))
            && !SelectedRoutes.routes(SelectedRoutes.ids(selected), ds).isEmpty()) {
            return SelectedRoutes.ids(selected);
        }
        MapFrame map = MainApplication.getMap();
        return map == null || map.relationListDialog == null ? List.of()
            : SelectedRoutes.ids(map.relationListDialog.getSelectedRelations().stream()
                .filter(r -> !selectedHere.contains(r)).toList());
    }

    /**
     * Asks about the routes in OSM that may be the ones of the variants without a route: first those the mapper
     * selected, then those of another operator.
     *
     * @param pointedOut the relations the mapper selected
     * @param then gets the rows, with those routes where the mapper said so; null if nothing is to be done
     */
    private void withExistingRoutes(List<VariantRow> rows, List<PrimitiveId> pointedOut,
        java.util.function.Consumer<List<VariantRow>> then) {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null || (inspectedDataSet != null && inspectedDataSet != layer.getDataSet())) {
            then.accept(rows);
            return;
        }
        Set<Relation> inUse = rows.stream().map(r -> r.matchedRelation).collect(Collectors.toSet());
        List<Relation> routes = SelectedRoutes.routes(pointedOut, layer.getDataSet()).stream()
            .filter(r -> !inUse.contains(r)).toList();
        if (routes.isEmpty() || rows.stream().noneMatch(r -> r.matchedRelation == null && r.route != null)) {
            then.accept(withRoutesOfOtherOperators(rows, Set.of()));
            return;
        }
        // their stops have to be known to tell how much they look like the variants
        int downloading = MemberLoader.download(routes, () -> {
            List<VariantRow> chosen = withSelectedRoutes(rows, routes, layer.getDataSet());
            then.accept(chosen == null ? null : withRoutesOfOtherOperators(chosen, routes));
        });
        if (downloading > 0) {
            statusLabel.setText(trn("Downloading the members of {0} route…",
                "Downloading the members of {0} routes…", downloading, downloading));
        }
    }

    /**
     * Asks which of the selected routes to use for the variants without a route.
     *
     * @return the rows, with those routes where the mapper said so; null if nothing is to be done
     */
    private List<VariantRow> withSelectedRoutes(List<VariantRow> rows, List<Relation> routes, DataSet ds) {
        GtfsOperatorProfile profile = selectedProfile();
        Map<String, List<OsmPrimitive>> platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(ds, profile);
        List<SelectedRoutes.Wanted> wanted = rows.stream().filter(r -> r.matchedRelation == null && r.route != null)
            .map(r -> new SelectedRoutes.Wanted(r.variant, r.route, label(r),
                VariantCalls.of(r.variant, r.route, currentStops, platformsByRef, ds, profile))).toList();
        Map<Relation, String> matchedTo = new HashMap<>();
        for (VariantRow r : currentRows) {
            if (r.matchedRelation != null && r.route != null) {
                matchedTo.put(r.matchedRelation, label(r));
            }
        }
        return withRoutes(rows, SelectedRoutes.ask(this, wanted, routes, matchedTo, profile));
    }

    private String label(VariantRow row) {
        return row.number + ": " + (row.route.getShortName() + " " + fromTo(row.variant)).trim();
    }

    /** Returns the rows with the routes chosen for them; null if {@code chosen} is null. */
    private static List<VariantRow> withRoutes(List<VariantRow> rows, Map<GtfsVariant, Relation> chosen) {
        return chosen == null ? null : rows.stream().map(r -> !chosen.containsKey(r.variant) ? r
            : new VariantRow(r.number, r.route, r.variant, r.schedule, chosen.get(r.variant))).collect(Collectors.toList());
    }

    /**
     * Asks whether the routes that OSM has under another operator are the ones of the variants without a route.
     *
     * @param askedAbout the routes that the mapper was already asked about
     * @return the rows, with those routes where the mapper said so; null if nothing is to be done
     */
    private List<VariantRow> withRoutesOfOtherOperators(List<VariantRow> rows, Collection<Relation> askedAbout) {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null || (inspectedDataSet != null && inspectedDataSet != layer.getDataSet())) {
            return rows;
        }
        List<VariantRow> without = rows.stream().filter(r -> r.matchedRelation == null && r.route != null)
            .collect(Collectors.toList());
        Map<String, GtfsRoute> routes = new HashMap<>();
        IdentityHashMap<GtfsVariant, String> labels = new IdentityHashMap<>();
        for (VariantRow r : without) {
            routes.put(r.variant.getRouteId(), r.route);
            labels.put(r.variant, label(r));
        }
        GtfsOperatorProfile profile = selectedProfile();
        Set<Relation> used = new HashSet<>(askedAbout);
        currentRows.stream().map(r -> r.matchedRelation).filter(java.util.Objects::nonNull).forEach(used::add);
        List<OtherOperatorRoutes.Candidate> candidates = OtherOperatorRoutes.find(
            without.stream().map(r -> r.variant).collect(Collectors.toList()),
            used, currentStops, routes, layer.getDataSet(), profile);
        if (candidates.isEmpty()) {
            return rows;
        }
        return withRoutes(rows, OtherOperatorRoutes.ask(this, candidates, labels,
            profile.forRoute(without.get(0).route).getOperatorTag()));
    }

    /** Returns the names of the first and the last stop of a variant. */
    private String fromTo(GtfsVariant variant) {
        List<String> ids = variant.getStopIds();
        GtfsStop first = ids.isEmpty() ? null : currentStops.get(ids.get(0));
        GtfsStop last = ids.isEmpty() ? null : currentStops.get(ids.get(ids.size() - 1));
        GtfsOperatorProfile profile = selectedProfile();
        return first == null || last == null ? variant.getHeadsign()
            : profile.normalizeStopName(first) + " → " + profile.normalizeStopName(last);
    }

    /**
     * Asks what to do with the variants whose matched route has changes of the mapper that are not uploaded yet.
     *
     * @return the variants to apply; empty if none is to be applied
     */
    private List<VariantRow> confirmUnsavedRoutes(List<VariantRow> rows) {
        List<VariantRow> unsaved = rows.stream().filter(r -> GtfsUnsavedRoutes.hasOtherChanges(r.matchedRelation))
            .collect(Collectors.toList());
        if (unsaved.isEmpty()) {
            return rows;
        }
        JList<String> list = new JList<>(unsaved.stream()
            .map(r -> r.number + ": " + VariantTableModel.describe(r.matchedRelation)).toArray(String[]::new));
        list.setVisibleRowCount(Math.min(unsaved.size(), 10));
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.add(new JLabel(trn(
            "This route has changes that are not uploaded yet. Its tags and stops would be overwritten from GTFS:",
            "These {0} routes have changes that are not uploaded yet. Their tags and stops would be overwritten from GTFS:",
            unsaved.size(), unsaved.size())), BorderLayout.NORTH);
        panel.add(new JScrollPane(list), BorderLayout.CENTER);
        String overwrite = tr("Overwrite");
        String leaveOut = tr("Leave out");
        String cancel = tr("Cancel");
        int choice = JOptionPane.showOptionDialog(this, panel, tr("Routes with unsaved changes"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null,
            new String[] {overwrite, leaveOut, cancel}, leaveOut);
        return switch (choice) {
            case 0 -> rows;
            case 1 -> rows.stream().filter(r -> !unsaved.contains(r)).collect(Collectors.toList());
            default -> List.of();
        };
    }

    /** Applies the variants and returns those that were applied. */
    private List<VariantRow> applyVariantsToOsm(List<VariantRow> requested) {
        OsmDataLayer activeLayer = MainApplication.getLayerManager().getEditLayer();
        if (activeLayer == null) {
            JOptionPane.showMessageDialog(this, tr("Please open or create an OSM data layer first."));
            return List.of();
        }
        if (requested.isEmpty()) {
            JOptionPane.showMessageDialog(this, tr("Select one or more route variants in the table first."));
            return List.of();
        }
        DataSet ds = activeLayer.getDataSet();
        if (inspectedDataSet != null && inspectedDataSet != ds) {
            JOptionPane.showMessageDialog(this,
                tr("The active OSM edit layer changed since these routes were inspected.\n"
                    + "Re-matching against the active layer now; please review and click Apply again."),
                tr("Active OSM Layer Changed"), JOptionPane.WARNING_MESSAGE);
            rematchCurrentRowsWithActiveProfile();
            applyTableFilter();
            return List.of();
        }
        List<VariantRow> selected = confirmUnsavedRoutes(requested);
        if (selected.isEmpty()) {
            statusLabel.setText(tr("No route variant was applied."));
            return selected;
        }
        boolean createMissing = createMissingStopsBox.isSelected();
        GtfsOperatorProfile profile = selectedProfile();

        Map<String, GtfsLine> lineByRouteId = lineByRouteId();
        Map<GtfsLine, List<GtfsOsmIntegrator.VariantApplySpec>> specsByLine = new LinkedHashMap<>();
        // the profile may leave out when the shorter variants run
        boolean shorterHours = profile.getScheduleOptions().shorterVariantOpeningHours();
        for (VariantRow row : selected) {
            GtfsLine line = lineByRouteId.get(row.route.getRouteId());
            if (line == null) {
                line = GtfsLine.groupRoutes(List.of(row.route), profile).get(0);
            }
            Relation validMatch = (row.matchedRelation != null
                && row.matchedRelation.getDataSet() == ds
                && !row.matchedRelation.isDeleted()) ? row.matchedRelation : null;
            specsByLine.computeIfAbsent(line, k -> new ArrayList<>())
                .add(new GtfsOsmIntegrator.VariantApplySpec(row.route, row.variant, row.schedule, validMatch,
                    row.variant.getSubVariants().stream()
                        .map(v -> new GtfsOsmIntegrator.SubVariant(v,
                            shorterHours ? currentShorterHours.getOrDefault(v, "") : ""))
                        .collect(Collectors.toList()),
                    currentVia.getOrDefault(row.variant, List.of())));
        }

        Map<String, String> stopRouteRefs = createMissing ? routeRefsOfMissingStops(ds, selected, profile) : Map.of();
        List<String> colorChanges = new ArrayList<>();
        List<OsmPrimitive> touched = new ArrayList<>();
        for (Map.Entry<GtfsLine, List<GtfsOsmIntegrator.VariantApplySpec>> entry : specsByLine.entrySet()) {
            GtfsOsmIntegrator.LineApplyResult res = GtfsOsmIntegrator.buildApplyLine(
                ds, entry.getKey(), entry.getValue(), currentStops, createMissing, profile, stopRouteRefs);
            UndoRedoHandler.getInstance().add(res.getCommand());
            colorChanges.addAll(res.getColourChangeNotes());
            touched.addAll(res.getCommand().getParticipatingPrimitives());
        }
        GtfsUnsavedRoutes.remember(ds, touched);
        GtfsFixmeTodo.offerLater(activeLayer, touched);
        StopAreaCreator.afterRoutes(activeLayer, touched);
        if (!colorChanges.isEmpty()) {
            new Notification(tr("GTFS color overrode existing OSM color:\n{0}", String.join("\n", colorChanges)))
                .setIcon(JOptionPane.WARNING_MESSAGE)
                .show();
        }
        statusLabel.setText(trn("Applied {0} route variant to the active OSM layer (undoable).",
            "Applied {0} route variants to the active OSM layer (undoable).", selected.size(), selected.size())
            + " " + tr("Lines: {0}.", specsByLine.size()));
        loadApplyBtn.setEnabled(false);
        rematchCurrentRowsWithActiveProfile();
        applyTableFilter();
        loadSelectedRoutesAsync();
        return selected;
    }

    /** Returns all the lines of the feed that call at the stops that are about to be created, by stop_id. */
    private Map<String, String> routeRefsOfMissingStops(DataSet ds, List<VariantRow> selected, GtfsOperatorProfile profile) {
        if (currentFeed == null) {
            return Map.of();
        }
        Map<String, List<OsmPrimitive>> platformsByRef = GtfsOsmIntegrator.indexPlatformsByRef(ds, profile);
        Set<String> missing = new LinkedHashSet<>();
        for (VariantRow row : selected) {
            for (VariantCalls.Call call : VariantCalls.of(row.variant, row.route, currentStops, platformsByRef, ds, profile)) {
                if (call.stop() != null && call.stop().hasValidCoords() && call.platform() == null) {
                    missing.add(call.stop().getStopId());
                }
            }
        }
        try {
            return missing.isEmpty() ? Map.of() : currentFeed.loadStopRouteRefs(missing, profile);
        } catch (Exception e) {
            // the new stops then get the lines that are applied now
            Logging.warn(e);
            return Map.of();
        }
    }

    private static final class LoadedFeedData {
        final DuckDbGtfsFeed feed;
        final List<GtfsRoute> routes;
        final String feedId;
        final List<String> agencies;
        final Map<String, String> agencyNames;
        final Map<String, Set<String>> stopAgencies;

        LoadedFeedData(DuckDbGtfsFeed feed, List<GtfsRoute> routes, String feedId, List<String> agencies,
                Map<String, String> agencyNames, Map<String, Set<String>> stopAgencies) {
            this.agencyNames = agencyNames;
            this.stopAgencies = stopAgencies;
            this.agencies = agencies;
            this.feed = feed;
            this.routes = routes;
            this.feedId = feedId;
        }
    }

    private static final class LoadedRouteData {
        final List<VariantRow> rows;
        final Map<String, GtfsStop> stops;
        final DataSet dataSet;
        /** When each of the shorter variants that were dropped runs, as for opening_hours. */
        final Map<GtfsVariant, String> shorterHours;
        final Map<String, GtfsVia.Use> stationUse;

        LoadedRouteData(List<VariantRow> rows, Map<String, GtfsStop> stops, DataSet dataSet,
            Map<GtfsVariant, String> shorterHours, Map<String, GtfsVia.Use> stationUse) {
            this.stationUse = stationUse;
            this.rows = rows;
            this.stops = stops;
            this.dataSet = dataSet;
            this.shorterHours = shorterHours;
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
            "#", tr("From -> To"), trc("table column, noun (plural)", "Stops"), trc("table column, noun (plural)", "Trips"),
            tr("Dates"), tr("Interval"), tr("Duration"), trc("table column, distance in kilometres", "Dist (km)"),
            tr("Opening hours"), trc("table column, noun (plural): remarks about the variant", "Notes"),
            trc("table column: the OSM route this variant matches", "Matched OSM"),
            trc("table column: the dates from and to which the variant is in service", "Runs")
        };
        private List<VariantRow> rows = Collections.emptyList();
        private Map<String, GtfsStop> stops = Collections.emptyMap();
        private GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC;
        private Map<GtfsVariant, List<String>> via = Map.of();

        void setRows(List<VariantRow> rows, Map<String, GtfsStop> stops, GtfsOperatorProfile profile,
            Map<GtfsVariant, List<String>> via) {
            this.via = via;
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
                case 9 -> formatNotes(r);
                case 10 -> formatMatch(r.matchedRelation);
                case 11 -> formatLifespan(r.schedule);
                default -> "";
            };
        }

        private static String formatNotes(VariantRow r) {
            List<String> notes = new ArrayList<>(r.schedule != null ? r.schedule.getNotes() : List.of());
            int otherBays = r.variant.getBayVariants().size() - 1;
            if (otherBays > 0) {
                notes.add(trn("also uses {0} other bay at the terminus", "also uses {0} other bays at the terminus",
                    otherBays, otherBays));
            }
            return String.join("; ", notes);
        }

        private String formatFromTo(VariantRow r) {
            List<String> ids = r.variant.getStopIds();
            if (ids.isEmpty()) {
                return r.variant.getHeadsign();
            }
            GtfsStop first = stops.get(ids.get(0));
            GtfsStop last = stops.get(ids.get(ids.size() - 1));
            String from = first != null ? profile.normalizeStopName(first) : ids.get(0);
            String to = last != null ? profile.normalizeStopName(last) : ids.get(ids.size() - 1);
            List<String> path = new ArrayList<>(List.of(from));
            path.addAll(via.getOrDefault(r.variant, List.of()));
            path.add(to);
            return String.join(" -> ", path);
        }

        /** Returns the dates a variant runs from and to, and "temporary" if that is a short time for this feed. */
        private String formatLifespan(GtfsVariantSchedule s) {
            if (s == null || s.getFirstDate() == null) {
                return "";
            }
            String range = s.getFirstDate().equals(s.getLastDate()) ? s.getFirstDate().toString()
                : s.getFirstDate() + " - " + s.getLastDate();
            String days = trn("{0} day", "{0} days", s.getLifespanDays(), s.getLifespanDays());
            boolean temporary = s.isShortLived(profile.getScheduleOptions().temporaryMaxDays());
            return (temporary ? tr("temporary") + ": " : "") + range + " (" + days + ")";
        }

        private String formatMatch(Relation rel) {
            if (rel == null) {
                return trc("adjective: there is no OSM route for this variant yet, one will be created", "new");
            }
            return GtfsUnsavedRoutes.isUnsaved(rel) ? tr("{0}, modified", describe(rel)) : describe(rel);
        }

        /** Returns the id and the name of a route. */
        static String describe(Relation rel) {
            String name = rel.get("name");
            return rel.getUniqueId() + (name != null ? " (" + name + ")" : "");
        }
    }
}
