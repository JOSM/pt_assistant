// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.MapViewPaintable;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.tools.Logging;
import org.xml.sax.SAXException;

/**
 * Compares bus route relations in the active edit layer against open GPX layers
 * or a selected GPX/ZIP file and highlights divergences on the map.
 */
public class CompareRoutesWithGpxAction extends JosmAction {
    public CompareRoutesWithGpxAction() {
        super(tr("Compare routes with GPX..."), null,
                tr("Compare bus route relations against GTFS-generated GPX tracks"),
                null, false);
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(MainApplication.getLayerManager().getEditLayer() != null);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        OsmDataLayer editLayer = MainApplication.getLayerManager().getEditLayer();
        if (editLayer == null) {
            return;
        }
        List<TrackEntry> tracks = collectTracks();
        if (tracks.isEmpty()) {
            return;
        }
        DataSet data = editLayer.data;
        Collection<Relation> selected = new ArrayList<>(data.getSelectedRelations());

        new SwingWorker<List<ComparisonResult>, Void>() {
            @Override
            protected List<ComparisonResult> doInBackground() {
                Collection<Relation> candidates = selected.isEmpty()
                        ? GpxRouteComparison.filterCandidateRelations(
                                data, tracks, GpxRouteComparison.DEFAULT_BBOX_BUFFER_METRES)
                        : selected;
                if (candidates.isEmpty()) {
                    return List.of();
                }
                ComposedBusRoutes composed = ComposedBusRoutes.build(candidates);
                return GpxRouteComparison.compare(
                        composed, tracks,
                        GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES,
                        GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES,
                        GpxRouteComparison.DEFAULT_BBOX_BUFFER_METRES,
                        DuckDbBridge.isAvailable() ? CompareRoutesWithGpxAction::cachedShape : null);
            }

            @Override
            protected void done() {
                try {
                    List<ComparisonResult> results = get();
                    if (results.isEmpty()) {
                        new Notification(tr("No bus route relations matched the loaded GPX tracks."))
                                .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
                        return;
                    }
                    showResultsDialog(editLayer, results);
                } catch (Exception ex) {
                    Logging.error(ex);
                    JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                            tr("GPX route comparison failed: {0}", ex.getMessage()),
                            tr("GPX comparison"), JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    /** The OSM cache's stored line of a route whose ways are not loaded; null if unknown. */
    private static GpxRouteComparison.OsmShape cachedShape(Relation relation) {
        if (relation.isNew()) {
            return null;
        }
        try {
            return OsmCacheDb.routeShape(relation.getUniqueId());
        } catch (Exception e) {
            Logging.warn(e);
            return null;
        }
    }

    private List<TrackEntry> collectTracks() {
        List<GpxLayer> gpxLayers = MainApplication.getLayerManager().getLayersOfType(GpxLayer.class);
        List<TrackEntry> tracks = new ArrayList<>();
        for (GpxLayer layer : gpxLayers) {
            tracks.addAll(GpxRouteComparison.extractTracks(layer.data, layer.getName()));
        }
        if (!tracks.isEmpty()) {
            return tracks;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(tr("Select GPX or ZIP file with GTFS tracks"));
        chooser.setFileFilter(new FileNameExtensionFilter(tr("GPX and ZIP files (*.gpx, *.zip)"), "gpx", "zip"));
        if (chooser.showOpenDialog(MainApplication.getMainFrame()) != JFileChooser.APPROVE_OPTION) {
            return tracks;
        }
        File file = chooser.getSelectedFile();
        try {
            tracks.addAll(GpxRouteComparison.loadTracksFromFile(file));
        } catch (IOException | SAXException ex) {
            Logging.error(ex);
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    tr("Could not read GPX tracks from {0}: {1}", file.getName(), ex.getMessage()),
                    tr("GPX comparison"), JOptionPane.ERROR_MESSAGE);
        }
        return tracks;
    }

    private static void showResultsDialog(OsmDataLayer editLayer, List<ComparisonResult> found) {
        // a row is compared again after its ways change
        List<ComparisonResult> results = new ArrayList<>(found);
        ComparisonOverlay overlay = new ComparisonOverlay(results);
        if (MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.addTemporaryLayer(overlay);
            MainApplication.getMap().mapView.repaint();
        }

        JDialog dialog = new JDialog(MainApplication.getMainFrame(), tr("Route vs. GPX Comparison"), false);
        dialog.setLayout(new BorderLayout(8, 8));

        ComparisonTableModel model = new ComparisonTableModel(results);
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(ev -> {
            if (!ev.getValueIsAdjusting()) {
                int row = table.getSelectedRow();
                overlay.setFocused(row >= 0 && row < results.size() ? results.get(row) : null);
                if (MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
                    MainApplication.getMap().mapView.repaint();
                }
            }
        });
        dialog.add(new JScrollPane(table), BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton zoomBtn = new JButton(tr("Zoom to divergence"));
        zoomBtn.addActionListener(ev -> {
            int row = table.getSelectedRow();
            if (row >= 0 && row < results.size()) {
                zoomToDivergence(results.get(row));
            }
        });
        JButton editBtn = new JButton(tr("Open relation editor"));
        editBtn.addActionListener(ev -> {
            int row = table.getSelectedRow();
            if (row >= 0 && row < results.size()) {
                ComparisonResult r = results.get(row);
                RelationEditor.getEditor(editLayer, r.relation(),
                        r.relation().getMembersFor(r.divergingWays())).setVisible(true);
            }
        });
        JButton removeBtn = new JButton(tr("Remove ways off the track..."));
        removeBtn.setToolTipText(tr("Remove the ways of the selected route that lie mostly more than {0} m from its "
                + "GPX track", (int) GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES));
        removeBtn.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(ev -> {
            int row = table.getSelectedRow();
            removeBtn.setEnabled(row >= 0 && row < results.size() && !results.get(row).offTrackWays().isEmpty());
        });
        removeBtn.addActionListener(ev -> {
            int row = table.getSelectedRow();
            if (row < 0 || row >= results.size()) {
                return;
            }
            ComparisonResult updated = removeOffTrackWays(dialog, results.get(row));
            if (updated != null) {
                results.set(row, updated);
                model.fireTableRowsUpdated(row, row);
                overlay.setFocused(updated);
                removeBtn.setEnabled(!updated.offTrackWays().isEmpty());
                if (MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
                    MainApplication.getMap().mapView.repaint();
                }
            }
        });
        JButton rerouteBtn = new JButton(tr("Reroute along the track..."));
        rerouteBtn.setToolTipText(tr("Replace the stretches of the selected route that leave its GPX track (or run "
                + "against it) by the roads along the track, splitting ways where needed"));
        rerouteBtn.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(ev -> {
            int row = table.getSelectedRow();
            rerouteBtn.setEnabled(row >= 0 && row < results.size() && !results.get(row).fromCachedShape()
                    && !results.get(row).relation().isDeleted());
        });
        rerouteBtn.addActionListener(ev -> {
            int row = table.getSelectedRow();
            if (row < 0 || row >= results.size()) {
                return;
            }
            ComparisonResult current = results.get(row);
            GpxRerouteSupport.reroute(dialog, current, updated -> {
                int at = results.indexOf(current);
                if (at < 0) {
                    return;
                }
                results.set(at, updated);
                model.fireTableRowsUpdated(at, at);
                overlay.setFocused(updated);
                removeBtn.setEnabled(!updated.offTrackWays().isEmpty());
                if (MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
                    MainApplication.getMap().mapView.repaint();
                }
            });
        });
        JButton closeBtn = new JButton(tr("Close"));
        closeBtn.addActionListener(ev -> dialog.dispose());
        buttons.add(zoomBtn);
        buttons.add(rerouteBtn);
        buttons.add(removeBtn);
        buttons.add(editBtn);
        buttons.add(closeBtn);
        dialog.add(buttons, BorderLayout.SOUTH);

        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                if (MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
                    MainApplication.getMap().mapView.removeTemporaryLayer(overlay);
                    MainApplication.getMap().mapView.repaint();
                }
            }
        });
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setSize(1000, 320);
        dialog.setLocationRelativeTo(MainApplication.getMainFrame());
        if (!results.isEmpty()) {
            table.setRowSelectionInterval(0, 0);
        }
        dialog.setVisible(true);
    }

    /**
     * Asks, then removes the route's ways that lie mostly off its GPX track, as one undoable command.
     *
     * @return the route compared again with the same track, or null if nothing was removed
     */
    private static ComparisonResult removeOffTrackWays(java.awt.Component parent, ComparisonResult result) {
        Relation route = result.relation();
        List<Way> off = result.offTrackWays().stream().filter(w -> !w.isDeleted()).toList();
        if (off.isEmpty() || route.isDeleted() || route.getDataSet() == null) {
            return null;
        }
        AutoScaleAction.zoomTo(off);
        route.getDataSet().setSelected(off);
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < off.size() && i < 15; i++) {
            names.append("\n  • ").append(off.get(i).getDisplayName(DefaultNameFormatter.getInstance()));
        }
        if (off.size() > 15) {
            names.append("\n  ").append(trn("… and {0} more", "… and {0} more", off.size() - 15, off.size() - 15));
        }
        int kept = result.divergingWays().size() - off.size();
        String message = trn("Remove {0} way from {1}? More than half of the part the route takes lies over {2} m "
                + "from the GPX track ''{3}''.",
                "Remove {0} ways from {1}? More than half of the part the route takes lies over {2} m "
                + "from the GPX track ''{3}''.", off.size(), off.size(), route.getDisplayName(DefaultNameFormatter.getInstance()),
                (int) GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES, result.track().name()) + names
                + (kept > 0 ? "\n\n" + trn("{0} other diverging way mostly follow the track and are kept.",
                "{0} other diverging ways mostly follow the track and are kept.", kept, kept) : "")
                + "\n\n" + tr("The ways are selected on the map. This can be undone.");
        if (JOptionPane.showConfirmDialog(parent, message, tr("Remove ways off the GPX track"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE) != JOptionPane.OK_OPTION) {
            return null;
        }
        List<org.openstreetmap.josm.data.osm.RelationMember> members = GpxRouteComparison.membersWithout(route, off);
        if (members.size() == route.getMembersCount()) {
            return null;
        }
        org.openstreetmap.josm.data.UndoRedoHandler.getInstance().add(
                new org.openstreetmap.josm.command.ChangeMembersCommand(route, members) {
                    @Override
                    public String getDescriptionText() {
                        return trn("Remove {0} way off the GPX track from {1}",
                                "Remove {0} ways off the GPX track from {1}", off.size(), off.size(),
                                route.getDisplayName(DefaultNameFormatter.getInstance()));
                    }
                });
        ComparisonResult again = GpxRouteComparison.compareToTrack(ComposedBusRoutes.build(List.of(route)),
                result.track(), GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES,
                GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES);
        return again != null ? again : result;
    }

    private static void zoomToDivergence(ComparisonResult result) {
        if (!result.divergingWays().isEmpty()) {
            AutoScaleAction.zoomTo(result.divergingWays());
            return;
        }
        if (!result.uncoveredGpxSegments().isEmpty() && MainApplication.isDisplayingMapView()
                && MainApplication.getMap() != null) {
            Bounds bounds = null;
            for (List<LatLon> seg : result.uncoveredGpxSegments()) {
                for (LatLon pt : seg) {
                    if (bounds == null) {
                        bounds = new Bounds(pt);
                    } else {
                        bounds.extend(pt);
                    }
                }
            }
            if (bounds != null) {
                MainApplication.getMap().mapView.zoomTo(bounds);
            }
        }
    }

    private static final class ComparisonOverlay implements MapViewPaintable {
        private final List<ComparisonResult> results;
        private ComparisonResult focused;

        private ComparisonOverlay(List<ComparisonResult> results) {
            this.results = results;
        }

        private void setFocused(ComparisonResult focused) {
            this.focused = focused;
        }

        @Override
        public void paint(Graphics2D g, MapView mv, Bounds box) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                List<ComparisonResult> toDraw = focused != null ? List.of(focused) : results;
                for (ComparisonResult r : toDraw) {
                    g2.setColor(new Color(0, 184, 148, 210));
                    g2.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    for (List<LatLon> seg : r.uncoveredGpxSegments()) {
                        Path2D path = new Path2D.Double();
                        for (int i = 0; i < seg.size(); i++) {
                            Point2D pt = mv.getPoint2D(seg.get(i));
                            if (i == 0) {
                                path.moveTo(pt.getX(), pt.getY());
                            } else {
                                path.lineTo(pt.getX(), pt.getY());
                            }
                        }
                        g2.draw(path);
                    }
                    g2.setColor(new Color(220, 38, 38, 210));
                    g2.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    for (Way way : r.divergingWays()) {
                        Path2D path = new Path2D.Double();
                        boolean first = true;
                        for (Node node : way.getNodes()) {
                            if (!node.isLatLonKnown()) {
                                continue;
                            }
                            Point2D pt = mv.getPoint2D(node.getCoor());
                            if (first) {
                                path.moveTo(pt.getX(), pt.getY());
                                first = false;
                            } else {
                                path.lineTo(pt.getX(), pt.getY());
                            }
                        }
                        if (!first) {
                            g2.draw(path);
                        }
                    }
                }
            } finally {
                g2.dispose();
            }
        }
    }

    private static final class ComparisonTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {
                tr("Route"), tr("Matched GPX"), tr("OSM (m)"), tr("GPX (m)"), tr("Max dev (m)"),
                tr("Diverging ways"), tr("Uncovered GPX"), tr("Stop issues"), tr("Flags")
        };
        private final List<ComparisonResult> results;

        private ComparisonTableModel(List<ComparisonResult> results) {
            this.results = results;
        }

        @Override
        public int getRowCount() {
            return results.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ComparisonResult r = results.get(rowIndex);
            switch (columnIndex) {
            case 0:
                return r.relation().getDisplayName(DefaultNameFormatter.getInstance());
            case 1:
                return r.track().name();
            case 2:
                return String.format(Locale.ROOT, "%.0f", r.osmLengthMetres());
            case 3:
                return String.format(Locale.ROOT, "%.0f", r.gpxLengthMetres());
            case 4:
                return String.format(Locale.ROOT, "%.1f", r.maxDeviationMetres());
            case 5:
                return r.divergingWays().size();
            case 6:
                return r.uncoveredGpxSegments().size();
            case 7:
                return r.stopIssues().size();
            case 8:
                List<String> flags = new ArrayList<>();
                if (r.reversed()) {
                    flags.add(tr("REVERSED"));
                }
                if (r.hasGaps()) {
                    flags.add(tr("GAPS"));
                }
                if (r.fromCachedShape()) {
                    // ways not loaded: compared with the shape stored in the OSM cache
                    flags.add(tr("CACHED SHAPE"));
                }
                return String.join(", ", flags);
            default:
                return "";
            }
        }
    }
}
