// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.StopAreas.Doubt;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;

/** Asks about the members of new stop areas that are not certain. */
final class StopAreaReview {

    private StopAreaReview() {
    }

    /**
     * Shows the members. The one that is selected in the list is shown on the map.
     *
     * @param owner the window it belongs to
     * @param doubts what to ask
     * @return the ones that do not belong; null if the mapper cancelled it all
     */
    static List<Doubt> ask(Window owner, List<Doubt> doubts) {
        Model model = new Model(doubts);
        JOptionPane pane = new JOptionPane(panel(model), JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
        JDialog dialog = pane.createDialog(owner, tr("Check the stop areas"));
        dialog.setResizable(true);
        // at the bottom, as the object it asks about is shown in the middle of the map
        dialog.setLocation(owner.getX() + 40, Math.max(0, owner.getY() + owner.getHeight() - dialog.getHeight() - 30));
        dialog.setVisible(true);
        dialog.dispose();
        return Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue()) ? model.excluded() : null;
    }

    static JPanel panel(Model model) {
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getColumnModel().getColumn(0).setMaxWidth(70);
        table.getColumnModel().getColumn(3).setPreferredWidth(260);
        table.getSelectionModel().addListSelectionListener(e -> {
            int row = table.getSelectedRow();
            if (!e.getValueIsAdjusting() && row >= 0) {
                show(model.doubts.get(row));
            }
        });
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        int n = model.doubts.size();
        panel.add(WizardDialog.text(trn("It is not certain that this object belongs in the stop area. Click on it to see "
            + "it on the map, and remove the tick if it does not.", "It is not certain that these {0} objects belong in "
            + "the stop areas. Click on one to see it on the map, and remove the tick if it does not.", n, n)),
            BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(680, Math.min(190, 40 + table.getRowHeight() * (n + 1))));
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    /** Selects the object, and shows it on the map with the stop. */
    private static void show(Doubt doubt) {
        OsmPrimitive p = doubt.member();
        if (p.getDataSet() == null || !MainApplication.isDisplayingMapView()) {
            return;
        }
        p.getDataSet().setSelected(p);
        List<OsmPrimitive> all = new ArrayList<>(doubt.area().stops());
        all.add(p);
        AutoScaleAction.zoomTo(all);
        MainApplication.getMap().mapView.zoomToFactor(2.5);
    }

    /** The objects, each with a tick. */
    static final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final transient List<Doubt> doubts;
        private final boolean[] included;

        Model(List<Doubt> doubts) {
            this.doubts = List.copyOf(doubts);
            this.included = new boolean[doubts.size()];
            java.util.Arrays.fill(included, true);
        }

        List<Doubt> excluded() {
            List<Doubt> out = new ArrayList<>();
            for (int i = 0; i < included.length; i++) {
                if (!included[i]) {
                    out.add(doubts.get(i));
                }
            }
            return out;
        }

        @Override
        public int getRowCount() {
            return included.length;
        }

        @Override
        public int getColumnCount() {
            return 4;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> tr("Include");
                case 1 -> tr("Stop area");
                case 2 -> tr("Object");
                default -> tr("Why it is not certain");
            };
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 0;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Doubt d = doubts.get(row);
            return switch (column) {
                case 0 -> included[row];
                case 1 -> d.area().label();
                case 2 -> kind(d.member());
                default -> d.reason();
            };
        }

        private static String kind(OsmPrimitive p) {
            String kind = p.hasTag("amenity", "shelter") ? tr("shelter") : p.hasTag("amenity", "bench") ? tr("bench")
                : p.hasTag("amenity", "waste_basket") ? tr("waste basket")
                : p.hasTag("public_transport", "stop_position") ? tr("stop position") : tr("platform");
            return kind + ": " + p.getDisplayName(DefaultNameFormatter.getInstance());
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            included[row] = Boolean.TRUE.equals(value);
            fireTableCellUpdated(row, column);
        }
    }
}
