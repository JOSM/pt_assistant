// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.GpxStops.Mapped;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.GpxStops.Place;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;

/** Asks which of the waypoints are stops to add, and what their names are. */
final class GpxStopsDialog {

    /** How much of the map is shown around the place that is selected in the table, in metres. */
    private static final double SHOWN_METRES = 80;

    private GpxStopsDialog() {
    }

    /**
     * Shows the places. The one that is selected in the table is shown on the map.
     *
     * @param owner the window it belongs to
     * @param places the places
     * @param mapped the stop that is mapped already near each place, or null
     * @param problem why it is not known what is mapped already, or null
     * @return the stops to add, with the names that the mapper wants; null if the mapper cancelled it
     */
    static List<Place> ask(Window owner, List<Place> places, List<Mapped> mapped, String problem) {
        Model model = new Model(places, mapped);
        JOptionPane pane = new JOptionPane(panel(model, problem), JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
        JDialog dialog = pane.createDialog(owner, tr("Stops from GPX recordings"));
        dialog.setResizable(true);
        // at the bottom, as the place it asks about is shown in the middle of the map
        dialog.setLocation(owner.getX() + 40, Math.max(0, owner.getY() + owner.getHeight() - dialog.getHeight() - 30));
        dialog.setVisible(true);
        dialog.dispose();
        return Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue()) ? model.chosen() : null;
    }

    static JPanel panel(Model model, String problem) {
        JTable table = new JTable(model);
        // a name that is still being typed when OK is pressed counts
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(0).setMaxWidth(60);
        table.getColumnModel().getColumn(1).setPreferredWidth(230);
        table.getColumnModel().getColumn(2).setPreferredWidth(230);
        table.getColumnModel().getColumn(3).setMaxWidth(70);
        table.getColumnModel().getColumn(4).setPreferredWidth(260);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && table.getSelectedRowCount() == 1) {
                show(model.places.get(table.convertRowIndexToModel(table.getSelectedRow())));
            }
        });
        JLabel count = new JLabel();
        Runnable tell = () -> count.setText(trn("{0} stop will be added", "{0} stops will be added", model.count(), model.count()));
        model.addTableModelListener(e -> tell.run());
        tell.run();

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        buttons.add(button(tr("Tick the selected rows"), table, model, true));
        buttons.add(button(tr("Untick the selected rows"), table, model, false));
        buttons.add(count);

        String text = tr("Tick the waypoints that are stops. The ones that were recorded as a stop are ticked already, "
            + "unless a stop is mapped there. Click on a row to see the place on the map. The names can be changed.");
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.add(WizardDialog.text(problem == null ? text : problem + "\n\n" + text), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(860, Math.min(300, 40 + table.getRowHeight() * (model.getRowCount() + 1))));
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private static JButton button(String text, JTable table, Model model, boolean ticked) {
        JButton button = new JButton(text);
        button.addActionListener(e -> model.tick(Arrays.stream(table.getSelectedRows())
            .map(table::convertRowIndexToModel).toArray(), ticked));
        return button;
    }

    private static void show(Place place) {
        if (MainApplication.isDisplayingMapView()) {
            MainApplication.getMap().mapView.zoomTo(new org.openstreetmap.josm.data.Bounds(place.at(),
                SHOWN_METRES / 111_320, SHOWN_METRES / 111_320));
        }
    }

    /** The places, each with a tick and a name. */
    static final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final transient List<Place> places;
        private final transient List<Mapped> mapped;
        private final boolean[] ticked;
        private final String[] names;

        Model(List<Place> places, List<Mapped> mapped) {
            this.places = List.copyOf(places);
            this.mapped = new ArrayList<>(mapped);
            this.ticked = new boolean[places.size()];
            this.names = new String[places.size()];
            for (int i = 0; i < ticked.length; i++) {
                ticked[i] = places.get(i).stop() && mapped.get(i) == null;
                names[i] = places.get(i).name();
            }
        }

        int count() {
            int count = 0;
            for (boolean t : ticked) {
                count += t ? 1 : 0;
            }
            return count;
        }

        void tick(int[] rows, boolean value) {
            for (int row : rows) {
                ticked[row] = value;
                fireTableCellUpdated(row, 0);
            }
        }

        List<Place> chosen() {
            List<Place> out = new ArrayList<>();
            for (int i = 0; i < ticked.length; i++) {
                if (ticked[i]) {
                    Place p = places.get(i);
                    out.add(new Place(p.at(), p.recorded(), names[i], p.heading(), true, p.times()));
                }
            }
            return out;
        }

        @Override
        public int getRowCount() {
            return ticked.length;
        }

        @Override
        public int getColumnCount() {
            return 5;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> tr("Add");
                case 1 -> tr("Name");
                case 2 -> tr("Recorded as");
                case 3 -> tr("Times");
                default -> tr("Mapped already");
            };
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 0 ? Boolean.class : column == 3 ? Integer.class : String.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column <= 1;
        }

        @Override
        public Object getValueAt(int row, int column) {
            return switch (column) {
                case 0 -> ticked[row];
                case 1 -> names[row];
                case 2 -> places.get(row).recorded();
                case 3 -> places.get(row).times();
                default -> describe(mapped.get(row));
            };
        }

        private static String describe(Mapped stop) {
            if (stop == null) {
                return "";
            }
            OsmPrimitive p = stop.stop();
            String name = p.hasKey("name") ? p.get("name") : tr("a stop without a name");
            return stop.otherSide() ? tr("{0}, {1}, on the other side of the road", name, GpxStops.metres(stop.metres()))
                : tr("{0}, {1}", name, GpxStops.metres(stop.metres()));
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (column == 0) {
                ticked[row] = Boolean.TRUE.equals(value);
            } else {
                names[row] = String.valueOf(value).strip();
            }
            fireTableCellUpdated(row, column);
        }
    }
}
