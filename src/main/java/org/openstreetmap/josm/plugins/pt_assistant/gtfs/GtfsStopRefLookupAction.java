// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.tools.Logging;

/**
 * Looks up the GTFS stops near the selected stop in the OSM cache and shows the reference each has under the
 * operator's key (e.g. {@code ref:De_Lijn}), and which OSM stops carry it already: what is needed to decide whether a
 * newly mapped stop next to another one is the same stop, and which reference it gets.
 */
public class GtfsStopRefLookupAction extends JosmAction {

    /** How far around the selected stop GTFS stops are looked for. */
    static final double RADIUS_METRES = 100;

    public GtfsStopRefLookupAction() {
        super(tr("Look up GTFS stop reference..."), (String) null,
            tr("Shows the GTFS stops near the selected bus stop with their operator reference, and which OSM stops "
                + "have it already"), null, false);
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(getLayerManager().getEditDataSet() != null);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet data = getLayerManager().getEditDataSet();
        OsmPrimitive stop = data == null ? null : data.getSelected().stream()
            .filter(p -> OsmCacheDb.isStop(p) && p.getBBox() != null).findFirst().orElse(null);
        if (stop == null) {
            new Notification(tr("Select a bus stop, platform or stop position first.")).show();
            return;
        }
        LatLon at = stop.getBBox().getCenter();
        DuckDbInstaller.runWithDuckDb(tr("Looking up GTFS stops"), () -> MainApplication.worker.submit(() -> {
            try {
                List<OsmCacheDb.GtfsStopNear> near = OsmCacheDb.gtfsStopsNear(at.lat(), at.lon(), RADIUS_METRES, 15);
                javax.swing.SwingUtilities.invokeLater(() -> show(data, stop, near));
            } catch (SQLException ex) {
                Logging.error(ex);
                javax.swing.SwingUtilities.invokeLater(() -> new Notification(
                    tr("The GTFS stops could not be read from the cache: {0}", ex.getMessage())).show());
            }
        }));
    }

    /** What an OSM stop in the data set shows for a key: the stops that carry the reference, loaded or cached. */
    static List<String> holders(DataSet data, OsmPrimitive selected, OsmCacheDb.GtfsStopNear stop, LatLon at) {
        List<String> out = new ArrayList<>();
        if (stop.refKey() == null || stop.stopRef() == null || stop.stopRef().isBlank()) {
            return out;
        }
        for (OsmPrimitive p : data.allNonDeletedPrimitives()) {
            if (p != selected && stop.stopRef().equals(p.get(stop.refKey()))) {
                out.add(p.getType().getAPIName() + " " + p.getUniqueId() + " " + name(p)
                    + (p.getBBox() == null ? "" : String.format(Locale.ROOT, " (%.0f m)",
                        at.greatCircleDistance(p.getBBox().getCenter())))
                    + (p.isNew() || p.isModified() ? " " + tr("edited") : ""));
            }
        }
        for (OsmCacheDb.RefHolder h : stop.holders()) {
            String key = h.osmType() + " " + h.osmId();
            if (out.stream().noneMatch(s -> s.startsWith(key + " "))
                && !(selected.getType().getAPIName().equals(h.osmType()) && selected.getUniqueId() == h.osmId())) {
                out.add(key + " " + (h.name() == null ? "" : h.name()) + String.format(Locale.ROOT, " (%.0f m)",
                    h.distanceMetres()) + " " + tr("cache"));
            }
        }
        return out;
    }

    private static String name(OsmPrimitive p) {
        String n = p.get("name");
        return n == null ? "" : n;
    }

    private void show(DataSet data, OsmPrimitive stop, List<OsmCacheDb.GtfsStopNear> near) {
        LatLon at = stop.getBBox().getCenter();
        JDialog dialog = new JDialog(MainApplication.getMainFrame(), tr("GTFS stops near {0}", name(stop)), false);
        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 8, 8, 8));

        if (near.isEmpty()) {
            root.add(new JLabel("<html>" + tr("The cache has no GTFS stop within {0} m.", (int) RADIUS_METRES) + "<br>"
                + tr("Load the feed in the GTFS browser and update the cache.") + "</html>"), BorderLayout.CENTER);
            dialog.setContentPane(root);
            dialog.pack();
            dialog.setLocationRelativeTo(MainApplication.getMainFrame());
            dialog.setVisible(true);
            return;
        }

        String[] columns = {tr("Distance"), tr("GTFS name"), tr("Key"), tr("Reference"), tr("GTFS stop id"),
            tr("OSM stops with this reference")};
        DefaultTableModel model = new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        List<List<String>> holderLists = new ArrayList<>();
        for (OsmCacheDb.GtfsStopNear g : near) {
            List<String> holders = holders(data, stop, g, at);
            holderLists.add(holders);
            model.addRow(new Object[] {String.format(Locale.ROOT, "%.0f m", g.distanceMetres()), g.name(),
                g.refKey() == null ? "" : g.refKey(), g.stopRef() == null ? "" : g.stopRef(), g.stopId(),
                holders.isEmpty() ? tr("none: free") : holders.stream().collect(Collectors.joining("; "))});
        }
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowSelectionInterval(0, 0);
        table.getColumnModel().getColumn(5).setPreferredWidth(360);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(900, Math.min(300, 40 + 20 * near.size())));
        root.add(scroll, BorderLayout.CENTER);

        StringBuilder own = new StringBuilder();
        near.stream().map(OsmCacheDb.GtfsStopNear::refKey).filter(k -> k != null).distinct().forEach(k -> {
            String v = stop.get(k);
            own.append(k).append(" = ").append(v == null ? tr("(not set)") : v).append("   ");
        });
        JLabel info = new JLabel("<html>" + tr("The selected stop: {0}", name(stop)) + ", " + own
            + "<br>" + tr("A reference that other OSM stops carry already suggests that the stops are one stop "
            + "(merge them), or that the reference is on the wrong one.") + "</html>");
        root.add(info, BorderLayout.NORTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton set = new JButton(tr("Set the reference on the selected stop"));
        set.addActionListener(ev -> {
            OsmCacheDb.GtfsStopNear g = near.get(table.getSelectedRow());
            if (g.refKey() == null || g.stopRef() == null || g.stopRef().isBlank()) {
                new Notification(tr("This GTFS stop has no reference under an operator key.")).show();
                return;
            }
            UndoRedoHandler.getInstance().add(new ChangePropertyCommand(List.of(stop), g.refKey(), g.stopRef()));
            dialog.dispose();
        });
        JButton select = new JButton(tr("Select the OSM stops with it"));
        select.addActionListener(ev -> {
            int row = table.getSelectedRow();
            OsmCacheDb.GtfsStopNear g = near.get(row);
            List<OsmPrimitive> found = new ArrayList<>();
            found.add(stop);
            if (g.refKey() != null) {
                for (OsmPrimitive p : data.allNonDeletedPrimitives()) {
                    if (p != stop && g.stopRef() != null && g.stopRef().equals(p.get(g.refKey()))) {
                        found.add(p);
                    }
                }
            }
            data.setSelected(found);
            if (found.size() > 1) {
                org.openstreetmap.josm.actions.AutoScaleAction.zoomTo(found);
            } else {
                new Notification(tr("No OSM stop in the loaded data has this reference.")).show();
            }
        });
        JButton close = new JButton(tr("Close"));
        close.addActionListener(ev -> dialog.dispose());
        buttons.add(set);
        buttons.add(select);
        buttons.add(close);
        root.add(buttons, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.pack();
        dialog.setLocationRelativeTo(MainApplication.getMainFrame());
        dialog.setVisible(true);
    }
}
