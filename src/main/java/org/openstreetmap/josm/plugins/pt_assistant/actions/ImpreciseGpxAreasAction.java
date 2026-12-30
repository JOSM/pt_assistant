// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Graphics2D;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.GpxPlaceQuestion;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas.Area;

/** Shows the areas where the mapper said that GPX tracks are imprecise, and deletes them. */
public final class ImpreciseGpxAreasAction extends JosmAction {
    private static final long serialVersionUID = 1L;
    /** What is shown around an area, in metres. */
    private static final double AROUND_METRES = 100;

    private transient JDialog dialog;

    /** Creates the action. */
    public ImpreciseGpxAreasAction() {
        super(tr("Places with imprecise GPX tracks..."), "layer/gpx_small",
            tr("Show or delete the places where you said that a GPX track is imprecise and the route is right"),
            null, false, "pt_assistant/imprecisegpx", true);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        if (dialog != null) {
            dialog.dispose();
        }
        dialog = create();
        dialog.setVisible(true);
    }

    private static JDialog create() {
        Model model = new Model();
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(480);
        JLabel text = new JLabel();
        JButton show = new JButton(tr("Show on the map"));
        JButton delete = new JButton(tr("Delete"));
        JButton close = new JButton(tr("Close"));
        Runnable update = () -> {
            text.setText(model.areas.isEmpty()
                ? tr("There are none. They are made with Fix on a warning that a route diverges from its GPX track.")
                : tr("The validator does not compare routes with these GPX tracks here. After you delete a place, "
                    + "validate again to see its warnings."));
            boolean selected = table.getSelectedRowCount() > 0;
            delete.setEnabled(selected);
            show.setEnabled(selected && MainApplication.isDisplayingMapView());
            if (MainApplication.isDisplayingMapView()) {
                MainApplication.getMap().mapView.repaint();
            }
        };
        table.getSelectionModel().addListSelectionListener(event -> update.run());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) {
                    zoomTo(selected(table, model));
                }
            }
        });
        show.addActionListener(event -> zoomTo(selected(table, model)));
        delete.addActionListener(event -> {
            GpxImpreciseAreas.remove(selected(table, model));
            model.read();
            update.run();
        });

        JDialog window = new JDialog(MainApplication.getMainFrame(), tr("Places with imprecise GPX tracks"), false);
        close.addActionListener(event -> window.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(show);
        buttons.add(delete);
        buttons.add(close);
        text.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        window.add(text, BorderLayout.NORTH);
        window.add(new JScrollPane(table), BorderLayout.CENTER);
        window.add(buttons, BorderLayout.SOUTH);
        window.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        window.setSize(900, 400);
        window.setLocationRelativeTo(MainApplication.getMainFrame());
        MapFrame map = MainApplication.getMap();
        if (map != null) {
            Boxes boxes = new Boxes(table, model);
            map.mapView.addTemporaryLayer(boxes);
            window.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent event) {
                    map.mapView.removeTemporaryLayer(boxes);
                }
            });
        }
        update.run();
        return window;
    }

    private static List<Area> selected(JTable table, Model model) {
        return Arrays.stream(table.getSelectedRows()).map(table::convertRowIndexToModel).mapToObj(model.areas::get)
            .toList();
    }

    private static void zoomTo(List<Area> areas) {
        if (areas.isEmpty() || !MainApplication.isDisplayingMapView()) {
            return;
        }
        Bounds all = new Bounds(areas.get(0).box());
        areas.forEach(area -> all.extend(area.box()));
        MainApplication.getMap().mapView.zoomTo(GpxImpreciseAreas.grow(all, AROUND_METRES));
    }

    /** Draws the areas while the window is open, the selected ones in another colour. */
    private static final class Boxes extends AbstractMapViewPaintable {
        private final JTable table;
        private final Model model;

        Boxes(JTable table, Model model) {
            this.table = table;
            this.model = model;
        }

        @Override
        public void paint(Graphics2D g, MapView mv, Bounds bbox) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setStroke(new BasicStroke(3));
            List<Area> selected = selected(table, model);
            for (Area area : model.areas) {
                Bounds box = area.box();
                if (!box.intersects(bbox)) {
                    continue;
                }
                Path2D line = new Path2D.Double();
                for (LatLon corner : List.of(box.getMin(), new LatLon(box.getMinLat(), box.getMaxLon()), box.getMax(),
                        new LatLon(box.getMaxLat(), box.getMinLon()))) {
                    Point2D at = mv.getPoint2D(corner);
                    if (line.getCurrentPoint() == null) {
                        line.moveTo(at.getX(), at.getY());
                    } else {
                        line.lineTo(at.getX(), at.getY());
                    }
                }
                line.closePath();
                g2.setColor(selected.contains(area) ? Color.ORANGE : Color.CYAN);
                g2.draw(line);
            }
            g2.dispose();
        }
    }

    /** The rows of the table. */
    private static final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private transient List<Area> areas = List.of();
        private transient Map<String, String> feedNames = new HashMap<>();

        Model() {
            read();
        }

        void read() {
            areas = GpxImpreciseAreas.list();
            areas.stream().filter(Area::wholeFeed)
                .forEach(area -> feedNames.computeIfAbsent(area.name(), GpxPlaceQuestion::feedName));
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return areas.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> tr("GPX tracks");
                case 1 -> tr("Size (m)");
                default -> tr("Accepted deviation (m)");
            };
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 0 ? String.class : Long.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Area area = areas.get(row);
            return switch (column) {
                case 0 -> area.wholeFeed() ? tr("All tracks of {0}", feedNames.get(area.name())) : area.name();
                case 1 -> Math.round(GpxImpreciseAreas.longestSide(area.box()));
                // an area of an older version has no limit
                default -> Double.isInfinite(area.metres()) ? null : Math.round(area.metres());
            };
        }
    }
}
