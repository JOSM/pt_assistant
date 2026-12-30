// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Rectangle2D;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

import org.openstreetmap.josm.actions.mapmode.MapMode;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.ExtendedDialog;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * The DoubleSplitAction is a mapmode that allows users to add a bus_bay, a
 * bridge or a tunnel: they click where it starts and where it ends.
 *
 * @author Biswesh
 */
public class DoubleSplitAction extends MapMode implements KeyListener {
    private static final String CULVERT = "culvert";
    private static final String NONE = "none";

    private final transient Set<OsmPrimitive> newHighlights = new HashSet<>();
    private final transient Set<OsmPrimitive> oldHighlights = new HashSet<>();
    private final transient DoubleSplitLayer temporaryLayer = new DoubleSplitLayer();
    /** The point clicked first, or null. */
    private transient RoadStretch.End first;
    /** The point clicked second, while the dialog about the stretch is open; else null. */
    private transient RoadStretch.End second;
    private transient ExtendedDialog dialog;

    private final Cursor cursorJoinNode;
    private final Cursor cursorJoinWay;

    /**
     * Creates a new DoubleSplitAction
     */
    public DoubleSplitAction() {
        super(tr("Double Split"), "double_split", tr("Double Split"),
            Shortcut.registerShortcut("pt_assistant:double_split", tr("PT Assistant: Double Split"),
                KeyEvent.CHAR_UNDEFINED, Shortcut.NONE), getCursor());
        cursorJoinNode = ImageProvider.getCursor("crosshair", "joinnode");
        cursorJoinWay = ImageProvider.getCursor("crosshair", "joinway");
    }

    private static Cursor getCursor() {
        return Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR);
    }

    @Override
    public boolean layerIsSupported(Layer l) {
        return isEditableDataLayer(l);
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(getLayerManager().getEditLayer() != null);
    }

    @Override
    public void enterMode() {
        super.enterMode();
        var map = MainApplication.getMap();
        if (map != null && map.mapView != null) {
            map.mapView.addMouseListener(this);
            map.mapView.addMouseMotionListener(this);
            map.mapView.addKeyListener(this);
            map.mapView.addTemporaryLayer(temporaryLayer);
        }
    }

    @Override
    public void exitMode() {
        newHighlights.clear();
        updateHighlights();
        super.exitMode();
        var map = MainApplication.getMap();
        if (map != null && map.mapView != null) {
            map.mapView.removeMouseListener(this);
            map.mapView.removeMouseMotionListener(this);
            map.mapView.removeKeyListener(this);
            map.mapView.removeTemporaryLayer(temporaryLayer);
        }
        reset();
    }

    private void reset() {
        first = null;
        second = null;
        if (dialog != null) {
            dialog.dispose();
            dialog = null;
        }
        temporaryLayer.invalidate();
    }

    /** Returns the point of a road that is meant with a click, or null if there is none near. */
    private static RoadStretch.End pointAt(Point p) {
        MapView mapView = MainApplication.getMap().mapView;
        // a stop beside the road or the corner of a building is not meant, however near it is
        Node node = mapView.getNearestNode(p, n -> n.isUsable() && roadOf((Node) n) != null);
        if (node != null) {
            return RoadStretch.at(roadOf(node), node);
        }
        Way way = mapView.getNearestWay(p, w -> w.isSelectable() && RoadStretch.isRoad(w));
        return way == null ? null : RoadStretch.at(way, mapView.getEastNorth(p.x, p.y));
    }

    private static Way roadOf(Node node) {
        return node.getParentWays().stream().filter(w -> w.isSelectable() && RoadStretch.isRoad(w)).findFirst().orElse(null);
    }

    private void apply(RoadStretch stretch, String key, String value) {
        RoadStretch.Edit edit = stretch.tag(key, value);
        if (edit != null) {
            UndoRedoHandler.getInstance().add(edit.command());
            edit.ways().get(0).getDataSet().setSelected(edit.ways());
        } else if (!key.isEmpty()) {
            new Notification(tr("Nothing was changed: the ways have the tag already, they changed meanwhile, or they were "
                + "not split.")).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
        }
    }

    @Override
    public void mouseMoved(MouseEvent e) {

        // while the mouse is moving, surroundings are checked
        // if anything is found, it will be highlighted.
        // priority is given to nodes
        Cursor newCurs = getCursor();

        RoadStretch.End point = pointAt(e.getPoint());
        if (point != null) {
            newHighlights.add(point.isNew() ? point.way() : point.node());
            newCurs = point.isNew() ? cursorJoinWay : cursorJoinNode;
        }

        MainApplication.getMap().mapView.setCursor(newCurs);
        updateHighlights();
    }

    @Override
    public void mouseClicked(MouseEvent e) {

        if (dialog != null) {
            dialog.toFront();
            return;
        }
        RoadStretch.End point = pointAt(e.getPoint());
        if (point == null) {
            return;
        }
        if (first == null) {
            first = point;
        } else {
            RoadStretch stretch = RoadStretch.between(first, point);
            if (stretch != null) {
                second = point;
                dialog = new SelectFromOptionDialog(stretch);
                dialog.setModal(false);
                dialog.showDialog();
            } else if (first.node().greatCircleDistance(point.node()) > 0.01) {
                // the point clicked now can be the start of another stretch
                first = point;
                new Notification(tr("The two points are not on ways that are connected nearby. "
                    + "The last one is now the first point: click where the stretch ends."))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            }
        }
        temporaryLayer.invalidate();
    }

    // turn off what has been highlighted on last mouse move and highlight what has
    // to be highlighted now
    private void updateHighlights() {
        if ((oldHighlights == null || oldHighlights.isEmpty()) && (newHighlights == null || newHighlights.isEmpty())) {
            return;
        }

        if (oldHighlights != null) {
            for (OsmPrimitive osm : oldHighlights) {
                osm.setHighlighted(false);
            }
        }


        for (OsmPrimitive osm : newHighlights) {
            osm.setHighlighted(true);
        }

        if (MainApplication.getLayerManager().getEditLayer() != null) {
            MainApplication.getLayerManager().getEditLayer().invalidate();
        }

        assert oldHighlights != null;
        oldHighlights.clear();
        oldHighlights.addAll(newHighlights);
        newHighlights.clear();
    }

    @Override
    public void keyTyped(KeyEvent e) {
        // Do nothing
    }

    @Override
    public void keyPressed(KeyEvent e) {
        boolean z = e.getKeyCode() == KeyEvent.VK_Z;
        updateKeyModifiers(e);
        if (z && first != null && second == null) {
            reset();
        }
    }

    @Override
    public void keyReleased(KeyEvent e) {
        // Do nothing
    }

    /** Asks what the stretch is: a bus_bay, a tunnel or a bridge for instance. */
    private class SelectFromOptionDialog extends ExtendedDialog {
        private final JComboBox<String> keys;
        private final JComboBox<String> values = new JComboBox<>();
        private final transient RoadStretch stretch;
        private final transient RoadStretch.Proposal proposal;

        SelectFromOptionDialog(RoadStretch stretch) {
            super(MainApplication.getMainFrame(), tr("What do you want the segment to be?"),
                new String[] {tr("Ok"), tr("Cancel")}, true);
            this.stretch = stretch;
            this.proposal = stretch.propose();

            setButtonIcons("ok", "cancel");
            setCancelButton(2);
            configureContextsensitiveHelp("/Dialog/AddValue", true /* show help button */);

            // the likely one first
            Set<String> options = new LinkedHashSet<>(List.of(proposal.key(), RoadStretch.BUS_BAY, RoadStretch.BRIDGE,
                RoadStretch.TUNNEL, RoadStretch.TRAFFIC_CALMING, NONE));
            keys = new JComboBox<>(options.toArray(new String[0]));
            keys.setEditable(true);
            keys.addActionListener(e -> updateValues());
            values.setEditable(true);
            updateValues();

            final JPanel pane = new JPanel(new GridBagLayout());
            pane.add(new JLabel(tr("Select the appropriate option")), GBC.eol().fill(GridBagConstraints.HORIZONTAL));
            pane.add(keys, GBC.eop().fill(GridBagConstraints.HORIZONTAL));
            pane.add(values, GBC.eop().fill(GridBagConstraints.HORIZONTAL));
            if (stretch.hasMixedDirections()) {
                pane.add(new JLabel(tr("Left and right are those of the way at the first point.")),
                    GBC.eol().fill(GridBagConstraints.HORIZONTAL));
            }
            setContent(pane, false);
            setDefaultCloseOperation(HIDE_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    reset();
                }
            });
        }

        private String key() {
            return keys.getSelectedItem() == null ? "" : keys.getSelectedItem().toString().trim();
        }

        private void updateValues() {
            List<String> options = switch (key()) {
                case RoadStretch.BUS_BAY -> proposal.sides();
                case RoadStretch.BRIDGE -> List.of("yes");
                case RoadStretch.TUNNEL -> RoadStretch.TUNNEL.equals(proposal.key())
                    ? List.of(CULVERT, "yes", "building_passage") : List.of("yes", CULVERT, "building_passage");
                case RoadStretch.TRAFFIC_CALMING -> List.of("table");
                default -> List.of("");
            };
            values.setModel(new DefaultComboBoxModel<>(options.toArray(new String[0])));
        }

        @Override
        protected void buttonAction(int buttonIndex, ActionEvent evt) {
            super.buttonAction(buttonIndex, evt);
            toggleSaveState(); // necessary since #showDialog() does not handle it due to the non-modal dialog

            if (getValue() == 3) {
                return; // the help button
            }
            String value = values.getSelectedItem() == null ? "" : values.getSelectedItem().toString().trim();
            boolean onlySplit = key().isEmpty() || NONE.equals(key()) || value.isEmpty();
            reset();
            if (getValue() == 1) {
                apply(stretch, onlySplit ? "" : key(), value);
            }
        }
    }

    private class DoubleSplitLayer extends AbstractMapViewPaintable {
        @Override
        public void paint(Graphics2D g, MapView mv, Bounds bbox) {
            for (RoadStretch.End end : new RoadStretch.End[] {first, second}) {
                if (end != null) {
                    Point p = mv.getPoint(end.node());
                    g.setColor(Color.RED);
                    g.fill(new Rectangle2D.Double(p.x - 3d, p.y - 3d, 6, 6));
                }
            }
        }
    }

}
